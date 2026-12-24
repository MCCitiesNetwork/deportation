package com.minecraftcitiesnetwork.deportation.notice;

import com.minecraftcitiesnetwork.deportation.RecordingAudience;
import com.minecraftcitiesnetwork.deportation.api.Deportation;
import com.minecraftcitiesnetwork.deportation.api.event.PlayerDeportedEvent;
import com.minecraftcitiesnetwork.deportation.localisation.TestMessages;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.UUID;

class DeportationNotificationListenerTest {

    private static final Deportation DEPORTATION = new Deportation(UUID.randomUUID(), "Steve", "<red>griefing", null);

    private final RecordingAudience player = new RecordingAudience();
    private final DeportationNotificationListener listener = new DeportationNotificationListener(TestMessages.shipped(),
            uuid -> uuid.equals(DEPORTATION.player()) ? this.player : null);

    @Test
    void aNewDeportationAndAChangedOneAreToldApart() {
        this.listener.onPlayerDeported(new PlayerDeportedEvent(DEPORTATION, false));
        this.listener.onPlayerDeported(new PlayerDeportedEvent(DEPORTATION, true));

        Assertions.assertEquals(List.of(
                "You have been deported for: <red>griefing. Time remaining: permanent",
                "Your deportation was changed. Reason: <red>griefing. Time remaining: permanent"),
                this.player.received());
    }

    @Test
    void aPlayerWhoIsNotHereIsNotTold() {
        Deportation other = new Deportation(UUID.randomUUID(), "Alex", "x", null);

        Assertions.assertDoesNotThrow(() -> this.listener.onPlayerDeported(new PlayerDeportedEvent(other, true)));

        Assertions.assertEquals(List.of(), this.player.received());
    }
}
