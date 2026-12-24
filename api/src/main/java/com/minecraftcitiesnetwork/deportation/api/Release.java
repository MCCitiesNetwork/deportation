package com.minecraftcitiesnetwork.deportation.api;

import org.jetbrains.annotations.Nullable;

import java.time.Instant;

/**
 * When a deportation is to end.
 *
 * @param at the moment, or {@code null} for permanent
 */
public record Release(@Nullable Instant at) {
}
