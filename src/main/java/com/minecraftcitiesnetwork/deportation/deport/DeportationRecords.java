package com.minecraftcitiesnetwork.deportation.deport;

import com.minecraftcitiesnetwork.deportation.concurrent.Async;
import com.minecraftcitiesnetwork.deportation.concurrent.KeyedSerializer;
import com.minecraftcitiesnetwork.deportation.data.DeportationHistoryEntry;
import com.minecraftcitiesnetwork.deportation.data.DeportationStore;
import com.minecraftcitiesnetwork.deportation.data.DeportedPlayer;
import com.minecraftcitiesnetwork.deportation.data.HistoryEventType;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.sql.SQLException;
import java.time.Instant;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.Executor;
import java.util.function.Function;
import java.util.function.UnaryOperator;
import java.util.stream.Collectors;

/**
 * The stored deportations, and this server's copy of them. The copy follows the database: it changes only after a
 * read or a write there has succeeded, so a failed write never looks like a deportation.
 *
 * <p>Thread-safe. A player's row is only read and written in a {@link Turn}, and they have one turn at a time:
 * otherwise an older answer could replace a newer one, and the mute and the group could disagree with the row.
 */
final class DeportationRecords {

    private final DeportationStore store;
    private final Executor dbExecutor;
    private final ConcurrentMap<UUID, DeportedPlayer> copy = new ConcurrentHashMap<>();
    private final KeyedSerializer<UUID> serializer = new KeyedSerializer<>();

    /** @param store called only on {@code dbExecutor}, except by {@link #load} */
    DeportationRecords(@NotNull DeportationStore store, @NotNull Executor dbExecutor) {
        this.store = Objects.requireNonNull(store, "store");
        this.dbExecutor = Objects.requireNonNull(dbExecutor, "dbExecutor");
    }

    /**
     * What a read found, beside what this server had been enforcing until then.
     *
     * @param known      what players on this server were last told, or {@code null} for not deported
     * @param stored     the row, or {@code null} when there is none
     * @param releasedBy who lifted it, when {@code known} is gone from the database
     */
    record Reading(@Nullable DeportedPlayer known, @Nullable DeportedPlayer stored,
                   @Nullable UndeportCause releasedBy) {

        /** Whether another server deported the player, or changed something that they were told. */
        boolean deportedElsewhere() {
            return this.stored != null && (this.known == null || !this.known.reason().equals(this.stored.reason())
                    || !Objects.equals(this.known.releaseAt(), this.stored.releaseAt()));
        }

        boolean releasedElsewhere() {
            return this.stored == null && this.known != null;
        }
    }

    /** Copies every stored deportation. Blocking. */
    int load() throws SQLException {
        this.copy.putAll(byPlayer(this.store.loadAll()));
        return this.copy.size();
    }

    private static @NotNull Map<UUID, DeportedPlayer> byPlayer(@NotNull List<DeportedPlayer> rows) {
        return rows.stream().collect(Collectors.toMap(DeportedPlayer::uuid, Function.identity()));
    }

    /** @return what this server knows, or {@code null} if the player is not deported */
    @Nullable DeportedPlayer get(@NotNull UUID uuid) {
        return this.copy.get(uuid);
    }

    @NotNull Collection<DeportedPlayer> all() {
        return this.copy.values();
    }

    /** @return the players whose row is not what this server knows */
    @NotNull CompletableFuture<Set<UUID>> outdated() {
        return onDatabase(() -> {
            Map<UUID, DeportedPlayer> stored = byPlayer(this.store.loadAll());
            Set<UUID> players = new HashSet<>(stored.keySet());
            players.addAll(this.copy.keySet());
            players.removeIf(uuid -> Objects.equals(this.copy.get(uuid), stored.get(uuid)));
            return players;
        });
    }

    /**
     * Runs {@code work} behind everything queued earlier for this player. The turn ends when its future completes,
     * so that has to include whatever belongs to the change outside the database.
     */
    <T> @NotNull CompletableFuture<T> inTurn(@NotNull UUID uuid,
                                             @NotNull Function<Turn, CompletableFuture<T>> work) {
        return this.serializer.serialize(uuid, () -> work.apply(new Turn(uuid)));
    }

    /** Access to one player's row. Not to be kept after the turn. */
    final class Turn {

        private final UUID uuid;
        /** What this server went by when the turn began, however often the row is read in it. */
        private final @Nullable DeportedPlayer known;

        private Turn(@NotNull UUID uuid) {
            this.uuid = uuid;
            this.known = DeportationRecords.this.copy.get(uuid);
        }

        @NotNull CompletableFuture<Reading> read() {
            return onDatabase(() -> {
                DeportedPlayer stored = DeportationRecords.this.store.find(this.uuid);
                UndeportCause releasedBy = this.known != null && stored == null ? releaseOf(this.known) : null;
                if (stored == null) {
                    DeportationRecords.this.copy.remove(this.uuid);
                } else {
                    DeportationRecords.this.copy.put(this.uuid, stored);
                }
                return new Reading(this.known, stored, releasedBy);
            });
        }

        /** @param record this player's */
        @NotNull CompletableFuture<DeportedPlayer> save(@NotNull DeportedPlayer record,
                                                        @NotNull HistoryEventType event, @Nullable UUID operator) {
            return onDatabase(() -> {
                DeportationRecords.this.store.saveWithHistory(record, event, operator);
                DeportationRecords.this.copy.put(this.uuid, record);
                return record;
            });
        }

        /**
         * @param record this player's
         * @return {@code false} when the row is gone, or is no longer expired; nothing has changed in that case
         */
        @NotNull CompletableFuture<Boolean> delete(@NotNull DeportedPlayer record, @NotNull HistoryEventType event,
                                                   @Nullable UUID operator) {
            return onDatabase(() -> {
                boolean deleted = DeportationRecords.this.store.deleteWithHistory(record, event, operator);
                if (deleted) {
                    DeportationRecords.this.copy.remove(this.uuid);
                }
                return deleted;
            });
        }

        /**
         * Ends the deportation if it is still recorded by the same mute.
         *
         * @param record this player's, with a mute
         * @return {@code false} when it is not; nothing has changed in that case
         */
        @NotNull CompletableFuture<Boolean> lift(@NotNull DeportedPlayer record, @Nullable UUID operator) {
            return onDatabase(() -> {
                boolean lifted = DeportationRecords.this.store.liftWithHistory(record, operator);
                if (lifted) {
                    DeportationRecords.this.copy.remove(this.uuid);
                }
                return lifted;
            });
        }

        /**
         * @param change turns what is stored at that moment into what is to be stored
         * @return the row as it now stands, or {@code null} when there is none
         */
        @NotNull CompletableFuture<@Nullable DeportedPlayer> change(@NotNull UnaryOperator<DeportedPlayer> change,
                                                                    @Nullable UUID operator) {
            return onDatabase(() -> {
                DeportedPlayer changed = DeportationRecords.this.store.changeWithHistory(this.uuid, change, operator);
                if (changed == null) {
                    DeportationRecords.this.copy.remove(this.uuid);
                } else {
                    DeportationRecords.this.copy.put(this.uuid, changed);
                }
                return changed;
            });
        }
    }

    private @NotNull UndeportCause releaseOf(@NotNull DeportedPlayer gone) throws SQLException {
        List<DeportationHistoryEntry> latest = this.store.historyFor(gone.uuid(), 1);
        HistoryEventType event = latest.isEmpty() ? null : latest.getFirst().eventType();
        if (event == HistoryEventType.UNDEPORT) {
            return new UndeportCause.Manual(latest.getFirst().operatorUuid());
        }
        // With neither event, somebody deleted the row by hand.
        return event == HistoryEventType.EXPIRE || gone.isExpired(Instant.now())
                ? UndeportCause.EXPIRED : new UndeportCause.Manual(null);
    }

    @NotNull CompletableFuture<List<DeportationHistoryEntry>> history(@NotNull UUID uuid, int limit) {
        return onDatabase(() -> this.store.historyFor(uuid, limit));
    }

    private <T> @NotNull CompletableFuture<T> onDatabase(@NotNull Callable<T> work) {
        return Async.call(work, this.dbExecutor);
    }
}
