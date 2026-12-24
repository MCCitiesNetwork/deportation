# Deportation Plugin

A modern deportation plugin for Minecraft servers with LibertyBans integration.

## Features

- **Modern Architecture**: Built with Cloud command framework and modern Java practices
- **LibertyBans Integration**: Seamlessly integrates with LibertyBans for punishment management
- **Flexible Configuration**: Highly configurable with YAML configuration
- **Time-based Deportations**: Support for temporary and permanent deportations
- **Player Restrictions**: Comprehensive restrictions for deported players
- **Auto-expiration**: A deportation ends by itself within five seconds of its time
- **Reminder System**: Configurable reminder messages for deported players
- **Database Support**: MariaDB, with connection pooling

## Commands

- `/deport <player> --reason <reason> [--time <time>]` - Deport a player. `--reason` is
  required; omitting `--time` makes the deportation permanent.
- `/undeport <player>` - Remove deportation from a player. Tells you if the LibertyBans mute or the
  LuckPerms group could not be removed with it.
- `/checkdeport <player>` - Show a player's deportation (reason, time left, mute number), their
  recent history and any linked accounts that are deported. Aliases: `/deportcheck`, `/deportstatus`
- `/deportation reload` - Apply changes to `config.yml` and `language.yml`. If either file is
  invalid, neither is applied. The `database` section still needs a restart.

## Permissions

- `deportation.deport` - Allows deporting players
- `deportation.undeport` - Allows undeporting players
- `deportation.check` - Allows checking a player's deportation status
- `deportation.reload` - Allows `/deportation reload`
- `deportation.admin` - Full access to deportation features (grants the four above)

All of them default to server operators.

## Configuration

`config.yml` holds behaviour, `language.yml` holds every user-facing string (MiniMessage format).

The plugin creates both files on first start and never writes to them again, so your wording and
comments stay as you left them. When an update adds an option, the plugin uses its default, logs a
warning naming the missing key, and describes it in `plugins/Deportation/defaults/`. That folder is
rewritten on every start and reload, and never read; compare your file with it and copy what you need.

If `config.yml` is not valid YAML, or a value has the wrong type, the plugin logs the error and disables
itself at startup, so nobody is restricted until you correct the file and restart. A `language.yml` that is
not valid YAML does not stop it: the shipped texts are used.

- **`reminder-ticks`** — interval for the appeal reminder. Non-positive values are clamped to the
  default rather than rejected. (Renamed from the nested `reminder.ticks`; the old name still works,
  with a warning asking you to rename it.)
- **`deport-join-location`** — optional location deported players are sent to on join, applied with
  Paper's `teleportAsync`.
- **`deportation-group`** — LuckPerms group added for the duration of a deportation. The plugin records
  which group it used, so changing this setting still takes each player out of the group they were put in.
- **`allowed-commands`** — commands a deported player may still run. Matching is exact on the first
  token, after stripping any `namespace:` prefix; everything else is denied.
- **`deport-commands` / `undeport-commands`** — console commands run on each transition. `deport-commands`
  also run when a deportation's reason or time is changed, and `undeport-commands` when it expires. A command with
  `%player%` is skipped, with a warning, for a deportation from before 2.0 that has no name stored.
- **`restrictions`** — individual toggles for each restriction (see below).
- **`database`** — MariaDB connection (renamed from `mysql`; the old section still works,
  with a warning asking you to rename it). The default `?sslMode=trust` encrypts but does **not** verify the
  server certificate; the file documents `sslMode=verify-full` plus a truststore as the hardened
  alternative.

### Several servers

Servers can share one Deportation database. A deportation, change or release made on one applies on the
others within five seconds, and is checked before a player joins. Only the server where it was made runs
`deport-commands` or `undeport-commands`. Share the LibertyBans and LuckPerms databases too, so that the
mute and the group follow the player. Staff can only deport a player who has joined the server they are
using.

### Restrictions

Every restriction is individually toggleable under `restrictions:` and all default to `true`:
`damage-immunity`, `block-break`, `block-place`, `interact`, `inventory`, `item-pickup`,
`item-drop`, `chat`, `commands`, `sign-editing`, `book-editing`.

`damage-immunity` makes deported players invulnerable to all damage including void, drowning and
fall. It defaults to `true` only because that was the previous hard-coded behaviour — combined with
the invisibility feature it makes a deported player effectively unkillable, so it is worth a
deliberate decision.

## For other plugins

Deportation publishes an API: `com.minecraftcitiesnetwork:deportation-api`, from
`https://maven.minecraftcitiesnetwork.com/releases/` (snapshots from `/snapshots/`). Compile against it only;
Deportation provides it at runtime.

```kotlin
repositories {
    maven("https://maven.minecraftcitiesnetwork.com/releases/")
}

dependencies {
    compileOnly("com.minecraftcitiesnetwork:deportation-api:2.3.0")
}
```

List Deportation as a dependency in your `paper-plugin.yml`, loaded before your plugin, then look the service up:

```java
DeportationApi deportations = Bukkit.getServicesManager().load(DeportationApi.class);
boolean deported = deportations.isDeported(player.getUniqueId());
Optional<Deportation> deportation = deportations.deportation(player.getUniqueId());
```

Both methods answer from memory, so call them from any thread. A deportation whose time has passed no longer
counts. Listen to `PlayerDeportedEvent` (a player was deported, or their deportation changed) and
`PlayerUndeportedEvent` (it ended, by staff or because its time ran out). Every server sharing the database fires
them, on the main thread. The Javadoc of each type says exactly when.

### Lifting and changing a deportation

`DeportationActions` is a second service. It names the LibertyBans mute that records the deportation, so an action
meant for an older one changes nothing:

```java
DeportationActions actions = Bukkit.getServicesManager().load(DeportationActions.class);
ActionOperator operator = new ActionOperator("Forum name", minecraftIdOrNull);

actions.change(player, muteId, new DeportationChange("new reason", new Release(endsAt)), operator)
        .thenAcceptAsync(result -> report(result.outcome(), result.warnings()), yourExecutor);
actions.lift(player, muteId, operator);
```

In a `DeportationChange`, `null` keeps the reason or the end as it is, and `new Release(null)` makes it permanent. A
reason has at most `DeportationActions.MAX_REASON_LENGTH` characters. Call both methods from any thread, and never wait
for the answer on the main thread. No answer, which can happen while the server stops, means that the result is not
known. The Javadoc lists every outcome.

Everything outside `com.minecraftcitiesnetwork.deportation.api` is internal and changes without notice.

## Upgrading to 2.3.0

- **Add `/link` to `allowed-commands`** if deported players should be able to link their account, for example to appeal
  on a forum. New installs have it. The plugin never changes your own list.
- **`allowed-commands: []` now means no commands at all.** Until now the plugin used its default list instead. If you
  wrote an empty list and rely on `/history` or `/register`, add them.
- **A player whose deportation is changed gets a new message,** `deportation-changed-notification`, instead of being
  told again that they were deported. Copy it from `defaults/language.yml` to reword it.
- **Players with a long reason no longer stay muted after their release.** The mute now shows at most 173 characters of
  the reason, and `/checkdeport` still shows all of it. A server that still runs 2.2 on the same database keeps the old
  behaviour, so update all of them. They can run side by side meanwhile: the database does not change.

## Upgrading to 2.2.0

**For plugins that use Deportation's classes:** use the API above. The events moved to
`com.minecraftcitiesnetwork.deportation.api.event`, carry a `Deportation` instead of the plugin's own record, and
use plain accessors: `deportation()`, `updated()`, `previous()`, `expired()` and `operator()`. Nothing else
changes for server owners.

## Upgrading to 2.1.0

Fixes to check against your own server:

- **`/deport <player> --reason <reason> --time <time>` ignored the time** when the flags came in that
  order, and made the deportation permanent. Deportations made that way on 2.0.0 are still permanent:
  review them with `/checkdeport`, and run `/deport` again with `--time` to correct them.
- **Deported players could still swap armour-stand equipment and break paintings and item frames**,
  and clicks made with the off hand were not restricted. The existing toggles, such as `interact`, now cover them.
- **On servers sharing one database, a deportation only applied on the server that made it** until the
  others restarted. The player kept the LibertyBans mute everywhere but could still drop items and
  interact. Every server now notices within five seconds, and before a player joins. Update all of them.
- **History times in `/checkdeport` were wrong** when the game server and the database were in
  different time zones. Existing entries now show correctly; the stored times were always right.
- **A deportation extended on one server just as it expired could be lost**, because the other server
  deleted it.
- **A database that froze without closing its connections blocked the plugin** until the operating system
  gave up. The plugin now gives up on a statement after 10 seconds.
- **Changing `deportation-group` left deported players in the old group** when they were released. The
  group is now recorded with each deportation.

Changed behaviour:

- **A mistake in `config.yml` now stops the plugin from starting.** It used to run on default settings,
  usually with the wrong database. Check your log after the update.
- **A deportation ends within five seconds of its time**, instead of up to a minute later.

On first start, migration V5 adds the column `deportation_group` to `deported_players`. After that,
version 2.0.0 refuses to start on that database, so **update every server that shares it at the same
time**. Back up the database first, in case you need to go back.

**For plugins that listen to Deportation's events:** the package is now `com.minecraftcitiesnetwork.deportation`
instead of `net.minecraftcitiesnetwork.deportation`, so `PlayerDeportedEvent` and `PlayerUndeportedEvent` are in
`com.minecraftcitiesnetwork.deportation.event`. Update the imports and rebuild those plugins.

New: `/deportation reload` and its permission `deportation.reload`. New text keys in `language.yml`
are used from their defaults until you copy them in.

## Upgrading to 2.0.0

**Back up your database first.** On first start the plugin creates a `deportation_schema_version`
table and applies four migrations. V1/V2 add `player_name` and convert legacy `-1` and `0` sentinels
in `time_to_release` / `libertybans_punishment_id` to `NULL` (`NULL` now means "permanent" and "no
punishment"). V3 drops the `online` column. V4 creates `deportation_history`. Existing tables are
migrated in place, not recreated, and every migration is written to be safely re-runnable. The tests
run them against MariaDB 11.7, including from the tables 1.x created. Other versions are not tested,
so try them on a copy of your production table first.

**The database driver changed from MySQL Connector/J to MariaDB Connector/J.** Your `mysql:` section
keeps working, and its connection arguments are translated each time the plugin starts: the old
`useSSL=true` is **not** a valid MariaDB option — it resolves to `sslMode=VERIFY_FULL`, which would
refuse to connect without a CA truststore — so it becomes `sslMode=trust`, preserving the previous
encrypted-but-unverified behaviour. `characterEncoding` is dropped because MariaDB Connector/J 3.x
ignores it and negotiates `utf8mb4` unconditionally.

**Deportation history is now recorded and never pruned.** Every deport, amendment, undeport and
expiry is written to `deportation_history` with the acting operator, in the same transaction as the
state change, so the audit row and the state can never diverge. Previously an undeport simply deleted
the row and left no trace. Because nothing prunes it, the table grows with staff activity
indefinitely — intentional, but worth knowing.

Behaviour changes to be aware of:

- **New default-on restrictions.** `sign-editing`, `book-editing` and `item-drop` did not exist
  before and are now enabled by default, closing channels a muted player could otherwise use to
  keep talking. Set them to `false` under `restrictions:` to restore the old behaviour.
- **`inventory` now also covers inventory clicks**, not just opening containers. A deported player
  previously could still craft and rearrange their gear; they now cannot move items at all.
- **`item-pickup` and `chat` now send their denial messages.** Both previously cancelled silently.
- **Deportation mutes now carry the correct duration.** Every mute was previously created without a
  duration, which LibertyBans treats as permanent, so a temporary deportation produced a permanent
  mute that only ended because undeport explicitly cleared it.
- **Deportations are attributed to the acting staff member** in LibertyBans instead of Console.
- **Deporting a player ends any pre-existing LibertyBans mute.** LibertyBans permits only one active
  mute per player, so an existing staff mute is undone (it stays in `/history`, but stops being
  enforced) before the deportation mute is created. **It is not restored on undeport** — a
  moderator's 30-day mute can therefore end up shortened to the length of a deportation. The ended
  punishment ids are logged at `WARNING` and reported to the acting staff member so the action is
  never silent.
- **`mysql.close` has been removed** — it was never read. Connection lifecycle is now handled by
  MyBatis' pooled data source.
- **The `deportation.admin` permission now works**, granting the command permissions as
  children.

## Dependencies

- **Paper**: 1.21.8 (Java 21)
- **LibertyBans**: punishment management (required). The live-server tests use 1.1.4 and 1.2.0-M1.
- **LuckPerms**: deportation group management (required)
- **MariaDB**: data persistence, via MyBatis and MariaDB Connector/J

Bundled and relocated into the jar: Cloud (commands), MyBatis, MariaDB Connector/J, Configurate.
Adventure/MiniMessage is deliberately **not** bundled — Paper supplies it.

## Building

```bash
./gradlew build
```

The build needs Java 21 and a running Docker, because the database tests start a real MariaDB. The
built JAR is written to `build/libs/` as `Deportation-<version>.jar`, and the API to `api/build/libs/`.

### Releasing

1. Set `version` in `gradle.properties` to the release (`2.2.0`), merge that, and wait for the build.
2. Publish a GitHub release tagged with the bare version (`2.2.0`). Publishing it starts **Deploy Maven**, which
   checks that the tag matches `gradle.properties`, publishes the API to `/releases` and attaches
   `Deportation-<version>.jar` to the release.
3. Set the next snapshot (`2.2.1-SNAPSHOT`).

A manual run of Deploy Maven publishes the current snapshot to `/snapshots`.

### Live-server tests

The `e2e` project starts real Paper servers (1.21.8 and 26.3) with LibertyBans, LuckPerms and
MariaDB, and plays through the plugin with bots. It needs Docker, Node.js 22 or newer and Java 25,
and is not part of `build`.

```bash
./gradlew :e2e:plugwrightTest -PacceptMinecraftEula=true        # both servers at once, about 4 minutes
./gradlew :e2e:plugwrightTestMc1218 -PacceptMinecraftEula=true  # 1.21.8 only
./gradlew :e2e:plugwrightTestMc263 -PacceptMinecraftEula=true   # 26.3 only
```

`-PacceptMinecraftEula=true` records that **you** accept the
[Minecraft EULA](https://aka.ms/MinecraftEULA) for these servers. Add `-PtestFiles=restrictions` or
`-PtestNames=armour` to run some of the tests. When one fails, read
`e2e/build/reports/plugwright/` and
`e2e/src/test/e2e/generated/<server>/run/logs/latest.log`.

## Installation

1. Place the JAR file in your server's `plugins` folder
2. Install LibertyBans and LuckPerms
3. Start the server once, then set the `database` section of `plugins/Deportation/config.yml`
4. Restart your server

## Author

MinecraftCitiesNetwork (com.minecraftcitiesnetwork)

## Version

The current version is in `gradle.properties`.
