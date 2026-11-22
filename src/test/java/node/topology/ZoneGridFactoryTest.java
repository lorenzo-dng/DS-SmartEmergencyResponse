package node.topology;

import domain.common.Position;
import domain.zone.Zone;
import domain.zone.ZoneId;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static node.topology.ZoneGridFactory.zoneIdOf;
import static org.junit.jupiter.api.Assertions.assertEquals;

// unit tests
public class ZoneGridFactoryTest {

    @Test
    void everyBorderPoint_belongsToExactlyOneZone() {
        // griglia 2x2
        Map<ZoneId, Zone> grid = ZoneGridFactory.buildGrid(2, 2, 0.0, 2.0, 0.0, 4.0);
        List<Position> borderPoints = List.of(
                new Position(0.0, 0.0), new Position(0.0, 4.0), new Position(2.0, 0.0), new Position(2.0, 4.0), // angoli della mappa
                new Position(0.0, 1.0), new Position(2.0, 1.0), new Position(1.0, 0.0), new Position(1.0, 4.0), // punti sui bordi esterni della mappa
                new Position(1.0, 1.0), new Position(0.5, 2.0), // punti tra i bordi tra le zone della mappa
                new Position(1.0, 2.0)); // punto in cui si incontrano tutte e quattro le zone
        for (Position point : borderPoints) { // per ogni punto
            long zonesContainingPoint = grid.values().stream().filter(zone -> zone.contains(point)).count();
            assertEquals(1, zonesContainingPoint, "The point " + point + " belongs to " + zonesContainingPoint + " zones");
        }
    }

    @Test
    void zonesAreNeighborsOnlyWhenAdjacent_diagonalsExcluded() {
        int size = 3;
        Map<ZoneId, Zone> grid = ZoneGridFactory.buildGrid(size, size, 0.0, 3.0, 0.0, 3.0);
        for (int row1 = 0; row1 < size; row1++) {
            for (int col1 = 0; col1 < size; col1++) {
                for (int row2 = 0; row2 < size; row2++) {
                    for (int col2 = 0; col2 < size; col2++) {
                        boolean expected = Math.abs(row1 - row2) + Math.abs(col1 - col2) == 1; // sono vicine solo se differiscono di 1 in una sola coordinata
                        boolean actual = grid.get(zoneIdOf(row1, col1)).getNeighbors().contains(zoneIdOf(row2, col2));
                        assertEquals(expected, actual, "zone-" + row1 + "-" + col1 + " relative to zone-" + row2 + "-" + col2);
                    }
                }
            }
        }
    }
}