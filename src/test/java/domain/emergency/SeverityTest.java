package domain.emergency;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

// unit tests
public class SeverityTest {

    private static final long MINUTE_MS = 60_000L;

    @Test
    void low_belowTenMinutesOfAging_staysLow() {
        assertEquals(Severity.LOW, Severity.LOW.effectiveSeverity(10 * MINUTE_MS - 1));
    }

    @Test
    void low_atTenMinutesOfAging_becomesMedium() {
        assertEquals(Severity.MEDIUM, Severity.LOW.effectiveSeverity(10 * MINUTE_MS));
    }

    @Test
    void low_atTwentyMinutesOfAging_becomesHigh() {
        assertEquals(Severity.HIGH, Severity.LOW.effectiveSeverity(20 * MINUTE_MS));
    }

    @Test
    void medium_atTenMinutesOfAging_becomesHigh() {
        assertEquals(Severity.HIGH, Severity.MEDIUM.effectiveSeverity(10 * MINUTE_MS));
    }
}
