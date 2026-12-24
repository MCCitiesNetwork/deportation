package com.minecraftcitiesnetwork.deportation;

import net.kyori.adventure.util.Ticks;
import com.minecraftcitiesnetwork.deportation.api.DeportationActions;
import com.minecraftcitiesnetwork.deportation.api.DeportationApi;
import com.minecraftcitiesnetwork.deportation.check.CheckDeportCommand;
import com.minecraftcitiesnetwork.deportation.command.CommandFailures;
import com.minecraftcitiesnetwork.deportation.command.PlayerTargets;
import com.minecraftcitiesnetwork.deportation.concurrent.ExecutorState;
import com.minecraftcitiesnetwork.deportation.concurrent.NonOverlappingTask;
import com.minecraftcitiesnetwork.deportation.config.ConfigManager;
import com.minecraftcitiesnetwork.deportation.config.ReloadCommand;
import com.minecraftcitiesnetwork.deportation.data.DeportationRepository;
import com.minecraftcitiesnetwork.deportation.data.maria.MariaDatabase;
import com.minecraftcitiesnetwork.deportation.deport.BukkitServerActions;
import com.minecraftcitiesnetwork.deportation.deport.DatabaseSync;
import com.minecraftcitiesnetwork.deportation.deport.DeportCommand;
import com.minecraftcitiesnetwork.deportation.deport.DeportationService;
import com.minecraftcitiesnetwork.deportation.deport.PublishedActions;
import com.minecraftcitiesnetwork.deportation.deport.PublishedDeportations;
import com.minecraftcitiesnetwork.deportation.deport.UnDeportCommand;
import com.minecraftcitiesnetwork.deportation.libertybans.LibertyBansIntegration;
import com.minecraftcitiesnetwork.deportation.luckperms.LuckPermsIntegration;
import com.minecraftcitiesnetwork.deportation.luckperms.RetryingGroups;
import com.minecraftcitiesnetwork.deportation.notice.ActionBarTask;
import com.minecraftcitiesnetwork.deportation.notice.DeportationNotificationListener;
import com.minecraftcitiesnetwork.deportation.notice.ReminderTask;
import com.minecraftcitiesnetwork.deportation.restriction.DenialCooldown;
import com.minecraftcitiesnetwork.deportation.restriction.RestrictionListener;
import com.minecraftcitiesnetwork.deportation.visibility.DeportedJoinListener;
import com.minecraftcitiesnetwork.deportation.visibility.VisibilityListener;
import org.bukkit.entity.Player;
import org.bukkit.event.Listener;
import org.bukkit.plugin.ServicePriority;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitScheduler;
import org.incendo.cloud.paper.PaperCommandManager;
import org.incendo.cloud.paper.util.sender.Source;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.io.IOException;
import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.logging.Level;

public final class DeportationPlugin extends JavaPlugin {

    /** How long the server may wait for a deportation in progress when it stops. */
    private static final Duration CHANGE_TIMEOUT = Duration.ofSeconds(15);

    /** How often to look for deportations that have ended, and for what other servers did. */
    private static final int CHECK_INTERVAL_TICKS = 5 * Ticks.TICKS_PER_SECOND;

    private final PaperCommandManager.Bootstrapped<Source> commandManager;

    private @Nullable DeportationRepository repository;
    private @Nullable ExecutorState executors;
    private @Nullable DeportationService service;

    public DeportationPlugin(@NotNull PaperCommandManager.Bootstrapped<Source> commandManager) {
        this.commandManager = Objects.requireNonNull(commandManager, "commandManager");
    }

    @Override
    public void onEnable() {
        this.commandManager.onEnable();

        ConfigManager config = new ConfigManager(this);
        LibertyBansIntegration libertyBans;
        try {
            config.load();
            libertyBans = LibertyBansIntegration.connect(getLogger());
            RetryingGroups groups = new RetryingGroups(LuckPermsIntegration.connect(getLogger()),
                    CompletableFuture.delayedExecutor(1, TimeUnit.SECONDS));
            this.repository = new DeportationRepository(
                    new MariaDatabase(config.databaseSettings(), getLogger()), getLogger());
            this.repository.initialize();
            this.executors = ExecutorState.create(this);
            this.service = new DeportationService(this.repository, this.executors.dbExec(),
                    this.executors.mainThreadExec(), config::settings, libertyBans, groups,
                    new BukkitServerActions(getServer()), getLogger());
            // Blocking on purpose: nobody is restricted until this has finished, and players can join as soon
            // as this method returns.
            getLogger().info("Loaded " + this.service.loadCache() + " deported player(s).");
        } catch (IOException ex) {
            disable("the configuration could not be loaded", ex);
            return;
        } catch (IntegrationUnavailableException ex) {
            disable("a required integration is unavailable", ex);
            return;
        } catch (SQLException ex) {
            disable("the database could not be prepared", ex);
            return;
        }

        DatabaseSync sync = new DatabaseSync(this.service::syncAll, this.service::refresh, getLogger());
        registerListeners(this.service, config, sync);
        startTasks(this.service, config, sync);
        registerCommands(this.service, config, libertyBans, this.executors);
        // Paper takes them away again when the plugin is disabled.
        getServer().getServicesManager().register(DeportationApi.class,
                new PublishedDeportations(this.service::get, Instant::now), this, ServicePriority.Normal);
        getServer().getServicesManager().register(DeportationActions.class,
                new PublishedActions(this.service, getLogger()), this, ServicePriority.Normal);
    }

    private void disable(@NotNull String reason, @NotNull Exception ex) {
        getLogger().log(Level.SEVERE, "Disabling Deportation: " + reason + '.', ex);
        getServer().getPluginManager().disablePlugin(this);
    }

    @Override
    public void onDisable() {
        // Each of these needs the next: changes need the threads, and the threads the connections.
        if (this.service != null) {
            this.service.stop(CHANGE_TIMEOUT);
        }
        if (this.executors != null) {
            this.executors.shutdown(getLogger());
        }
        if (this.repository != null) {
            this.repository.close();
        }
    }

    private void registerListeners(@NotNull DeportationService service, @NotNull ConfigManager config,
                                   @NotNull DatabaseSync sync) {
        for (Listener listener : List.of(
                new RestrictionListener(config::settings, config.messages(), service::isDeported,
                        new DenialCooldown(System::nanoTime)),
                sync,
                new VisibilityListener(this),
                new DeportedJoinListener(this, config::settings, service, getLogger()),
                new DeportationNotificationListener(config.messages(), getServer()::getPlayer))) {
            getServer().getPluginManager().registerEvents(listener, this);
        }
    }

    private void startTasks(@NotNull DeportationService service, @NotNull ConfigManager config,
                            @NotNull DatabaseSync sync) {
        BukkitScheduler scheduler = getServer().getScheduler();
        // Two tasks, so that a release waiting for LibertyBans or LuckPerms does not hold up the other check.
        scheduler.runTaskTimerAsynchronously(this,
                new NonOverlappingTask(() -> sync.whileReachable(service::releaseExpired)),
                CHECK_INTERVAL_TICKS, CHECK_INTERVAL_TICKS);
        scheduler.runTaskTimerAsynchronously(this, new NonOverlappingTask(sync::run),
                CHECK_INTERVAL_TICKS, CHECK_INTERVAL_TICKS);
        scheduler.runTaskTimer(this, new ActionBarTask(getServer(), service, config.messages()),
                Ticks.TICKS_PER_SECOND, Ticks.TICKS_PER_SECOND);
        scheduler.runTaskTimer(this, new ReminderTask(() -> config.settings().reminderTicks(),
                () -> onlineDeported(service), config.messages()), 1, 1);
    }

    private @NotNull List<? extends Player> onlineDeported(@NotNull DeportationService service) {
        return getServer().getOnlinePlayers().stream()
                .filter(player -> service.isDeported(player.getUniqueId()))
                .toList();
    }

    private void registerCommands(@NotNull DeportationService service, @NotNull ConfigManager config,
                                  @NotNull LibertyBansIntegration libertyBans, @NotNull ExecutorState executorState) {
        PlayerTargets targets = PlayerTargets.of(this, executorState.mainThreadExec(), config.messages());
        CommandFailures.registerNoPermission(this.commandManager, config.messages());
        new DeportCommand(service, targets, config.messages()).register(this.commandManager);
        new UnDeportCommand(service, targets, config.messages()).register(this.commandManager);
        new CheckDeportCommand(service, libertyBans, targets, config.messages()).register(this.commandManager);
        new ReloadCommand(config, executorState.dbExec(), executorState.mainThreadExec(), getLogger())
                .register(this.commandManager);
    }
}
