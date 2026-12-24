package com.minecraftcitiesnetwork.deportation.data.mapper;

import com.minecraftcitiesnetwork.deportation.data.DeportedPlayer;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/** Statements against the {@code deported_players} state table. The SQL lives on the vendor sub-interface. */
public interface DeportedPlayerMapper {

    /** @return every row with a parseable uuid, in no particular order */
    @NotNull List<DeportedPlayer> selectAll();

    /** @return this player's row, or {@code null} when there is none */
    @Nullable DeportedPlayer selectByUuid(@NotNull UUID uuid);

    /** Like {@link #selectByUuid}, and nobody else can write the row until the transaction ends. */
    @Nullable DeportedPlayer selectForUpdate(@NotNull UUID uuid);

    /** @return the uuid values of the rows that {@link #selectAll()} leaves out */
    @NotNull List<String> selectMalformedUuids();

    /** Inserts the row, or replaces everything in it but {@code createdAt}. */
    int upsert(@NotNull DeportedPlayer row);

    /** @return the number of rows deleted: 0 when the player was not deported */
    int deleteByUuid(@NotNull UUID uuid);

    /** @return the number of rows deleted: 0 when the deportation is gone or is recorded by another mute, or none */
    int deleteWithMute(@NotNull UUID uuid, long muteId);

    /**
     * Deletes the row if it still ends at {@code releaseAt}.
     *
     * @return the number of rows deleted: 0 when the deportation is gone or has been given another end
     */
    int deleteExpired(@NotNull UUID uuid, @NotNull Instant releaseAt);
}
