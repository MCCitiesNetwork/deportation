package com.minecraftcitiesnetwork.deportation.data.maria;

import com.minecraftcitiesnetwork.deportation.data.DeportedPlayer;
import com.minecraftcitiesnetwork.deportation.data.mapper.DeportedPlayerMapper;
import org.apache.ibatis.annotations.Arg;
import org.apache.ibatis.annotations.ConstructorArgs;
import org.apache.ibatis.annotations.Delete;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.ResultMap;
import org.apache.ibatis.annotations.Results;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.type.JdbcType;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/** The MariaDB statements behind {@link DeportedPlayerMapper}. */
public interface MariaDeportedPlayerMapper extends DeportedPlayerMapper {

    /** The uuid column is free text, and one value edited by hand must not stop every other row from loading. */
    String UUID_PATTERN = "'^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$'";

    String SELECT_DEPORTED_PLAYER = """
            SELECT uuid,
                   NULLIF(TRIM(player_name), '') AS player_name,
                   reason,
                   time_to_release,
                   libertybans_punishment_id,
                   created_at,
                   deportation_group
            FROM deported_players
            """;

    @Override
    @Select({SELECT_DEPORTED_PLAYER, "WHERE uuid REGEXP " + UUID_PATTERN})
    @Results(id = "deportedPlayer")
    @ConstructorArgs({
            // In the order of DeportedPlayer's components. Boxed types, so that NULL stays null.
            @Arg(column = "uuid", javaType = UUID.class, id = true),
            @Arg(column = "player_name", javaType = String.class),
            @Arg(column = "reason", javaType = String.class),
            @Arg(column = "time_to_release", javaType = Instant.class, jdbcType = JdbcType.BIGINT),
            @Arg(column = "libertybans_punishment_id", javaType = Long.class),
            @Arg(column = "created_at", javaType = Instant.class),
            @Arg(column = "deportation_group", javaType = String.class)
    })
    @NotNull List<DeportedPlayer> selectAll();

    @Override
    @Select({SELECT_DEPORTED_PLAYER, "WHERE uuid = #{uuid}"})
    @ResultMap("deportedPlayer")
    @Nullable DeportedPlayer selectByUuid(@Param("uuid") @NotNull UUID uuid);

    @Override
    @Select({SELECT_DEPORTED_PLAYER, "WHERE uuid = #{uuid} FOR UPDATE"})
    @ResultMap("deportedPlayer")
    @Nullable DeportedPlayer selectForUpdate(@Param("uuid") @NotNull UUID uuid);

    @Override
    @Select("SELECT uuid FROM deported_players WHERE uuid NOT REGEXP " + UUID_PATTERN)
    @NotNull List<String> selectMalformedUuids();

    @Override
    @Insert("""
            INSERT INTO deported_players
                (uuid, player_name, reason, time_to_release, libertybans_punishment_id, created_at,
                 deportation_group)
            VALUES (#{row.uuid},
                    #{row.playerName,jdbcType=VARCHAR},
                    #{row.reason},
                    #{row.releaseAt,jdbcType=BIGINT},
                    #{row.libertyBansPunishmentId,jdbcType=BIGINT},
                    #{row.createdAt},
                    #{row.group,jdbcType=VARCHAR})
            ON DUPLICATE KEY UPDATE
                player_name = VALUES(player_name),
                reason = VALUES(reason),
                time_to_release = VALUES(time_to_release),
                libertybans_punishment_id = VALUES(libertybans_punishment_id),
                deportation_group = VALUES(deportation_group)
            """)
    int upsert(@Param("row") @NotNull DeportedPlayer row);

    @Override
    @Delete("""
            DELETE FROM deported_players
            WHERE uuid = #{uuid}
            """)
    int deleteByUuid(@Param("uuid") @NotNull UUID uuid);

    @Override
    @Delete("""
            DELETE FROM deported_players
            WHERE uuid = #{uuid}
              AND libertybans_punishment_id = #{muteId}
            """)
    int deleteWithMute(@Param("uuid") @NotNull UUID uuid, @Param("muteId") long muteId);

    @Override
    @Delete("""
            DELETE FROM deported_players
            WHERE uuid = #{uuid}
              AND time_to_release = #{releaseAt,jdbcType=BIGINT}
            """)
    int deleteExpired(@Param("uuid") @NotNull UUID uuid, @Param("releaseAt") @NotNull Instant releaseAt);
}
