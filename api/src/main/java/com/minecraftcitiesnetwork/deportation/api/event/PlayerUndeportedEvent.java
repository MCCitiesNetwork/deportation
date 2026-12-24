package com.minecraftcitiesnetwork.deportation.api.event;

import com.minecraftcitiesnetwork.deportation.api.Deportation;
import org.bukkit.event.Event;
import org.bukkit.event.HandlerList;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.Objects;
import java.util.UUID;

/**
 * A player's deportation ended: staff lifted it, or its time ran out.
 *
 * <p>Called on the main thread, after the release is stored, whether or not the player is online. Every server that
 * shares the database calls it: the one that released it, and the others within a few seconds.
 *
 * <p>A deportation that runs out is released within about five seconds of its end. While the database cannot be
 * reached the release waits until it can; a server that was stopped releases what ran out meanwhile within seconds of
 * starting. Not cancellable.
 */
public class PlayerUndeportedEvent extends Event {

    private static final HandlerList HANDLERS = new HandlerList();

    private final Deportation previous;
    private final boolean expired;
    private final @Nullable UUID operator;

    /** Called by Deportation only. */
    @ApiStatus.Internal
    public PlayerUndeportedEvent(@NotNull Deportation previous, boolean expired, @Nullable UUID operator) {
        if (expired && operator != null) {
            throw new IllegalArgumentException("A deportation that ran out was not ended by anybody");
        }
        this.previous = Objects.requireNonNull(previous, "previous");
        this.expired = expired;
        this.operator = operator;
    }

    /** @return the deportation that ended, as it stood until then */
    public @NotNull Deportation previous() {
        return this.previous;
    }

    /** @return {@code true} when its time ran out, {@code false} when staff lifted it */
    public boolean expired() {
        return this.expired;
    }

    /**
     * @return the staff member who lifted it, or {@code null} for the console, for somebody whose Minecraft account is
     *         not known, and always for an expiry
     */
    public @Nullable UUID operator() {
        return this.operator;
    }

    @Override
    public @NotNull HandlerList getHandlers() {
        return HANDLERS;
    }

    public static @NotNull HandlerList getHandlerList() {
        return HANDLERS;
    }
}
