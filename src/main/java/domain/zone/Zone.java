package domain.zone;

import domain.common.Position;

import java.util.Collections;
import java.util.HashSet;
import java.util.Set;

public class Zone {

    private final ZoneId id;
    private final double latMin, latMax;
    private final double lonMin, lonMax;
    private final boolean isTopRow;
    private final boolean isRightCol;
    private final Set<ZoneId> neighbors;

    public Zone(ZoneId id, double latMin, double latMax, double lonMin, double lonMax, boolean isTopRow, boolean isRightCol, Set<ZoneId> neighbors) {
        if (id == null) {
            throw new IllegalArgumentException("ZoneId cannot be null");
        }
        if (latMin >= latMax) {
            throw new IllegalArgumentException("latMin must be < latMax");
        }
        if (lonMin >= lonMax) {
            throw new IllegalArgumentException("lonMin must be < lonMax");
        }
        if (neighbors == null) {
            throw new IllegalArgumentException("neighbors cannot be null");
        }
        this.id = id;
        this.latMin = latMin;
        this.latMax = latMax;
        this.lonMin = lonMin;
        this.lonMax = lonMax;
        this.isTopRow = isTopRow;
        this.isRightCol = isRightCol;
        this.neighbors = new HashSet<>(neighbors);
    }

    public ZoneId getId() {
        return id;
    }

    public Set<ZoneId> getNeighbors() {
        return Collections.unmodifiableSet(neighbors);
    }

    public boolean contains(Position position) {
        boolean latOk = isTopRow ? position.latitude() >= latMin && position.latitude() <= latMax : position.latitude() >= latMin && position.latitude() < latMax;
        boolean lonOk = isRightCol ? position.longitude() >= lonMin && position.longitude() <= lonMax : position.longitude() >= lonMin && position.longitude() < lonMax;
        return latOk && lonOk;
    }
}