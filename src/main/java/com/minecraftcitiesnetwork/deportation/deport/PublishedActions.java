package com.minecraftcitiesnetwork.deportation.deport;

import com.minecraftcitiesnetwork.deportation.api.ActionOperator;
import com.minecraftcitiesnetwork.deportation.api.ActionResult;
import com.minecraftcitiesnetwork.deportation.api.DeportationActions;
import com.minecraftcitiesnetwork.deportation.api.DeportationChange;
import org.jetbrains.annotations.NotNull;

import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.logging.Logger;

/**
 * What other plugins do through {@link DeportationActions}. The operator's name is written to the log, because nothing
 * else keeps it.
 */
public final class PublishedActions implements DeportationActions {

    private final DeportationService service;
    private final Logger logger;

    public PublishedActions(@NotNull DeportationService service, @NotNull Logger logger) {
        this.service = Objects.requireNonNull(service, "service");
        this.logger = Objects.requireNonNull(logger, "logger");
    }

    @Override
    public @NotNull CompletableFuture<ActionResult> lift(@NotNull UUID player, long muteId,
                                                         @NotNull ActionOperator operator) {
        return logged("lift", player, muteId, operator, this.service.lift(player, muteId, operator.minecraftId()));
    }

    @Override
    public @NotNull CompletableFuture<ActionResult> change(@NotNull UUID player, long muteId,
                                                           @NotNull DeportationChange change,
                                                           @NotNull ActionOperator operator) {
        return logged("change", player, muteId, operator,
                this.service.change(player, muteId, change, operator.minecraftId()));
    }

    private @NotNull CompletableFuture<ActionResult> logged(@NotNull String action, @NotNull UUID player, long muteId,
                                                            @NotNull ActionOperator operator,
                                                            @NotNull CompletableFuture<ActionResult> answer) {
        return answer.thenApply(result -> {
            // The name comes from elsewhere, and must not be able to forge a line.
            String name = operator.name().replaceAll("[\\p{Cc}\\p{Zl}\\p{Zp}]", " ");
            this.logger.info("Asked through the API by " + name + " ("
                    + (operator.minecraftId() == null ? "no Minecraft account" : operator.minecraftId()) + ") to "
                    + action + " the deportation of " + player + " with mute #" + muteId + ": " + result.outcome()
                    + (result.warnings().isEmpty() ? "" : " " + result.warnings()));
            return result;
        });
    }
}
