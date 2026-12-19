package node.vehicle;

import domain.common.Position;
import domain.vehicle.Vehicle;
import domain.vehicle.VehicleCategory;
import domain.vehicle.VehicleId;
import domain.zone.ZoneId;
import io.vertx.core.json.JsonArray;
import io.vertx.core.json.JsonObject;
import node.zone.ZoneState;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

public class VehiclePopulator {

    public static void populate(ZoneState zoneState, Path configPath) {
        JsonObject root = readConfig(configPath);
        ZoneId zoneId = zoneState.getZoneId();
        JsonObject zoneConfig = root.getJsonObject(zoneId.value());
        if (zoneConfig == null) {
            throw new IllegalStateException("No vehicle configuration found for zone: " + zoneId.value());
        }
        for (VehicleCategory category : VehicleCategory.values()) {
            addVehiclesOfCategory(zoneState, zoneId, category, zoneConfig.getJsonArray(category.name()));
        }
    }

    private static JsonObject readConfig(Path configPath) {
        try {
            return new JsonObject(Files.readString(configPath));
        } catch (IOException e) {
            throw new IllegalStateException("Cannot read vehicles config file: " + configPath, e);
        }
    }

    private static void addVehiclesOfCategory(ZoneState zoneState, ZoneId zoneId, VehicleCategory category, JsonArray positions) {
        if (positions != null) {
            for (int i = 0; i < positions.size(); i++) {
                JsonObject posJson = positions.getJsonObject(i);
                Position position = new Position(posJson.getDouble("lat"), posJson.getDouble("lon"));
                VehicleId vehicleId = new VehicleId(zoneId.value() + "-" + category.name() + "-" + i);
                zoneState.addVehicle(new Vehicle(vehicleId, category, position));
            }
        }
    }
}