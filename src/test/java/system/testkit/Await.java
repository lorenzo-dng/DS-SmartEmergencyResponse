package system.testkit;

import java.time.Duration;

import static org.junit.jupiter.api.Assertions.fail;

public final class Await {

    private static final long POLL_INTERVAL_MS = 1_000;

    @FunctionalInterface
    public interface Condition {
        boolean isTrue() throws Exception;
    }

    @SuppressWarnings("BusyWait")
    public static void await(Condition condition, Duration timeout, String description) throws Exception {
        long deadlineNanos = System.nanoTime() + timeout.toNanos();
        while (!condition.isTrue()) {
            if (System.nanoTime() > deadlineNanos) {
                fail("Timeout while waiting for: " + description);
            }
            Thread.sleep(POLL_INTERVAL_MS);
        }
    }
}