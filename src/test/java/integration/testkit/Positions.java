package integration.testkit;

import domain.common.Position;

public final class Positions {

    private static final double KM_PER_DEGREE_OF_LATITUDE = 111.195; // km per 1 grado di latitudine

    // restituisce la posizione a nord o a sud di quella indicata (nord se km > 0, sud se km < 0), alla distanza in km richiesta (serve per posizionare un veicolo rispetto ad una posizione di origine)
    public static Position kmNorthOf(Position origin, double km) {
        return new Position(origin.latitude() + km / KM_PER_DEGREE_OF_LATITUDE, origin.longitude());
    }
}