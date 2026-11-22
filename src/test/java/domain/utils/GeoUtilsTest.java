package domain.utils;

import domain.common.Position;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

// unit tests
public class GeoUtilsTest {

    private static final Position MILAN = new Position(45.4642, 9.1900);
    private static final Position ROME = new Position(41.9028, 12.4964);
    private static final double MILAN_ROME_DISTANCE_KM = 477.0;
    private static final double DISTANCE_TOLERANCE_KM = 1.0; // tolleranza

    @Test
    void haversine_milanToRome_matchesKnownDistance() {
        assertEquals(MILAN_ROME_DISTANCE_KM, GeoUtils.haversine(MILAN, ROME), DISTANCE_TOLERANCE_KM);
    }
}
