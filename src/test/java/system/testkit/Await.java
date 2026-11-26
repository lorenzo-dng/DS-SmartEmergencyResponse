package system.testkit;

import java.time.Duration;

import static org.junit.jupiter.api.Assertions.fail;

// controlla a intervalli regolari che una condizione diventa vera
public final class Await {

    private static final long POLL_INTERVAL_MS = 1_000; // ogni controllo può copiare un db da un container: non serve farlo più spesso
    @FunctionalInterface
    public interface Condition {
        boolean isTrue() throws Exception;
    }

    // esegue polling fino a un determinato istante di scadenza
    @SuppressWarnings("BusyWait")
    public static void await(Condition condition, Duration timeout, String description) throws Exception {
        long deadlineNanos = System.nanoTime() + timeout.toNanos(); // calcola l'istante di scadenza (tempo adesso + tempo passato come parametro)
        while (!condition.isTrue()) { // esegue la condizione passata come parametro
            if (System.nanoTime() > deadlineNanos) { // se l'istante di scadenza è stato superato
                fail("Timeout while waiting for: " + description); // il test fallisce
            }
            Thread.sleep(POLL_INTERVAL_MS); // ferma il thread di test per 1 sec
        }
    }
}