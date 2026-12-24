package com.minecraftcitiesnetwork.deportation.config;

import com.minecraftcitiesnetwork.deportation.restriction.Restriction;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.World;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.spongepowered.configurate.ConfigurationNode;
import org.spongepowered.configurate.objectmapping.ConfigSerializable;
import org.spongepowered.configurate.objectmapping.meta.Setting;
import org.spongepowered.configurate.serialize.TypeSerializer;

import java.lang.reflect.Type;
import java.util.Arrays;
import java.util.EnumSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.logging.Logger;
import java.util.stream.Collectors;

/**
 * {@code config.yml} without its {@code database:} section, which is {@link DatabaseSettings}.
 *
 * <p>Invalid values are clamped rather than rejected, because a typo must not keep the plugin from starting. That
 * is also why nothing here is {@code @Required}: one missing key would discard the whole file.
 * {@link ConfigManager} fills missing keys from the bundled file.
 *
 * <p>The {@code DEFAULT_*} constants and {@link #defaults()} equal the shipped {@code config.yml}, including the
 * numbers in its comments, which {@code DeportationSettingsTest} checks.
 */
@ConfigSerializable
public record DeportationSettings(@Setting("reminder-ticks") int reminderTicks,
                                  @Setting("deportation-group") @NotNull String deportationGroup,
                                  @Setting("allowed-commands") @NotNull List<String> allowedCommands,
                                  @Setting("deport-commands") @NotNull List<String> deportCommands,
                                  @Setting("undeport-commands") @NotNull List<String> undeportCommands,
                                  @Setting("deport-join-location") @Nullable JoinLocation joinLocation,
                                  @Setting("restrictions") @NotNull Restrictions restrictions) {

    /** Five minutes. */
    public static final int DEFAULT_REMINDER_TICKS = 6000;

    public static final String DEFAULT_GROUP = "deported";
    public static final List<String> DEFAULT_ALLOWED_COMMANDS = List.of("/history", "/register", "/link");
    public static final String DEFAULT_JOIN_WORLD = "world";

    public DeportationSettings {
        if (reminderTicks <= 0) {
            reminderTicks = DEFAULT_REMINDER_TICKS;
        }
        if (deportationGroup == null || deportationGroup.isBlank()) {
            deportationGroup = DEFAULT_GROUP;
        }
        allowedCommands = immutableCopy(allowedCommands);
        deportCommands = immutableCopy(deportCommands);
        undeportCommands = immutableCopy(undeportCommands);
        if (restrictions == null) {
            restrictions = Restrictions.allEnabled();
        }
    }

    public static @NotNull DeportationSettings defaults() {
        return new DeportationSettings(DEFAULT_REMINDER_TICKS, DEFAULT_GROUP,
                DEFAULT_ALLOWED_COMMANDS, List.of(), List.of(), null, Restrictions.allEnabled());
    }

    private static @NotNull List<String> immutableCopy(@Nullable List<String> input) {
        if (input == null || input.isEmpty()) {
            return List.of();
        }
        return input.stream().filter(Objects::nonNull).toList();
    }

    /** Where deported players are sent when they join. {@code null} in the settings means nowhere. */
    public record JoinLocation(@NotNull String world, double x, double y, double z,
                               float yaw, float pitch) {

        public JoinLocation {
            if (world == null || world.isBlank()) {
                throw new IllegalArgumentException("world must not be blank");
            }
        }

        /**
         * Resolved at each use, because a world can be loaded after the plugin and unloaded again.
         *
         * @return {@code null} while the world is not loaded
         */
        public @Nullable Location toLocation() {
            World target = Bukkit.getWorld(this.world);
            if (target == null) {
                return null;
            }
            return new Location(target, this.x, this.y, this.z, this.yaw, this.pitch);
        }

        /** Reads {@code enabled: false}, and an enabled section that names no world, as {@code null}. */
        static final class Serializer implements TypeSerializer<JoinLocation> {

            private final Logger logger;

            Serializer(@NotNull Logger logger) {
                this.logger = logger;
            }

            @Override
            public @Nullable JoinLocation deserialize(@NotNull Type type,
                                                      @NotNull ConfigurationNode node) {
                if (node.isNull() || !node.node("enabled").getBoolean(false)) {
                    return null;
                }
                String world = node.node("world").getString(DEFAULT_JOIN_WORLD);
                if (world.isBlank()) {
                    this.logger.warning("deport-join-location.enabled is true but no world is set; "
                            + "join teleport disabled.");
                    return null;
                }
                return new JoinLocation(world,
                        node.node("x").getDouble(0.5),
                        node.node("y").getDouble(64.0),
                        node.node("z").getDouble(0.5),
                        node.node("yaw").getFloat(0.0F),
                        node.node("pitch").getFloat(0.0F));
            }

            @Override
            public void serialize(@NotNull Type type, @Nullable JoinLocation obj, @NotNull ConfigurationNode node) {
                throw new UnsupportedOperationException("config.yml is never written");
            }
        }
    }

    /** @param enabled the restrictions that apply to a deported player */
    public record Restrictions(@NotNull Set<Restriction> enabled) {

        public Restrictions {
            enabled = Set.copyOf(enabled);
        }

        public static @NotNull Restrictions allEnabled() {
            return new Restrictions(EnumSet.allOf(Restriction.class));
        }

        public boolean has(@NotNull Restriction restriction) {
            return this.enabled.contains(restriction);
        }

        /** Reads a missing or unreadable switch as on, because off would lift the restriction. */
        static final class Serializer implements TypeSerializer<Restrictions> {

            @Override
            public @NotNull Restrictions deserialize(@NotNull Type type, @NotNull ConfigurationNode node) {
                return new Restrictions(Arrays.stream(Restriction.values())
                        .filter(restriction -> node.node(restriction.key()).getBoolean(true))
                        .collect(Collectors.toSet()));
            }

            @Override
            public void serialize(@NotNull Type type, @Nullable Restrictions obj, @NotNull ConfigurationNode node) {
                throw new UnsupportedOperationException("config.yml is never written");
            }
        }
    }
}
