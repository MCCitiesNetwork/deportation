package com.minecraftcitiesnetwork.deportation.data;

import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.sql.SQLException;
import java.util.List;
import java.util.UUID;
import java.util.function.UnaryOperator;

/**
 * What the service needs from persistence. Every method blocks. A change and its history row are written
 * together or not at all.
 */
public interface DeportationStore {

    /** @return every stored deportation, in no particular order */
    @NotNull List<DeportedPlayer> loadAll() throws SQLException;

    /** @return the stored deportation, or {@code null} when this player has none */
    @Nullable DeportedPlayer find(@NotNull UUID uuid) throws SQLException;

    /**
     * Stores a new or amended deportation.
     *
     * @param operatorUuid who did it, or {@code null} for the console
     */
    void saveWithHistory(@NotNull DeportedPlayer record, @NotNull HistoryEventType type,
                         @Nullable UUID operatorUuid) throws SQLException;

    /**
     * Ends a deportation.
     *
     * @param previous     the record, whose name, reason and release time go into the history
     * @param operatorUuid who did it, or {@code null} for the console and for an expiry
     * @return {@code false} when there was no row to delete, or an expired one has been extended. Nothing was
     *         written in that case
     */
    boolean deleteWithHistory(@NotNull DeportedPlayer previous, @NotNull HistoryEventType type,
                              @Nullable UUID operatorUuid) throws SQLException;

    /**
     * Ends a deportation, as staff do, if it is recorded by this mute. No other server can write the row meanwhile.
     *
     * @param operatorUuid who did it, or {@code null} for the console
     * @return the row as it was when it was deleted, or {@code null} when this player has none or it has another mute
     *         or none. Nothing was written in that case
     */
    @Nullable DeportedPlayer liftWithHistory(@NotNull UUID uuid, long muteId, @Nullable UUID operatorUuid)
            throws SQLException;

    /**
     * Changes a deportation from what is stored at that moment. No other server can write the row meanwhile.
     *
     * @param change       turns the stored row into the new one. When that is equal, nothing is written
     * @param operatorUuid who did it, or {@code null} for the console
     * @return the row as it now stands, or {@code null} when this player has none
     */
    @Nullable DeportedPlayer changeWithHistory(@NotNull UUID uuid, @NotNull UnaryOperator<DeportedPlayer> change,
                                               @Nullable UUID operatorUuid) throws SQLException;

    /** @return the player's most recent history, newest first */
    @NotNull List<DeportationHistoryEntry> historyFor(@NotNull UUID uuid, int limit) throws SQLException;
}
