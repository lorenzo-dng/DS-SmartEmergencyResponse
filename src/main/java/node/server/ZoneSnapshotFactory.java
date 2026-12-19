package node.server;

import domain.common.Position;
import domain.emergency.Emergency;
import domain.vehicle.Vehicle;
import io.vertx.core.json.JsonArray;
import io.vertx.core.json.JsonObject;
import node.zone.ZoneState;

public final class ZoneSnapshotFactory {

    public static JsonObject create(ZoneState zoneState) {
        JsonArray vehicles = new JsonArray();
        for (Vehicle vehicle : zoneState.getVehicles()) {
            vehicles.add(vehicleJson(vehicle));
        }
        JsonArray emergencies = new JsonArray();
        for (Emergency emergency : zoneState.getOpenEmergencies()) {
            emergencies.add(emergencyJson(emergency));
        }
        return new JsonObject().put("vehicles", vehicles).put("emergencies", emergencies);
    }

    private static JsonObject vehicleJson(Vehicle vehicle) {
        Position position = vehicle.getPosition();
        return new JsonObject()
                .put("id", vehicle.getId().value())
                .put("category", vehicle.getCategory().name())
                .put("status", vehicle.getStatus().name())
                .put("lat", position.latitude())
                .put("lon", position.longitude())
                .put("destination", destinationJson(vehicle.getDestination()));
    }

    private static JsonObject destinationJson(Position destination) {
        if (destination == null) {
            return null;
        }
        return new JsonObject().put("lat", destination.latitude()).put("lon", destination.longitude());
    }

    private static JsonObject emergencyJson(Emergency emergency) {
        Position position = emergency.getPosition();
        return new JsonObject()
                .put("id", emergency.getId().value())
                .put("type", emergency.getType().name())
                .put("lat", position.latitude())
                .put("lon", position.longitude())
                .put("severity", emergency.getEffectiveSeverity().name())
                .put("status", emergency.getStatus().name());
    }
}