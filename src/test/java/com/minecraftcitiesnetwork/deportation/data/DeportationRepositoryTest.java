package com.minecraftcitiesnetwork.deportation.data;

import com.minecraftcitiesnetwork.deportation.CapturingLogger;
import com.minecraftcitiesnetwork.deportation.concurrent.Async;
import com.minecraftcitiesnetwork.deportation.data.maria.AbstractDatabaseTest;
import com.minecraftcitiesnetwork.deportation.data.maria.MariaDatabase;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.TimeZone;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ForkJoinPool;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.logging.Level;

class DeportationRepositoryTest extends AbstractDatabaseTest {

    private static final String SCHEMA = "repository_test";
    private static final UUID PLAYER = UUID.fromString("11111111-2222-3333-4444-555555555555");
    private static final UUID STAFF = UUID.fromString("99999999-8888-7777-6666-555555555555");

    private static DeportationRepository repository;

    @BeforeAll
    static void migrate() throws SQLException {
        recreateSchema(SCHEMA);
        repository = repository(SCHEMA);
        repository.initialize();
    }

    @AfterAll
    static void close() {
        repository.close();
    }

    @BeforeEach
    void truncate() throws SQLException {
        execute(SCHEMA, "TRUNCATE TABLE deported_players", "TRUNCATE TABLE deportation_history");
    }

    private static @NotNull Instant now() {
        return Instant.now().truncatedTo(ChronoUnit.SECONDS);
    }

    private static @NotNull DeportedPlayer deported(@NotNull String reason, @Nullable Instant releaseAt,
                                                    @Nullable Long muteId, @NotNull Instant createdAt) {
        return new DeportedPlayer(PLAYER, "Steve", reason, releaseAt, muteId, createdAt, "deported");
    }

    @Test
    void aTemporaryDeportationIsReadBackExactly() throws SQLException {
        DeportedPlayer record = deported("griefing", Instant.ofEpochMilli(1_900_000_000_123L), 42L, now());

        repository.saveWithHistory(record, HistoryEventType.DEPORT, STAFF);

        Assertions.assertEquals(List.of(record), repository.loadAll());
    }

    @Test
    void oneDeportationCanBeFoundByItsPlayer() throws SQLException {
        DeportedPlayer record = deported("griefing", Instant.ofEpochMilli(1_900_000_000_123L), 42L, now());
        repository.saveWithHistory(record, HistoryEventType.DEPORT, STAFF);

        Assertions.assertEquals(record, repository.find(PLAYER));
        Assertions.assertNull(repository.find(STAFF));
    }

    @Test
    void aPermanentDeportationWithoutAMuteStoresNullsNotSentinels() throws SQLException {
        DeportedPlayer record = deported("griefing", null, null, now());

        repository.saveWithHistory(record, HistoryEventType.DEPORT, null);

        Assertions.assertEquals(List.of(record), repository.loadAll());
        Assertions.assertEquals(List.of("1"), column(SCHEMA, """
                SELECT COUNT(*) FROM deported_players
                WHERE time_to_release IS NULL AND libertybans_punishment_id IS NULL
                """));
    }

    @Test
    void anAmendmentKeepsTheOriginalCreationTime() throws SQLException {
        Instant original = now().minus(3, ChronoUnit.DAYS);
        repository.saveWithHistory(deported("first", null, 1L, original), HistoryEventType.DEPORT, STAFF);

        repository.saveWithHistory(deported("second", null, 2L, now()), HistoryEventType.AMEND, STAFF);

        Assertions.assertEquals(List.of(deported("second", null, 2L, original)), repository.loadAll());
    }

    @Test
    void unicodeAndMarkupInAReasonSurvive() throws SQLException {
        String reason = "désolé ✦ 🚫 <click:run_command:'/op me'>x</click> '); DROP TABLE deported_players; --";
        repository.saveWithHistory(deported(reason, null, null, now()), HistoryEventType.DEPORT, null);

        Assertions.assertEquals(reason, repository.loadAll().getFirst().reason());
    }

    @Test
    void aDeleteRemovesTheRowAndRecordsWhoDidIt() throws SQLException {
        DeportedPlayer record = deported("griefing", null, null, now());
        repository.saveWithHistory(record, HistoryEventType.DEPORT, null);

        Assertions.assertTrue(repository.deleteWithHistory(record, HistoryEventType.UNDEPORT, STAFF));

        Assertions.assertEquals(List.of(), repository.loadAll());
        List<DeportationHistoryEntry> history = repository.historyFor(PLAYER, 10);
        Assertions.assertEquals(List.of(HistoryEventType.UNDEPORT, HistoryEventType.DEPORT),
                history.stream().map(DeportationHistoryEntry::eventType).toList());
        Assertions.assertEquals(STAFF, history.getFirst().operatorUuid());
        Assertions.assertNull(history.getLast().operatorUuid());
    }

    @Test
    void deletingAnAbsentRowWritesNoHistory() throws SQLException {
        DeportedPlayer never = deported("griefing", null, null, now());

        Assertions.assertFalse(repository.deleteWithHistory(never, HistoryEventType.UNDEPORT, STAFF));

        Assertions.assertEquals(List.of(), repository.historyFor(PLAYER, 10));
    }

    @Test
    void anExpiryDoesNotDeleteADeportationThatWasExtendedMeanwhile() throws SQLException {
        Instant past = Instant.now().minusSeconds(5);
        DeportedPlayer expired = deported("griefing", past, null, now());
        DeportedPlayer extended = deported("griefing", past.plusSeconds(600), null, expired.createdAt());
        repository.saveWithHistory(expired, HistoryEventType.DEPORT, null);
        repository.saveWithHistory(extended, HistoryEventType.AMEND, null);

        Assertions.assertFalse(repository.deleteWithHistory(expired, HistoryEventType.EXPIRE, null));
        Assertions.assertEquals(extended, repository.find(PLAYER));

        Assertions.assertTrue(repository.deleteWithHistory(extended, HistoryEventType.EXPIRE, null));
        Assertions.assertNull(repository.find(PLAYER));
    }

    private static @NotNull DeportedPlayer withReason(@NotNull DeportedPlayer row, @NotNull String reason) {
        return new DeportedPlayer(row.uuid(), row.playerName(), reason, row.releaseAt(), row.libertyBansPunishmentId(),
                row.createdAt(), row.group());
    }

    private static @NotNull List<HistoryEventType> events() throws SQLException {
        return repository.historyFor(PLAYER, 10).stream().map(DeportationHistoryEntry::eventType).toList();
    }

    @Test
    void aLiftEndsTheDeportationWithTheSameMute() throws SQLException {
        DeportedPlayer record = deported("griefing", null, 7L, now());
        repository.saveWithHistory(record, HistoryEventType.DEPORT, null);

        Assertions.assertEquals(record, repository.liftWithHistory(PLAYER, 7L, STAFF));

        Assertions.assertNull(repository.find(PLAYER));
        Assertions.assertEquals(List.of(HistoryEventType.UNDEPORT, HistoryEventType.DEPORT), events());
        Assertions.assertEquals(STAFF, repository.historyFor(PLAYER, 1).getFirst().operatorUuid());
    }

    @Test
    void aLiftLeavesADeportationWithAnotherMuteOrNone() throws SQLException {
        for (Long current : new Long[]{8L, null}) {
            DeportedPlayer replaced = deported("again", null, current, now());
            execute(SCHEMA, "DELETE FROM deported_players");
            repository.saveWithHistory(replaced, HistoryEventType.DEPORT, null);

            Assertions.assertNull(repository.liftWithHistory(PLAYER, 7L, STAFF));

            Assertions.assertEquals(replaced, repository.find(PLAYER));
        }
        Assertions.assertEquals(List.of(HistoryEventType.DEPORT, HistoryEventType.DEPORT), events());
    }

    @Test
    void aLiftOfNobodyWritesNothing() throws SQLException {
        Assertions.assertNull(repository.liftWithHistory(PLAYER, 7L, STAFF));

        Assertions.assertEquals(List.of(), events());
    }

    @Test
    void aLiftWhoseHistoryCannotBeWrittenIsRolledBack() throws SQLException {
        DeportedPlayer stored = deported("griefing", null, 7L, now());
        repository.saveWithHistory(stored, HistoryEventType.DEPORT, null);
        execute(SCHEMA, "RENAME TABLE deportation_history TO deportation_history_hidden");
        try {
            Assertions.assertThrows(SQLException.class, () -> repository.liftWithHistory(PLAYER, 7L, STAFF));
            Assertions.assertEquals(stored, repository.find(PLAYER));
        } finally {
            execute(SCHEMA, "RENAME TABLE deportation_history_hidden TO deportation_history");
        }
    }

    @Test
    void aChangeStartsFromWhatIsStoredAndIsRecorded() throws SQLException {
        DeportedPlayer stored = deported("first", Instant.ofEpochMilli(1_900_000_000_123L), 7L, now());
        repository.saveWithHistory(stored, HistoryEventType.DEPORT, null);

        DeportedPlayer changed = repository.changeWithHistory(PLAYER, row -> withReason(row, "second"), STAFF);

        Assertions.assertEquals(withReason(stored, "second"), changed);
        Assertions.assertEquals(changed, repository.find(PLAYER));
        DeportationHistoryEntry latest = repository.historyFor(PLAYER, 1).getFirst();
        Assertions.assertEquals(HistoryEventType.AMEND, latest.eventType());
        Assertions.assertEquals("second", latest.reason());
        Assertions.assertEquals(STAFF, latest.operatorUuid());
    }

    @Test
    void aChangeToTheSameWritesNothing() throws SQLException {
        DeportedPlayer stored = deported("first", null, 7L, now());
        repository.saveWithHistory(stored, HistoryEventType.DEPORT, null);

        Assertions.assertEquals(stored, repository.changeWithHistory(PLAYER, row -> row, STAFF));

        Assertions.assertEquals(List.of(HistoryEventType.DEPORT), events());
    }

    @Test
    void aChangeCreatesNoDeportation() throws SQLException {
        Assertions.assertNull(repository.changeWithHistory(PLAYER, row -> withReason(row, "second"), STAFF));

        Assertions.assertNull(repository.find(PLAYER));
        Assertions.assertEquals(List.of(), events());
    }

    @Test
    void aChangeWaitsForAReleaseInProgressOnAnotherServerAndDoesNotUndoIt() throws Exception {
        repository.saveWithHistory(deported("first", null, 7L, now()), HistoryEventType.DEPORT, null);
        try (Connection other = connect(SCHEMA); Statement statement = other.createStatement()) {
            other.setAutoCommit(false);
            statement.execute("DELETE FROM deported_players");
            CompletableFuture<DeportedPlayer> change = Async.call(
                    () -> repository.changeWithHistory(PLAYER, row -> withReason(row, "second"), STAFF),
                    ForkJoinPool.commonPool());
            Assertions.assertThrows(TimeoutException.class, () -> change.get(500, TimeUnit.MILLISECONDS));

            other.commit();

            Assertions.assertNull(change.get(10, TimeUnit.SECONDS));
        }
        Assertions.assertNull(repository.find(PLAYER));
    }

    @Test
    void aChangeWhoseHistoryCannotBeWrittenIsRolledBack() throws SQLException {
        DeportedPlayer stored = deported("first", null, 7L, now());
        repository.saveWithHistory(stored, HistoryEventType.DEPORT, null);
        execute(SCHEMA, "RENAME TABLE deportation_history TO deportation_history_hidden");
        try {
            Assertions.assertThrows(SQLException.class,
                    () -> repository.changeWithHistory(PLAYER, row -> withReason(row, "second"), STAFF));
            Assertions.assertEquals(stored, repository.find(PLAYER));
        } finally {
            execute(SCHEMA, "RENAME TABLE deportation_history_hidden TO deportation_history");
        }
    }

    @Test
    void aFailedHistoryInsertRollsTheDeportationBack() throws SQLException {
        execute(SCHEMA, "RENAME TABLE deportation_history TO deportation_history_hidden");
        try {
            Assertions.assertThrows(SQLException.class, () -> repository.saveWithHistory(
                    deported("griefing", null, null, now()), HistoryEventType.DEPORT, null));
            Assertions.assertEquals(List.of(), repository.loadAll());
        } finally {
            execute(SCHEMA, "RENAME TABLE deportation_history_hidden TO deportation_history");
        }
    }

    /** The database runs in UTC here. A game server need not. */
    @Test
    void historyTimesAreRightWhenTheServerIsInAnotherTimeZone() throws SQLException {
        TimeZone original = TimeZone.getDefault();
        TimeZone.setDefault(TimeZone.getTimeZone("Australia/Perth"));
        try (DeportationRepository elsewhere = repository(SCHEMA)) {
            elsewhere.saveWithHistory(deported("griefing", null, null, now()), HistoryEventType.DEPORT, null);

            Duration error = Duration.between(elsewhere.historyFor(PLAYER, 1).getFirst().occurredAt(),
                    Instant.now()).abs();

            Assertions.assertTrue(error.compareTo(Duration.ofMinutes(1)) < 0, "off by " + error);
        } finally {
            TimeZone.setDefault(original);
        }
    }

    @Test
    void historyIsLimitedToTheNewest() throws SQLException {
        for (int index = 0; index < 4; index++) {
            repository.saveWithHistory(deported("r" + index, null, null, now()), HistoryEventType.AMEND, null);
        }

        Assertions.assertEquals(List.of("r3", "r2", "r1"),
                repository.historyFor(PLAYER, 3).stream().map(DeportationHistoryEntry::reason).toList());
    }

    @Test
    void aRowWithAMalformedUuidIsSkippedAndReportedAtStartup() throws SQLException {
        execute(SCHEMA, "INSERT INTO deported_players (uuid, reason) VALUES ('not-a-uuid', 'x')");
        DeportedPlayer good = deported("griefing", null, null, now());
        repository.saveWithHistory(good, HistoryEventType.DEPORT, null);
        CapturingLogger log = new CapturingLogger();
        try (DeportationRepository restarted =
                     new DeportationRepository(new MariaDatabase(settings(SCHEMA), log.logger()), log.logger())) {
            restarted.initialize();
        }

        Assertions.assertEquals(List.of(good), repository.loadAll());
        Assertions.assertTrue(log.logged(Level.SEVERE, "[not-a-uuid]"), log.all());
    }

    @Test
    void aRowWithoutANameStaysWithoutOne() throws SQLException {
        DeportedPlayer nameless = new DeportedPlayer(PLAYER, null, "x", null, null, now(), null);
        repository.saveWithHistory(nameless, HistoryEventType.DEPORT, null);
        Assertions.assertEquals(nameless, repository.find(PLAYER));

        Assertions.assertTrue(repository.deleteWithHistory(nameless, HistoryEventType.UNDEPORT, null));

        Assertions.assertEquals(List.of("2"),
                column(SCHEMA, "SELECT COUNT(*) FROM deportation_history WHERE player_name IS NULL"));
    }

    @Test
    void aBlankNameIsNone() throws SQLException {
        execute(SCHEMA, "INSERT INTO deported_players (uuid, player_name, reason) VALUES ('" + PLAYER + "', ' ', 'x')");

        Assertions.assertNull(repository.find(PLAYER).playerName());
    }

    @Test
    void theGroupIsStoredAndMayBeMissing() throws SQLException {
        DeportedPlayer moved = new DeportedPlayer(PLAYER, "Steve", "x", null, null, now(), "jail");
        DeportedPlayer unknown = new DeportedPlayer(STAFF, "Alex", "x", null, null, now(), null);

        repository.saveWithHistory(deported("x", null, null, moved.createdAt()), HistoryEventType.DEPORT, null);
        repository.saveWithHistory(moved, HistoryEventType.AMEND, null);
        repository.saveWithHistory(unknown, HistoryEventType.DEPORT, null);

        Assertions.assertEquals(moved, repository.find(PLAYER));
        Assertions.assertEquals(unknown, repository.find(STAFF));
    }
}
