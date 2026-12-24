package com.minecraftcitiesnetwork.deportation.config;

import com.minecraftcitiesnetwork.deportation.CapturingLogger;
import com.minecraftcitiesnetwork.deportation.localisation.MessageKeys;
import com.minecraftcitiesnetwork.deportation.localisation.TestMessages;
import com.minecraftcitiesnetwork.deportation.restriction.Restriction;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.logging.Level;

/**
 * Exercises the real {@link ConfigManager} load path against a temporary data folder: an operator
 * file with edits, comments or a legacy section goes in, the published records come out, and the
 * file itself must be byte-for-byte what the operator left there.
 */
class ConfigManagerTest {

    @TempDir
    private Path dataFolder;
    private final CapturingLogger log = new CapturingLogger();

    private ConfigManager manager() {
        return new ConfigManager(this.dataFolder, this.log.logger(), ShippedFiles::open);
    }

    /** Starts the plugin's configuration, as often as a test asks. */
    private ConfigManager loaded() throws IOException {
        ConfigManager config = manager();
        config.load();
        return config;
    }

    private ConfigManager loaded(String configYaml) throws IOException {
        write("config.yml", configYaml);
        return loaded();
    }

    private static String message(ConfigManager config, String key) {
        return TestMessages.plain(config.messages().messageFor(key));
    }

    private String read(String name) throws IOException {
        return Files.readString(this.dataFolder.resolve(name));
    }

    private void write(String name, String content) throws IOException {
        Path file = this.dataFolder.resolve(name);
        Files.createDirectories(file.getParent());
        Files.writeString(file, content);
    }

    @Nested
    @DisplayName("a fresh install")
    class FreshInstall {

        @Test
        @DisplayName("copies both resources out verbatim, comments included")
        void copiesResourcesVerbatim() throws IOException {
            loaded();

            Assertions.assertEquals(ShippedFiles.text("config.yml"),
                    read("config.yml"));
            Assertions.assertEquals(ShippedFiles.text("language.yml"),
                    read("language.yml"));
            Assertions.assertFalse(log.logged(Level.WARNING, "missing keys"), log.all());
        }

        @Test
        @DisplayName("publishes the shipped defaults")
        void publishesDefaults() throws IOException {
            ConfigManager config = loaded();
            Assertions.assertEquals(DeportationSettings.defaults(), config.settings());
            Assertions.assertEquals(DatabaseSettings.defaults(), config.databaseSettings());
            Assertions.assertEquals("You don't have permission to do that.",
                    message(config, MessageKeys.NO_PERMISSION));
        }

        @Test
        @DisplayName("creates the data folder if it does not exist")
        void createsDataFolder() throws IOException {
            Path absent = ConfigManagerTest.this.dataFolder.resolve("plugins/Deportation");
            new ConfigManager(absent, log.logger(), ShippedFiles::open).load();
            Assertions.assertTrue(Files.isDirectory(absent));
        }

        @Test
        @DisplayName("a second load leaves the files untouched")
        void reloadIsIdempotent() throws IOException {
            ConfigManager config = loaded();
            String afterFirst = read("config.yml");
            config.load();
            Assertions.assertEquals(afterFirst, read("config.yml"));
        }
    }

    @Nested
    @DisplayName("accessors before load")
    class BeforeLoad {

        @Test
        @DisplayName("settings() and databaseSettings() refuse to invent a snapshot")
        void throwBeforeLoad() {
            ConfigManager config = manager();
            Assertions.assertThrows(IllegalStateException.class, config::settings);
            Assertions.assertThrows(IllegalStateException.class, config::databaseSettings);
            Assertions.assertNotNull(config.messages(),
                    "the container is stable across reloads, so it exists before the first load");
        }
    }

    @Nested
    @DisplayName("merging jar defaults into an existing operator file")
    class Merge {

        private static final String OPERATOR_CONFIG = """
                # Our own header, written by us.
                # Do not delete.

                # We slowed the reminder down deliberately.
                reminder-ticks: 200
                deportation-group: "quarantine"
                allowed-commands:
                  - "/history"
                restrictions:
                  damage-immunity: false
                database:
                  hostname: "db.internal"
                  port: 3307
                  database: "mcn"
                  username: "mcn_user"
                  password: "s3cret"
                  arguments: "?sslMode=verify-full&trustStore=file:///etc/ssl/db.jks"
                """;

        @Test
        @DisplayName("keeps every operator value and fills in only the missing keys")
        void keepsOperatorValues() throws IOException {
            ConfigManager config = loaded(OPERATOR_CONFIG);

            DeportationSettings settings = config.settings();
            Assertions.assertEquals(200, settings.reminderTicks());
            Assertions.assertEquals("quarantine", settings.deportationGroup());
            Assertions.assertEquals(List.of("/history"), settings.allowedCommands(),
                    "the operator's list must not gain the jar's extra entries");
            Assertions.assertFalse(settings.restrictions().has(Restriction.DAMAGE_IMMUNITY),
                    "the operator turned damage-immunity off");
            Assertions.assertTrue(settings.restrictions().has(Restriction.BLOCK_BREAK),
                    "a toggle the operator never wrote defaults to true, not false");
            Assertions.assertEquals(List.of(), settings.deportCommands(),
                    "deport-commands was merged in from the jar");

            DatabaseSettings database = config.databaseSettings();
            Assertions.assertEquals("db.internal", database.hostname());
            Assertions.assertEquals(3307, database.port());
            Assertions.assertEquals("mcn", database.database());
            Assertions.assertEquals("mcn_user", database.username());
            Assertions.assertEquals("s3cret", database.password());
            Assertions.assertEquals(
                    "jdbc:mariadb://db.internal:3307/mcn?sslMode=verify-full"
                            + "&trustStore=file:///etc/ssl/db.jks",
                    database.jdbcUrl());
        }

        @Test
        @DisplayName("a section without any keys still restricts, and stops nothing from loading")
        void emptySectionsAreHarmless() throws IOException {
            ConfigManager config = loaded("restrictions:\ndeport-join-location:\ndatabase:\n");
            Assertions.assertEquals(DeportationSettings.defaults(), config.settings());
            Assertions.assertEquals(DatabaseSettings.defaults(), config.databaseSettings());
        }

        @Test
        @DisplayName("never writes to the operator's file, so every comment survives")
        void operatorFileIsNeverRewritten() throws IOException {
            loaded(OPERATOR_CONFIG);
            Assertions.assertEquals(OPERATOR_CONFIG, read("config.yml"));
        }

        @Test
        @DisplayName("warns once per file, naming the keys the operator lacks")
        void missingKeysAreReported() throws IOException {
            loaded(OPERATOR_CONFIG);
            Assertions.assertTrue(log.logged(Level.WARNING, "config.yml is missing keys"), log.all());
            Assertions.assertTrue(log.logged(Level.WARNING, "undeport-commands"), log.all());
            Assertions.assertTrue(log.logged(Level.WARNING, "restrictions.book-editing"), log.all());
            Assertions.assertTrue(log.logged(Level.WARNING, "defaults/config.yml"), log.all());
            Assertions.assertFalse(log.logged(Level.WARNING, "language.yml is missing"), log.all());
        }

        @Test
        @DisplayName("an omitted allowed-commands means the shipped list, not an empty one")
        void missingListTakesTheShippedDefault() throws IOException {
            ConfigManager config = loaded("reminder-ticks: 200\n");
            Assertions.assertEquals(DeportationSettings.DEFAULT_ALLOWED_COMMANDS,
                    config.settings().allowedCommands());
        }

        @Test
        @DisplayName("an empty allowed-commands means none, not the shipped list")
        void emptyListStaysEmpty() throws IOException {
            ConfigManager config = loaded("allowed-commands: []\n");
            Assertions.assertEquals(List.of(), config.settings().allowedCommands());
            Assertions.assertFalse(log.logged(Level.WARNING, "[allowed-commands"), log.all());
        }

        @Test
        @DisplayName("an empty list in place of a text takes the shipped text")
        void emptyListIsNoText() throws IOException {
            write("language.yml", "no-permission: []\n");
            ConfigManager config = loaded("deportation-group: []\n");
            Assertions.assertEquals(DeportationSettings.DEFAULT_GROUP, config.settings().deportationGroup());
            Assertions.assertEquals("You don't have permission to do that.",
                    message(config, MessageKeys.NO_PERMISSION));
        }

        @Test
        @DisplayName("a reference copy of each default is refreshed on every load")
        void referenceCopiesAreWritten() throws IOException {
            write("config.yml", OPERATOR_CONFIG);
            write("defaults/config.yml", "stale: true\n");
            loaded();
            Assertions.assertEquals(ShippedFiles.text("config.yml"), read("defaults/config.yml"));
            Assertions.assertEquals(ShippedFiles.text("language.yml"), read("defaults/language.yml"));
        }

        @Test
        @DisplayName("non-ASCII message text is read as UTF-8")
        void utf8IsRead() throws IOException {
            write("language.yml",
                    "no-permission: \"<red>Vous n'avez pas la permission — désolé ✦\"\n");
            ConfigManager config = loaded();
            Assertions.assertEquals("Vous n'avez pas la permission — désolé ✦",
                    message(config, MessageKeys.NO_PERMISSION));
        }

        @Test
        @DisplayName("a missing message key is merged in from the jar")
        void mergesMissingMessages() throws IOException {
            write("language.yml", "no-permission: \"nope\"\n");
            ConfigManager config = loaded();
            Assertions.assertEquals("nope", message(config, MessageKeys.NO_PERMISSION));
            Assertions.assertNotEquals(MessageKeys.PLAYER_DEPORTED,
                    message(config, MessageKeys.PLAYER_DEPORTED),
                    "player-deported should have been merged in from the jar");
        }
    }

    @Nested
    @DisplayName("legacy mysql: section")
    class LegacyDatabaseSection {

        private static final String LEGACY_CONFIG = """
                reminder-ticks: 6000
                mysql:
                  hostname: "db.internal"
                  port: 3307
                  database: "mcn"
                  username: "mcn_user"
                  password: "s3cret"
                  arguments: "?characterEncoding=utf8&useSSL=true"
                """;

        @Test
        @DisplayName("is used on every start, translated, with the file untouched")
        void isUsedOnEveryStart() throws IOException {
            for (int start = 0; start < 2; start++) {
                // useSSL=true would be read by MariaDB Connector/J as sslMode=VERIFY_FULL, which needs a CA
                // truststore and would fail to connect at all.
                Assertions.assertEquals(
                        new DatabaseSettings("db.internal", 3307, "mcn", "mcn_user", "s3cret", "?sslMode=trust"),
                        loaded(LEGACY_CONFIG).databaseSettings());
            }
            Assertions.assertEquals(LEGACY_CONFIG, read("config.yml"));
        }

        @Test
        @DisplayName("is warned about, naming the database but not the password")
        void warns() throws IOException {
            loaded(LEGACY_CONFIG);
            Assertions.assertTrue(log.logged(Level.WARNING, "legacy `mysql:`"), log.all());
            Assertions.assertTrue(log.logged(Level.WARNING, "db.internal:3307/mcn"), log.all());
            Assertions.assertFalse(log.all().contains("s3cret"), log.all());
        }

        @Test
        @DisplayName("takes the defaults for what it leaves out")
        void incompleteSectionTakesDefaults() throws IOException {
            Assertions.assertEquals("jdbc:mariadb://db.internal:3306/deportation?sslMode=trust",
                    loaded("mysql:\n  hostname: db.internal\n").databaseSettings().jdbcUrl());
            Assertions.assertTrue(log.logged(Level.WARNING, "db.internal:3306/deportation"), log.all());
        }

        @Test
        @DisplayName("a database: section already present wins over a leftover mysql: one")
        void modernSectionWins() throws IOException {
            ConfigManager config = loaded("""
                    mysql:
                      hostname: "old.host"
                      database: "old"
                    database:
                      hostname: "new.host"
                      port: 3306
                      database: "new"
                      username: "u"
                      password: ""
                      arguments: "?sslMode=trust"
                    """);
            Assertions.assertEquals("new.host", config.databaseSettings().hostname());
            Assertions.assertEquals("new", config.databaseSettings().database());
        }

        @Test
        @DisplayName("a hand-written database.arguments using MySQL names is warned about, not edited")
        void handWrittenLegacyArgumentsAreWarnedAbout() throws IOException {
            ConfigManager config = loaded("""
                    database:
                      hostname: "localhost"
                      port: 3306
                      database: "deportation"
                      username: "root"
                      password: ""
                      arguments: "?characterEncoding=utf8&useSSL=true"
                    """);
            Assertions.assertEquals("?characterEncoding=utf8&useSSL=true",
                    config.databaseSettings().arguments(),
                    "a deliberate database.arguments is the operator's to own");
            Assertions.assertTrue(log.logged(Level.WARNING, "MySQL-driver option names"), log.all());
        }
    }

    @Nested
    @DisplayName("legacy reminder.ticks")
    class LegacyReminderSection {

        @Test
        @DisplayName("is honoured, with the file untouched")
        void isHonoured() throws IOException {
            ConfigManager config = loaded("reminder:\n  ticks: 200\n");

            Assertions.assertEquals(200, config.settings().reminderTicks(),
                    "the operator's tuned reminder period must not be reset to the default");
            Assertions.assertTrue(log.logged(Level.WARNING, "legacy `reminder.ticks`"), log.all());

            Assertions.assertEquals("reminder:\n  ticks: 200\n", read("config.yml"));

            ConfigManager reloaded = loaded();
            Assertions.assertEquals(200, reloaded.settings().reminderTicks());
        }

        @Test
        @DisplayName("a non-positive legacy value is still clamped")
        void nonPositiveIsClamped() throws IOException {
            ConfigManager config = loaded("reminder:\n  ticks: 0\n");
            Assertions.assertEquals(DeportationSettings.DEFAULT_REMINDER_TICKS,
                    config.settings().reminderTicks());
        }

        @Test
        @DisplayName("reminder-ticks already present wins")
        void modernKeyWins() throws IOException {
            ConfigManager config = loaded("reminder-ticks: 300\nreminder:\n  ticks: 200\n");
            Assertions.assertEquals(300, config.settings().reminderTicks());
        }
    }

    @Nested
    @DisplayName("an operator file that is not valid YAML")
    class BrokenFile {

        private static final String BROKEN = """
                # Our config, which we spent an afternoon on.
                reminder-ticks: 200
                allowed-commands:
                  - "/history"
                 - "/register"
                """;

        @Test
        @DisplayName("stops the first load and is never overwritten")
        void isRefusedAndNeverOverwritten() throws IOException {
            write("config.yml", BROKEN);

            Assertions.assertThrows(IOException.class, manager()::load);

            Assertions.assertEquals(BROKEN, read("config.yml"),
                    "overwriting a file we could not parse would destroy the operator's work");
        }

        @Test
        @DisplayName("a broken language.yml still leaves the messages readable")
        void brokenLanguageFallsBack() throws IOException {
            write("language.yml", "no-permission: \"nope\"\n  bad-indent: true\n");
            ConfigManager config = loaded();
            Assertions.assertTrue(log.logged(Level.SEVERE, "Could not parse language.yml"),
                    log.all());
            Assertions.assertEquals("You don't have permission to do that.",
                    message(config, MessageKeys.NO_PERMISSION));
        }
    }

    @Nested
    @DisplayName("a value of the wrong type in config.yml")
    class WrongType {

        @Test
        @DisplayName("stops the first load, rather than running on settings nobody chose")
        void isRefused() throws IOException {
            for (String mistake : List.of("reminder-ticks: \"often\"\n", "database:\n  port: \"default\"\n",
                    "mysql:\n  hostname: db.internal\n  port: \"default\"\n", "reminder:\n  ticks: \"often\"\n",
                    "database: \"db.internal\"\n", "mysql: \"db.internal\"\n", "database:\n  - db.internal\n",
                    "just some text\n")) {
                write("config.yml", mistake);
                Assertions.assertThrows(IOException.class, manager()::load, mistake);
            }
        }
    }

    @Nested
    @DisplayName("reload")
    class Reload {

        @Test
        @DisplayName("publishes edited settings and messages")
        void publishesEdits() throws IOException {
            ConfigManager config = loaded();
            write("config.yml", "reminder-ticks: 40\n");
            write("language.yml", "no-permission: \"nope\"\n");

            config.reload();

            Assertions.assertEquals(40, config.settings().reminderTicks());
            Assertions.assertEquals("nope", message(config, MessageKeys.NO_PERMISSION));
        }

        @Test
        @DisplayName("a file that does not parse is refused and everything stays as it was")
        void brokenFileKeepsTheOldSnapshot() throws IOException {
            ConfigManager config = loaded();
            write("config.yml", "reminder-ticks: 40\n");
            write("language.yml", "no-permission: \"nope\"\n  bad-indent: true\n");

            Assertions.assertThrows(IOException.class, config::reload);

            Assertions.assertEquals(DeportationSettings.defaults(), config.settings(),
                    "config.yml was valid, but half a reload must not be published");
            Assertions.assertNotEquals("nope", message(config, MessageKeys.NO_PERMISSION));
        }

        @Test
        @DisplayName("a value of the wrong type is refused")
        void wrongTypeIsRefused() throws IOException {
            ConfigManager config = loaded();
            write("config.yml", "reminder-ticks: \"often\"\n");

            Assertions.assertThrows(IOException.class, config::reload);

            Assertions.assertEquals(DeportationSettings.defaults(), config.settings());
        }

        @Test
        @DisplayName("a changed database section waits for a restart, and says so")
        void databaseIsNotReloadable() throws IOException {
            ConfigManager config = loaded();
            write("config.yml", "database:\n  hostname: elsewhere\n");

            config.reload();

            Assertions.assertEquals("localhost", config.databaseSettings().hostname());
            Assertions.assertTrue(log.logged(Level.WARNING, "restart"), log.all());
        }
    }
}
