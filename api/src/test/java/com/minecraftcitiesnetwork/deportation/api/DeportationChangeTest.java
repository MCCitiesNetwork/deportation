package com.minecraftcitiesnetwork.deportation.api;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class DeportationChangeTest {

    @Test
    void theLongestReasonIsTakenAndOneMoreCharacterIsNot() {
        String longest = "x".repeat(DeportationActions.MAX_REASON_LENGTH);

        Assertions.assertEquals(longest, new DeportationChange(longest, null).reason());
        Assertions.assertThrows(IllegalArgumentException.class, () -> new DeportationChange(longest + "x", null));
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "  ", "two\nlines", "two\rlines", "two\u0085lines", "two\u2028lines", "two\u2029lines"})
    void aReasonThatIsBlankOrHasALineBreakIsRefused(String reason) {
        Assertions.assertThrows(IllegalArgumentException.class, () -> new DeportationChange(reason, null));
    }

    @Test
    void changingNothingIsRefusedButMakingItPermanentIsAChange() {
        Assertions.assertThrows(IllegalArgumentException.class, () -> new DeportationChange(null, null));

        Assertions.assertNull(new DeportationChange(null, new Release(null)).release().at());
    }
}
