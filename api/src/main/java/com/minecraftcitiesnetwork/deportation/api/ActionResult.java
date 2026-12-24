package com.minecraftcitiesnetwork.deportation.api;

import org.jetbrains.annotations.NotNull;

import java.util.Objects;
import java.util.Set;

/**
 * How an action ended.
 *
 * <p>A minor version may add an outcome or a warning, so handle one you do not know.
 *
 * @param warnings what did not go as intended although the outcome is {@link Outcome#DONE}; empty otherwise
 */
public record ActionResult(@NotNull Outcome outcome, @NotNull Set<Warning> warnings) {

    public ActionResult {
        Objects.requireNonNull(outcome, "outcome");
        warnings = Set.copyOf(warnings);
    }

    /** What became of the deportation. Only {@link #DONE} and {@link #FAILED} can have changed anything. */
    public enum Outcome {

        /** It is as asked, including when it already was. */
        DONE,

        /**
         * The player is not deported. For a change, that includes a deportation whose time has passed and which is about
         * to be released.
         */
        NOT_DEPORTED,

        /** The player's deportation is recorded by another mute than the one named. */
        OTHER_DEPORTATION,

        /**
         * The player is deported, but no mute is stored for it, so it may or may not be the deportation that was meant.
         * The named mute may belong to it.
         */
        MUTE_UNKNOWN,

        /** The mute was ended outside Deportation, so the deportation cannot be changed. It can be lifted. */
        MUTE_NOT_ACTIVE,

        /** The new end is not in the future. */
        RELEASE_PASSED,

        /** It was not done, or could not be confirmed. Look at the deportation again. The server log has the cause. */
        FAILED
    }

    /** Something to tell staff about an action that is done. */
    public enum Warning {

        /** The deportation is lifted, but its mute may still be in force. */
        MUTE_NOT_ENDED,

        /** The deportation is lifted, but LuckPerms did not take the player out of the group. */
        GROUP_NOT_REMOVED,

        /**
         * The deportation is changed, but its mute may have the old reason and end. The same change again repairs it,
         * unless the mute has ended meanwhile: that answers {@link Outcome#MUTE_NOT_ACTIVE}.
         */
        MUTE_NOT_UPDATED
    }
}
