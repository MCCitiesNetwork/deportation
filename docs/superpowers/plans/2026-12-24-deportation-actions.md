# Deportation Actions Implementation Plan

**Goal:** publish `DeportationActions`, so that another plugin can lift or change a deportation, as 2.3.0.
**Spec:** [2026-12-24-deportation-actions-design.md](../specs/2026-12-24-deportation-actions-design.md)

Baseline: 279 tests in `:`, 6 in `:api`, 2 in `:e2e`, all passing. Every task is test-first: write the tests, see them
fail for the missing behaviour, implement, see them pass, commit. `./gradlew build` runs before the last commit.

## Task 1: API types

**Files:** `api/.../DeportationActions`, `DeportationChange`, `Release`, `ActionOperator`, `ActionResult`;
`event/PlayerUndeportedEvent` (Javadoc). Test: `api/.../DeportationChangeTest`.
**Interfaces:** as in the spec. `DeportationChange` makes the argument checks.

- [x] `./gradlew :api:test --tests '*DeportationChangeTest'`: 173 characters pass and 174 fail; blank, a line break and
      neither field fail; a permanent release differs from none

## Task 2: Mute text and the end of a mute

**Files:** new `libertybans/MuteText`; `DeportationMutes`, `LibertyBansIntegration`. Tests: `MuteTextTest`,
`LibertyBansIntegrationTest` with a fake of the LibertyBans API.
**Interfaces:** `MuteText.deportation(String, @Nullable Instant)`, `MuteText.completed(String, Instant)`,
`DeportationMutes.stateOf(UUID, long): CompletableFuture<MuteState>` with `ACTIVE`, `NOT_ACTIVE`, `UNKNOWN`.

- [x] `./gradlew :test --tests '*libertybans*'`: the lengths in the spec; the cut does not move; a surrogate pair is whole;
      a failed edit still undoes the mute; a matching mute is not edited

## Task 3: Storage

**Files:** `DeportationStore`, `DeportationRepository`, `DeportedPlayerMapper`, `MariaDeportedPlayerMapper`. Test:
`DeportationRepositoryTest`.
**Interfaces:** `boolean liftWithHistory(DeportedPlayer previous, @Nullable UUID operator)`;
`@Nullable DeportedPlayer changeWithHistory(UUID, UnaryOperator<DeportedPlayer>, @Nullable UUID operator)`.

- [x] `./gradlew :test --tests '*DeportationRepositoryTest'`: mute ID matches, differs or is missing; an equal row writes
      nothing; a change waits for a release in progress elsewhere; a failed history insert rolls back

## Task 4: Service

**Files:** `DeportationRecords`, `DeportationService`, new `PublishedActions`, `DeportationPlugin`. Tests:
`DeportationServiceTest`, `PublishedActionsTest`.
**Interfaces:** `DeportationService.lift(UUID, long, @Nullable UUID)` and
`change(UUID, long, DeportationChange, @Nullable UUID)`, both `CompletableFuture<ActionResult>`.

- [x] `./gradlew :test --tests '*DeportationServiceTest' --tests '*PublishedActionsTest'`: every outcome and warning; races
      between read and write; one event; the answer arrives while the main thread is blocked

## Task 5: What players see

**Files:** `language.yml`, `MessageKeys`, `DeportationNotificationListener`, `config.yml`, `DeportationSettings`. Tests:
new `DeportationNotificationListenerTest`, `DeportationSettingsTest`.

- [x] `./gradlew :test --tests '*Notification*' --tests '*config*' --tests '*MessageKeysTest'`

## Task 6: Live specs, documentation, version

**Files:** `ProbePlugin` (`lift`, `change`, `change-elsewhere`), `support/deportation.ts`, `api.spec.ts`, `deport.spec.ts`,
`shared-database.spec.ts`, `README.md`, `CLAUDE.md` (not tracked), `gradle.properties`.

- [x] `./gradlew build`
- [ ] `./gradlew :e2e:plugwrightTest -PacceptMinecraftEula=true`, once the owner accepts the Minecraft EULA for the run
