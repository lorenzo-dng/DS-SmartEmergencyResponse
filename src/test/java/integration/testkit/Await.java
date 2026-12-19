package integration.testkit;

import io.vertx.core.Future;

import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;

import static org.junit.jupiter.api.Assertions.fail;

public final class Await {

    private static final long TIMEOUT_SECONDS = 5;
    private static final long POLL_INTERVAL_MS = 50;

    public static <T> T await(Future<T> future) throws Exception {
        return future.toCompletionStage().toCompletableFuture().get(TIMEOUT_SECONDS, TimeUnit.SECONDS);
    }

    public static void until(BooleanSupplier condition, long timeoutMs, String description) throws InterruptedException {
        long deadline = System.currentTimeMillis() + timeoutMs;
        while (!condition.getAsBoolean()) {
            if (System.currentTimeMillis() > deadline) {
                fail("Timeout while waiting for: " + description);
            }
            Thread.sleep(POLL_INTERVAL_MS);
        }
    }
}
