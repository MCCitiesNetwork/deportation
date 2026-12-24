# Deportation actions for other plugins

**Status:** approved by the owner on 2026-12-24.
**Release:** 2.3.0, before CraftLink 0.3.0, which compiles against its API.

## Goal

Another plugin can lift a deportation, or change its reason or end. CraftLink needs this so that staff can act from
the forum. When this release is done:

- A second service, `DeportationActions`, sits beside the unchanged `DeportationApi`.
- An action names the LibertyBans mute it was meant for, so an old forum page cannot touch a newer deportation.
- A player whose deportation is changed is told that it changed, not that they "have been deported" again.
- A long reason no longer leaves a released player muted.
- `/link` is in the default `allowed-commands`, so deported players can link their account and appeal.

The facts about LibertyBans below were read in its source at tag 1.2.0-M1. None of it has been tried on a server.

## API

In `com.minecraftcitiesnetwork.deportation.api`:

```java
public interface DeportationActions {
    int MAX_REASON_LENGTH = 173;
    CompletableFuture<ActionResult> lift(UUID player, long muteId, ActionOperator operator);
    CompletableFuture<ActionResult> change(UUID player, long muteId, DeportationChange change, ActionOperator operator);
}
public record DeportationChange(@Nullable String reason, @Nullable Release release) {}
public record Release(@Nullable Instant at) {}
public record ActionOperator(String name, @Nullable UUID minecraftId) {}
public record ActionResult(Outcome outcome, Set<Warning> warnings) {}
```

`Outcome` and `Warning` are enums nested in `ActionResult`. In a `DeportationChange`, null leaves that field as it
is. A `Release` whose `at` is null means permanent.

| Outcome | Meaning |
|---|---|
| `DONE` | It is as asked, including when it already was |
| `NOT_DEPORTED` | There is no deportation. For a change, also one whose time has passed but is not released yet |
| `OTHER_DEPORTATION` | The current deportation has another mute ID. Nothing changed |
| `MUTE_UNKNOWN` | There is a deportation, but no mute ID is stored for it, so it may or may not be the one meant. Nothing changed |
| `MUTE_NOT_ACTIVE` | Change only: the mute was ended outside Deportation. Nothing changed |
| `RELEASE_PASSED` | Change only: the new end is not in the future. Nothing changed |
| `FAILED` | Not done, or not confirmed, such as a connection lost during the commit. The caller reads the state again |

| Warning, with `DONE` | Meaning |
|---|---|
| `MUTE_NOT_ENDED` | Lift: the mute may still be in force |
| `GROUP_NOT_REMOVED` | Lift: LuckPerms did not take the player out of the group |
| `MUTE_NOT_UPDATED` | Change: the mute may still show the old reason or end. Repeating the change repairs it while the mute is active, and answers `MUTE_NOT_ACTIVE` otherwise |

These throw `IllegalArgumentException` at the call: a reason that is blank, too long or has a line break of any kind, and a change
with neither field. The records check what they can themselves.

The Javadoc promises:

- **Threads.** Call from any thread; it never blocks. The future completes on no particular thread, and never needs
  the main thread. Do not wait for it on the main thread.
- **Order.** The future completes once the row, the mute and the group are dealt with. `undeport-commands` and the
  event follow on the main thread, so the event can fire after the future completes.
- **This server's copy.** When a future completes with `DONE`, `DeportationApi` on the same server already shows the
  result: gone after a lift, the new values after a change, with the end cut to milliseconds. Only something that
  happened since can make it differ, such as a newer change or the end passing. Other servers follow within about five
  seconds.
- **Time.** An action waits behind the player's other changes, and may retry LuckPerms after a second. A caller that
  stops waiting does not cancel it.
- **Shutdown.** Deportation waits up to 15 seconds for work that has started, and those futures complete normally. A
  later call answers `FAILED` or not at all, and work cut off after 15 seconds may never answer. No answer means "not
  known", never "not done".
- **Growth.** A minor version may add an outcome or a warning, so callers need a default branch.

## Behaviour

### Lift

It does what `/undeport` does: delete the row with an `UNDEPORT` history entry, leave the group, end the mute, run
`undeport-commands` and fire `PlayerUndeportedEvent`. It works when the mute is already gone. The delete also matches
the mute ID, because a turn orders only this server's work, and another server can replace the deportation between the
read and the delete. The row is locked, checked and deleted in one transaction, and the history, the event and the
group follow that row rather than the one read before. `/undeport` still ends whatever is there.

### Change

1. Read the row in the player's turn, and stop with the outcome above if it does not fit.
2. Check that the mute is active. If LibertyBans cannot answer, the outcome is `FAILED` and nothing changed.
3. In one transaction, lock the row (`SELECT ... FOR UPDATE`), check it again, write the new values and add an `AMEND`
   history entry. The field that was not named comes from the locked row.
4. Edit the mute to match the row.
5. On the main thread, fire `PlayerDeportedEvent` with `updated() == true`.

A change that alters nothing writes no row or history and fires no event of its own, but still repairs the mute. A
change never creates a deportation or a mute, never touches the group, and does not run `deport-commands`.

**Why the row comes first:** if the row cannot be written, the mute is untouched. The other order, which `/deport` uses,
could leave a changed mute with nothing behind it.

**Why a missing mute is refused:** creating one ends every other active mute of the player, and gives the deportation a
new ID that the caller does not know.

### Operator

The Minecraft UUID goes into the history and the event. Without one, both hold null, which history shows as the console.
The name goes only to the server log, without line breaks. The Javadoc of `PlayerUndeportedEvent.operator()` is widened
to say that null can also be somebody without a known Minecraft account.

### What the player is told

`DeportationNotificationListener` sends a new message when `updated()` is true:

```yaml
deportation-changed-notification: "<yellow>Your deportation was changed. Reason: <reason>. Time remaining: <time>"
```

This covers forum changes and `/deport` run again, on every 2.3.0 server. A `language.yml` without the key uses the
shipped text. LibertyBans also shows an online player its own mute message after an edit; Deportation cannot prevent it.

### Long reasons

A LibertyBans reason holds 256 characters. Deportation adds up to 47 around the staff's reason, and 36 more on
release. Today, when that last edit fails, the undo is skipped. Two changes, for `/deport` as well:

- **Shortening.** A staff reason over 173 characters becomes, in the mute's text, its first 172 followed by `…`
  (U+2026), or its first 171 where 172 would split a character. Lengths are Java `String` lengths. Only the staff's
  reason is cut, never `Deportation: `, `(Expiry: ...)` or ` - Completed ...`. The place does not depend on the end date,
  so changing the end or releasing the player does not move it. Deportation's own row keeps the whole reason.
- **Release.** If ` - Completed ...` does not fit, as on a mute written by 2.2.2 or reworded by staff, the text is left as
  it is. If the edit fails for any other reason, the mute is undone all the same.

The Javadoc of `MAX_REASON_LENGTH` states the shortening rule, because CraftLink reads the mute's text when a deportation
is over and has to recognise a shortened copy of a reason.

`MAX_REASON_LENGTH` is 256 - 47 - 36, so a reason given through the API is never shortened. It is kept although the text
is shortened, because a 2.2.2 server on the same database may be the one that does the release.

### Default commands

An owner's `allowed-commands: []` used to be filled with the default list, which would have let `/link` through. An
empty list now stays empty.

`/link` joins `allowed-commands` in `config.yml` and `DeportationSettings.DEFAULT_ALLOWED_COMMANDS`. This reaches new
installs and files without that key. The plugin never writes to an existing `config.yml`, so the README tells owners to
add it.

## Code

| Where | Change |
|---|---|
| `api` | The types above; the `operator()` Javadoc |
| `deport/PublishedActions` (new) | Implements `DeportationActions`: checks arguments, logs the operator, calls the service. Registered in `DeportationPlugin` |
| `deport/DeportationService` | `lift` and `change`. A form of `turn` whose answer is given after the first half, through `completeAsync` so that a caller never runs on Deportation's threads. The turn still ends after the main-thread half |
| `deport/DeportationRecords.Turn`, `data/DeportationStore` | A delete that also matches the mute ID, and the locked change. Both update this server's copy before they complete |
| `data/mapper`, `data/maria` | The statements for both |
| `libertybans/DeportationMutes` | A check that the mute is active; the two long-reason changes; no edit when the mute already matches |
| `notice`, `MessageKeys`, `language.yml` | The new message |
| `e2e` probe | `lift` and `change`, called off the main thread |

Commands keep futures that complete on the main thread.

## Compatibility

- **Other plugins:** additions only, so a minor version. `DeportationApi` and both events keep their promises.
- **Servers still on 2.2.2:** they can share the database. There is no migration, because 2.2.2 refuses a newer schema and
  disables itself, and no new history type. They still send the old message, and still have the long-reason fault
  when they do the release.

## Conventions

The playbook skills `database`, `threading`, `localisation`, `configuration`, `testing`, `live-server-testing` and
`release` apply. The exceptions are those already in CLAUDE.md.

## Testing

Written test-first.

- **Service, with fakes:** every outcome and warning; `DeportationApi` showing the result as soon as `DONE` arrives; a mute ID that does not match, or is replaced between read and
  write; each field alone, both, and neither altered; repair after `MUTE_NOT_UPDATED`; no commands or group work on a
  change; one event per change; the future completing while the main thread is blocked; a call during and after `stop`.
- **Database, on MariaDB:** the delete and the locked change, each with a matching, another and no mute ID, and with a
  concurrent release; history written together with the row or not at all.
- **Mutes:** the text at 173, 174, 209, 210 and 256 characters, permanent and timed; the same cut
  before and after a change of end and a release; a character outside the basic plane at the cut; an old mute with no room
  for the release text; a failed edit on release still undoes the mute. The package has no tests today, so this adds a fake of the LibertyBans API.
- **API records:** the argument checks, and `MAX_REASON_LENGTH` against the real text lengths.
- **Live, on both servers under test:** lift and change through the probe; a stale mute ID; an offline player; the new
  message after a forum change, after `/deport` run again and after a change on the other server; a deportation with a
  200-character reason that runs out and leaves no active mute. Specs that expect the old message after a change are
  updated.

## Documentation

The README gets the new service with an example, an **Upgrading to 2.3.0** section (`/link`, the new message, updating
every server), and the new version in its dependency example.

## Known limitations

- **The operator's name is not stored,** only logged. Storing it needs a migration, which every server would have to
  take at once.
- **`/deport` can still bring back a deportation** released on another server at the same moment. Staff asked for it to
  exist, so it is left as it is.
- **`undeport-commands` can be lost** when the server stops between the two halves of a lift. That is so today for
  `/undeport`.
- **A deportation without a stored mute ID** cannot be acted on through this API. Use the commands.
- **If the server stops after a change's row is written but before its mute is edited,** the mute keeps the old text
  and end until the change is repeated or the deportation ends.
