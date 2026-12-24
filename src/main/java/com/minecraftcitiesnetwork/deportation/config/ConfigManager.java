package com.minecraftcitiesnetwork.deportation.config;

import com.minecraftcitiesnetwork.deportation.localisation.MessageContainer;
import org.bukkit.plugin.Plugin;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.spongepowered.configurate.ConfigurateException;
import org.spongepowered.configurate.ConfigurationNode;
import org.spongepowered.configurate.serialize.SerializationException;
import org.spongepowered.configurate.yaml.YamlConfigurationLoader;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Loads {@code config.yml} and {@code language.yml} and publishes them as immutable snapshots.
 *
 * <p>Both files belong to the operator. They are created when absent and never written again, because saving them
 * would strip the operator's comments. A key they lack takes the bundled value in memory and is named in a
 * warning, and {@code defaults/} holds a copy of the bundled files, rewritten on every load, to compare with. The
 * pre-2.0 sections ({@code mysql:}, {@code reminder.ticks}) are likewise honoured in memory.
 *
 * <p>Callers read {@link #settings()} at each use rather than keeping the record, so a {@link #reload()} reaches
 * them all.
 */
public final class ConfigManager {

    private static final String CONFIG_FILE = "config.yml";
    private static final String LANGUAGE_FILE = "language.yml";
    private static final String REFERENCE_FOLDER = "defaults";

    private static final String LEGACY_DATABASE_SECTION = "mysql";
    private static final String DATABASE_SECTION = "database";

    private static final String LEGACY_REMINDER_SECTION = "reminder";
    private static final String REMINDER_TICKS_KEY = "reminder-ticks";

    private final Path dataFolder;
    private final Logger logger;
    private final Function<String, InputStream> resources;
    private final MessageContainer messages = new MessageContainer();
    private volatile @Nullable DeportationSettings settings;
    private volatile @Nullable DatabaseSettings databaseSettings;

    public ConfigManager(@NotNull Plugin plugin) {
        this(plugin.getDataFolder().toPath(), plugin.getLogger(), plugin::getResource);
    }

    /** @param resources opens a bundled file by name, or returns {@code null} if there is none */
    ConfigManager(@NotNull Path dataFolder, @NotNull Logger logger,
                  @NotNull Function<String, InputStream> resources) {
        this.dataFolder = dataFolder;
        this.logger = logger;
        this.resources = resources;
    }

    /**
     * First load, at startup. The bundled texts stand in for a {@code language.yml} that does not parse, which is
     * logged at {@link Level#SEVERE}. Nothing stands in for {@code config.yml}: it says which database to use and
     * what to restrict, so running without it could restrict nobody.
     *
     * @throws IOException if {@code config.yml} does not parse or has a value of the wrong type, or if a file
     *                     cannot be created
     */
    public void load() throws IOException {
        Snapshot snapshot = read(this::languageOrBundled);
        this.settings = snapshot.settings();
        this.databaseSettings = snapshot.database();
        this.messages.load(snapshot.language());
    }

    /**
     * Re-reads both files and publishes them together, or not at all. Does file IO, so call it off the
     * main thread; the swap itself is safe from any thread.
     *
     * <p>The database section is not reloadable: the pool is built once, at startup.
     *
     * @throws IOException if either file cannot be read or parsed. Nothing has changed in that case.
     */
    public synchronized void reload() throws IOException {
        Snapshot snapshot = read(this::language);
        if (!snapshot.database().equals(this.databaseSettings)) {
            this.logger.warning("The " + DATABASE_SECTION + " section of " + CONFIG_FILE
                    + " changed. It is only read at startup, so restart the server to apply it.");
        }
        this.settings = snapshot.settings();
        this.messages.load(snapshot.language());
    }

    public @NotNull DeportationSettings settings() {
        return loaded(this.settings);
    }

    /** The {@code database} section as it was at startup. */
    public @NotNull DatabaseSettings databaseSettings() {
        return loaded(this.databaseSettings);
    }

    /** Always the same container: a reload replaces its contents. */
    public @NotNull MessageContainer messages() {
        return this.messages;
    }

    private static <T> @NotNull T loaded(@Nullable T snapshot) {
        if (snapshot == null) {
            throw new IllegalStateException("ConfigManager#load has not been called yet");
        }
        return snapshot;
    }

    private @NotNull Snapshot read(@NotNull LanguageReader language) throws IOException {
        ConfigurationNode config = readFile(CONFIG_FILE, this::applyLegacySections);
        // Reading a plain value as a section finds no keys in it, which would pass for a section of defaults.
        requireSection(config);
        requireSection(config.node(DATABASE_SECTION));
        return new Snapshot(
                config.get(DeportationSettings.class, DeportationSettings.defaults()),
                readDatabaseSettings(config.node(DATABASE_SECTION)),
                language.read());
    }

    private static void requireSection(@NotNull ConfigurationNode node) throws SerializationException {
        if (!node.isMap()) {
            throw new SerializationException(node, Map.class, "Expected a section with keys");
        }
    }

    private @NotNull ConfigurationNode language() throws IOException {
        return readFile(LANGUAGE_FILE, root -> {
        });
    }

    private @NotNull ConfigurationNode languageOrBundled() throws IOException {
        try {
            return language();
        } catch (ConfigurateException ex) {
            this.logger.log(Level.SEVERE, "Could not parse " + LANGUAGE_FILE
                    + "; using the bundled texts and leaving your file untouched. "
                    + "Fix the YAML, then reload or restart.", ex);
            return parseBundled(LANGUAGE_FILE);
        }
    }

    private @NotNull DatabaseSettings readDatabaseSettings(@NotNull ConfigurationNode node)
            throws SerializationException {
        DatabaseSettings result = node.get(DatabaseSettings.class, DatabaseSettings.defaults());
        if (result.hasLegacyMySqlArguments()) {
            // Only reported, because in this section the options are the operator's own choice.
            this.logger.warning(DATABASE_SECTION + ".arguments contains MySQL-driver option names ("
                    + DatabaseSettings.withoutPasswords(result.arguments()) + "). MariaDB Connector/J ignores"
                    + " characterEncoding and reads useSSL=true as sslMode=VERIFY_FULL, which requires a CA"
                    + " truststore. Use \"" + DatabaseSettings.DEFAULT_ARGUMENTS + "\" for the previous"
                    + " encrypted-but-unverified behaviour.");
        }
        return result;
    }

    /**
     * Reads one operator file with the bundled copy underneath it, in memory only.
     *
     * @param upgrade run on the operator's file before its missing keys are looked up
     */
    private @NotNull ConfigurationNode readFile(@NotNull String name,
                                                @NotNull Consumer<ConfigurationNode> upgrade) throws IOException {
        Path file = this.dataFolder.resolve(name);
        Path reference = this.dataFolder.resolve(REFERENCE_FOLDER).resolve(name);
        byte[] bundled = bundled(name);
        Files.createDirectories(reference.getParent());
        Files.write(reference, bundled);
        if (Files.notExists(file)) {
            Files.write(file, bundled);
        }

        ConfigurationNode defaults = parseBundled(name);
        ConfigurationNode root = loader(this.logger).path(file).build().load();
        upgrade.accept(root);
        List<String> missing = ConfigLeaves.of(defaults).entrySet().stream()
                .filter(leaf -> root.node(leaf.getValue().path()).virtual())
                .map(Map.Entry::getKey)
                .toList();
        if (!missing.isEmpty()) {
            this.logger.warning(name + " is missing keys: " + missing + ". Their default values are in "
                    + "use; see " + REFERENCE_FOLDER + '/' + name + " for what they do.");
        }
        // Merging takes an empty list for a missing one, but in the operator's file it means none.
        List<ConfigurationNode> emptied = ConfigLeaves.of(defaults).values().stream()
                .filter(ConfigurationNode::isList)
                .map(leaf -> root.node(leaf.path()))
                .filter(node -> node.isList() && node.empty())
                .toList();
        // Fills only what the operator's file lacks; their values win.
        root.mergeFrom(defaults);
        emptied.forEach(node -> node.raw(List.of()));
        return root;
    }

    /** Moves pre-2.0 keys onto their current names, in memory, unless the current name is also there. */
    private void applyLegacySections(@NotNull ConfigurationNode root) {
        ConfigurationNode legacyDatabase = root.node(LEGACY_DATABASE_SECTION);
        ConfigurationNode database = root.node(DATABASE_SECTION);
        boolean legacy = database.virtual() && !legacyDatabase.virtual();
        if (legacy) {
            database.from(legacyDatabase);
        }
        // Anything but a section is left as it is, to be refused.
        if (legacy && database.isMap()) {
            String arguments = DatabaseSettings.modernizeArguments(database.node("arguments")
                    .getString(DatabaseSettings.DEFAULT_ARGUMENTS));
            database.node("arguments").raw(arguments);
            this.logger.warning("Using the legacy `" + LEGACY_DATABASE_SECTION + ":` section of "
                    + CONFIG_FILE + ": connecting to "
                    + database.node("hostname").getString(DatabaseSettings.DEFAULT_HOSTNAME) + ':'
                    + database.node("port").getInt(DatabaseSettings.DEFAULT_PORT) + '/'
                    + database.node("database").getString(DatabaseSettings.DEFAULT_DATABASE) + " with arguments \""
                    + DatabaseSettings.withoutPasswords(arguments) + "\". Rename the section to `"
                    + DATABASE_SECTION + ":` and use those arguments; the driver is MariaDB Connector/J now.");
        }
        ConfigurationNode legacyTicks = root.node(LEGACY_REMINDER_SECTION, "ticks");
        if (root.node(REMINDER_TICKS_KEY).virtual() && !legacyTicks.virtual()) {
            root.node(REMINDER_TICKS_KEY).from(legacyTicks);
            this.logger.warning("Using the legacy `" + LEGACY_REMINDER_SECTION + ".ticks` value in "
                    + CONFIG_FILE + ". Rename it to `" + REMINDER_TICKS_KEY + "`.");
        }
    }

    private @NotNull ConfigurationNode parseBundled(@NotNull String name) throws IOException {
        return loader(this.logger).buildAndLoadString(new String(bundled(name), StandardCharsets.UTF_8));
    }

    private byte @NotNull [] bundled(@NotNull String name) throws IOException {
        try (InputStream stream = this.resources.apply(name)) {
            if (stream == null) {
                throw new IOException("No bundled " + name + " in the jar");
            }
            return stream.readAllBytes();
        }
    }

    static @NotNull YamlConfigurationLoader.Builder loader(@NotNull Logger logger) {
        return YamlConfigurationLoader.builder()
                // Otherwise reading a section also writes its defaults into the node.
                .defaultOptions(options -> options.shouldCopyDefaults(false).serializers(builder -> builder
                        .register(DeportationSettings.JoinLocation.class,
                                new DeportationSettings.JoinLocation.Serializer(logger))
                        .register(DeportationSettings.Restrictions.class,
                                new DeportationSettings.Restrictions.Serializer())));
    }

    @FunctionalInterface
    private interface LanguageReader {
        @NotNull ConfigurationNode read() throws IOException;
    }

    /** Everything one read produced, so it is published whole or not at all. */
    private record Snapshot(@NotNull DeportationSettings settings, @NotNull DatabaseSettings database,
                            @NotNull ConfigurationNode language) {
    }
}
