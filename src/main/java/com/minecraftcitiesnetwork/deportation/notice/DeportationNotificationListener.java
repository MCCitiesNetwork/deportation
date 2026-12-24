package com.minecraftcitiesnetwork.deportation.notice;

import net.kyori.adventure.audience.Audience;
import com.minecraftcitiesnetwork.deportation.api.event.PlayerDeportedEvent;
import com.minecraftcitiesnetwork.deportation.api.event.PlayerUndeportedEvent;
import com.minecraftcitiesnetwork.deportation.localisation.MessageContainer;
import com.minecraftcitiesnetwork.deportation.localisation.MessageKeys;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Function;

/**
 * Tells a player that their deportation started, changed or ended. Driven by the plugin's own events, so it
 * holds for every way that can happen, including on another server.
 */
public final class DeportationNotificationListener implements Listener {

    private final MessageContainer messages;
    private final Function<UUID, @Nullable Audience> players;

    /** @param players finds an online player, normally {@code Server#getPlayer} */
    public DeportationNotificationListener(@NotNull MessageContainer messages,
                                           @NotNull Function<UUID, @Nullable Audience> players) {
        this.messages = Objects.requireNonNull(messages, "messages");
        this.players = Objects.requireNonNull(players, "players");
    }

    @EventHandler
    public void onPlayerDeported(@NotNull PlayerDeportedEvent event) {
        Audience player = this.players.apply(event.deportation().player());
        if (player != null) {
            player.sendMessage(this.messages.messageFor(event.updated()
                            ? MessageKeys.DEPORTATION_CHANGED_NOTIFICATION : MessageKeys.PLAYER_DEPORTED_NOTIFICATION,
                    MessageContainer.value("reason", event.deportation().reason()),
                    MessageContainer.markup("time",
                            this.messages.remaining(event.deportation().releaseAt(), Instant.now()))));
        }
    }

    @EventHandler
    public void onPlayerUndeported(@NotNull PlayerUndeportedEvent event) {
        Audience player = this.players.apply(event.previous().player());
        if (player != null) {
            player.sendMessage(this.messages.messageFor(event.expired()
                    ? MessageKeys.DEPORTATION_EXPIRED : MessageKeys.DEPORTATION_LIFTED));
        }
    }
}
