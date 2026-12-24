package com.minecraftcitiesnetwork.deportation.e2e;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import io.papermc.paper.command.brigadier.BasicCommand;
import io.papermc.paper.command.brigadier.CommandSourceStack;
import io.papermc.paper.plugin.lifecycle.event.types.LifecycleEvents;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import net.luckperms.api.LuckPerms;
import net.luckperms.api.model.user.User;
import net.luckperms.api.node.NodeType;
import net.luckperms.api.node.types.InheritanceNode;
import com.minecraftcitiesnetwork.deportation.api.ActionOperator;
import com.minecraftcitiesnetwork.deportation.api.ActionResult;
import com.minecraftcitiesnetwork.deportation.api.DeportationActions;
import com.minecraftcitiesnetwork.deportation.api.DeportationApi;
import com.minecraftcitiesnetwork.deportation.api.DeportationChange;
import com.minecraftcitiesnetwork.deportation.api.Release;
import com.minecraftcitiesnetwork.deportation.config.ConfigManager;
import com.minecraftcitiesnetwork.deportation.config.DeportationSettings;
import com.minecraftcitiesnetwork.deportation.data.DeportationRepository;
import com.minecraftcitiesnetwork.deportation.data.DeportedPlayer;
import com.minecraftcitiesnetwork.deportation.data.HistoryEventType;
import com.minecraftcitiesnetwork.deportation.data.maria.MariaDatabase;
import com.minecraftcitiesnetwork.deportation.api.event.PlayerDeportedEvent;
import com.minecraftcitiesnetwork.deportation.api.event.PlayerUndeportedEvent;
import org.bukkit.Art;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.WorldCreator;
import org.bukkit.WorldType;
import org.bukkit.block.BlockFace;
import org.bukkit.block.Sign;
import org.bukkit.block.sign.Side;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Entity;
import org.bukkit.entity.EntityType;
import org.bukkit.entity.Item;
import org.bukkit.entity.ItemFrame;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Mob;
import org.bukkit.entity.Painting;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerTeleportEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.BookMeta;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.java.JavaPlugin;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import space.arim.libertybans.api.LibertyBans;
import space.arim.libertybans.api.Operator;
import space.arim.libertybans.api.PlayerOperator;
import space.arim.libertybans.api.PlayerVictim;
import space.arim.libertybans.api.PunishmentType;
import space.arim.libertybans.api.punish.Punishment;
import space.arim.omnibus.OmnibusProvider;

import java.io.IOException;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;

/**
 * Test-only plugin for the live servers. {@code /probe} (console only) sets up what no player can and
 * reports server-side state, so a spec never has to trust the plugin's own account of what it did.
 * Every reply is one line starting {@code probe: }.
 */
public final class ProbePlugin extends JavaPlugin implements Listener {

    private static final long LOOKUP_SECONDS = 10;

    private final Map<UUID, JsonArray> events = new ConcurrentHashMap<>();
    /** The last action asked for each player. */
    private final Map<UUID, CompletableFuture<ActionResult>> answers = new ConcurrentHashMap<>();
    private @Nullable DeportationRepository elsewhere;

    @Override
    public void onEnable() {
        getServer().getPluginManager().registerEvents(this, this);
        // The bots join in a flat world, where slimes would hurt them before a test begins.
        getServer().getWorlds().forEach(world -> world.setSpawnFlags(false, false));
        // The group the shipped config names. A new server has only LuckPerms' default group.
        Bukkit.getServicesManager().load(LuckPerms.class).getGroupManager()
                .createAndLoadGroup(DeportationSettings.DEFAULT_GROUP).join();
        getLifecycleManager().registerEventHandler(LifecycleEvents.COMMANDS,
                event -> event.registrar().register("probe", "Deportation e2e probe", new ProbeCommand()));
    }

    @EventHandler
    public void onDeported(@NotNull PlayerDeportedEvent event) {
        JsonObject json = record(event.deportation().player(), "deported");
        json.addProperty("reason", event.deportation().reason());
        json.addProperty("update", event.updated());
    }

    @EventHandler
    public void onUndeported(@NotNull PlayerUndeportedEvent event) {
        UUID operator = event.operator();
        JsonObject json = record(event.previous().player(), "undeported");
        json.addProperty("manual", !event.expired());
        json.addProperty("operator", operator == null ? null : operator.toString());
    }

    private static @NotNull String api(@NotNull UUID player) {
        DeportationApi api = Bukkit.getServicesManager().load(DeportationApi.class);
        if (api == null) {
            return "none";
        }
        JsonObject json = new JsonObject();
        json.addProperty("deported", api.isDeported(player));
        api.deportation(player).ifPresent(deportation -> {
            json.addProperty("playerName", deportation.playerName());
            json.addProperty("reason", deportation.reason());
            json.addProperty("permanent", deportation.permanent());
            json.addProperty("releaseAt", String.valueOf(deportation.releaseAt()));
        });
        return json.toString();
    }

    private @NotNull JsonObject record(@NotNull UUID player, @NotNull String type) {
        JsonObject json = new JsonObject();
        json.addProperty("type", type);
        json.addProperty("mainThread", Bukkit.isPrimaryThread());
        this.events.computeIfAbsent(player, ignored -> new JsonArray()).add(json);
        return json;
    }

    @Override
    public void onDisable() {
        if (this.elsewhere != null) {
            this.elsewhere.close();
        }
    }

    /** The other server on this database: the plugin's own storage code, with connections of its own. */
    private @NotNull DeportationRepository elsewhere() throws IOException {
        if (this.elsewhere == null) {
            ConfigManager config = new ConfigManager(Bukkit.getPluginManager().getPlugin("Deportation"));
            config.load();
            this.elsewhere = new DeportationRepository(
                    new MariaDatabase(config.databaseSettings(), getLogger()), getLogger());
        }
        return this.elsewhere;
    }

    private final class ProbeCommand implements BasicCommand {

        @Override
        public void execute(@NotNull CommandSourceStack source, @NotNull String[] args) {
            CommandSender sender = source.getSender();
            if (sender instanceof Player) {
                sender.sendPlainMessage("probe: error console only");
                return;
            }
            try {
                sender.sendPlainMessage("probe: " + run(args));
            } catch (Exception ex) {
                sender.sendPlainMessage("probe: error " + ex);
            }
        }
    }

    private @NotNull String run(@NotNull String[] args) throws Exception {
        return switch (args[0]) {
            case "enabled" -> {
                Plugin plugin = Bukkit.getPluginManager().getPlugin(args[1]);
                yield String.valueOf(plugin != null && plugin.isEnabled());
            }
            // One player's only: a console reply is cut off at 4096 characters.
            case "events" -> {
                JsonArray seen = this.events.remove(UUID.fromString(args[1]));
                yield seen == null ? "[]" : seen.toString();
            }
            case "state" -> state(player(args[1])).toString();
            // What another plugin gets from the service, asked off the main thread, as it may be.
            case "api" -> CompletableFuture.supplyAsync(() -> api(UUID.fromString(args[1]))).join();
            // uuid, mute id, operator's uuid or "nobody"
            case "lift" -> {
                UUID uuid = UUID.fromString(args[1]);
                this.answers.put(uuid, actions().lift(uuid, Long.parseLong(args[2]), operator(args[3])));
                yield "ok";
            }
            // uuid, mute id, operator's uuid or "nobody", seconds from now or "permanent" or "same", and any new reason
            case "change" -> {
                UUID uuid = UUID.fromString(args[1]);
                Release release = switch (args[4]) {
                    case "same" -> null;
                    case "permanent" -> new Release(null);
                    default -> new Release(Instant.now().plusSeconds(Long.parseLong(args[4])));
                };
                String reason = args.length > 5 ? String.join(" ", List.of(args).subList(5, args.length)) : null;
                this.answers.put(uuid, actions().change(uuid, Long.parseLong(args[2]),
                        new DeportationChange(reason, release), operator(args[3])));
                yield "ok";
            }
            // The answer to the last of those two. Not waited for: the console is on the main thread.
            case "answer" -> {
                ActionResult result = this.answers.get(UUID.fromString(args[1])).getNow(null);
                yield result == null ? "pending" : (result.outcome() + " " + result.warnings());
            }
            // viewer, target
            case "sees" -> String.valueOf(player(args[1]).canSee(player(args[2])));
            case "perm" -> String.valueOf(player(args[1]).hasPermission(args[2]));
            case "groups" -> groups(UUID.fromString(args[1]));
            case "mutes" -> mutes(UUID.fromString(args[1]));
            case "undo" -> {
                await(await(libertyBans().getSelector().getActivePunishmentById(Long.parseLong(args[1]))
                        .toCompletableFuture()).orElseThrow().undoPunishment().toCompletableFuture());
                yield "ok";
            }
            // uuid, name, reason
            case "deport-elsewhere" -> {
                elsewhere().saveWithHistory(new DeportedPlayer(UUID.fromString(args[1]), args[2],
                        String.join(" ", List.of(args).subList(3, args.length)), null, null, Instant.now(),
                        DeportationSettings.DEFAULT_GROUP),
                        HistoryEventType.DEPORT, null);
                yield "ok";
            }
            // uuid, reason
            case "change-elsewhere" -> {
                String reason = String.join(" ", List.of(args).subList(2, args.length));
                yield String.valueOf(elsewhere().changeWithHistory(UUID.fromString(args[1]),
                        row -> new DeportedPlayer(row.uuid(), row.playerName(), reason, row.releaseAt(),
                                row.libertyBansPunishmentId(), row.createdAt(), row.group()), null) != null);
            }
            // uuid, and the operator's unless it is the console
            case "release-elsewhere" -> {
                DeportedPlayer row = elsewhere().find(UUID.fromString(args[1]));
                yield String.valueOf(row != null && elsewhere().deleteWithHistory(row, HistoryEventType.UNDEPORT,
                        args.length > 2 ? UUID.fromString(args[2]) : null));
            }
            case "missed-events" -> HandlerCoverage.missed().toString();
            case "world" -> {
                World world = new WorldCreator(args[1]).type(WorldType.FLAT).generateStructures(false).createWorld();
                world.setSpawnFlags(false, false);
                yield "ok";
            }
            case "tp" -> String.valueOf(player(args[1]).teleport(location(args, 2),
                    PlayerTeleportEvent.TeleportCause.PLUGIN));
            case "set" -> {
                location(args, 1).getBlock().setBlockData(Bukkit.createBlockData(args[5]));
                yield "ok";
            }
            case "block" -> location(args, 1).getBlock().getType().getKey().getKey();
            case "block-data" -> location(args, 1).getBlock().getBlockData().getAsString();
            case "sign" -> {
                Sign sign = (Sign) location(args, 1).getBlock().getState();
                JsonArray lines = new JsonArray();
                sign.getSide(Side.FRONT).lines().forEach(line ->
                        lines.add(PlainTextComponentSerializer.plainText().serialize(line)));
                yield lines.toString();
            }
            case "open-sign" -> {
                player(args[1]).openSign((Sign) location(args, 2).getBlock().getState(), Side.FRONT);
                yield "ok";
            }
            case "summon" -> {
                Location at = location(args, 1);
                EntityType type = EntityType.valueOf(args[5].toUpperCase(Locale.ROOT));
                // Near the ground Paper hangs a painting on nothing, and the server soon removes it.
                // The specs put its wall to the east.
                Entity entity = type != EntityType.PAINTING ? at.getWorld().spawnEntity(at, type)
                        : at.getWorld().spawn(at, Painting.class, painting -> {
                            painting.setFacingDirection(BlockFace.WEST, true);
                            painting.setArt(Art.KEBAB, true);
                        });
                if (entity instanceof Mob mob) {
                    mob.setAI(false);
                }
                entity.setGravity(false);
                JsonObject made = new JsonObject();
                made.addProperty("id", entity.getEntityId());
                made.addProperty("uuid", entity.getUniqueId().toString());
                yield made.toString();
            }
            case "equip" -> {
                LivingEntity entity = (LivingEntity) Bukkit.getEntity(UUID.fromString(args[1]));
                entity.getEquipment().setHelmet(Bukkit.getItemFactory().createItemStack(args[2]));
                yield "ok";
            }
            case "frame" -> {
                ItemFrame frame = (ItemFrame) Bukkit.getEntity(UUID.fromString(args[1]));
                frame.setItem(Bukkit.getItemFactory().createItemStack(args[2]));
                yield "ok";
            }
            case "entity" -> entity(Bukkit.getEntity(UUID.fromString(args[1]))).toString();
            case "drop" -> {
                Location at = location(args, 1);
                at.getWorld().dropItem(at, Bukkit.getItemFactory().createItemStack(args[5])).setPickupDelay(0);
                yield "ok";
            }
            case "drops" -> {
                Location at = location(args, 1);
                JsonArray found = new JsonArray();
                at.getWorld().getNearbyEntitiesByType(Item.class, at, 6).forEach(item ->
                        found.add(item.getItemStack().getType().getKey().getKey()));
                yield found.toString();
            }
            case "damage" -> {
                Player player = player(args[1]);
                // A player who has just joined cannot be hurt for three seconds.
                player.setNoDamageTicks(0);
                player.damage(Double.parseDouble(args[2]));
                yield "ok";
            }
            case "address" -> player(args[1]).getAddress().getAddress().getHostAddress();
            default -> throw new IllegalArgumentException("unknown subcommand " + args[0]);
        };
    }

    private static @NotNull DeportationActions actions() {
        return Bukkit.getServicesManager().load(DeportationActions.class);
    }

    private static @NotNull ActionOperator operator(@NotNull String uuid) {
        return new ActionOperator("Forum Mod", uuid.equals("nobody") ? null : UUID.fromString(uuid));
    }

    private static @NotNull Player player(@NotNull String name) {
        Player player = Bukkit.getPlayerExact(name);
        if (player == null) {
            throw new IllegalArgumentException(name + " is not online");
        }
        return player;
    }

    /** Reads {@code <world> <x> <y> <z>} starting at {@code from}. */
    private static @NotNull Location location(@NotNull String[] args, int from) {
        World world = Bukkit.getWorld(args[from]);
        if (world == null) {
            throw new IllegalArgumentException("world " + args[from] + " is not loaded");
        }
        return new Location(world, Double.parseDouble(args[from + 1]), Double.parseDouble(args[from + 2]),
                Double.parseDouble(args[from + 3]));
    }

    private static <T> @NotNull T await(@NotNull CompletableFuture<T> future) throws Exception {
        return future.get(LOOKUP_SECONDS, TimeUnit.SECONDS);
    }

    private static @NotNull LibertyBans libertyBans() {
        return OmnibusProvider.getOmnibus().getRegistry().getProvider(LibertyBans.class).orElseThrow();
    }

    private @NotNull String groups(@NotNull UUID uuid) throws Exception {
        LuckPerms luckPerms = Bukkit.getServicesManager().load(LuckPerms.class);
        User user = await(luckPerms.getUserManager().loadUser(uuid));
        Set<String> names = new TreeSet<>();
        for (InheritanceNode node : user.getNodes(NodeType.INHERITANCE)) {
            names.add(node.getGroupName());
        }
        JsonArray json = new JsonArray();
        names.forEach(json::add);
        return json.toString();
    }

    /** Every mute LibertyBans has ever recorded for the player, active or not, oldest first. */
    private static @NotNull String mutes(@NotNull UUID uuid) throws Exception {
        LibertyBans api = libertyBans();
        JsonArray json = new JsonArray();
        List<Punishment> all = await(api.getSelector().selectionBuilder().victim(PlayerVictim.of(uuid))
                .type(PunishmentType.MUTE).selectActiveOnly(false).build().getAllSpecificPunishments()
                .toCompletableFuture());
        for (Punishment mute : all.reversed()) {
            JsonObject entry = new JsonObject();
            Operator operator = mute.getOperator();
            entry.addProperty("id", mute.getIdentifier());
            entry.addProperty("reason", mute.getReason());
            entry.addProperty("operator", operator instanceof PlayerOperator player
                    ? player.getUUID().toString() : "console");
            entry.addProperty("permanent", mute.isPermanent());
            entry.addProperty("endsAt", mute.isPermanent() ? null : mute.getEndDate().toEpochMilli());
            entry.addProperty("active", await(api.getSelector().getActivePunishmentById(mute.getIdentifier())
                    .toCompletableFuture()).isPresent());
            json.add(entry);
        }
        return json.toString();
    }

    private static @NotNull JsonObject state(@NotNull Player player) {
        JsonObject json = new JsonObject();
        Location location = player.getLocation();
        json.addProperty("uuid", player.getUniqueId().toString());
        json.addProperty("world", location.getWorld().getName());
        json.addProperty("x", location.getX());
        json.addProperty("y", location.getY());
        json.addProperty("z", location.getZ());
        json.addProperty("yaw", location.getYaw());
        json.addProperty("pitch", location.getPitch());
        json.addProperty("health", player.getHealth());
        json.addProperty("openInventory", player.getOpenInventory().getType().name());
        json.addProperty("vehicle", player.getVehicle() == null ? null : player.getVehicle().getType().name());
        JsonArray items = new JsonArray();
        for (ItemStack stack : player.getInventory().getContents()) {
            items.add(item(stack));
        }
        json.add("items", items);
        json.addProperty("cursor", item(player.getItemOnCursor()));
        if (player.getInventory().getItemInMainHand().getItemMeta() instanceof BookMeta book) {
            json.addProperty("book", book.pages().stream()
                    .map(page -> PlainTextComponentSerializer.plainText().serialize(page)).toList().toString());
        }
        return json;
    }

    private static @Nullable String item(@Nullable ItemStack stack) {
        return stack == null || stack.isEmpty() ? null : stack.getType().getKey().getKey() + ' ' + stack.getAmount();
    }

    private static @NotNull JsonObject entity(@Nullable Entity entity) {
        JsonObject json = new JsonObject();
        json.addProperty("alive", entity != null && !entity.isDead());
        if (entity instanceof LivingEntity living) {
            json.addProperty("health", living.getHealth());
            json.addProperty("helmet", living.getEquipment() == null
                    ? null : item(living.getEquipment().getHelmet()));
        }
        if (entity instanceof ItemFrame frame) {
            json.addProperty("rotation", frame.getRotation().name());
        }
        return json;
    }
}
