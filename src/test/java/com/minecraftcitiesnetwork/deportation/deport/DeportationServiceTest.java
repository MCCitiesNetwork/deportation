package com.minecraftcitiesnetwork.deportation.deport;

import com.minecraftcitiesnetwork.deportation.CapturingLogger;
import com.minecraftcitiesnetwork.deportation.api.event.PlayerDeportedEvent;
import com.minecraftcitiesnetwork.deportation.api.event.PlayerUndeportedEvent;
import com.minecraftcitiesnetwork.deportation.config.DeportationSettings;
import com.minecraftcitiesnetwork.deportation.data.DeportedPlayer;
import com.minecraftcitiesnetwork.deportation.data.HistoryEventType;
import com.minecraftcitiesnetwork.deportation.deport.Fakes.FakeGroups;
import com.minecraftcitiesnetwork.deportation.deport.Fakes.FakeMutes;
import com.minecraftcitiesnetwork.deportation.deport.Fakes.FakeStore;
import com.minecraftcitiesnetwork.deportation.deport.Fakes.RecordingServer;
import com.minecraftcitiesnetwork.deportation.libertybans.DeportationMutes.Actor;
import com.minecraftcitiesnetwork.deportation.libertybans.DeportationMutes.CreateResult;
import com.minecraftcitiesnetwork.deportation.libertybans.DeportationMutes.UpdateResult;
import com.minecraftcitiesnetwork.deportation.luckperms.DeportationGroups.GroupResult;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;
import java.util.logging.Level;

class DeportationServiceTest {

    private static final UUID PLAYER = UUID.randomUUID();
    private static final UUID STAFF = UUID.randomUUID();

    private final FakeStore store = new FakeStore(PLAYER);
    private final FakeMutes mutes = new FakeMutes();
    private final FakeGroups groups = new FakeGroups();
    private final RecordingServer server = new RecordingServer();
    private final CapturingLogger log = new CapturingLogger();
    /** What the database thread does with its work. */
    private Executor databaseThread = Runnable::run;
    private DeportationSettings settings = settings("deported");
    private final DeportationService service = new DeportationService(this.store, this::onDatabase, Runnable::run,
            () -> this.settings, this.mutes, this.groups, this.server, this.log.logger());

    private static @NotNull DeportationSettings settings(@NotNull String group) {
        return new DeportationSettings(6000, group, List.of(),
                List.of("say %player% out", " ", "broken %player%"), List.of("say %player% back"), null,
                DeportationSettings.Restrictions.allEnabled());
    }

    private void onDatabase(@NotNull Runnable work) {
        this.databaseThread.execute(work);
    }

    private @NotNull DeportResult.Success deported(@Nullable Duration duration, @NotNull String reason) {
        return Assertions.assertInstanceOf(DeportResult.Success.class, deport(duration, reason));
    }

    private @NotNull DeportedPlayer record() {
        return Assertions.assertInstanceOf(DeportedPlayer.class, this.service.get(PLAYER));
    }

    private @NotNull UndeportResult undeportByStaff() {
        return this.service.undeport(PLAYER, new UndeportCause.Manual(STAFF)).join();
    }

    private @NotNull DeportResult deport(@Nullable Duration duration, @NotNull String reason) {
        return this.service.deport(Actor.player(STAFF), PLAYER, "Griefer", duration, reason).join();
    }

    @Test
    void aNewDeportationIsStoredMutedGroupedAndAnnounced() {
        DeportResult.Success success = deported(Duration.ofHours(1), "griefing");

        Assertions.assertEquals(List.of(), success.warnings());
        Assertions.assertEquals(1L, record().libertyBansPunishmentId());
        Assertions.assertEquals(record(), this.store.rows.get(PLAYER));
        Assertions.assertEquals(List.of("DEPORT by " + STAFF), this.store.events());
        Assertions.assertEquals(List.of("add deported"), this.groups.calls);
        PlayerDeportedEvent event = Assertions.assertInstanceOf(PlayerDeportedEvent.class,
                this.server.events.getFirst());
        Assertions.assertEquals("griefing", event.deportation().reason());
    }

    @Test
    void aBrokenConfiguredCommandDoesNotStopTheDeportation() {
        deported(null, "x");

        Assertions.assertEquals(List.of("say Griefer out", "broken Griefer"), this.server.commands);
        Assertions.assertEquals(1, this.server.events.size());
    }

    @Test
    void deportingAgainAmendsTheSameMuteAndKeepsTheOriginalDate() {
        deport(null, "first");
        DeportedPlayer first = record();

        DeportResult.Success updated = deported(Duration.ofDays(1), "second");

        Assertions.assertTrue(updated.amended());
        Assertions.assertEquals(first.createdAt(), record().createdAt());
        Assertions.assertEquals(first.libertyBansPunishmentId(), record().libertyBansPunishmentId());
        Assertions.assertEquals("second", this.service.get(PLAYER).reason());
        Assertions.assertEquals(List.of("DEPORT by " + STAFF, "AMEND by " + STAFF), this.store.events());
        Assertions.assertEquals(List.of("apply", "update 1"), this.mutes.calls);
    }

    @Test
    void aFailedWriteChangesNothingAndClosesTheMuteItCreated() {
        this.store.failure = new SQLException("jdbc:mariadb://secret-host password=hunter2");

        Assertions.assertInstanceOf(DeportResult.Error.class, deport(null, "x"));

        Assertions.assertFalse(this.service.isDeported(PLAYER));
        Assertions.assertEquals(List.of("apply", "end 1"), this.mutes.calls);
        Assertions.assertEquals(List.of(), this.groups.calls);
        Assertions.assertEquals(List.of(), this.server.events);
    }

    @Test
    void endingSomebodyElsesMuteIsReported() {
        this.mutes.applied = new CreateResult(9L, List.of(4L, 5L));

        DeportResult.Success success = deported(null, "x");

        Assertions.assertEquals(List.of(new DeportWarning.MutesEnded(List.of(4L, 5L))), success.warnings());
    }

    @Test
    void aFailedMuteStillDeportsAndReportsWhatItEnded() {
        this.mutes.applied = new CreateResult(null, List.of(4L));

        DeportResult.Success success = deported(null, "x");

        Assertions.assertTrue(this.service.isDeported(PLAYER));
        Assertions.assertNull(record().libertyBansPunishmentId());
        Assertions.assertEquals(List.of(new DeportWarning.MutesEnded(List.of(4L)),
                new DeportWarning.MuteNotCreated()), success.warnings());
    }

    @Test
    void aFailedMuteUpdateKeepsTheStoredMuteId() {
        deport(null, "x");
        this.mutes.updated = UpdateResult.ERROR;

        DeportResult.Success updated = deported(null, "y");

        Assertions.assertEquals(1L, record().libertyBansPunishmentId());
        Assertions.assertEquals(List.of(new DeportWarning.MuteNotUpdated(1)), updated.warnings());
    }

    @Test
    void aMuteUndoneOutsideThePluginIsReplacedOnAmend() {
        deport(null, "x");
        this.mutes.updated = UpdateResult.NOT_FOUND;
        this.mutes.applied = new CreateResult(2L, List.of());

        deport(null, "y");

        Assertions.assertEquals(2L, record().libertyBansPunishmentId());
    }

    @Test
    void aGroupThatWasNotAppliedIsReported() {
        this.groups.result = GroupResult.GROUP_MISSING;
        Assertions.assertEquals(List.of(new DeportWarning.GroupMissing("deported")),
                deported(null, "x").warnings());

        this.groups.result = GroupResult.FAILED;
        Assertions.assertEquals(List.of(new DeportWarning.GroupNotApplied("deported")),
                deported(null, "x").warnings());
    }

    @Test
    void aReleaseReportsWhatItCouldNotUndo() {
        deport(null, "x");
        this.groups.result = GroupResult.FAILED;
        this.mutes.ended = false;

        Assertions.assertEquals(
                List.of(new DeportWarning.GroupNotRemoved("deported"), new DeportWarning.MuteNotEnded(1)),
                Assertions.assertInstanceOf(UndeportResult.Success.class, undeportByStaff()).warnings());
        Assertions.assertFalse(this.service.isDeported(PLAYER));
    }

    @Test
    void anAmendmentReportsTheGroupItCouldNotLeave() {
        deport(null, "x");
        this.settings = settings("jail");
        this.groups.result = GroupResult.FAILED;

        Assertions.assertEquals(
                List.of(new DeportWarning.GroupNotRemoved("deported"), new DeportWarning.GroupNotApplied("jail")),
                deported(null, "y").warnings());
    }

    @Test
    void aWriteTheDatabaseThreadRefusesStillClosesTheMute() {
        this.mutes.onApply = () -> this.databaseThread = work -> {
            throw new RejectedExecutionException("shut down");
        };

        Assertions.assertInstanceOf(DeportResult.Error.class, deport(null, "x"));

        Assertions.assertEquals(List.of("apply", "end 1"), this.mutes.calls);
    }

    @Test
    void stoppingWaitsForADeportationInProgressAndRefusesTheNext() {
        CompletableFuture<GroupResult> luckPerms = new CompletableFuture<>();
        this.groups.pending = luckPerms;
        CompletableFuture<DeportResult> inProgress =
                this.service.deport(Actor.player(STAFF), PLAYER, "Griefer", null, "x");
        this.service.stop(Duration.ofMillis(1));
        Assertions.assertTrue(this.log.logged(Level.SEVERE, "still in progress"), this.log.all());

        luckPerms.complete(GroupResult.APPLIED);

        Assertions.assertInstanceOf(DeportResult.Success.class, inProgress.join());
        Assertions.assertInstanceOf(UndeportResult.Error.class, undeportByStaff());
        Assertions.assertTrue(this.service.isDeported(PLAYER));
    }

    @Test
    void undeportingReversesEveryStep() {
        deport(null, "x");

        Assertions.assertInstanceOf(UndeportResult.Success.class,
                undeportByStaff());

        Assertions.assertFalse(this.service.isDeported(PLAYER));
        Assertions.assertTrue(this.store.rows.isEmpty());
        Assertions.assertEquals("UNDEPORT by " + STAFF, this.store.events().getLast());
        Assertions.assertEquals("end 1", this.mutes.calls.getLast());
        Assertions.assertEquals("remove deported", this.groups.calls.getLast());
        Assertions.assertEquals("say Griefer back", this.server.commands.getLast());
        Assertions.assertInstanceOf(PlayerUndeportedEvent.class, this.server.events.getLast());
    }

    @Test
    void undeportingSomeoneWhoIsNotDeportedDoesNothing() {
        Assertions.assertInstanceOf(UndeportResult.NotDeported.class,
                this.service.undeport(PLAYER, new UndeportCause.Manual(null)).join());

        Assertions.assertEquals(List.of(), this.store.events());
    }

    @Test
    void aFailedDeleteKeepsThePlayerDeported() {
        deport(null, "x");
        this.store.failure = new SQLException("down");

        Assertions.assertInstanceOf(UndeportResult.Error.class,
                undeportByStaff());

        Assertions.assertTrue(this.service.isDeported(PLAYER));
        Assertions.assertEquals(List.of("apply"), this.mutes.calls);
    }

    @Test
    void anExpiryQueuedBehindAnExtensionDoesNotRelease() {
        deport(Duration.ofHours(1), "x");

        Assertions.assertInstanceOf(UndeportResult.NotDeported.class,
                this.service.undeport(PLAYER, UndeportCause.EXPIRED).join());

        Assertions.assertTrue(this.service.isDeported(PLAYER));
    }

    @Test
    void theExpirySweepReleasesOnlyExpiredRecords() throws SQLException {
        UUID current = UUID.randomUUID();
        Instant now = Instant.now();
        this.store.rows.put(PLAYER, new DeportedPlayer(PLAYER, "Old", "x", now.minusSeconds(5), null, now, null));
        this.store.rows.put(current, new DeportedPlayer(current, "New", "x", now.plusSeconds(600), null, now, null));
        Assertions.assertEquals(2, this.service.loadCache());

        this.service.releaseExpired().join();

        Assertions.assertFalse(this.service.isDeported(PLAYER));
        Assertions.assertTrue(this.service.isDeported(current));
        Assertions.assertEquals(List.of("EXPIRE by null"), this.store.events());
    }

    /** A row another server sharing the database wrote. */
    private @NotNull DeportedPlayer deportedElsewhere(@NotNull String reason, @Nullable Instant releaseAt) {
        DeportedPlayer row = new DeportedPlayer(PLAYER, "Griefer", reason, releaseAt, 7L, Instant.now(), "deported");
        this.store.rows.put(PLAYER, row);
        return row;
    }

    @Test
    void aDeportationMadeOnAnotherServerIsEnforcedHereWithoutRepeatingItsSideEffects() {
        deportedElsewhere("griefing", null);

        this.service.syncAll().join();

        Assertions.assertTrue(this.service.isDeported(PLAYER));
        Assertions.assertFalse(Assertions.assertInstanceOf(PlayerDeportedEvent.class,
                this.server.events.getFirst()).updated());
        Assertions.assertEquals(List.of(), this.server.commands);
        Assertions.assertEquals(List.of(), this.mutes.calls);
        Assertions.assertEquals(List.of(), this.groups.calls);
        Assertions.assertEquals(List.of(), this.store.events());
    }

    @Test
    void aReleaseOnAnotherServerIsAppliedHere() {
        deportedElsewhere("griefing", null);
        this.service.syncAll().join();
        this.store.rows.remove(PLAYER);

        this.service.syncAll().join();

        Assertions.assertFalse(this.service.isDeported(PLAYER));
        Assertions.assertFalse(Assertions.assertInstanceOf(PlayerUndeportedEvent.class,
                this.server.events.getLast()).expired());
        Assertions.assertEquals(List.of(), this.server.commands);
    }

    @Test
    void anExpiryHandledByAnotherServerIsReportedAsAnExpiry() {
        deportedElsewhere("griefing", Instant.now().minusSeconds(1));
        this.service.syncAll().join();
        this.store.rows.remove(PLAYER);

        this.service.syncAll().join();

        Assertions.assertTrue(Assertions.assertInstanceOf(PlayerUndeportedEvent.class,
                this.server.events.getLast()).expired());
    }

    @Test
    void anAmendmentOnAnotherServerIsAppliedHere() {
        deportedElsewhere("first", null);
        this.service.syncAll().join();
        deportedElsewhere("second", null);

        this.service.syncAll().join();

        Assertions.assertEquals("second", this.service.get(PLAYER).reason());
        Assertions.assertTrue(Assertions.assertInstanceOf(PlayerDeportedEvent.class,
                this.server.events.getLast()).updated());
    }

    @Test
    void aDeportationMadeHereIsNotAnnouncedAgainWhenItIsReadBack() {
        deport(Duration.ofHours(1), "x");

        this.service.syncAll().join();

        Assertions.assertEquals(1, this.server.events.size());
    }

    @Test
    void aDeportationMadeElsewhereCanBeLiftedHereStraightAway() {
        deportedElsewhere("griefing", null);

        Assertions.assertInstanceOf(UndeportResult.Success.class,
                undeportByStaff());

        Assertions.assertEquals(List.of("end 7"), this.mutes.calls);
        Assertions.assertTrue(this.store.rows.isEmpty());
    }

    @Test
    void aDeportationMadeElsewhereIsAmendedHereNotReplaced() {
        deportedElsewhere("griefing", null);

        Assertions.assertTrue(deported(null, "again").amended());

        Assertions.assertEquals(List.of("update 7"), this.mutes.calls);
    }

    @Test
    void anExtensionMadeElsewhereStopsAnExpiryHere() {
        deportedElsewhere("griefing", Instant.now().minusSeconds(1));
        this.service.syncAll().join();
        deportedElsewhere("griefing", Instant.now().plusSeconds(600));

        Assertions.assertInstanceOf(UndeportResult.NotDeported.class,
                this.service.undeport(PLAYER, UndeportCause.EXPIRED).join());

        Assertions.assertTrue(this.service.isDeported(PLAYER));
        Assertions.assertEquals(1, this.store.rows.size());
    }

    @Test
    void anUnreadableDatabaseKeepsWhatIsKnown() {
        deport(null, "x");
        this.store.readFailure = new SQLException("down");

        Assertions.assertTrue(this.service.syncAll().handle((ignored, ex) -> ex != null).join());
        Assertions.assertInstanceOf(DeportResult.Error.class, deport(null, "y"));
        Assertions.assertInstanceOf(UndeportResult.Error.class,
                undeportByStaff());

        Assertions.assertEquals("x", this.service.get(PLAYER).reason());
        Assertions.assertEquals(List.of("apply"), this.mutes.calls);
    }

    /** What another server's {@code /undeport} or expiry leaves behind. */
    private void releasedElsewhere(@NotNull HistoryEventType type, @Nullable UUID operator) {
        this.store.record(this.store.rows.remove(PLAYER), type, operator);
    }

    private void assertReleasedBy(@NotNull UUID operator) {
        Assertions.assertFalse(onlyRelease().expired());
        Assertions.assertEquals(operator, onlyRelease().operator());
    }

    private @NotNull PlayerUndeportedEvent onlyRelease() {
        List<PlayerUndeportedEvent> releases = this.server.events.stream()
                .filter(PlayerUndeportedEvent.class::isInstance).map(PlayerUndeportedEvent.class::cast).toList();
        Assertions.assertEquals(1, releases.size());
        return releases.getFirst();
    }

    @Test
    void aReleaseElsewhereNamesWhoDidIt() {
        deportedElsewhere("griefing", Instant.now().minusSeconds(1));
        this.service.syncAll().join();
        releasedElsewhere(HistoryEventType.UNDEPORT, STAFF);

        this.service.syncAll().join();

        assertReleasedBy(STAFF);
    }

    @Test
    void anExpiryElsewhereIsOneEvenWhenThisClockIsBehind() {
        deportedElsewhere("griefing", Instant.now().plusSeconds(30));
        this.service.syncAll().join();
        releasedElsewhere(HistoryEventType.EXPIRE, null);

        this.service.syncAll().join();

        Assertions.assertTrue(onlyRelease().expired());
    }

    @Test
    void liftingADeportationTheServerHadNotSeenAnnouncesOnlyTheRelease() {
        deportedElsewhere("griefing", null);

        undeportByStaff();

        Assertions.assertEquals(1, this.server.events.size());
        assertReleasedBy(STAFF);
    }

    @Test
    void amendingADeportationTheServerHadNotSeenAnnouncesOnlyTheAmendment() {
        deportedElsewhere("griefing", null);

        deport(null, "again");

        Assertions.assertEquals(1, this.server.events.size());
        Assertions.assertEquals("again", Assertions.assertInstanceOf(PlayerDeportedEvent.class,
                this.server.events.getFirst()).deportation().reason());
    }

    @Test
    void onlyTheServerThatDeletedTheRowUndoesTheRest() {
        deport(null, "x");
        this.server.commands.clear();
        this.store.beforeDelete = () -> releasedElsewhere(HistoryEventType.UNDEPORT, STAFF);

        Assertions.assertInstanceOf(UndeportResult.NotDeported.class,
                this.service.undeport(PLAYER, new UndeportCause.Manual(null)).join());

        Assertions.assertEquals(List.of("apply"), this.mutes.calls);
        Assertions.assertEquals(List.of("add deported"), this.groups.calls);
        Assertions.assertEquals(List.of(), this.server.commands);
        assertReleasedBy(STAFF);
        Assertions.assertFalse(this.service.isDeported(PLAYER));
    }

    @Test
    void aReleaseOfADeportationNobodyHereWasToldOfIsNotAnnounced() {
        deportedElsewhere("griefing", null);
        this.store.beforeDelete = () -> releasedElsewhere(HistoryEventType.UNDEPORT, STAFF);

        Assertions.assertInstanceOf(UndeportResult.NotDeported.class, undeportByStaff());

        Assertions.assertEquals(List.of(), this.server.events);
    }

    @Test
    void aChangeWaitsForTheOneBeforeItMuteAndGroupIncluded() {
        CompletableFuture<GroupResult> luckPerms = new CompletableFuture<>();
        this.groups.pending = luckPerms;
        this.service.deport(Actor.player(STAFF), PLAYER, "Griefer", null, "x");

        CompletableFuture<UndeportResult> release = this.service.undeport(PLAYER, new UndeportCause.Manual(STAFF));
        Assertions.assertEquals(List.of("DEPORT by " + STAFF), this.store.events());

        luckPerms.complete(GroupResult.APPLIED);
        Assertions.assertInstanceOf(UndeportResult.Success.class, release.join());
    }

    @Test
    void anExtensionMadeElsewhereDuringAnExpiryStandsAndIsAnnounced() {
        deportedElsewhere("griefing", Instant.now().minusSeconds(1));
        this.service.syncAll().join();
        this.server.events.clear();
        this.store.beforeDelete = () -> deportedElsewhere("griefing", Instant.now().plusSeconds(600));

        Assertions.assertInstanceOf(UndeportResult.NotDeported.class,
                this.service.undeport(PLAYER, UndeportCause.EXPIRED).join());

        Assertions.assertFalse(record().isExpired(Instant.now()));
        Assertions.assertEquals(List.of(), this.mutes.calls);
        Assertions.assertEquals(List.of(), this.groups.calls);
        Assertions.assertEquals(1, this.server.events.size());
        Assertions.assertTrue(Assertions.assertInstanceOf(PlayerDeportedEvent.class,
                this.server.events.getFirst()).updated());
    }

    @Test
    void aFailedAmendmentLeavesTheMuteThatWasThereAlone() {
        deport(null, "x");
        this.store.failure = new SQLException("down");

        Assertions.assertInstanceOf(DeportResult.Error.class, deport(null, "y"));

        Assertions.assertEquals(List.of("apply", "update 1"), this.mutes.calls);
        Assertions.assertEquals("x", this.service.get(PLAYER).reason());
    }

    @Test
    void aChangeThatFailsStillAnnouncesWhatAnotherServerDid() {
        deportedElsewhere("griefing", null);
        this.store.failure = new SQLException("down");

        Assertions.assertInstanceOf(DeportResult.Error.class, deport(null, "y"));

        Assertions.assertEquals("griefing", Assertions.assertInstanceOf(PlayerDeportedEvent.class,
                this.server.events.getFirst()).deportation().reason());
    }

    @Test
    void mutesEndedForADeportationThatWasNotStoredAreNamedInTheLog() {
        this.mutes.applied = new CreateResult(9L, List.of(4L, 5L));
        this.store.failure = new SQLException("down");

        deport(null, "x");

        Assertions.assertTrue(this.log.logged(Level.SEVERE, "[4, 5]"), this.log.all());
    }

    @Test
    void aReleaseLeavesTheGroupTheDeportationUsed() {
        deport(null, "x");
        this.settings = settings("jail");

        undeportByStaff();

        Assertions.assertEquals(List.of("add deported", "remove deported"), this.groups.calls);
    }

    @Test
    void anAmendmentMovesThePlayerToTheNewGroup() {
        deport(null, "x");
        this.settings = settings("jail");
        deport(null, "y");

        Assertions.assertEquals("jail", record().group());

        Assertions.assertEquals(List.of("add deported", "remove deported", "add jail"), this.groups.calls);
    }

    @Test
    void aRowWithoutAGroupUsesTheConfiguredOne() {
        this.store.rows.put(PLAYER, new DeportedPlayer(PLAYER, "Griefer", "x", null, null, Instant.now(), null));

        undeportByStaff();

        Assertions.assertEquals(List.of("remove deported"), this.groups.calls);
    }

    @Test
    void aRowWithoutANameRunsNoCommandThatNeedsOne() {
        this.settings = new DeportationSettings(6000, "deported", List.of(), List.of(),
                List.of("say %player% back", "save-all"), null, DeportationSettings.Restrictions.allEnabled());
        this.store.rows.put(PLAYER, new DeportedPlayer(PLAYER, null, "x", null, null, Instant.now(), null));

        Assertions.assertInstanceOf(UndeportResult.Success.class, undeportByStaff());

        Assertions.assertEquals(List.of("save-all"), this.server.commands);
        Assertions.assertTrue(this.log.logged(Level.WARNING, "say %player% back"), this.log.all());
    }

    @Test
    void unreadableHistoryIsEmptyRatherThanAFailure() {
        this.store.failure = new SQLException("down");

        Assertions.assertEquals(List.of(), this.service.history(PLAYER, 5).join());
    }
}
