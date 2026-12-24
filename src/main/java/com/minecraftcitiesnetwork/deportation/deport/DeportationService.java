package com.minecraftcitiesnetwork.deportation.deport;

import com.minecraftcitiesnetwork.deportation.api.ActionResult;
import com.minecraftcitiesnetwork.deportation.api.ActionResult.Outcome;
import com.minecraftcitiesnetwork.deportation.api.ActionResult.Warning;
import com.minecraftcitiesnetwork.deportation.api.DeportationChange;
import com.minecraftcitiesnetwork.deportation.api.event.PlayerDeportedEvent;
import com.minecraftcitiesnetwork.deportation.api.event.PlayerUndeportedEvent;
import com.minecraftcitiesnetwork.deportation.concurrent.Throwables;
import com.minecraftcitiesnetwork.deportation.concurrent.WorkInProgress;
import com.minecraftcitiesnetwork.deportation.config.DeportationSettings;
import com.minecraftcitiesnetwork.deportation.data.DeportationHistoryEntry;
import com.minecraftcitiesnetwork.deportation.data.DeportationStore;
import com.minecraftcitiesnetwork.deportation.data.DeportedPlayer;
import com.minecraftcitiesnetwork.deportation.data.HistoryEventType;
import com.minecraftcitiesnetwork.deportation.deport.DeportationRecords.Reading;
import com.minecraftcitiesnetwork.deportation.deport.DeportationRecords.Turn;
import com.minecraftcitiesnetwork.deportation.libertybans.DeportationMutes;
import com.minecraftcitiesnetwork.deportation.libertybans.DeportationMutes.Actor;
import com.minecraftcitiesnetwork.deportation.libertybans.DeportationMutes.CreateResult;
import com.minecraftcitiesnetwork.deportation.libertybans.DeportationMutes.UpdateResult;
import com.minecraftcitiesnetwork.deportation.luckperms.DeportationGroups;
import com.minecraftcitiesnetwork.deportation.luckperms.DeportationGroups.GroupResult;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.function.Supplier;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * The single place a deportation is created, amended or released. Commands, listeners and tasks call this
 * class and never the repository.
 *
 * <h2>One turn at a time per player</h2>
 * Everything that changes a player's deportation is queued behind the previous change for that player by
 * {@link DeportationRecords#inTurn}. Different players stay concurrent.
 *
 * <h2>The database is the truth, and other servers write to it too</h2>
 * Every turn starts by reading the row, because another server may have changed it. What that server did is then
 * applied here: enforce it, and fire the event on which listeners hide or reveal the player and tell them. The mute,
 * the group, the history and the configured commands are shared, and were dealt with by the server that made the
 * change.
 *
 * <p>A turn announces one thing. When it changes the deportation itself, that is the change it made; when it
 * changes nothing, or fails, it is whatever another server had done.
 *
 * <h2>Threading</h2>
 * A change has two halves. The first touches the database, LibertyBans and LuckPerms, on their threads, and
 * {@link #stop} waits for it. The second touches this server, on the main thread. The futures of {@link #deport},
 * {@link #undeport} and {@link #history} complete on the main thread and never exceptionally, so callers can touch
 * Bukkit in a plain {@code thenAccept}. Those of {@link #lift} and {@link #change}, which other plugins call, complete
 * between the halves instead.
 */
public final class DeportationService {

    /** Token substituted with the target's name in {@code deport-commands}/{@code undeport-commands}. */
    private static final String PLAYER_TOKEN = "%player%";

    private final DeportationRecords records;
    private final Executor mainThreadExecutor;
    private final Supplier<DeportationSettings> settings;
    private final DeportationMutes mutes;
    private final DeportationGroups groups;
    private final ServerActions server;
    private final Logger logger;

    private final WorkInProgress changes = new WorkInProgress();

    /**
     * @param store              all SQL, called only on {@code dbExecutor}
     * @param dbExecutor         runs blocking database work
     * @param mainThreadExecutor runs everything that touches the server
     * @param settings           read at the point of use, so a config reload takes effect immediately
     * @param mutes              records each deportation as a mute
     * @param groups             moves deported players in and out of the deportation group
     * @param server             commands and events
     * @param logger             the plugin logger
     */
    public DeportationService(@NotNull DeportationStore store,
                              @NotNull Executor dbExecutor,
                              @NotNull Executor mainThreadExecutor,
                              @NotNull Supplier<DeportationSettings> settings,
                              @NotNull DeportationMutes mutes,
                              @NotNull DeportationGroups groups,
                              @NotNull ServerActions server,
                              @NotNull Logger logger) {
        this.records = new DeportationRecords(store, dbExecutor);
        this.mainThreadExecutor = Objects.requireNonNull(mainThreadExecutor, "mainThreadExecutor");
        this.settings = Objects.requireNonNull(settings, "settings");
        this.mutes = Objects.requireNonNull(mutes, "mutes");
        this.groups = Objects.requireNonNull(groups, "groups");
        this.server = Objects.requireNonNull(server, "server");
        this.logger = Objects.requireNonNull(logger, "logger");
    }

    // ----------------------------------------------------------------------------------------
    // What this server knows
    // ----------------------------------------------------------------------------------------

    /**
     * Loads every stored deportation. Blocking, and to be called once before players can join: until it
     * returns nobody is restricted.
     *
     * @return how many were loaded
     * @throws SQLException if the read fails; the caller is expected to disable the plugin
     */
    public int loadCache() throws SQLException {
        return this.records.load();
    }

    public boolean isDeported(@NotNull UUID uuid) {
        return get(uuid) != null;
    }

    /** @return this player's deportation, or {@code null} if they are not deported */
    public @Nullable DeportedPlayer get(@NotNull UUID uuid) {
        return this.records.get(uuid);
    }

    /**
     * Reads a player's history, newest first. Not queued behind the player's changes, so that a slow write
     * cannot hold up a staff member's {@code /checkdeport}.
     *
     * @return empty when there is none, or when the read failed, which is logged
     */
    public @NotNull CompletableFuture<List<DeportationHistoryEntry>> history(@NotNull UUID uuid, int limit) {
        Objects.requireNonNull(uuid, "uuid");
        return this.records.history(uuid, limit).handleAsync((entries, ex) -> {
            if (ex != null) {
                logFailure("read the deportation history of", uuid, ex);
                return List.of();
            }
            return entries;
        }, this.mainThreadExecutor);
    }

    // ----------------------------------------------------------------------------------------
    // Other servers on the same database
    // ----------------------------------------------------------------------------------------

    /**
     * Applies every change other servers made. Comparing the full list only finds who to look at; each of
     * those players is then read again in their own turn, so a write made here meanwhile is not undone.
     *
     * @return completes once every difference is applied, or exceptionally when the database could not be
     *         read, in which case this server keeps what it knew
     */
    public @NotNull CompletableFuture<Void> syncAll() {
        return this.records.outdated().thenCompose(players -> CompletableFuture.allOf(
                players.stream().map(this::refresh).toArray(CompletableFuture[]::new)));
    }

    /**
     * Applies what another server did to one player, behind anything already queued for them. Any thread.
     *
     * @return completes once it is in force here; exceptionally when the database could not be read
     */
    public @NotNull CompletableFuture<Void> refresh(@NotNull UUID uuid) {
        Objects.requireNonNull(uuid, "uuid");
        // A login waits for this, so it goes to the main thread only when there is something to do there.
        return this.records.inTurn(uuid, turn -> turn.read().thenCompose(reading ->
                reading.deportedElsewhere() || reading.releasedElsewhere()
                        ? CompletableFuture.runAsync(() -> announce(reading), this.mainThreadExecutor)
                        : CompletableFuture.completedFuture(null)));
    }

    /** Puts another server's change, if there was one, into effect here. Main thread only. */
    private void announce(@NotNull Reading reading) {
        if (reading.deportedElsewhere()) {
            this.server.callEvent(new PlayerDeportedEvent(reading.stored().published(), reading.known() != null));
        } else if (reading.releasedElsewhere()) {
            this.server.callEvent(released(reading.known(), reading.releasedBy()));
        }
    }

    private static @NotNull PlayerUndeportedEvent released(@NotNull DeportedPlayer previous,
                                                           @NotNull UndeportCause cause) {
        return new PlayerUndeportedEvent(previous.published(), !cause.manual(), cause.operator());
    }

    @FunctionalInterface
    private interface Change<R> {
        @NotNull CompletableFuture<Supplier<R>> apply(@NotNull Turn turn, @NotNull Reading reading);
    }

    /**
     * Runs one change in the player's turn.
     *
     * @param verb   completes the log line "Failed to ... (uuid)"
     * @param change gets the turn and what the database holds, does the first half, and returns the one for the main
     *               thread
     * @param error  the result when the change failed
     */
    private <R> @NotNull CompletableFuture<R> turn(@NotNull UUID uuid, @NotNull String verb,
                                                  @NotNull Change<R> change, @NotNull R error) {
        return this.records.inTurn(uuid, turn -> this.changes
                .start(() -> turn.read().thenCompose(reading -> change.apply(turn, reading)
                        .exceptionally(ex -> () -> {
                            logFailure(verb, uuid, ex);
                            announce(reading);
                            return error;
                        })))
                .thenApplyAsync(Supplier::get, this.mainThreadExecutor)
                .exceptionallyAsync(ex -> {
                    logFailure(verb, uuid, ex);
                    return error;
                }, this.mainThreadExecutor));
    }

    /**
     * Refuses further changes and waits until those that have started are stored, with their mute and group. Blocks,
     * and is meant for the main thread while the plugin stops; the database executor must still be running.
     */
    public void stop(@NotNull Duration timeout) {
        try {
            if (!this.changes.finish(timeout)) {
                this.logger.severe("A deportation or release was still in progress after " + timeout.toSeconds()
                        + "s and was cut off. Compare the player's LibertyBans mute and LuckPerms group with"
                        + " /checkdeport.");
            }
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            this.logger.severe("Interrupted while waiting for deportations in progress.");
        }
    }

    // ----------------------------------------------------------------------------------------
    // Deport
    // ----------------------------------------------------------------------------------------

    /**
     * Deports a player, or amends their existing deportation. Any thread.
     *
     * @param punisher   who is issuing it; recorded on the mute and in the history
     * @param uuid       the player to deport, known to exist
     * @param playerName their name, stored with the deportation
     * @param duration   how long it lasts, or {@code null} for permanent
     * @param reason     the staff-supplied reason, untrusted text
     */
    public @NotNull CompletableFuture<DeportResult> deport(@NotNull Actor punisher, @NotNull UUID uuid,
                                                          @NotNull String playerName,
                                                          @Nullable Duration duration,
                                                          @NotNull String reason) {
        Objects.requireNonNull(punisher, "punisher");
        Objects.requireNonNull(uuid, "uuid");
        Objects.requireNonNull(playerName, "playerName");
        Objects.requireNonNull(reason, "reason");
        return turn(uuid, "deport",
                (turn, reading) -> performDeport(turn, uuid, playerName, punisher, duration, reason, reading.stored()),
                new DeportResult.Error());
    }

    private @NotNull CompletableFuture<Supplier<DeportResult>> performDeport(@NotNull Turn turn, @NotNull UUID uuid,
                                                                            @NotNull String playerName,
                                                                            @NotNull Actor punisher,
                                                                            @Nullable Duration duration,
                                                                            @NotNull String reason,
                                                                            @Nullable DeportedPlayer existing) {
        Instant now = Instant.now();
        Instant releaseAt = duration == null ? null : now.plus(duration);
        Instant createdAt = existing == null ? now : existing.createdAt();
        String group = this.settings.get().deportationGroup();
        HistoryEventType event = existing == null ? HistoryEventType.DEPORT : HistoryEventType.AMEND;

        return recordMute(uuid, punisher, reason, releaseAt, existing).thenCompose(mute -> turn
                .save(new DeportedPlayer(uuid, playerName, reason, releaseAt, mute.punishmentId(), createdAt, group),
                        event, punisher.uuid())
                .exceptionallyCompose(ex -> rollBack(uuid, mute.created())
                        .thenCompose(ignored -> CompletableFuture.failedFuture(ex)))
                .thenCompose(record -> joinGroup(uuid, group, existing).thenApply(groupWarnings -> () -> {
                    runConfiguredCommands(this.settings.get().deportCommands(), playerName);
                    this.server.callEvent(new PlayerDeportedEvent(record.published(), existing != null));
                    List<DeportWarning> warnings = new ArrayList<>(mute.warnings());
                    warnings.addAll(groupWarnings);
                    return new DeportResult.Success(existing != null, warnings);
                })));
    }

    /**
     * The mute that records this deportation.
     *
     * @param punishmentId the id to store, or {@code null} when no mute records it
     * @param created      what creating one did, or {@code null} when the existing one was kept
     * @param warnings     empty when the mute is as intended
     */
    private record Mute(@Nullable Long punishmentId, @Nullable CreateResult created,
                        @NotNull List<DeportWarning> warnings) {
    }

    private @NotNull CompletableFuture<Mute> recordMute(@NotNull UUID uuid, @NotNull Actor punisher,
                                                       @NotNull String reason, @Nullable Instant releaseAt,
                                                       @Nullable DeportedPlayer existing) {
        Long existingId = existing == null ? null : existing.libertyBansPunishmentId();
        if (existingId == null) {
            return createMute(uuid, punisher, reason, releaseAt);
        }
        return this.mutes.updateDeportationMute(uuid, existingId, reason, releaseAt)
                .thenCompose(result -> switch (result) {
                    case UPDATED -> CompletableFuture.completedFuture(
                            new Mute(existingId, null, List.of()));
                    case NOT_FOUND -> {
                        this.logger.info("Deportation mute #" + existingId + " for " + uuid
                                + " is no longer active; creating a replacement.");
                        yield createMute(uuid, punisher, reason, releaseAt);
                    }
                    // The id stays stored: the mute is still out there, and has to be closed one day.
                    case ERROR -> CompletableFuture.completedFuture(
                            new Mute(existingId, null, List.of(new DeportWarning.MuteNotUpdated(existingId))));
                });
    }

    private @NotNull CompletableFuture<Mute> createMute(@NotNull UUID uuid, @NotNull Actor punisher,
                                                       @NotNull String reason, @Nullable Instant releaseAt) {
        return this.mutes.applyDeportationMute(uuid, punisher, reason, releaseAt).thenApply(created -> {
            List<DeportWarning> warnings = new ArrayList<>();
            if (!created.endedIds().isEmpty()) {
                // Revoking another moderator's mute must never be silent in the log.
                this.logger.warning("Deporting " + uuid + " on behalf of "
                        + (punisher.uuid() == null ? "the console" : punisher.uuid())
                        + " ended LibertyBans mute(s) " + created.endedIds()
                        + " that this plugin did not issue. Undeporting will not restore them.");
                warnings.add(new DeportWarning.MutesEnded(created.endedIds()));
            }
            if (created.createdId() == null) {
                warnings.add(new DeportWarning.MuteNotCreated());
            }
            return new Mute(created.createdId(), created, warnings);
        });
    }

    /** Closes the mute of a deportation that could not be stored, so it is not left without one. */
    private @NotNull CompletableFuture<?> rollBack(@NotNull UUID uuid, @Nullable CreateResult created) {
        if (created == null) {
            return CompletableFuture.completedFuture(null);
        }
        if (!created.endedIds().isEmpty()) {
            this.logger.severe("The deportation of " + uuid + " could not be stored, but LibertyBans mute(s) "
                    + created.endedIds() + " had already been ended for it. This player is"
                    + " now neither deported nor muted. Issue those mutes again if they are still wanted.");
        }
        return endMute(uuid, created.createdId());
    }

    private @NotNull CompletableFuture<List<DeportWarning>> endMute(@NotNull UUID uuid, @Nullable Long muteId) {
        return muteId == null
                ? CompletableFuture.completedFuture(List.of())
                : this.mutes.endDeportationMute(uuid, muteId)
                        .thenApply(ended -> ended ? List.of() : List.of(new DeportWarning.MuteNotEnded(muteId)));
    }

    /** Puts the player in {@code group}, out of the one an earlier deportation used if that was another. */
    private @NotNull CompletableFuture<List<DeportWarning>> joinGroup(@NotNull UUID uuid, @NotNull String group,
                                                                     @Nullable DeportedPlayer existing) {
        CompletableFuture<List<DeportWarning>> left = existing == null || groupOf(existing).equals(group)
                ? CompletableFuture.completedFuture(List.of())
                : leaveGroup(existing);
        return left.thenCompose(warnings -> this.groups.addToGroup(uuid, group).thenApply(result -> {
            List<DeportWarning> all = new ArrayList<>(warnings);
            switch (result) {
                case APPLIED -> {
                }
                case GROUP_MISSING -> {
                    this.logger.severe("LuckPerms group '" + group + "' does not exist, so " + uuid
                            + " is not in it. Create it with: /lp creategroup " + group);
                    all.add(new DeportWarning.GroupMissing(group));
                }
                case FAILED -> all.add(new DeportWarning.GroupNotApplied(group));
            }
            return all;
        }));
    }

    private @NotNull CompletableFuture<List<DeportWarning>> leaveGroup(@NotNull DeportedPlayer record) {
        String group = groupOf(record);
        return this.groups.removeFromGroup(record.uuid(), group).thenApply(result -> result == GroupResult.FAILED
                ? List.of(new DeportWarning.GroupNotRemoved(group)) : List.of());
    }

    private @NotNull String groupOf(@NotNull DeportedPlayer record) {
        return record.group() == null ? this.settings.get().deportationGroup() : record.group();
    }

    // ----------------------------------------------------------------------------------------
    // Undeport
    // ----------------------------------------------------------------------------------------

    /** Releases every deportation whose time has passed. Never completes exceptionally. */
    public @NotNull CompletableFuture<Void> releaseExpired() {
        Instant now = Instant.now();
        return CompletableFuture.allOf(this.records.all().stream()
                .filter(record -> record.isExpired(now))
                .map(record -> undeport(record.uuid(), UndeportCause.EXPIRED))
                .toArray(CompletableFuture[]::new));
    }

    /**
     * Releases a deportation. Any thread. The player is told by {@code DeportationNotificationListener}, which
     * observes the event.
     *
     * @param cause why it ended; an {@link UndeportCause#EXPIRED} one is only released if it has expired
     */
    public @NotNull CompletableFuture<UndeportResult> undeport(@NotNull UUID uuid,
                                                              @NotNull UndeportCause cause) {
        Objects.requireNonNull(uuid, "uuid");
        Objects.requireNonNull(cause, "cause");
        return turn(uuid, "undeport", (turn, reading) -> performUndeport(turn, reading, cause),
                new UndeportResult.Error());
    }

    private @NotNull CompletableFuture<Supplier<UndeportResult>> performUndeport(@NotNull Turn turn,
                                                                                @NotNull Reading reading,
                                                                                @NotNull UndeportCause cause) {
        DeportedPlayer previous = reading.stored();
        if (previous == null || (!cause.manual() && !previous.isExpired(Instant.now()))) {
            return CompletableFuture.completedFuture(() -> notDeported(reading));
        }
        HistoryEventType event = cause.manual() ? HistoryEventType.UNDEPORT : HistoryEventType.EXPIRE;
        return turn.delete(previous, event, cause.operator()).thenCompose(deleted -> {
            if (!deleted) {
                // Another server released them, or extended an expired deportation, since the read. Whoever deletes
                // the row does the rest, once.
                return turn.read().thenApply(latest -> () -> notDeported(latest));
            }
            return release(previous, cause).thenApply(released -> () -> {
                released.afterwards().run();
                return new UndeportResult.Success(released.warnings());
            });
        });
    }

    /**
     * What is left of a release once the row is gone.
     *
     * @param afterwards for the main thread
     */
    private record Released(@NotNull List<DeportWarning> warnings, @NotNull Runnable afterwards) {
    }

    private @NotNull CompletableFuture<Released> release(@NotNull DeportedPlayer previous,
                                                         @NotNull UndeportCause cause) {
        // Neither needs the other, and neither can fail the release: the row is already gone.
        return leaveGroup(previous).thenCombine(endMute(previous.uuid(), previous.libertyBansPunishmentId()),
                (groupWarnings, muteWarnings) -> {
                    List<DeportWarning> warnings = new ArrayList<>(groupWarnings);
                    warnings.addAll(muteWarnings);
                    return new Released(warnings, () -> {
                        this.logger.info("Released " + previous.uuid() + " (" + previous.playerName() + "): "
                                + (cause.manual() ? HistoryEventType.UNDEPORT : HistoryEventType.EXPIRE));
                        runConfiguredCommands(this.settings.get().undeportCommands(), previous.playerName());
                        this.server.callEvent(released(previous, cause));
                    });
                });
    }

    private @NotNull UndeportResult notDeported(@NotNull Reading reading) {
        announce(reading);
        return new UndeportResult.NotDeported();
    }

    // ----------------------------------------------------------------------------------------
    // Actions of other plugins
    // ----------------------------------------------------------------------------------------

    /**
     * How an action ended, known before the main thread has done its part.
     *
     * @param afterwards for the main thread
     */
    private record Settled(@NotNull ActionResult result, @NotNull Runnable afterwards) {
    }

    @FunctionalInterface
    private interface Action {
        @NotNull CompletableFuture<Settled> apply(@NotNull Turn turn, @NotNull Reading reading);
    }

    /**
     * Runs one action in the player's turn. Unlike {@link #turn}, it answers after the first half, so that a caller which
     * the main thread waits for still gets its answer. The turn itself lasts until the second half is done.
     *
     * @param verb completes the log line "Failed to ... (uuid)"
     */
    private @NotNull CompletableFuture<ActionResult> act(@NotNull UUID uuid, @NotNull String verb,
                                                         @NotNull Action action) {
        CompletableFuture<ActionResult> answer = new CompletableFuture<>();
        this.records.inTurn(uuid, turn -> this.changes
                .start(() -> turn.read().thenCompose(reading -> action.apply(turn, reading)
                        .exceptionally(ex -> {
                            logFailure(verb, uuid, ex);
                            return new Settled(result(Outcome.FAILED), () -> announce(reading));
                        })))
                .whenComplete((settled, ex) -> {
                    ActionResult result = ex == null ? settled.result() : result(Outcome.FAILED);
                    // On a thread of nobody's: what the caller does next must not hold up LibertyBans or the database.
                    answer.completeAsync(() -> result);
                })
                .thenAcceptAsync(settled -> settled.afterwards().run(), this.mainThreadExecutor)
                .exceptionally(ex -> {
                    logFailure(verb, uuid, ex);
                    return null;
                }));
        return answer;
    }

    private static @NotNull ActionResult result(@NotNull Outcome outcome, @NotNull Warning... warnings) {
        return new ActionResult(outcome, Set.of(warnings));
    }

    /** @return why {@code row} is not the deportation that {@code muteId} records, or {@code null} when it is */
    private static @Nullable Outcome mismatch(@Nullable DeportedPlayer row, long muteId) {
        if (row == null) {
            return Outcome.NOT_DEPORTED;
        }
        if (row.libertyBansPunishmentId() == null) {
            return Outcome.MUTE_UNKNOWN;
        }
        return row.libertyBansPunishmentId() == muteId ? null : Outcome.OTHER_DEPORTATION;
    }

    private @NotNull Settled refused(@NotNull Outcome outcome, @NotNull Reading reading) {
        return new Settled(result(outcome), () -> announce(reading));
    }

    /**
     * Releases one particular deportation, as {@link #undeport} does. Any thread. The future completes on any thread, as
     * soon as the first half is done, and never exceptionally.
     *
     * @param muteId   the mute that has to record it
     * @param operator who is lifting it, or {@code null} when they have no known account
     */
    public @NotNull CompletableFuture<ActionResult> lift(@NotNull UUID uuid, long muteId, @Nullable UUID operator) {
        Objects.requireNonNull(uuid, "uuid");
        return act(uuid, "lift the deportation of", (turn, reading) -> {
            Outcome mismatch = mismatch(reading.stored(), muteId);
            if (mismatch != null) {
                return CompletableFuture.completedFuture(refused(mismatch, reading));
            }
            return turn.lift(muteId, operator).thenCompose(lifted -> {
                if (lifted == null) {
                    return turn.read().thenApply(latest -> replaced(latest, muteId));
                }
                // As it was when it was deleted: another server may have changed its reason or group since the read.
                return release(lifted, new UndeportCause.Manual(operator)).thenApply(released ->
                        new Settled(new ActionResult(Outcome.DONE, published(released.warnings())),
                                released.afterwards()));
            });
        });
    }

    /** Another server was faster. If it even put the same deportation back, the caller has to look again. */
    private @NotNull Settled replaced(@NotNull Reading latest, long muteId) {
        return refused(Objects.requireNonNullElse(mismatch(latest.stored(), muteId), Outcome.FAILED), latest);
    }

    private static @NotNull Set<Warning> published(@NotNull List<DeportWarning> warnings) {
        Set<Warning> published = EnumSet.noneOf(Warning.class);
        for (DeportWarning warning : warnings) {
            switch (warning) {
                case DeportWarning.MuteNotEnded ignored -> published.add(Warning.MUTE_NOT_ENDED);
                case DeportWarning.GroupNotRemoved ignored -> published.add(Warning.GROUP_NOT_REMOVED);
                default -> throw new IllegalArgumentException("Not a warning about a release: " + warning);
            }
        }
        return published;
    }

    /**
     * Changes the reason, the end or both of one particular deportation. Never creates a deportation or a mute. Any
     * thread; the future is like that of {@link #lift}.
     *
     * <p>The row is written before the mute, the other way round from {@link #deport}: there is no new id to store, and a
     * row that cannot be written then leaves the mute as it was.
     *
     * @param muteId   the mute that has to record it
     * @param operator who is changing it, or {@code null} when they have no known account
     */
    public @NotNull CompletableFuture<ActionResult> change(@NotNull UUID uuid, long muteId,
                                                           @NotNull DeportationChange change,
                                                           @Nullable UUID operator) {
        Objects.requireNonNull(uuid, "uuid");
        Objects.requireNonNull(change, "change");
        return act(uuid, "change the deportation of", (turn, reading) -> {
            Instant now = Instant.now();
            Outcome refusal = refusal(reading.stored(), muteId, change, now);
            if (refusal != null) {
                return CompletableFuture.completedFuture(refused(refusal, reading));
            }
            return this.mutes.stateOf(uuid, muteId).thenCompose(state -> switch (state) {
                case ACTIVE -> performChange(turn, reading, muteId, change, operator, now);
                case NOT_ACTIVE -> CompletableFuture.completedFuture(refused(Outcome.MUTE_NOT_ACTIVE, reading));
                case UNKNOWN -> CompletableFuture.completedFuture(refused(Outcome.FAILED, reading));
            });
        });
    }

    /** @return why {@code row} cannot be changed like that, or {@code null} when it can */
    private static @Nullable Outcome refusal(@Nullable DeportedPlayer row, long muteId,
                                             @NotNull DeportationChange change, @NotNull Instant now) {
        if (row != null && row.isExpired(now)) {
            return Outcome.NOT_DEPORTED;
        }
        Outcome mismatch = mismatch(row, muteId);
        if (mismatch != null) {
            return mismatch;
        }
        return changed(row, change).isExpired(now) ? Outcome.RELEASE_PASSED : null;
    }

    private static @NotNull DeportedPlayer changed(@NotNull DeportedPlayer row, @NotNull DeportationChange change) {
        return new DeportedPlayer(row.uuid(), row.playerName(),
                change.reason() == null ? row.reason() : change.reason(),
                change.release() == null ? row.releaseAt() : change.release().at(),
                row.libertyBansPunishmentId(), row.createdAt(), row.group());
    }

    private @NotNull CompletableFuture<Settled> performChange(@NotNull Turn turn, @NotNull Reading reading, long muteId,
                                                              @NotNull DeportationChange change,
                                                              @Nullable UUID operator, @NotNull Instant now) {
        return turn.change(row -> refusal(row, muteId, change, now) == null ? changed(row, change) : row, operator)
                .thenCompose(stored -> {
                    if (refusal(stored, muteId, change, now) != null) {
                        return turn.read().thenApply(latest -> replaced(latest, muteId));
                    }
                    return this.mutes.updateDeportationMute(stored.uuid(), muteId, stored.reason(), stored.releaseAt())
                            .thenApply(mute -> new Settled(mute == UpdateResult.UPDATED
                                    ? result(Outcome.DONE) : result(Outcome.DONE, Warning.MUTE_NOT_UPDATED),
                                    () -> announceChange(reading, stored)));
                });
    }

    /** Main thread only. */
    private void announceChange(@NotNull Reading before, @NotNull DeportedPlayer stored) {
        if (stored.equals(before.stored())) {
            announce(before);
        } else {
            this.server.callEvent(new PlayerDeportedEvent(stored.published(), true));
        }
    }

    // ----------------------------------------------------------------------------------------
    // Internals
    // ----------------------------------------------------------------------------------------

    /** One broken entry must not stop the rest of a change that is already stored. Main thread only. */
    private void runConfiguredCommands(@NotNull List<String> commands, @Nullable String playerName) {
        for (String command : commands) {
            if (command.isBlank()) {
                continue;
            }
            if (playerName == null && command.contains(PLAYER_TOKEN)) {
                this.logger.warning("Skipped the configured command \"" + command
                        + "\": the deportation is from before 2.0 and has no player name stored.");
                continue;
            }
            String resolved = playerName == null ? command : command.replace(PLAYER_TOKEN, playerName);
            try {
                this.server.runConsoleCommand(resolved);
            } catch (RuntimeException ex) {
                this.logger.log(Level.SEVERE, "Configured deportation command failed: " + resolved, ex);
            }
        }
    }

    private void logFailure(@NotNull String verb, @NotNull UUID uuid, @NotNull Throwable ex) {
        this.logger.log(Level.SEVERE, "Failed to " + verb + " " + uuid, Throwables.unwrap(ex));
    }
}
