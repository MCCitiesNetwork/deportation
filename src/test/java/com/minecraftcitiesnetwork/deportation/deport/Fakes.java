package com.minecraftcitiesnetwork.deportation.deport;

import com.minecraftcitiesnetwork.deportation.data.DeportationHistoryEntry;
import com.minecraftcitiesnetwork.deportation.data.DeportationStore;
import com.minecraftcitiesnetwork.deportation.data.DeportedPlayer;
import com.minecraftcitiesnetwork.deportation.data.HistoryEventType;
import com.minecraftcitiesnetwork.deportation.libertybans.DeportationMutes.Actor;
import com.minecraftcitiesnetwork.deportation.libertybans.DeportationMutes.CreateResult;
import com.minecraftcitiesnetwork.deportation.libertybans.DeportationMutes.UpdateResult;
import com.minecraftcitiesnetwork.deportation.libertybans.DeportationMutes;
import com.minecraftcitiesnetwork.deportation.luckperms.DeportationGroups.GroupResult;
import com.minecraftcitiesnetwork.deportation.luckperms.DeportationGroups;
import org.bukkit.event.Event;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.sql.SQLException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.function.UnaryOperator;

/** Stands in for the database, LibertyBans, LuckPerms and the server. */
final class Fakes {

    private Fakes() {
    }

    static final class FakeStore implements DeportationStore {

        final Map<UUID, DeportedPlayer> rows = new HashMap<>();
        private final UUID player;
        /** Newest last. */
        final Map<UUID, List<DeportationHistoryEntry>> history = new HashMap<>();
        /** Runs just before a row is deleted: what another server does between our read and our write. */
        Runnable beforeDelete = () -> {
        };
        /** The same, before a row is changed. */
        Runnable beforeChange = () -> {
        };
        @Nullable SQLException failure;
        @Nullable SQLException readFailure;

        /** @param player whose history {@link #events} tells */
        FakeStore(@NotNull UUID player) {
            this.player = player;
        }

        private void failIfAsked() throws SQLException {
            if (this.failure != null) {
                throw this.failure;
            }
        }

        @Override
        public @NotNull List<DeportedPlayer> loadAll() throws SQLException {
            if (this.readFailure != null) {
                throw this.readFailure;
            }
            return List.copyOf(this.rows.values());
        }

        @Override
        public @Nullable DeportedPlayer find(@NotNull UUID uuid) throws SQLException {
            if (this.readFailure != null) {
                throw this.readFailure;
            }
            return this.rows.get(uuid);
        }

        /** What happened to the player, as "EVENT by operator". */
        @NotNull List<String> events() {
            return this.history.getOrDefault(this.player, List.of()).stream()
                    .map(entry -> entry.eventType() + " by " + entry.operatorUuid()).toList();
        }

        @NotNull List<DeportationHistoryEntry> historyOf(@NotNull UUID uuid) {
            return this.history.getOrDefault(uuid, List.of());
        }

        void record(@NotNull DeportedPlayer row, @NotNull HistoryEventType type,
                            @Nullable UUID operatorUuid) {
            this.history.computeIfAbsent(row.uuid(), ignored -> new ArrayList<>())
                    .add(new DeportationHistoryEntry(row.reason(), type, operatorUuid, Instant.now()));
        }

        @Override
        public void saveWithHistory(@NotNull DeportedPlayer row, @NotNull HistoryEventType type,
                                    @Nullable UUID operatorUuid) throws SQLException {
            failIfAsked();
            this.rows.put(row.uuid(), row);
            record(row, type, operatorUuid);
        }

        @Override
        public boolean deleteWithHistory(@NotNull DeportedPlayer previous, @NotNull HistoryEventType type,
                                         @Nullable UUID operatorUuid) throws SQLException {
            failIfAsked();
            this.beforeDelete.run();
            DeportedPlayer stored = this.rows.get(previous.uuid());
            if (type == HistoryEventType.EXPIRE && stored != null
                    && !Objects.equals(stored.releaseAt(), previous.releaseAt())) {
                return false;
            }
            if (this.rows.remove(previous.uuid()) == null) {
                return false;
            }
            record(previous, type, operatorUuid);
            return true;
        }

        @Override
        public @Nullable DeportedPlayer liftWithHistory(@NotNull UUID uuid, long muteId,
                                                        @Nullable UUID operatorUuid) throws SQLException {
            failIfAsked();
            this.beforeDelete.run();
            DeportedPlayer stored = this.rows.get(uuid);
            if (stored == null || !Objects.equals(stored.libertyBansPunishmentId(), muteId)) {
                return null;
            }
            this.rows.remove(uuid);
            record(stored, HistoryEventType.UNDEPORT, operatorUuid);
            return stored;
        }

        @Override
        public @Nullable DeportedPlayer changeWithHistory(@NotNull UUID uuid,
                                                          @NotNull UnaryOperator<DeportedPlayer> change,
                                                          @Nullable UUID operatorUuid) throws SQLException {
            failIfAsked();
            this.beforeChange.run();
            DeportedPlayer stored = this.rows.get(uuid);
            if (stored == null) {
                return null;
            }
            DeportedPlayer changed = change.apply(stored);
            if (!changed.equals(stored)) {
                this.rows.put(uuid, changed);
                record(changed, HistoryEventType.AMEND, operatorUuid);
            }
            return changed;
        }

        @Override
        public @NotNull List<DeportationHistoryEntry> historyFor(@NotNull UUID uuid, int limit)
                throws SQLException {
            failIfAsked();
            return this.history.getOrDefault(uuid, List.of()).reversed().stream().limit(limit).toList();
        }
    }

    static final class FakeMutes implements DeportationMutes {

        final List<String> calls = new ArrayList<>();
        CreateResult applied = new CreateResult(1L, List.of());
        UpdateResult updated = UpdateResult.UPDATED;
        MuteState state = MuteState.ACTIVE;
        boolean ended = true;
        Runnable onApply = () -> {
        };

        @Override
        public @NotNull CompletableFuture<CreateResult> applyDeportationMute(
                @NotNull UUID victim, @NotNull Actor actor, @NotNull String reason, @Nullable Instant releaseAt) {
            this.calls.add("apply");
            this.onApply.run();
            return CompletableFuture.completedFuture(this.applied);
        }

        @Override
        public @NotNull CompletableFuture<UpdateResult> updateDeportationMute(
                @NotNull UUID victim, long punishmentId, @NotNull String reason, @Nullable Instant releaseAt) {
            this.calls.add("update " + punishmentId);
            return CompletableFuture.completedFuture(this.updated);
        }

        @Override
        public @NotNull CompletableFuture<MuteState> stateOf(@NotNull UUID victim, long punishmentId) {
            return CompletableFuture.completedFuture(this.state);
        }

        @Override
        public @NotNull CompletableFuture<Boolean> endDeportationMute(@NotNull UUID victim, long punishmentId) {
            this.calls.add("end " + punishmentId);
            return CompletableFuture.completedFuture(this.ended);
        }
    }

    static final class FakeGroups implements DeportationGroups {

        final List<String> calls = new ArrayList<>();
        GroupResult result = GroupResult.APPLIED;
        /** Answers in place of {@link #result}, when a test decides. */
        @Nullable CompletableFuture<GroupResult> pending;
        /** The same for {@link #removeFromGroup}. */
        @Nullable CompletableFuture<GroupResult> removing;

        @Override
        public @NotNull CompletableFuture<GroupResult> addToGroup(@NotNull UUID uuid, @NotNull String group) {
            this.calls.add("add " + group);
            return this.pending == null ? CompletableFuture.completedFuture(this.result) : this.pending;
        }

        @Override
        public @NotNull CompletableFuture<GroupResult> removeFromGroup(@NotNull UUID uuid,
                                                                       @NotNull String group) {
            this.calls.add("remove " + group);
            return this.removing == null ? CompletableFuture.completedFuture(this.result) : this.removing;
        }
    }

    static final class RecordingServer implements ServerActions {

        final List<String> commands = new ArrayList<>();
        final List<Event> events = new ArrayList<>();

        @Override
        public void runConsoleCommand(@NotNull String command) {
            this.commands.add(command);
            if (command.startsWith("broken")) {
                throw new IllegalStateException("broken command");
            }
        }

        @Override
        public void callEvent(@NotNull Event event) {
            this.events.add(event);
        }
    }
}
