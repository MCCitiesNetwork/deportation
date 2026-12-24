package com.minecraftcitiesnetwork.deportation.data;

import org.apache.ibatis.exceptions.PersistenceException;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.sql.SQLException;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.function.UnaryOperator;
import java.util.logging.Logger;

/**
 * All persistence for the plugin. Synchronous and blocking, on whichever thread calls it, so that the caller
 * decides the order of writes.
 *
 * <p>A failure is thrown, never logged and swallowed: staff would be told that a deportation worked although no
 * row exists.
 */
public final class DeportationRepository implements DeportationStore, AutoCloseable {

    private final Database database;
    private final Logger logger;

    public DeportationRepository(@NotNull Database database, @NotNull Logger logger) {
        this.database = Objects.requireNonNull(database, "database");
        this.logger = Objects.requireNonNull(logger, "logger");
    }

    /**
     * Brings the schema up to date, and reports rows that cannot be used. The first connection is opened here, so
     * an unreachable database blocks for the driver's connect timeout.
     *
     * @throws SQLException if the database is unreachable or a migration fails
     */
    public void initialize() throws SQLException {
        this.database.initializeSchema();
        List<String> malformed = run(this.database::readSession,
                session -> session.deportedPlayers().selectMalformedUuids());
        if (!malformed.isEmpty()) {
            this.logger.severe("Ignoring " + malformed.size() + " deported_players row(s) whose uuid is not one: "
                    + malformed + ". Those players are NOT deported. Fix or delete the rows.");
        }
    }

    @Override
    public @NotNull List<DeportedPlayer> loadAll() throws SQLException {
        return run(this.database::readSession, session -> session.deportedPlayers().selectAll());
    }

    @Override
    public @Nullable DeportedPlayer find(@NotNull UUID uuid) throws SQLException {
        return run(this.database::readSession, session -> session.deportedPlayers().selectByUuid(uuid));
    }

    @Override
    public void saveWithHistory(@NotNull DeportedPlayer record, @NotNull HistoryEventType type,
                                @Nullable UUID operatorUuid) throws SQLException {
        run(this.database::writeSession, session -> {
            session.deportedPlayers().upsert(record);
            session.history().insert(record, type, operatorUuid);
            session.session().commit();
            return null;
        });
    }

    @Override
    public boolean deleteWithHistory(@NotNull DeportedPlayer previous, @NotNull HistoryEventType type,
                                     @Nullable UUID operatorUuid) throws SQLException {
        return run(this.database::writeSession, session -> {
            // Staff end whatever there is. An expiry ends only the deportation whose time has passed, which another
            // server may have extended since it was read.
            int deleted = type == HistoryEventType.EXPIRE
                    ? session.deportedPlayers().deleteExpired(previous.uuid(), previous.releaseAt())
                    : session.deportedPlayers().deleteByUuid(previous.uuid());
            if (deleted == 0) {
                return false;
            }
            session.history().insert(previous, type, operatorUuid);
            session.session().commit();
            return true;
        });
    }

    @Override
    public @Nullable DeportedPlayer liftWithHistory(@NotNull UUID uuid, long muteId, @Nullable UUID operatorUuid)
            throws SQLException {
        return run(this.database::writeSession, session -> {
            DeportedPlayer stored = session.deportedPlayers().selectForUpdate(uuid);
            if (stored == null || !Objects.equals(stored.libertyBansPunishmentId(), muteId)) {
                return null;
            }
            session.deportedPlayers().deleteByUuid(uuid);
            session.history().insert(stored, HistoryEventType.UNDEPORT, operatorUuid);
            session.session().commit();
            return stored;
        });
    }

    @Override
    public @Nullable DeportedPlayer changeWithHistory(@NotNull UUID uuid,
                                                      @NotNull UnaryOperator<DeportedPlayer> change,
                                                      @Nullable UUID operatorUuid) throws SQLException {
        return run(this.database::writeSession, session -> {
            DeportedPlayer stored = session.deportedPlayers().selectForUpdate(uuid);
            if (stored == null) {
                return null;
            }
            DeportedPlayer changed = change.apply(stored);
            if (!changed.equals(stored)) {
                session.deportedPlayers().upsert(changed);
                session.history().insert(changed, HistoryEventType.AMEND, operatorUuid);
                session.session().commit();
            }
            return changed;
        });
    }

    @Override
    public @NotNull List<DeportationHistoryEntry> historyFor(@NotNull UUID uuid, int limit) throws SQLException {
        return run(this.database::readSession, session -> session.history().selectByUuid(uuid, limit));
    }

    /** Closes the connections. Only after all queued work has finished, or it is lost. */
    @Override
    public void close() {
        this.database.close();
    }

    /**
     * Does one unit of work in a session of its own. A write that does not reach its commit is rolled back.
     *
     * @throws SQLException the failure itself, taken out of MyBatis' unchecked wrapper
     */
    private static <T> T run(@NotNull Supplier<SqlSessionWrapper> open, @NotNull Function<SqlSessionWrapper, T> work)
            throws SQLException {
        try (SqlSessionWrapper session = open.get()) {
            return work.apply(session);
        } catch (PersistenceException ex) {
            for (Throwable cause = ex.getCause(); cause != null; cause = cause.getCause()) {
                if (cause instanceof SQLException sqlException) {
                    throw sqlException;
                }
            }
            throw new SQLException(ex);
        }
    }
}
