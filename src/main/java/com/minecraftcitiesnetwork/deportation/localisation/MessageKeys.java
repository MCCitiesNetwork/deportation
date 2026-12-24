package com.minecraftcitiesnetwork.deportation.localisation;


/**
 * Every key present in {@code language.yml}, as a compile-time constant.
 *
 * <p>The constant name is the SCREAMING_SNAKE_CASE form of the dashed yml key. Adding a message
 * means adding it in <em>both</em> places; {@code MessageKeysTest} fails the build if the two ever
 * drift apart, in either direction.
 *
 * <p>The shipped {@code language.yml} is the single source of truth for the default <em>text</em> —
 * defaults are deliberately not duplicated as string literals here. A key the operator's file lacks
 * takes the jar's text in memory, and {@code ConfigManager} logs a warning naming it.
 */
public final class MessageKeys {

    private MessageKeys() {
    }

    // Command feedback
    public static final String NO_PERMISSION = "no-permission";
    public static final String SYNTAX_ERROR = "syntax-error";
    public static final String INVALID_TIME_FORMAT = "invalid-time-format";
    public static final String PLAYER_NOT_FOUND = "player-not-found";
    public static final String PLAYER_DEPORTED = "player-deported";
    public static final String PLAYER_DEPORTED_NOTIFICATION = "player-deported-notification";
    public static final String DEPORTATION_CHANGED_NOTIFICATION = "deportation-changed-notification";
    public static final String STAFF_DEPORTATION_NOTIFICATION = "staff-deportation-notification";
    public static final String PLAYER_NOT_DEPORTED = "player-not-deported";
    public static final String PLAYER_UNDEPORTED = "player-undeported";

    /**
     * Confirms an amendment to an existing deportation. Deporting an already-deported player is an
     * amend, not a refusal, so there is no "already deported" message to send.
     */
    public static final String DEPORTATION_UPDATED = "deportation-updated";

    /** Generic failure message; its {@code <message>} slot is always {@link #ERROR_DETAIL}. */
    public static final String ERROR = "error";
    public static final String ERROR_DETAIL = "error-detail";

    // /deportation reload
    public static final String RELOAD_SUCCESS = "reload-success";
    public static final String RELOAD_FAILED = "reload-failed";

    /**
     * Shown to the acting staff member <em>in addition</em> to a success message, when the
     * deportation or release was stored but something around it needs their attention. Carries the
     * detail in a {@code <message>} slot.
     */
    public static final String DEPORT_WARNING = "deport-warning";

    // One per DeportWarning case; each fills the <message> slot of DEPORT_WARNING.
    public static final String DEPORT_WARNING_MUTES_ENDED = "deport-warning-mutes-ended";
    public static final String DEPORT_WARNING_MUTE_NOT_CREATED = "deport-warning-mute-not-created";
    public static final String DEPORT_WARNING_MUTE_NOT_UPDATED = "deport-warning-mute-not-updated";
    public static final String DEPORT_WARNING_GROUP_MISSING = "deport-warning-group-missing";
    public static final String DEPORT_WARNING_GROUP_NOT_APPLIED = "deport-warning-group-not-applied";
    public static final String DEPORT_WARNING_MUTE_NOT_ENDED = "deport-warning-mute-not-ended";
    public static final String DEPORT_WARNING_GROUP_NOT_REMOVED = "deport-warning-group-not-removed";

    /** Fills {@code <sender>} of {@link #STAFF_DEPORTATION_NOTIFICATION} when the console acted. */
    public static final String SENDER_CONSOLE = "sender-console";

    // Restriction denials (one per config `restrictions:` toggle that can notify the player)
    public static final String CANNOT_USE_COMMANDS = "cannot-use-commands";
    public static final String CANNOT_BREAK_BLOCKS = "cannot-break-blocks";
    public static final String CANNOT_PLACE_BLOCKS = "cannot-place-blocks";
    public static final String CANNOT_INTERACT = "cannot-interact";
    public static final String CANNOT_CHAT = "cannot-chat";
    public static final String CANNOT_USE_INVENTORY = "cannot-use-inventory";
    public static final String CANNOT_PICKUP_ITEMS = "cannot-pickup-items";
    public static final String CANNOT_DROP_ITEMS = "cannot-drop-items";
    public static final String CANNOT_EDIT_SIGNS = "cannot-edit-signs";
    public static final String CANNOT_EDIT_BOOKS = "cannot-edit-books";

    // Lifecycle notifications
    public static final String DEPORTATION_EXPIRED = "deportation-expired";

    /**
     * Sent to the player when a staff member lifted their deportation early, as opposed to
     * {@link #DEPORTATION_EXPIRED} for one that ran its course. Both are delivered by
     * {@code DeportationNotificationListener}, so no release path can forget to send one.
     */
    public static final String DEPORTATION_LIFTED = "deportation-lifted";
    public static final String REMINDER_MESSAGE = "reminder-message";
    public static final String DEPORTATION_ACTIONBAR = "deportation-actionbar";

    // /checkdeport
    public static final String CHECK_NOT_DEPORTED = "check-not-deported";
    public static final String CHECK_DEPORTATION_STATUS = "check-deportation-status";
    public static final String ALTS_DEPORTED_HEADER = "alts-deported-header";
    public static final String ALTS_DEPORTED_LINE = "alts-deported-line";

    // Used by MessageContainer.remaining and MessageContainer.duration; call those.
    public static final String TIME_PERMANENT = "time-permanent";
    public static final String TIME_EXPIRED = "time-expired";

    /** Fills the {@code <status>} slot of {@link #CHECK_DEPORTATION_STATUS} for an online player. */
    public static final String STATUS_ONLINE = "status-online";

    /** Fills the {@code <status>} slot of {@link #CHECK_DEPORTATION_STATUS} for an offline player. */
    public static final String STATUS_OFFLINE = "status-offline";

    /** Fills the {@code <id>} slot of {@link #CHECK_DEPORTATION_STATUS} when there is no punishment. */
    public static final String ID_UNAVAILABLE = "id-unavailable";

    // /checkdeport history section. Fed from `deportation_history`, which is never pruned, so this
    // survives every undeport, expiry and re-deport.

    /** Header for the recent-history block; sent only when there is at least one entry. */
    public static final String HISTORY_HEADER = "history-header";

    /**
     * One history entry. Slots: {@code <event>} (one of the {@code history-event-*} keys),
     * {@code <operator>}, {@code <when>} and {@code <reason>}. The reason is stored, staff-typed
     * text, so it goes in through {@code MessageContainer.value}.
     */
    public static final String HISTORY_LINE = "history-line";

    /**
     * Fills the {@code <operator>} slot of {@link #HISTORY_LINE} when the entry has no operator -
     * the console, or an automatic expiry, where nothing "acted".
     */
    public static final String HISTORY_OPERATOR_CONSOLE = "history-operator-console";

    public static final String HISTORY_EVENT_DEPORT = "history-event-deport";
    public static final String HISTORY_EVENT_AMEND = "history-event-amend";
    public static final String HISTORY_EVENT_UNDEPORT = "history-event-undeport";
    public static final String HISTORY_EVENT_EXPIRE = "history-event-expire";
}
