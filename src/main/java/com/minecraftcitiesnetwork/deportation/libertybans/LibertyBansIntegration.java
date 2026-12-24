package com.minecraftcitiesnetwork.deportation.libertybans;

import com.minecraftcitiesnetwork.deportation.IntegrationUnavailableException;
import com.minecraftcitiesnetwork.deportation.concurrent.Throwables;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import space.arim.libertybans.api.ConsoleOperator;
import space.arim.libertybans.api.LibertyBans;
import space.arim.libertybans.api.NetworkAddress;
import space.arim.libertybans.api.Operator;
import space.arim.libertybans.api.PlayerOperator;
import space.arim.libertybans.api.PlayerVictim;
import space.arim.libertybans.api.PunishmentType;
import space.arim.libertybans.api.punish.Punishment;
import space.arim.libertybans.api.user.AltAccount;
import space.arim.libertybans.api.user.KnownAccount;
import space.arim.omnibus.OmnibusProvider;

import java.net.InetAddress;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.logging.Level;
import java.util.logging.Logger;
import java.util.stream.Collectors;

/**
 * Records each deportation as a LibertyBans {@link PunishmentType#MUTE}, so that it appears in
 * {@code /history} and {@code /alts} beside ordinary punishments and the player really is muted.
 *
 * <h2>Ownership is decided by id, never by reason text</h2>
 * A mute is this plugin's when its id is the stored one and its victim is the deported player. A staff mute
 * that mentions a deportation is not ours, and ours stays ours when staff reword it.
 *
 * <h2>Other people's mutes are ended, and not restored</h2>
 * LibertyBans allows one active mute per player, so a deportation first ends the one that is there. It is
 * undone rather than expunged: it stays in {@code /history} with its operator and reason, and only stops
 * being enforced. Undeporting does not bring it back, because that would mean a new punishment, with a new
 * id, start date and guessed duration, in the name of a moderator who never issued it. Staff are told the
 * ids when they deport, and can issue the mutes again.
 *
 * <h2>Threading</h2>
 * Nothing here touches Bukkit. Callbacks run on LibertyBans' own threads.
 */
public final class LibertyBansIntegration implements DeportationMutes, LinkedAccounts {

    /** LibertyBans rejects a negative duration, and reads zero as permanent. */
    private static final Duration MINIMUM_DURATION = Duration.ofSeconds(1);

    private final LibertyBans api;
    private final Logger logger;

    /** For {@link #connect}, and for tests. */
    LibertyBansIntegration(@NotNull LibertyBans api, @NotNull Logger logger) {
        this.api = api;
        this.logger = logger;
    }

    /** @throws IntegrationUnavailableException if LibertyBans is not registered, or could not be looked up */
    public static @NotNull LibertyBansIntegration connect(@NotNull Logger logger)
            throws IntegrationUnavailableException {
        Objects.requireNonNull(logger, "logger");
        Optional<LibertyBans> provider;
        try {
            provider = OmnibusProvider.getOmnibus().getRegistry().getProvider(LibertyBans.class);
        } catch (RuntimeException | LinkageError ex) {
            throw new IntegrationUnavailableException(
                    "Failed to query the Omnibus registry for LibertyBans. Is LibertyBans installed?", ex);
        }
        return new LibertyBansIntegration(provider.orElseThrow(() -> new IntegrationUnavailableException(
                "LibertyBans is not registered in the Omnibus registry. Deportation records every "
                        + "deportation as a LibertyBans mute and cannot run without it.", null)), logger);
    }

    /**
     * {@inheritDoc}
     *
     * <p>Only mutes on exactly this player are ended. One that covers an address reaches other accounts too,
     * so it is left alone even when it stands in the way.
     */
    @Override
    public @NotNull CompletableFuture<CreateResult> applyDeportationMute(@NotNull UUID victim,
                                                                         @NotNull Actor actor,
                                                                         @NotNull String reason,
                                                                         @Nullable Instant releaseAt) {
        Objects.requireNonNull(victim, "victim");
        Objects.requireNonNull(actor, "actor");
        Objects.requireNonNull(reason, "reason");
        // Filled as each mute ends, so that a failure halfway still reports the ones already gone. The
        // stages run one after another, so a plain list is safe.
        List<Long> ended = new ArrayList<>();
        return this.api.getSelector()
                .selectionBuilder()
                .selectActiveOnly(true)
                .victim(PlayerVictim.of(victim))
                .type(PunishmentType.MUTE)
                .build()
                .getAllSpecificPunishments()
                .toCompletableFuture()
                .thenCompose(mutes -> endAll(mutes, ended))
                .thenCompose(ignored -> enact(victim, actor, reason, releaseAt))
                .handle((created, ex) -> {
                    if (ex != null) {
                        logFailure(ex, "Could not create the deportation mute for " + victim);
                    }
                    return new CreateResult(created, ended);
                });
    }

    private static @NotNull CompletableFuture<Void> endAll(@NotNull List<? extends Punishment> mutes,
                                                           @NotNull List<Long> ended) {
        CompletableFuture<Void> chain = CompletableFuture.completedFuture(null);
        for (Punishment mute : mutes) {
            chain = chain.thenCompose(ignored -> mute.undoPunishment().toCompletableFuture())
                    .thenAccept(undone -> {
                        // False means it had already expired or been undone, so nothing was revoked.
                        if (undone) {
                            ended.add(mute.getIdentifier());
                        }
                    });
        }
        return chain;
    }

    /** @return the new punishment's id, or {@code null} when LibertyBans refused it */
    private @NotNull CompletableFuture<@Nullable Long> enact(@NotNull UUID victim, @NotNull Actor actor,
                                                             @NotNull String reason,
                                                             @Nullable Instant releaseAt) {
        return this.api.getDrafter()
                .draftBuilder()
                .type(PunishmentType.MUTE)
                .victim(PlayerVictim.of(victim))
                .operator(operator(actor))
                .reason(MuteText.deportation(reason, releaseAt))
                .duration(toDuration(releaseAt))
                .build()
                .enactPunishment()
                .toCompletableFuture()
                .thenApply(enacted -> {
                    if (enacted.isEmpty()) {
                        this.logger.warning("LibertyBans refused the deportation mute for " + victim + ": another"
                                + " active mute is in the way, and it is not one this plugin will revoke.");
                        return null;
                    }
                    return enacted.get().getIdentifier();
                });
    }

    @Override
    public @NotNull CompletableFuture<UpdateResult> updateDeportationMute(@NotNull UUID victim,
                                                                          long punishmentId,
                                                                          @NotNull String reason,
                                                                          @Nullable Instant releaseAt) {
        Objects.requireNonNull(victim, "victim");
        Objects.requireNonNull(reason, "reason");
        String text = MuteText.deportation(reason, releaseAt);
        Instant endsAt = releaseAt == null ? Punishment.PERMANENT_END_DATE : releaseAt;
        return ownedMute(victim, punishmentId)
                .thenCompose(found -> {
                    // LibertyBans shows the player their mute again after an edit, so none is made for nothing.
                    if (found.isEmpty() || (found.get().getReason().equals(text) && endsAt(found.get(), releaseAt))) {
                        return CompletableFuture.completedFuture(found);
                    }
                    return found.get().modifyPunishment(editor -> {
                        editor.setReason(text);
                        editor.setEndDate(endsAt);
                    }).toCompletableFuture();
                })
                .thenApply(mute -> mute.isPresent() ? UpdateResult.UPDATED : UpdateResult.NOT_FOUND)
                .exceptionally(ex -> {
                    logFailure(ex, "Could not update deportation mute #" + punishmentId + " for " + victim);
                    return UpdateResult.ERROR;
                });
    }

    /**
     * {@inheritDoc}
     *
     * <p>The mute is undone rather than given an end date of now, because only undoing clears it from
     * LibertyBans' cache, and until then the player could still not chat.
     */
    @Override
    public @NotNull CompletableFuture<Boolean> endDeportationMute(@NotNull UUID victim, long punishmentId) {
        Objects.requireNonNull(victim, "victim");
        return ownedMute(victim, punishmentId)
                .thenCompose(found -> found.isEmpty()
                        ? CompletableFuture.completedFuture(false)
                        : markCompleted(found.get())
                                .thenCompose(mute -> mute.undoPunishment().toCompletableFuture()))
                // False only says that there was nothing left to undo.
                .thenApply(ignored -> true)
                .exceptionally(ex -> {
                    logFailure(ex, "Could not close deportation mute #" + punishmentId + " for " + victim);
                    return false;
                });
    }

    /** Compares whole seconds, because LibertyBans keeps no more. */
    private static boolean endsAt(@NotNull Punishment mute, @Nullable Instant releaseAt) {
        return releaseAt == null ? mute.isPermanent()
                : !mute.isPermanent() && mute.getEndDateSeconds() == releaseAt.getEpochSecond();
    }

    /** @return the mute to undo: the edited one, or the same when its reason is left as it is. Never fails. */
    private @NotNull CompletableFuture<Punishment> markCompleted(@NotNull Punishment mute) {
        String text = MuteText.completed(mute.getReason(), Instant.now());
        if (text.equals(mute.getReason())) {
            return CompletableFuture.completedFuture(mute);
        }
        return CompletableFuture.completedFuture(mute)
                .thenCompose(current -> current.modifyPunishment(editor -> editor.setReason(text))
                        .toCompletableFuture())
                .handle((edited, ex) -> {
                    if (ex != null) {
                        // The wording is for the record. A released player must not stay muted for it.
                        this.logger.log(Level.WARNING, "Could not note the end of deportation mute #"
                                + mute.getIdentifier() + " in its reason. It is undone all the same.",
                                Throwables.unwrap(ex));
                        return mute;
                    }
                    return edited.orElse(mute);
                });
    }

    /**
     * Finds the mute stored for a deportation, if it is active.
     *
     * @return empty when it is not active; fails when it is on somebody else
     */
    private @NotNull CompletableFuture<Optional<Punishment>> ownedMute(@NotNull UUID victim, long punishmentId) {
        return this.api.getSelector()
                .getActivePunishmentByIdAndType(punishmentId, PunishmentType.MUTE)
                .toCompletableFuture()
                .thenApply(found -> {
                    if (found.isPresent() && !found.get().getVictim().equals(PlayerVictim.of(victim))) {
                        throw new IllegalStateException("Punishment " + punishmentId + " belongs to "
                                + found.get().getVictim() + ", so it is left alone");
                    }
                    return found;
                });
    }

    @Override
    public @NotNull CompletableFuture<MuteState> stateOf(@NotNull UUID victim, long punishmentId) {
        Objects.requireNonNull(victim, "victim");
        return ownedMute(victim, punishmentId)
                .thenApply(found -> found.isPresent() ? MuteState.ACTIVE : MuteState.NOT_ACTIVE)
                .exceptionally(ex -> {
                    logFailure(ex, "Could not look up deportation mute #" + punishmentId + " for " + victim);
                    return MuteState.UNKNOWN;
                });
    }

    @Override
    public @NotNull CompletableFuture<Set<UUID>> linkedTo(@NotNull UUID subject,
                                                          @Nullable InetAddress currentAddress) {
        Objects.requireNonNull(subject, "subject");
        return address(subject, currentAddress)
                .thenCompose(address -> address.isEmpty()
                        ? CompletableFuture.completedFuture(List.<AltAccount>of())
                        : this.api.getAccountSupervisor()
                                .detectAlts(subject, address.get())
                                .build()
                                .detect()
                                .toCompletableFuture())
                .thenApply(alts -> alts.stream()
                        .map(AltAccount::uuid)
                        .filter(alt -> !alt.equals(subject))
                        .collect(Collectors.toUnmodifiableSet()))
                .exceptionally(ex -> {
                    logFailure(ex, "Could not look up the linked accounts of " + subject);
                    return Set.of();
                });
    }

    private @NotNull CompletableFuture<Optional<NetworkAddress>> address(@NotNull UUID subject,
                                                                         @Nullable InetAddress currentAddress) {
        if (currentAddress != null) {
            return CompletableFuture.completedFuture(Optional.of(NetworkAddress.of(currentAddress)));
        }
        return this.api.getAccountSupervisor()
                .findAccountsMatching(subject)
                .toCompletableFuture()
                .thenApply(accounts -> accounts.stream()
                        .filter(account -> account.uuid().equals(subject))
                        .max(Comparator.comparing(KnownAccount::recorded))
                        .map(KnownAccount::address));
    }

    private static @NotNull Duration toDuration(@Nullable Instant releaseAt) {
        if (releaseAt == null) {
            return Duration.ZERO;
        }
        Duration duration = Duration.between(Instant.now(), releaseAt);
        return duration.compareTo(MINIMUM_DURATION) < 0 ? MINIMUM_DURATION : duration;
    }

    private static @NotNull Operator operator(@NotNull Actor actor) {
        return actor.uuid() == null ? ConsoleOperator.INSTANCE : PlayerOperator.of(actor.uuid());
    }

    private void logFailure(@NotNull Throwable ex, @NotNull String message) {
        this.logger.log(Level.SEVERE, message, Throwables.unwrap(ex));
    }
}
