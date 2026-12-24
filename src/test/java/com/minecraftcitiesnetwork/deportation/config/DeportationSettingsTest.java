package com.minecraftcitiesnetwork.deportation.config;

import com.minecraftcitiesnetwork.deportation.restriction.AllowedCommands;
import com.minecraftcitiesnetwork.deportation.restriction.Restriction;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.spongepowered.configurate.ConfigurationNode;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

class DeportationSettingsTest {

    private static DeportationSettings settings(int reminderTicks) {
        return new DeportationSettings(reminderTicks, "deported", List.of(), List.of(), List.of(),
                null, DeportationSettings.Restrictions.allEnabled());
    }

    @Nested
    @DisplayName("shipped config.yml mirrors the code defaults")
    class ShippedDefaults {

        @Test
        @DisplayName("the reminder-ticks comment quotes the same number as the value")
        void reminderTicksCommentMatches() {
            // An operator reads the comment, not the constant.
            String text = ShippedFiles.text("config.yml");
            Matcher block = Pattern
                    .compile("((?:^#[^\\n]*\\n)+)^reminder-ticks:", Pattern.MULTILINE)
                    .matcher(text);
            Assertions.assertTrue(block.find(), "reminder-ticks has no comment block above it");
            String comment = block.group(1);
            String expected = Integer.toString(DeportationSettings.DEFAULT_REMINDER_TICKS);
            Assertions.assertTrue(comment.contains(expected),
                    "the reminder-ticks comment never mentions " + expected + ": " + comment);
            List<String> wrongNumbers = new ArrayList<>();
            Matcher numbers = Pattern.compile("\\b(\\d{3,})\\b").matcher(comment);
            while (numbers.find()) {
                if (!numbers.group(1).equals(expected)) {
                    wrongNumbers.add(numbers.group(1));
                }
            }
            Assertions.assertTrue(wrongNumbers.isEmpty(),
                    "the reminder-ticks comment quotes a tick count that is not "
                            + expected + ": " + wrongNumbers);
        }

        @Test
        @DisplayName("every restriction is written out, and on")
        void restrictionsAreAllPresentAndTrue() {
            Map<Object, Object> expected = Arrays.stream(Restriction.values())
                    .collect(Collectors.toMap(Restriction::key, restriction -> true));
            Assertions.assertEquals(expected, ShippedFiles.load("config.yml").node("restrictions").raw());
        }

        @Test
        @DisplayName("the shipped file deserializes to exactly defaults()")
        void deserializesToDefaults() {
            // defaults() is what the plugin runs on when the operator's file cannot be parsed. If it
            // drifts from the shipped file, a YAML typo silently changes behaviour rather than just
            // logging an error.
            DeportationSettings loaded =
                    Assertions.assertDoesNotThrow(() -> ShippedFiles.load("config.yml").get(DeportationSettings.class));
            Assertions.assertEquals(DeportationSettings.defaults(), loaded);
        }

        @Test
        @DisplayName("a deported player may link their account, which an appeal needs")
        void linkingIsAllowed() {
            Assertions.assertTrue(AllowedCommands.allows(DeportationSettings.defaults().allowedCommands(), "/link"));
        }

        @Test
        @DisplayName("the database section replaced the mysql section")
        void databaseSectionIsRenamed() {
            ConfigurationNode config = ShippedFiles.load("config.yml");
            Assertions.assertTrue(config.node("mysql").virtual(),
                    "the mysql section was renamed to database in 2.0; the shipped file must not "
                            + "still declare it, or the legacy migration would fire on a fresh "
                            + "install");
            Assertions.assertFalse(config.node("database").virtual(),
                    "config.yml has no database section");
        }
    }

    @Nested
    @DisplayName("compact constructor clamping")
    class Clamping {

        @ParameterizedTest
        @ValueSource(ints = {0, -1, -12000, Integer.MIN_VALUE})
        @DisplayName("a non-positive reminder period is clamped to the default")
        void nonPositiveReminderTicksClamped(int ticks) {
            Assertions.assertEquals(DeportationSettings.DEFAULT_REMINDER_TICKS,
                    settings(ticks).reminderTicks());
        }

        @Test
        @DisplayName("a positive reminder period is kept as written")
        void positiveReminderTicksKept() {
            Assertions.assertEquals(1, settings(1).reminderTicks());
        }

        @Test
        @DisplayName("a blank or missing group falls back to the default")
        void blankGroupClamped() {
            DeportationSettings blank = new DeportationSettings(100, "   ", List.of(), List.of(),
                    List.of(), null, DeportationSettings.Restrictions.allEnabled());
            Assertions.assertEquals(DeportationSettings.DEFAULT_GROUP, blank.deportationGroup());
        }

        @Test
        @DisplayName("null lists and restrictions are replaced, never propagated")
        void nullsReplaced() {
            DeportationSettings nulls =
                    new DeportationSettings(100, null, null, null, null, null, null);
            Assertions.assertEquals(List.of(), nulls.allowedCommands());
            Assertions.assertEquals(List.of(), nulls.deportCommands());
            Assertions.assertEquals(List.of(), nulls.undeportCommands());
            Assertions.assertEquals(DeportationSettings.Restrictions.allEnabled(),
                    nulls.restrictions());
        }

        @Test
        @DisplayName("command lists are defensively copied")
        void listsAreCopied() {
            List<String> mutable = new ArrayList<>(List.of("/history"));
            DeportationSettings copied = new DeportationSettings(100, "deported", mutable,
                    List.of(), List.of(), null, DeportationSettings.Restrictions.allEnabled());
            mutable.add("/op");
            Assertions.assertEquals(List.of("/history"), copied.allowedCommands());
        }
    }

    @Nested
    @DisplayName("a missing or partial restrictions section still restricts")
    class RestrictionDefaults {

        private static DeportationSettings.Restrictions read(String yaml) {
            return ShippedFiles.settings(yaml).restrictions();
        }

        @Test
        @DisplayName("an absent section enables everything")
        void absentSectionIsAllEnabled() {
            Assertions.assertEquals(DeportationSettings.Restrictions.allEnabled(),
                    read("reminder-ticks: 6000\n"));
        }

        @Test
        @DisplayName("an empty section enables everything")
        void emptySectionIsAllEnabled() {
            Assertions.assertEquals(DeportationSettings.Restrictions.allEnabled(),
                    read("restrictions: {}\n"));
        }

        @Test
        @DisplayName("a partial section leaves the unlisted toggles enabled")
        void partialSectionKeepsTheRestEnabled() {
            DeportationSettings.Restrictions partial =
                    read("restrictions:\n  damage-immunity: false\n  chat: false\n");
            Assertions.assertFalse(partial.has(Restriction.DAMAGE_IMMUNITY));
            Assertions.assertFalse(partial.has(Restriction.CHAT));
            Assertions.assertTrue(partial.has(Restriction.BLOCK_BREAK));
            Assertions.assertTrue(partial.has(Restriction.COMMANDS));
            Assertions.assertTrue(partial.has(Restriction.BOOK_EDITING));
        }
    }

    @Nested
    @DisplayName("deport-join-location")
    class JoinLocationMapping {

        @Test
        @DisplayName("enabled: false deserializes to null")
        void disabledIsNull() {
            Assertions.assertNull(ShippedFiles.settings("""
                    deport-join-location:
                      enabled: false
                      world: "prison"
                    """).joinLocation());
        }

        @Test
        @DisplayName("enabled: true reads every coordinate")
        void enabledReadsCoordinates() {
            DeportationSettings.JoinLocation location = ShippedFiles.settings("""
                    deport-join-location:
                      enabled: true
                      world: "prison"
                      x: 1.5
                      y: 70.0
                      z: -2.5
                      yaw: 90.0
                      pitch: -10.0
                    """).joinLocation();
            Assertions.assertNotNull(location);
            Assertions.assertEquals("prison", location.world());
            Assertions.assertEquals(1.5, location.x());
            Assertions.assertEquals(70.0, location.y());
            Assertions.assertEquals(-2.5, location.z());
            Assertions.assertEquals(90.0f, location.yaw());
            Assertions.assertEquals(-10.0f, location.pitch());
        }

        @Test
        @DisplayName("enabled with a blank world disables the feature instead of failing the load")
        void blankWorldDisablesRatherThanThrows() {
            DeportationSettings loaded = ShippedFiles.settings("""
                    deport-join-location:
                      enabled: true
                      world: ""
                    deportation-group: "quarantine"
                    """);
            Assertions.assertNull(loaded.joinLocation());
            Assertions.assertEquals("quarantine", loaded.deportationGroup(),
                    "one bad sub-key must not discard the rest of the config");
        }

        @Test
        @DisplayName("a blank world is rejected when constructed directly")
        void blankWorldRejectedDirectly() {
            Assertions.assertThrows(IllegalArgumentException.class,
                    () -> new DeportationSettings.JoinLocation("  ", 0, 0, 0, 0, 0));
        }
    }
}
