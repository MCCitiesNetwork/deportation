package com.minecraftcitiesnetwork.deportation.api;

import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.Objects;
import java.util.UUID;

/**
 * Who is acting on a deportation.
 *
 * @param name        what the caller knows them by. It goes to the server log and is not stored.
 * @param minecraftId their Minecraft account, for the history and the events, or {@code null} when it is not known. The
 *                    history then shows the console.
 */
public record ActionOperator(@NotNull String name, @Nullable UUID minecraftId) {

    public ActionOperator {
        Objects.requireNonNull(name, "name");
    }
}
