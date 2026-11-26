package system.testkit;

import domain.common.Position;
import domain.vehicle.VehicleCategory;
import io.vertx.core.json.JsonArray;
import io.vertx.core.json.JsonObject;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

// descrizione del sistema avviato, letta dai file generati da DeploymentGenerator (grid.json e vehicles.json)
public final class Deployment {

    private final JsonObject grid;
    private final JsonObject vehicles;

    private Deployment(JsonObject grid, JsonObject vehicles) {
        this.grid = grid;
        this.vehicles = vehicles;
    }

    public static Deployment read() throws IOException {
        return new Deployment(new JsonObject(Files.readString(Path.of("grid.json"))), new JsonObject(Files.readString(Path.of("vehicles.json"))));
    }

    public List<String> zoneIds() {
        List<String> zoneIds = new ArrayList<>();
        for (int i = 0; i < grid.getJsonArray("zones").size(); i++) {
            zoneIds.add(grid.getJsonArray("zones").getJsonObject(i).getString("id"));
        }
        return zoneIds;
    }

    // porta con cui il nodo è raggiungibile dal computer
    public int portOf(String zoneId) {
        return zone(zoneId).getInteger("port");
    }

    // restituisce l'oggetto json (nel file) della zona
    private JsonObject zone(String zoneId) {
        JsonArray zones = grid.getJsonArray("zones");
        for (int i = 0; i < zones.size(); i++) {
            if (zones.getJsonObject(i).getString("id").equals(zoneId)) {
                return zones.getJsonObject(i);
            }
        }
        throw new IllegalArgumentException("Unknown zone: " + zoneId);
    }

    // parte centrale della zona
    public Position centerOf(String zoneId) {
        JsonObject zone = zone(zoneId);
        double cellHeight = (grid.getDouble("mapLatMax") - grid.getDouble("mapLatMin")) / grid.getInteger("rows");
        double cellWidth = (grid.getDouble("mapLonMax") - grid.getDouble("mapLonMin")) / grid.getInteger("cols");
        double lat = grid.getDouble("mapLatMin") + (zone.getInteger("row") + 0.5) * cellHeight;
        double lon = grid.getDouble("mapLonMin") + (zone.getInteger("col") + 0.5) * cellWidth;
        return new Position(lat, lon);
    }

    // posizione della base dei veicoli di una categoria in una zona
    public Position baseOf(String zoneId, VehicleCategory category) {
        JsonArray bases = vehicles.getJsonObject(zoneId).getJsonArray(category.name());
        if (bases == null || bases.isEmpty()) {
            throw new IllegalArgumentException("Zone " + zoneId + " has no vehicles of category " + category);
        }
        JsonObject base = bases.getJsonObject(0);
        return new Position(base.getDouble("lat"), base.getDouble("lon"));
    }

    // numero di veicoli di una categoria in una zona
    public int vehicleCount(String zoneId, VehicleCategory category) {
        JsonArray bases = vehicles.getJsonObject(zoneId).getJsonArray(category.name());
        return bases == null ? 0 : bases.size();
    }
}