package com.minecraftcitiesnetwork.deportation.libertybans;

import com.minecraftcitiesnetwork.deportation.api.DeportationActions;
import com.minecraftcitiesnetwork.deportation.duration.UtcTimestamp;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.time.Instant;

/**
 * The reason of a deportation's mute, as LibertyBans stores and shows it. Other plugins read it, so its wording is kept,
 * and the rule for shortening is published at {@link DeportationActions#MAX_REASON_LENGTH}.
 */
final class MuteText {

    /** What LibertyBans' {@code reason} column holds. */
    static final int LIMIT = 256;

    private static final String SHORTENED = "…";

    private MuteText() {
    }

    /** @return the text for a deportation in force, with room left for {@link #completed} */
    static @NotNull String deportation(@NotNull String reason, @Nullable Instant releaseAt) {
        return "Deportation: " + shorten(reason) + " (Expiry: "
                + (releaseAt == null ? "None" : UtcTimestamp.format(releaseAt)) + ")";
    }

    /**
     * @param current the text as it stands, which staff may have reworded
     * @return the text for a deportation that is over, or {@code current} when there is no room to say so
     */
    static @NotNull String completed(@NotNull String current, @NotNull Instant now) {
        String completed = current + " - Completed " + UtcTimestamp.format(now);
        return completed.length() <= LIMIT ? completed : current;
    }

    private static @NotNull String shorten(@NotNull String reason) {
        if (reason.length() <= DeportationActions.MAX_REASON_LENGTH) {
            return reason;
        }
        int end = DeportationActions.MAX_REASON_LENGTH - SHORTENED.length();
        return reason.substring(0, Character.isHighSurrogate(reason.charAt(end - 1)) ? end - 1 : end) + SHORTENED;
    }
}
