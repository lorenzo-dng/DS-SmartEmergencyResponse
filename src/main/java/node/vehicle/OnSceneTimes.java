package node.vehicle;

import domain.vehicle.VehicleId;

import java.util.HashMap;
import java.util.Map;

class OnSceneTimes {
    private final Map<VehicleId, Long> startedAt = new HashMap<>();
    private final Map<VehicleId, Long> deadline = new HashMap<>();

    Long startedAt(VehicleId id) {
        return startedAt.get(id);
    }

    Long deadline(VehicleId id) {
        return deadline.get(id);
    }

    boolean hasDeadline(VehicleId id) {
        return deadline.containsKey(id);
    }

    void setStartedAt(VehicleId id, long millis) {
        startedAt.put(id, millis);
    }

    void setDeadline(VehicleId id, long millis) {
        deadline.put(id, millis);
    }

    void clear(VehicleId id) {
        startedAt.remove(id);
        deadline.remove(id);
    }
}