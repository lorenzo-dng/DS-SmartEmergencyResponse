package node.server;

import domain.common.Position;
import domain.emergency.Emergency;
import domain.vehicle.Vehicle;
import io.vertx.core.json.JsonArray;
import io.vertx.core.json.JsonObject;
import node.zone.ZoneState;

// costruisce lo stato corrente delle zone per la gui
public final class ZoneSnapshotFactory {

    // crea un oggetto json contenente lo stato di una zona
    public static JsonObject create(ZoneState zoneState) {
        JsonArray vehicles = new JsonArray();
        for (Vehicle vehicle : zoneState.getVehicles()) {
            vehicles.add(vehicleJson(vehicle));  // veicoli
        }
        JsonArray emergencies = new JsonArray();
        for (Emergency emergency : zoneState.getOpenEmergencies()) {
            emergencies.add(emergencyJson(emergency)); // emergenze aperte (quelle chiuse vengono eliminate)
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

    // genera un oggetto json con la destinazione di un veicolo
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
                .put("severity", emergency.getEffectiveSeverity().name()) // gravità effettiva (con l'aging), non quella dichiarata dal triage
                .put("status", emergency.getStatus().name());
    }
}