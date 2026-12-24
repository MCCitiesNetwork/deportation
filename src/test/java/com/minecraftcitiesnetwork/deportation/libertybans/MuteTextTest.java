package com.minecraftcitiesnetwork.deportation.libertybans;

import com.minecraftcitiesnetwork.deportation.api.DeportationActions;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.time.Instant;

class MuteTextTest {

    private static final Instant END = Instant.parse("2027-01-02T03:04:05Z");
    private static final Instant NOW = Instant.parse("2026-12-24T12:00:00Z");
    private static final int LONGEST = DeportationActions.MAX_REASON_LENGTH;

    @Test
    void theLongestReasonOfTheApiExactlyFitsWithEverythingThatIsAdded() {
        String reason = "x".repeat(LONGEST);

        String text = MuteText.completed(MuteText.deportation(reason, END), NOW);

        Assertions.assertEquals("Deportation: " + reason
                + " (Expiry: 2027-01-02 03:04:05 UTC) - Completed 2026-12-24 12:00:00 UTC", text);
        Assertions.assertEquals(MuteText.LIMIT, text.length());
    }

    @ParameterizedTest
    @ValueSource(ints = {174, 209, 210, 256, 5000})
    void aLongerReasonIsCutAtTheSamePlaceWhateverTheEnd(int length) {
        String cut = "x".repeat(LONGEST - 1) + "…";
        String reason = "x".repeat(length);

        Assertions.assertEquals("Deportation: " + cut + " (Expiry: None)", MuteText.deportation(reason, null));
        Assertions.assertEquals("Deportation: " + cut + " (Expiry: 2027-01-02 03:04:05 UTC)",
                MuteText.deportation(reason, END));
    }

    @Test
    void aCharacterOfTwoHalvesIsNotSplit() {
        String reason = "x".repeat(LONGEST - 2) + "🚫" + "x".repeat(20);

        Assertions.assertEquals("Deportation: " + "x".repeat(LONGEST - 2) + "… (Expiry: None)",
                MuteText.deportation(reason, null));
    }

    @Test
    void aTextWithoutRoomForTheEndingIsLeftAsItIs() {
        String fits = "x".repeat(220);
        String full = fits + "x";

        Assertions.assertEquals(fits + " - Completed 2026-12-24 12:00:00 UTC", completed(fits));
        Assertions.assertEquals(full, completed(full));
    }

    private static @NotNull String completed(@NotNull String current) {
        return MuteText.completed(current, NOW);
    }
}
