package integration.testkit;

import domain.common.Position;

public final class Positions {

    private static final double KM_PER_DEGREE_OF_LATITUDE = 111.195;

    public static Position kmNorthOf(Position origin, double km) {
        return new Position(origin.latitude() + km / KM_PER_DEGREE_OF_LATITUDE, origin.longitude());
    }
}