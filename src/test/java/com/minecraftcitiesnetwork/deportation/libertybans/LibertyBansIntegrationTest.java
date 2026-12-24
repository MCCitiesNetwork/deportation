package com.minecraftcitiesnetwork.deportation.libertybans;

import com.minecraftcitiesnetwork.deportation.CapturingLogger;
import com.minecraftcitiesnetwork.deportation.libertybans.DeportationMutes.MuteState;
import com.minecraftcitiesnetwork.deportation.libertybans.DeportationMutes.UpdateResult;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import space.arim.libertybans.api.LibertyBans;
import space.arim.libertybans.api.PlayerVictim;
import space.arim.libertybans.api.PunishmentType;
import space.arim.libertybans.api.punish.Punishment;
import space.arim.libertybans.api.punish.PunishmentEditor;
import space.arim.libertybans.api.select.PunishmentSelector;
import space.arim.omnibus.util.concurrent.FactoryOfTheFuture;
import space.arim.omnibus.util.concurrent.ReactionStage;
import space.arim.omnibus.util.concurrent.impl.IndifferentFactoryOfTheFuture;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Proxy;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;

/** Against a LibertyBans that holds one mute. What the real one does with it is for the live specs. */
class LibertyBansIntegrationTest {

    private static final UUID PLAYER = UUID.randomUUID();
    private static final Instant END = Instant.parse("2099-01-02T03:04:05Z");
    private static final long ID = 7;

    private final FactoryOfTheFuture futures = new IndifferentFactoryOfTheFuture();
    private final CapturingLogger log = new CapturingLogger();
    private final List<String> calls = new ArrayList<>();
    private final LibertyBansIntegration integration =
            new LibertyBansIntegration(fake(LibertyBans.class, (proxy, method, args) -> selector()), this.log.logger());

    private boolean active = true;
    private UUID victim = PLAYER;
    private String reason = "Deportation: griefing (Expiry: None)";
    private Instant endsAt = Punishment.PERMANENT_END_DATE;
    private @Nullable RuntimeException lookupFailure;
    private @Nullable RuntimeException editFailure;

    private static <T> @NotNull T fake(@NotNull Class<T> type, @NotNull InvocationHandler answers) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type}, answers));
    }

    private <T> @NotNull ReactionStage<T> answer(@Nullable T value, @Nullable RuntimeException failure) {
        return this.futures.copyStage(failure == null
                ? CompletableFuture.completedFuture(value) : CompletableFuture.failedFuture(failure));
    }

    private @NotNull PunishmentSelector selector() {
        return fake(PunishmentSelector.class, (proxy, method, args) -> {
            Assertions.assertEquals("getActivePunishmentByIdAndType", method.getName());
            Assertions.assertEquals(PunishmentType.MUTE, args[1]);
            return answer(this.active && args[0].equals(ID) ? Optional.of(mute()) : Optional.empty(),
                    this.lookupFailure);
        });
    }

    private @NotNull Punishment mute() {
        return fake(Punishment.class, (proxy, method, args) -> switch (method.getName()) {
            case "getIdentifier" -> ID;
            case "getVictim" -> PlayerVictim.of(this.victim);
            case "getReason" -> this.reason;
            case "getEndDate" -> this.endsAt;
            // As the API's default methods answer.
            case "isPermanent" -> this.endsAt.equals(Punishment.PERMANENT_END_DATE);
            case "getEndDateSeconds" -> this.endsAt.equals(Punishment.PERMANENT_END_DATE)
                    ? 0L : this.endsAt.getEpochSecond();
            case "modifyPunishment" -> edit(args[0]);
            case "undoPunishment" -> {
                this.calls.add("undo");
                this.active = false;
                yield answer(true, null);
            }
            default -> throw new UnsupportedOperationException(method.getName());
        });
    }

    @SuppressWarnings("unchecked")
    private @NotNull ReactionStage<Optional<Punishment>> edit(@NotNull Object consumer) {
        this.calls.add("edit");
        if (this.editFailure == null) {
            ((Consumer<PunishmentEditor>) consumer).accept(fake(PunishmentEditor.class, (proxy, method, args) -> {
                switch (method.getName()) {
                    case "setReason" -> this.reason = (String) args[0];
                    case "setEndDate" -> this.endsAt = (Instant) args[0];
                    default -> throw new UnsupportedOperationException(method.getName());
                }
                return null;
            }));
        }
        return answer(Optional.of(mute()), this.editFailure);
    }

    @Test
    void anUpdateRewritesTheReasonAndTheEnd() {
        Assertions.assertEquals(UpdateResult.UPDATED,
                this.integration.updateDeportationMute(PLAYER, ID, "worse", END).join());

        Assertions.assertEquals("Deportation: worse (Expiry: 2099-01-02 03:04:05 UTC)", this.reason);
        Assertions.assertEquals(END, this.endsAt);
    }

    /** LibertyBans shows the player their mute again after every edit, and keeps whole seconds. */
    @Test
    void aMuteThatIsAlreadyAsAskedIsNotEdited() {
        this.integration.updateDeportationMute(PLAYER, ID, "worse", END).join();
        this.calls.clear();

        Assertions.assertEquals(UpdateResult.UPDATED,
                this.integration.updateDeportationMute(PLAYER, ID, "worse", END.plusMillis(5)).join());

        Assertions.assertEquals(List.of(), this.calls);
    }

    @Test
    void aPermanentMuteThatIsAlreadyAsAskedIsNotEditedEither() {
        Assertions.assertEquals(UpdateResult.UPDATED,
                this.integration.updateDeportationMute(PLAYER, ID, "griefing", null).join());

        Assertions.assertEquals(List.of(), this.calls);
    }

    /** 0 is how LibertyBans writes "permanent" in seconds. */
    @Test
    void aPermanentMuteIsNotTakenForOneThatEndsAtTheEpoch() {
        this.reason = MuteText.deportation("griefing", Instant.EPOCH);

        this.integration.updateDeportationMute(PLAYER, ID, "griefing", Instant.EPOCH).join();

        Assertions.assertEquals(List.of("edit"), this.calls);
    }

    @Test
    void aNewEndAloneIsAnEdit() {
        this.reason = "Deportation: griefing (Expiry: 2099-01-02 03:04:05 UTC)";

        this.integration.updateDeportationMute(PLAYER, ID, "griefing", END).join();

        Assertions.assertEquals(END, this.endsAt);
    }

    @Test
    void endingAMuteSaysSoInItsReasonAndUndoesIt() {
        Assertions.assertTrue(this.integration.endDeportationMute(PLAYER, ID).join());

        Assertions.assertEquals(List.of("edit", "undo"), this.calls);
        Assertions.assertTrue(this.reason.startsWith("Deportation: griefing (Expiry: None) - Completed "), this.reason);
    }

    @Test
    void aMuteWhoseReasonCannotBeEditedIsUndoneAllTheSame() {
        this.editFailure = new IllegalStateException("Data too long for column 'reason'");

        Assertions.assertTrue(this.integration.endDeportationMute(PLAYER, ID).join());

        Assertions.assertEquals(List.of("edit", "undo"), this.calls);
    }

    @Test
    void aReasonWithoutRoomIsNotEditedBeforeTheUndo() {
        this.reason = "x".repeat(MuteText.LIMIT);

        Assertions.assertTrue(this.integration.endDeportationMute(PLAYER, ID).join());

        Assertions.assertEquals(List.of("undo"), this.calls);
    }

    @Test
    void aMuteThatIsGoneNeedsNoEnding() {
        this.active = false;

        Assertions.assertTrue(this.integration.endDeportationMute(PLAYER, ID).join());

        Assertions.assertEquals(List.of(), this.calls);
    }

    @Test
    void aMuteOfSomebodyElseIsLeftAloneAndReported() {
        this.victim = UUID.randomUUID();

        Assertions.assertFalse(this.integration.endDeportationMute(PLAYER, ID).join());

        Assertions.assertEquals(List.of(), this.calls);
    }

    @Test
    void theStateOfAMuteIsActiveNotActiveOrUnknown() {
        Assertions.assertEquals(MuteState.ACTIVE, this.integration.stateOf(PLAYER, ID).join());

        this.active = false;
        Assertions.assertEquals(MuteState.NOT_ACTIVE, this.integration.stateOf(PLAYER, ID).join());

        this.lookupFailure = new IllegalStateException("down");
        Assertions.assertEquals(MuteState.UNKNOWN, this.integration.stateOf(PLAYER, ID).join());
    }

    @Test
    void theStateOfSomebodyElsesMuteIsUnknown() {
        this.victim = UUID.randomUUID();

        Assertions.assertEquals(MuteState.UNKNOWN, this.integration.stateOf(PLAYER, ID).join());
    }
}
