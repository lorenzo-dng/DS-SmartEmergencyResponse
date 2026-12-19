package node.topology;

import domain.zone.Zone;
import domain.zone.ZoneId;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

public class ZoneGridFactory {

    public static Map<ZoneId, Zone> buildGrid(int rows, int cols, double mapLatMin, double mapLatMax, double mapLonMin, double mapLonMax) {
        double cellHeight = (mapLatMax - mapLatMin) / rows;
        double cellWidth = (mapLonMax - mapLonMin) / cols;
        Map<ZoneId, Zone> grid = new HashMap<>();
        for (int row = 0; row < rows; row++) {
            for (int col = 0; col < cols; col++) {
                ZoneId id = zoneIdOf(row, col);
                double latMin = mapLatMin + row * cellHeight;
                double latMax = mapLatMin + (row + 1) * cellHeight;
                double lonMin = mapLonMin + col * cellWidth;
                double lonMax = mapLonMin + (col + 1) * cellWidth;
                boolean isTopRow = (row == rows - 1);
                boolean isRightCol = (col == cols - 1);
                Set<ZoneId> neighbors = new HashSet<>();
                if (row > 0) neighbors.add(zoneIdOf(row - 1, col));
                if (row < rows - 1) neighbors.add(zoneIdOf(row + 1, col));
                if (col > 0) neighbors.add(zoneIdOf(row, col - 1));
                if (col < cols - 1) neighbors.add(zoneIdOf(row, col + 1));
                grid.put(id, new Zone(id, latMin, latMax, lonMin, lonMax, isTopRow, isRightCol, neighbors));
            }
        }
        return grid;
    }

    public static ZoneId zoneIdOf(int row, int col) {
        return new ZoneId("zone-" + row + "-" + col);
    }
}