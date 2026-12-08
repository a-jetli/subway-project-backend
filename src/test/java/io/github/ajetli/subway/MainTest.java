package io.github.ajetli.subway;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

class MainTest {

    @Test
    void aTimerTaskThatThrowsAnErrorKeepsRunning() throws Exception {
        AtomicInteger runs = new AtomicInteger();
        Runnable alwaysFails = () -> {
            runs.incrementAndGet();
            throw new StackOverflowError("simulated");
        };
        ScheduledExecutorService timer = Executors.newSingleThreadScheduledExecutor();
        try (StderrCapture log = new StderrCapture()) {
            timer.scheduleWithFixedDelay(Main.keepTimerAlive("Test task", alwaysFails), 0, 10, TimeUnit.MILLISECONDS);
            Thread.sleep(200);
            timer.shutdownNow();
            assertTrue(timer.awaitTermination(2, TimeUnit.SECONDS));

            assertTrue(runs.get() >= 3, "the timer stopped after " + runs.get() + " runs");
            assertTrue(log.text().contains("Test task failed, will run again next time"));
        }
    }

    @Test
    void aTaskThatWorksRunsNormally() {
        AtomicInteger runs = new AtomicInteger();
        Runnable guarded = Main.keepTimerAlive("Test task", runs::incrementAndGet);

        assertDoesNotThrow(guarded::run);
        assertEquals(1, runs.get());
    }
}
