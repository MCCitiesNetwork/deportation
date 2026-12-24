package com.minecraftcitiesnetwork.deportation.libertybans;

import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

/**
 * The mute that records a deportation.
 *
 * <p>No future completes exceptionally: a failure is logged by the implementation, with its cause, and
 * arrives as a result. They complete on any thread.
 */
public interface DeportationMutes {

    /**
     * Creates the mute for a new deportation, ending every active mute the player already has.
     *
     * @param victim    the player being deported
     * @param actor     who issued the deportation; {@code /history} attributes the mute to them
     * @param reason    the staff-supplied reason
     * @param releaseAt when the deportation expires, or {@code null} for permanent
     */
    @NotNull CompletableFuture<CreateResult> applyDeportationMute(@NotNull UUID victim, @NotNull Actor actor,
                                                                  @NotNull String reason,
                                                                  @Nullable Instant releaseAt);

    /**
     * Rewrites the reason and end date of the mute recording an existing deportation. The operator stays
     * the original one: LibertyBans cannot reattribute a punishment.
     *
     * @param victim       the deported player, checked against the punishment's victim
     * @param punishmentId the id stored for this deportation
     * @param reason       the new staff-supplied reason
     * @param releaseAt    the new expiry, or {@code null} for permanent
     */
    @NotNull CompletableFuture<UpdateResult> updateDeportationMute(@NotNull UUID victim, long punishmentId,
                                                                   @NotNull String reason,
                                                                   @Nullable Instant releaseAt);

    /**
     * Asks LibertyBans whether the mute is in force, and changes nothing.
     *
     * @param victim       the deported player, checked against the punishment's victim
     * @param punishmentId the id stored for this deportation
     */
    @NotNull CompletableFuture<MuteState> stateOf(@NotNull UUID victim, long punishmentId);

    /**
     * Closes the mute when a deportation ends. A mute that is already inactive is left as it is, and a
     * mute that {@link #applyDeportationMute} ended is not restored.
     *
     * @param victim       the deported player, checked against the punishment's victim
     * @param punishmentId the id stored for this deportation
     * @return {@code false} when the mute may still be in force
     */
    @NotNull CompletableFuture<Boolean> endDeportationMute(@NotNull UUID victim, long punishmentId);

    /**
     * Who is enacting a punishment. A type of its own, so a victim's uuid cannot be passed as the operator
     * and a caller cannot leave the operator out and silently act as the console.
     *
     * @param uuid the acting player, or {@code null} for the console
     */
    record Actor(@Nullable UUID uuid) {

        public static @NotNull Actor console() {
            return new Actor(null);
        }

        public static @NotNull Actor player(@NotNull UUID uuid) {
            return new Actor(Objects.requireNonNull(uuid, "uuid"));
        }
    }

    /**
     * What {@link #applyDeportationMute} did. Its two halves are independent: mutes can have been ended
     * although the new one could not then be created.
     *
     * @param createdId the id to store, or {@code null} when no mute was created
     * @param endedIds  other people's mutes that were ended and are no longer enforced; staff must be told
     */
    record CreateResult(@Nullable Long createdId, @NotNull List<Long> endedIds) {
        public CreateResult {
            endedIds = List.copyOf(endedIds);
        }
    }

    enum MuteState {

        ACTIVE,

        /** It was undone, expunged or expired outside this plugin. */
        NOT_ACTIVE,

        /** LibertyBans did not answer, or the mute is on somebody else. */
        UNKNOWN
    }

    enum UpdateResult {

        UPDATED,

        /** The stored mute was undone, expunged or expired outside this plugin. Nothing was changed. */
        NOT_FOUND,

        /** The mute is still there, with its old reason and end date. */
        ERROR
    }
}
