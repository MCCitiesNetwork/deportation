package com.minecraftcitiesnetwork.deportation.deport;

import com.minecraftcitiesnetwork.deportation.CapturingLogger;
import com.minecraftcitiesnetwork.deportation.api.ActionOperator;
import com.minecraftcitiesnetwork.deportation.api.ActionResult;
import com.minecraftcitiesnetwork.deportation.api.ActionResult.Outcome;
import com.minecraftcitiesnetwork.deportation.api.ActionResult.Warning;
import com.minecraftcitiesnetwork.deportation.api.Deportation;
import com.minecraftcitiesnetwork.deportation.api.DeportationChange;
import com.minecraftcitiesnetwork.deportation.api.Release;
import com.minecraftcitiesnetwork.deportation.api.event.PlayerDeportedEvent;
import com.minecraftcitiesnetwork.deportation.api.event.PlayerUndeportedEvent;
import com.minecraftcitiesnetwork.deportation.config.DeportationSettings;
import com.minecraftcitiesnetwork.deportation.data.DeportedPlayer;
import com.minecraftcitiesnetwork.deportation.data.HistoryEventType;
import com.minecraftcitiesnetwork.deportation.deport.Fakes.FakeGroups;
import com.minecraftcitiesnetwork.deportation.deport.Fakes.FakeMutes;
import com.minecraftcitiesnetwork.deportation.deport.Fakes.FakeStore;
import com.minecraftcitiesnetwork.deportation.deport.Fakes.RecordingServer;
import com.minecraftcitiesnetwork.deportation.libertybans.DeportationMutes.MuteState;
import com.minecraftcitiesnetwork.deportation.libertybans.DeportationMutes.UpdateResult;
import com.minecraftcitiesnetwork.deportation.luckperms.DeportationGroups.GroupResult;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayDeque;
import java.util.List;
import java.util.Queue;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.logging.Level;

class PublishedActionsTest {

    private static final UUID PLAYER = UUID.randomUUID();
    private static final UUID STAFF = UUID.randomUUID();
    private static final long MUTE = 7;
    private static final Instant LATER = Instant.now().plusSeconds(3600).truncatedTo(ChronoUnit.MILLIS);
    private static final ActionOperator OPERATOR = new ActionOperator("Forum Mod", STAFF);

    private final FakeStore store = new FakeStore(PLAYER);
    private final FakeMutes mutes = new FakeMutes();
    private final FakeGroups groups = new FakeGroups();
    private final RecordingServer server = new RecordingServer();
    private final CapturingLogger log = new CapturingLogger();
    /** Main-thread work that waits while the main thread is busy, or {@code null} when it runs at once. */
    private @Nullable Queue<Runnable> waiting;
    private boolean disabled;
    private final DeportationService service = new DeportationService(this.store, Runnable::run, this::onMainThread,
            () -> new DeportationSettings(6000, "deported", List.of(), List.of("say out"), List.of("say %player% back"),
                    null, DeportationSettings.Restrictions.allEnabled()),
            this.mutes, this.groups, this.server, this.log.logger());
    private final PublishedActions actions = new PublishedActions(this.service, this.log.logger());

    private void onMainThread(@NotNull Runnable work) {
        if (this.disabled) {
            throw new RejectedExecutionException("Plugin attempted to register task while disabled");
        }
        if (this.waiting == null) {
            work.run();
        } else {
            this.waiting.add(work);
        }
    }

    /** What is stored, and already known here. */
    private void stored(@Nullable Long muteId, @Nullable Instant releaseAt) {
        this.store.rows.put(PLAYER, row("griefing", releaseAt, muteId));
        this.service.syncAll().join();
        this.server.events.clear();
    }

    private static @NotNull DeportedPlayer row(@NotNull String reason, @Nullable Instant releaseAt,
                                               @Nullable Long muteId) {
        return new DeportedPlayer(PLAYER, "Griefer", reason, releaseAt, muteId, Instant.EPOCH, "deported");
    }

    @BeforeEach
    void deportation() {
        stored(MUTE, null);
    }

    private static @NotNull ActionResult answer(@NotNull CompletableFuture<ActionResult> future) {
        return future.orTimeout(5, TimeUnit.SECONDS).join();
    }

    private @NotNull ActionResult lift() {
        return answer(this.actions.lift(PLAYER, MUTE, OPERATOR));
    }

    private @NotNull ActionResult change(@Nullable String reason, @Nullable Release release) {
        return answer(this.actions.change(PLAYER, MUTE, new DeportationChange(reason, release), OPERATOR));
    }

    private static @NotNull ActionResult only(@NotNull Outcome outcome, @NotNull Warning... warnings) {
        return new ActionResult(outcome, Set.of(warnings));
    }

    private void assertNothingChanged() {
        Assertions.assertEquals(List.of(), this.store.events());
        Assertions.assertEquals(List.of(), this.mutes.calls);
        Assertions.assertEquals(List.of(), this.groups.calls);
        Assertions.assertEquals(List.of(), this.server.commands);
    }

    // Lift ----------------------------------------------------------------------------------------

    @Test
    void aLiftDoesEverythingThatUndeportDoes() {
        Assertions.assertEquals(only(Outcome.DONE), lift());

        Assertions.assertFalse(this.service.isDeported(PLAYER));
        Assertions.assertEquals(List.of("UNDEPORT by " + STAFF), this.store.events());
        Assertions.assertEquals(List.of("end 7"), this.mutes.calls);
        Assertions.assertEquals(List.of("remove deported"), this.groups.calls);
        Assertions.assertEquals(List.of("say Griefer back"), this.server.commands);
        PlayerUndeportedEvent event = Assertions.assertInstanceOf(PlayerUndeportedEvent.class,
                this.server.events.getFirst());
        Assertions.assertEquals(STAFF, event.operator());
        Assertions.assertFalse(event.expired());
    }

    @Test
    void aLiftWarnsAboutTheMuteAndTheGroupApart() {
        this.mutes.ended = false;
        Assertions.assertEquals(only(Outcome.DONE, Warning.MUTE_NOT_ENDED), lift());

        stored(MUTE, null);
        this.mutes.ended = true;
        this.groups.result = GroupResult.FAILED;
        Assertions.assertEquals(only(Outcome.DONE, Warning.GROUP_NOT_REMOVED), lift());
    }

    @Test
    void aLiftOfAnythingButTheNamedDeportationChangesNothing() {
        stored(8L, null);
        Assertions.assertEquals(only(Outcome.OTHER_DEPORTATION), lift());

        stored(null, null);
        Assertions.assertEquals(only(Outcome.MUTE_UNKNOWN), lift());
        assertNothingChanged();
        Assertions.assertTrue(this.service.isDeported(PLAYER));
        Assertions.assertEquals(List.of(), this.server.events);

        this.store.rows.clear();
        Assertions.assertEquals(only(Outcome.NOT_DEPORTED), lift());
        assertNothingChanged();
    }

    @Test
    void aDeportationReplacedElsewhereDuringTheLiftStands() {
        this.store.beforeDelete = () -> this.store.rows.put(PLAYER, row("again", null, 8L));

        Assertions.assertEquals(only(Outcome.OTHER_DEPORTATION), lift());

        assertNothingChanged();
        Assertions.assertEquals("again", Assertions.assertInstanceOf(PlayerDeportedEvent.class,
                this.server.events.getFirst()).deportation().reason());
    }

    @Test
    void aDeportationReleasedElsewhereDuringTheLiftIsNotLiftedTwice() {
        this.store.beforeDelete = () ->
                this.store.record(this.store.rows.remove(PLAYER), HistoryEventType.UNDEPORT, null);

        Assertions.assertEquals(only(Outcome.NOT_DEPORTED), lift());

        Assertions.assertEquals(List.of(), this.mutes.calls);
        Assertions.assertEquals(1, this.server.events.size());
    }

    @Test
    void aLiftEndsTheDeportationAsAnotherServerJustLeftIt() {
        this.store.beforeDelete = () -> this.store.rows.put(PLAYER,
                new DeportedPlayer(PLAYER, "Griefer", "worse", LATER, MUTE, Instant.EPOCH, "exiled"));

        Assertions.assertEquals(only(Outcome.DONE), lift());

        Assertions.assertEquals(List.of("remove exiled"), this.groups.calls);
        Assertions.assertEquals("worse", this.store.historyOf(PLAYER).getLast().reason());
        Assertions.assertEquals("worse", Assertions.assertInstanceOf(PlayerUndeportedEvent.class,
                this.server.events.getFirst()).previous().reason());
    }

    // Change --------------------------------------------------------------------------------------

    @Test
    void aChangeOfTheReasonKeepsTheEndAndTouchesNothingElse() {
        stored(MUTE, LATER);

        Assertions.assertEquals(only(Outcome.DONE), change("worse", null));

        Assertions.assertEquals(row("worse", LATER, MUTE), this.store.rows.get(PLAYER));
        Assertions.assertEquals(List.of("AMEND by " + STAFF), this.store.events());
        Assertions.assertEquals(List.of("update 7"), this.mutes.calls);
        Assertions.assertEquals(List.of(), this.groups.calls);
        Assertions.assertEquals(List.of(), this.server.commands);
        PlayerDeportedEvent event = Assertions.assertInstanceOf(PlayerDeportedEvent.class,
                this.server.events.getFirst());
        Assertions.assertTrue(event.updated());
        Assertions.assertEquals(new Deportation(PLAYER, "Griefer", "worse", LATER), event.deportation());
        Assertions.assertEquals(1, this.server.events.size());
    }

    @Test
    void aChangeOfTheEndKeepsTheReasonAndCanMakeItPermanent() {
        Assertions.assertEquals(only(Outcome.DONE), change(null, new Release(LATER)));
        Assertions.assertEquals(row("griefing", LATER, MUTE), this.store.rows.get(PLAYER));

        Assertions.assertEquals(only(Outcome.DONE), change(null, new Release(null)));
        Assertions.assertEquals(row("griefing", null, MUTE), this.store.rows.get(PLAYER));
    }

    @Test
    void bothCanChangeAtOnceAsOneEntryAndOneEvent() {
        Assertions.assertEquals(only(Outcome.DONE), change("worse", new Release(LATER)));

        Assertions.assertEquals(row("worse", LATER, MUTE), this.store.rows.get(PLAYER));
        Assertions.assertEquals(1, this.store.events().size());
        Assertions.assertEquals(1, this.server.events.size());
    }

    @Test
    void aFieldThatWasNotNamedKeepsWhatAnotherServerJustWrote() {
        this.store.beforeChange = () -> this.store.rows.put(PLAYER, row("griefing", LATER, MUTE));

        Assertions.assertEquals(only(Outcome.DONE), change("worse", null));

        Assertions.assertEquals(row("worse", LATER, MUTE), this.store.rows.get(PLAYER));
    }

    @Test
    void theApiShowsAChangeAsSoonAsItIsDone() {
        this.waiting = new ArrayDeque<>();

        Assertions.assertEquals(only(Outcome.DONE), change("worse", null));

        Assertions.assertEquals("worse", this.service.get(PLAYER).reason());
    }

    @Test
    void aMuteThatCouldNotBeUpdatedIsAWarningAndTheSameChangeRepairsIt() {
        this.mutes.updated = UpdateResult.ERROR;
        Assertions.assertEquals(only(Outcome.DONE, Warning.MUTE_NOT_UPDATED), change("worse", null));

        this.mutes.updated = UpdateResult.UPDATED;
        Assertions.assertEquals(only(Outcome.DONE), change("worse", null));

        Assertions.assertEquals(List.of("update 7", "update 7"), this.mutes.calls);
        Assertions.assertEquals(1, this.store.events().size());
        Assertions.assertEquals(1, this.server.events.size());
    }

    @Test
    void aMuteEndedWhileTheChangeRanIsAWarning() {
        this.mutes.updated = UpdateResult.NOT_FOUND;

        Assertions.assertEquals(only(Outcome.DONE, Warning.MUTE_NOT_UPDATED), change("worse", null));

        Assertions.assertEquals(List.of("update 7"), this.mutes.calls);
    }

    @Test
    void aChangeOfAnythingButTheNamedDeportationChangesNothing() {
        stored(8L, null);
        Assertions.assertEquals(only(Outcome.OTHER_DEPORTATION), change("worse", null));

        stored(null, null);
        Assertions.assertEquals(only(Outcome.MUTE_UNKNOWN), change("worse", null));

        stored(MUTE, Instant.now().minusSeconds(1));
        Assertions.assertEquals(only(Outcome.NOT_DEPORTED), change(null, new Release(null)));

        this.store.rows.clear();
        Assertions.assertEquals(only(Outcome.NOT_DEPORTED), change("worse", null));
        assertNothingChanged();
    }

    @Test
    void anEndThatIsNotInTheFutureIsRefused() {
        Assertions.assertEquals(only(Outcome.RELEASE_PASSED), change("worse", new Release(Instant.now())));

        assertNothingChanged();
        Assertions.assertEquals("griefing", this.store.rows.get(PLAYER).reason());
    }

    @Test
    void aMuteThatIsNotActiveIsNotReplaced() {
        this.mutes.state = MuteState.NOT_ACTIVE;
        Assertions.assertEquals(only(Outcome.MUTE_NOT_ACTIVE), change("worse", null));

        this.mutes.state = MuteState.UNKNOWN;
        Assertions.assertEquals(only(Outcome.FAILED), change("worse", null));

        assertNothingChanged();
    }

    @Test
    void aReleaseOrAReplacementElsewhereDuringTheChangeStands() {
        this.store.beforeChange = () -> this.store.rows.put(PLAYER, row("again", null, 8L));
        Assertions.assertEquals(only(Outcome.OTHER_DEPORTATION), change("worse", null));
        Assertions.assertEquals("again", this.service.get(PLAYER).reason());

        stored(MUTE, null);
        this.store.beforeChange = () ->
                this.store.record(this.store.rows.remove(PLAYER), HistoryEventType.UNDEPORT, null);
        Assertions.assertEquals(only(Outcome.NOT_DEPORTED), change("worse", null));

        Assertions.assertFalse(this.service.isDeported(PLAYER));
        Assertions.assertEquals(List.of(), this.mutes.calls);
        Assertions.assertInstanceOf(PlayerUndeportedEvent.class, this.server.events.getFirst());
    }

    // Failure, threads and the end of the server ----------------------------------------------------

    @Test
    void aFailedWriteLeavesTheMuteAlone() {
        this.store.failure = new SQLException("down");

        Assertions.assertEquals(only(Outcome.FAILED), change("worse", null));
        Assertions.assertEquals(only(Outcome.FAILED), lift());

        Assertions.assertEquals(List.of(), this.mutes.calls);
        Assertions.assertTrue(this.service.isDeported(PLAYER));
        Assertions.assertTrue(this.log.logged(Level.SEVERE, "Failed to change the deportation of"), this.log.all());
    }

    @Test
    void theAnswerDoesNotWaitForTheMainThreadButTheEventDoes() {
        this.waiting = new ArrayDeque<>();

        Assertions.assertEquals(only(Outcome.DONE), lift());
        Assertions.assertEquals(List.of(), this.server.events);
        Assertions.assertEquals(List.of(), this.server.commands);

        this.waiting.forEach(Runnable::run);
        Assertions.assertEquals(1, this.server.events.size());
        Assertions.assertEquals(List.of("say Griefer back"), this.server.commands);
    }

    @Test
    void theNextActionWaitsForTheEventOfTheOneBefore() {
        this.waiting = new ArrayDeque<>();
        change("worse", null);

        CompletableFuture<ActionResult> next = this.actions.lift(PLAYER, MUTE, OPERATOR);
        Assertions.assertThrows(TimeoutException.class, () -> next.get(100, TimeUnit.MILLISECONDS));

        this.waiting.remove().run();
        Assertions.assertEquals(only(Outcome.DONE), answer(next));
    }

    @Test
    void anActionInProgressIsAnsweredWhileTheServerStops() {
        CompletableFuture<GroupResult> luckPerms = new CompletableFuture<>();
        this.groups.removing = luckPerms;
        CompletableFuture<ActionResult> inProgress = this.actions.lift(PLAYER, MUTE, OPERATOR);
        this.disabled = true;
        this.service.stop(Duration.ofMillis(1));

        luckPerms.complete(GroupResult.APPLIED);

        Assertions.assertEquals(only(Outcome.DONE), answer(inProgress));
        Assertions.assertEquals(only(Outcome.FAILED), lift());
    }

    @Test
    void theLogNamesTheOperatorOnOneLine() {
        answer(this.actions.lift(PLAYER, MUTE, new ActionOperator("Mod\n[INFO]\u2028forged\u0085", null)));

        Assertions.assertTrue(this.log.logged(Level.INFO, "by Mod [INFO] forged  (no Minecraft account) to lift"),
                this.log.all());
        Assertions.assertEquals(List.of("UNDEPORT by null"), this.store.events());
    }
}
