package io.github.ajetli.subway.realtime;

import static org.junit.jupiter.api.Assertions.assertEquals;

import io.github.ajetli.subway.TestDatabase;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class LivePositionStoreTest {

    private static final LocalDate MONDAY = LocalDate.of(2026, 11, 23);
    private static final Instant EIGHT_AM = Instant.parse("2026-11-23T13:00:00Z");

    private TestDatabase database;
    private LivePositionStore store;

    @BeforeEach
    void createDatabase() throws Exception {
        database = TestDatabase.create();
        store = new LivePositionStore(database.config());
    }

    @AfterEach
    void dropDatabase() throws Exception {
        // Without Postgres, TestDatabase.create() skips the test before setup finishes, so this can still be null.
        if (database != null) {
            database.close();
        }
    }

    @Test
    void loadsBackWhatItSaved() throws Exception {
        LivePosition position = position("046450_G..S14R", MONDAY, "F25S", TrainStatus.STOPPED_AT, EIGHT_AM);

        store.save(List.of(position));

        assertEquals(List.of(position), store.loadAll());
    }

    @Test
    void keepsOneRowPerTrainWithItsNewestPosition() throws Exception {
        LivePosition atFifteenSt = position("046450_G..S14R", MONDAY, "F25S", TrainStatus.STOPPED_AT, EIGHT_AM);
        LivePosition headingOn = position("046450_G..S14R", MONDAY, "F26S", TrainStatus.IN_TRANSIT_TO, EIGHT_AM.plusSeconds(15));

        store.save(List.of(atFifteenSt));
        store.save(List.of(headingOn));

        assertEquals(List.of(headingOn), store.loadAll());
    }

    @Test
    void anOlderReportDoesNotOverwriteANewerOne() throws Exception {
        LivePosition newer = position("046450_G..S14R", MONDAY, "F26S", TrainStatus.IN_TRANSIT_TO, EIGHT_AM.plusSeconds(15));
        LivePosition older = position("046450_G..S14R", MONDAY, "F25S", TrainStatus.STOPPED_AT, EIGHT_AM);

        store.save(List.of(newer));
        store.save(List.of(older));

        assertEquals(List.of(newer), store.loadAll());
    }

    @Test
    void theSameLiveIdOnTwoDaysIsTwoTrains() throws Exception {
        store.save(List.of(
                position("046450_G..S14R", MONDAY, "F25S", TrainStatus.STOPPED_AT, EIGHT_AM),
                position("046450_G..S14R", MONDAY.plusDays(1), "G22S", TrainStatus.STOPPED_AT, EIGHT_AM)));

        assertEquals(2, store.loadAll().size());
    }

    @Test
    void deletesOnlyTrainsNotSeenSinceTheCutoff() throws Exception {
        LivePosition finishedRun = position("040000_G..S14R", MONDAY, "F27S", TrainStatus.STOPPED_AT, EIGHT_AM);
        LivePosition stillRunning = position("046450_G..S14R", MONDAY, "F25S", TrainStatus.STOPPED_AT, EIGHT_AM.plusSeconds(600));
        store.save(List.of(finishedRun, stillRunning));

        int deleted = store.deleteNotSeenSince(EIGHT_AM.plusSeconds(300));

        assertEquals(1, deleted);
        assertEquals(List.of(stillRunning), store.loadAll());
    }

    // seenInFeedAt matches the position time here, as when a train's position changes in the newest feed.
    private static LivePosition position(String tripId, LocalDate startDate, String stopId, TrainStatus status, Instant time) {
        return new LivePosition(tripId, "G", startDate, stopId, status, time, time, true);
    }
}
