package com.minecraftcitiesnetwork.deportation.api;

import org.jetbrains.annotations.Nullable;

/**
 * What to change about a deportation. At least one of the two is needed.
 *
 * @param reason  the new reason, as staff typed it, or {@code null} to keep the present one. Not blank, on one line, and
 *                no longer than {@link DeportationActions#MAX_REASON_LENGTH}.
 * @param release the new end, or {@code null} to keep the present one
 */
public record DeportationChange(@Nullable String reason, @Nullable Release release) {

    /** @throws IllegalArgumentException if both are {@code null}, or the reason breaks a rule above */
    public DeportationChange {
        if (reason == null && release == null) {
            throw new IllegalArgumentException("A change needs a reason, a release or both");
        }
        if (reason != null) {
            if (reason.isBlank()) {
                throw new IllegalArgumentException("The reason is blank");
            }
            if (reason.length() > DeportationActions.MAX_REASON_LENGTH) {
                throw new IllegalArgumentException("The reason has " + reason.length() + " characters, and "
                        + DeportationActions.MAX_REASON_LENGTH + " is the most");
            }
            if (reason.indexOf('\n') >= 0 || reason.indexOf('\r') >= 0) {
                throw new IllegalArgumentException("The reason has a line break");
            }
        }
    }
}
