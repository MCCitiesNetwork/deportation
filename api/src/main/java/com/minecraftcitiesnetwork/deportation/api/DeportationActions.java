package com.minecraftcitiesnetwork.deportation.api;

import org.jetbrains.annotations.NotNull;

import java.util.UUID;
import java.util.concurrent.CompletableFuture;

/**
 * What another plugin may do to a deportation: lift it, or change its reason or its end. It cannot create one. Look it
 * up through Bukkit's services manager once Deportation has enabled:
 *
 * <pre>{@code
 * DeportationActions actions = Bukkit.getServicesManager().load(DeportationActions.class);
 * }</pre>
 *
 * <h2>Which deportation</h2>
 * Each action names the LibertyBans mute that records the deportation. When the player's deportation now has another
 * one, nothing changes and the answer is {@link ActionResult.Outcome#OTHER_DEPORTATION}.
 *
 * <h2>Threads</h2>
 * Both methods may be called from any thread and never block. The future completes on no particular thread, never
 * exceptionally, and does not need the main thread. Use the {@code Async} methods of the future with an executor of your
 * own, and do not wait for it on the main thread.
 *
 * <h2>When it completes</h2>
 * Once the deportation, its mute and the player's group are dealt with. The configured commands and the event follow on
 * the main thread, so {@link com.minecraftcitiesnetwork.deportation.api.event.PlayerDeportedEvent} or
 * {@link com.minecraftcitiesnetwork.deportation.api.event.PlayerUndeportedEvent} can fire after that.
 *
 * <p>With {@link ActionResult.Outcome#DONE}, {@link DeportationApi} on this server already shows the result, with the end
 * cut to milliseconds, unless something has happened since. Other servers on the same database follow within a few
 * seconds.
 *
 * <p>An action waits behind the player's other changes, so it can take seconds. A caller that stops waiting does not
 * cancel it.
 *
 * <h2>When the server stops</h2>
 * Deportation waits up to 15 seconds for actions that have started, and those are answered. A later call answers
 * {@link ActionResult.Outcome#FAILED}, or not at all. No answer means that the result is not known, never that nothing
 * was done.
 */
public interface DeportationActions {

    /**
     * The longest reason that {@link DeportationChange} takes, as {@link String#length()} counts.
     *
     * <p>It is what fits in the mute beside the text that Deportation adds. A longer reason can only come from a
     * command. {@link Deportation#reason()} always has the whole of it, but the mute has its first 172 characters, or
     * 171 when 172 would split a surrogate pair, followed by {@code …} (U+2026). Where it is cut does not change when
     * the end changes or the player is released. Versions before 2.3.0 did not shorten.
     */
    int MAX_REASON_LENGTH = 173;

    /**
     * Ends a deportation, as {@code /undeport} does. It works when the mute has already been ended.
     *
     * @param muteId   the LibertyBans ID of the mute that records it
     * @param operator who is lifting it
     */
    @NotNull CompletableFuture<ActionResult> lift(@NotNull UUID player, long muteId, @NotNull ActionOperator operator);

    /**
     * Changes the reason, the end or both, on the deportation and on its mute. Unlike deporting the player again, it
     * leaves their group alone and does not run {@code deport-commands}. The player is told.
     *
     * <p>Asking for what is already so answers {@link ActionResult.Outcome#DONE} without an entry in the history or an
     * event, and repairs the mute if an earlier change could not update it and it is still active.
     *
     * @param muteId   the LibertyBans ID of the mute that records it
     * @param operator who is changing it
     */
    @NotNull CompletableFuture<ActionResult> change(@NotNull UUID player, long muteId, @NotNull DeportationChange change,
                                                    @NotNull ActionOperator operator);
}
