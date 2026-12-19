package tools;

import domain.common.Position;
import domain.utils.GeoUtils;
import domain.vehicle.VehicleCategory;
import io.vertx.core.json.JsonObject;
import node.topology.ZoneGridFactory;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;

public class DeploymentGenerator {

    private static final Path CITIES_FILE = Path.of("cities.json");
    private static final int NODE_PORT = 8080;
    private static final int FIRST_HOST_PORT = 9000;
    private static final int GUI_INTERNAL_PORT = 80;
    private static final int GUI_HOST_PORT = 8000;
    private static final double BASE_MARGIN = 0.1;
    private static final double MIN_BASE_DISTANCE_KM = 2.0;
    private static final int MAX_BASE_ATTEMPTS = 100;
    private static final String DEFAULT_CITY = "cesena";
    private static final double DEFAULT_TIME_SCALE = 30.0;
    private static final String GUI_SERVICE_NAME = "gui";
    private static final String GUI_IMAGE_NAME = "nginx:alpine";
    private static final String IMAGE_NAME = "ser-node";

    private record MapBounds(double latMin, double latMax, double lonMin, double lonMax) {
    }

    private record City(MapBounds bounds, int rows, int cols, Map<String, Map<VehicleCategory, Integer>> fleet) {
    }

    public static void main(String[] args) throws IOException {
        if (args.length > 2) {
            throw new IllegalArgumentException("Usage: DeploymentGenerator <city> [timeScale] (default " + DEFAULT_TIME_SCALE + "; cities are listed in " + CITIES_FILE + ")");
        }
        String cityName = args.length >= 1 ? args[0] : DEFAULT_CITY;
        double timeScale = args.length == 2 ? parseTimeScale(args[1]) : DEFAULT_TIME_SCALE;
        City city = readCity(cityName);
        Files.writeString(Path.of("vehicles.json"), vehiclesJson(city));
        Files.writeString(Path.of("docker-compose.yml"), composeYaml(city, timeScale));
        Files.writeString(Path.of("grid.json"), gridJson(city));
        System.out.println("Generated docker-compose.yml, vehicles.json and grid.json for " + cityName + ": " + city.rows + " rows x " + city.cols + " columns");
    }

    private static double parseTimeScale(String value) {
        double timeScale = Double.parseDouble(value);
        if (timeScale <= 0) {
            throw new IllegalArgumentException("timeScale must be positive: " + value);
        }
        return timeScale;
    }

    private static City readCity(String cityName) throws IOException {
        JsonObject cities = new JsonObject(Files.readString(CITIES_FILE));
        JsonObject city = cities.getJsonObject(cityName);
        if (city == null) {
            throw new IllegalArgumentException("Unknown city: " + cityName);
        }
        String source = CITIES_FILE + " (" + cityName + ")";
        MapBounds bounds = readBounds(requireObject(city, "bounds", source), source);
        JsonObject grid = requireObject(city, "grid", source);
        Integer rows = grid.getInteger("rows");
        Integer cols = grid.getInteger("cols");
        if (rows == null || cols == null || rows < 1 || cols < 1) {
            throw new IllegalArgumentException("Invalid grid in " + source + ": rows and cols must be positive numbers");
        }
        return new City(bounds, rows, cols, readFleet(requireObject(city, "fleet", source), zoneIds(rows, cols), source));
    }

    private static MapBounds readBounds(JsonObject json, String source) {
        MapBounds bounds = new MapBounds(json.getDouble("latMin"), json.getDouble("latMax"), json.getDouble("lonMin"), json.getDouble("lonMax"));
        if (bounds.latMin() >= bounds.latMax() || bounds.lonMin() >= bounds.lonMax()) {
            throw new IllegalArgumentException("Invalid bounds in " + source + ": min must be lower than max");
        }
        return bounds;
    }

    private static JsonObject requireObject(JsonObject json, String key, String source) {
        JsonObject section = json.getJsonObject(key);
        if (section == null) {
            throw new IllegalArgumentException("Missing section \"" + key + "\" in " + source);
        }
        return section;
    }

    private static Map<String, Map<VehicleCategory, Integer>> readFleet(JsonObject fleetJson, List<String> gridZones, String source) {
        if (!new HashSet<>(fleetJson.fieldNames()).equals(new HashSet<>(gridZones))) {
            throw new IllegalArgumentException("The fleet in " + source + " must define exactly the zones of its grid " + gridZones + " (found: " + fleetJson.fieldNames() + ")");
        }
        Map<String, Map<VehicleCategory, Integer>> fleet = new HashMap<>();
        for (String zoneId : gridZones) {
            fleet.put(zoneId, readZoneFleet(fleetJson.getJsonObject(zoneId), source));
        }
        return fleet;
    }

    private static Map<VehicleCategory, Integer> readZoneFleet(JsonObject zone, String source) {
        Map<VehicleCategory, Integer> counts = new EnumMap<>(VehicleCategory.class);
        for (String name : zone.fieldNames()) {
            VehicleCategory category;
            try {
                category = VehicleCategory.valueOf(name);
            } catch (IllegalArgumentException e) {
                throw new IllegalArgumentException("Unknown vehicle category in " + source + ": " + name + " (valid: " + Arrays.toString(VehicleCategory.values()) + ")");
            }
            Integer count = zone.getInteger(name);
            if (count == null || count < 0) {
                throw new IllegalArgumentException("Invalid count for " + name + " in " + source);
            }
            counts.put(category, count);
        }
        return counts;
    }

    private static List<String> zoneIds(int rows, int cols) {
        List<String> zoneIds = new ArrayList<>();
        for (int row = 0; row < rows; row++) {
            for (int col = 0; col < cols; col++) {
                zoneIds.add(ZoneGridFactory.zoneIdOf(row, col).value());
            }
        }
        return zoneIds;
    }

    private static String vehiclesJson(City city) {
        List<String> zones = new ArrayList<>();
        for (int row = 0; row < city.rows; row++) {
            for (int col = 0; col < city.cols; col++) {
                zones.add(zoneVehicles(row, col, city));
            }
        }
        return "{\n" + String.join(",\n", zones) + "\n}\n";
    }

    private static String zoneVehicles(int row, int col, City city) {
        String zoneId = ZoneGridFactory.zoneIdOf(row, col).value();
        MapBounds zone = zoneBounds(row, col, city);
        Random random = new Random(31L * row + col);
        List<Position> placedBases = new ArrayList<>();
        List<String> categories = new ArrayList<>();
        for (VehicleCategory category : VehicleCategory.values()) {
            int count = city.fleet.get(zoneId).getOrDefault(category, 0);
            if (count == 0) {
                continue;
            }
            Position base = randomBasePosition(random, placedBases, zone);
            placedBases.add(base);
            categories.add(categoryJson(category, base, count));
        }
        return "  \"" + zoneId + "\": {\n" + String.join(",\n", categories) + "\n  }";
    }

    private static MapBounds zoneBounds(int row, int col, City city) {
        MapBounds map = city.bounds;
        double cellHeight = (map.latMax() - map.latMin()) / city.rows;
        double cellWidth = (map.lonMax() - map.lonMin()) / city.cols;
        double latMin = map.latMin() + row * cellHeight;
        double lonMin = map.lonMin() + col * cellWidth;
        return new MapBounds(latMin, latMin + cellHeight, lonMin, lonMin + cellWidth);
    }

    private static Position randomBasePosition(Random random, List<Position> placedBases, MapBounds zone) {
        Position candidate;
        int attempts = 0;
        do {
            double lat = zone.latMin() + (zone.latMax() - zone.latMin()) * (BASE_MARGIN + (1 - 2 * BASE_MARGIN) * random.nextDouble());
            double lon = zone.lonMin() + (zone.lonMax() - zone.lonMin()) * (BASE_MARGIN + (1 - 2 * BASE_MARGIN) * random.nextDouble());
            candidate = new Position(lat, lon);
            attempts++;
        } while (attempts < MAX_BASE_ATTEMPTS && !isFarFromAll(candidate, placedBases));
        return candidate;
    }

    private static boolean isFarFromAll(Position candidate, List<Position> placedBases) {
        return placedBases.stream().allMatch(placed -> GeoUtils.haversine(placed, candidate) >= MIN_BASE_DISTANCE_KM);
    }

    private static String categoryJson(VehicleCategory category, Position base, int count) {
        String position = String.format(Locale.ROOT, "{\"lat\": %.6f, \"lon\": %.6f}", base.latitude(), base.longitude());
        String items = String.join(",\n      ", Collections.nCopies(count, position));
        return "    \"" + category.name() + "\": [\n      " + items + "\n    ]";
    }

    private static String composeYaml(City city, double timeScale) {
        StringBuilder services = new StringBuilder("name: smart-emergency-response\nservices:\n");
        StringBuilder volumes = new StringBuilder("volumes:\n");
        for (int row = 0; row < city.rows; row++) {
            for (int col = 0; col < city.cols; col++) {
                String zoneId = ZoneGridFactory.zoneIdOf(row, col).value();
                services.append(serviceYaml(zoneId, row, col, hostPortOf(row, col, city), city, timeScale));
                volumes.append("  ").append(zoneId).append("-data:\n");
            }
        }
        services.append(guiServiceYaml());
        return services.append(volumes).toString();
    }

    private static String serviceYaml(String zoneId, int row, int col, int hostPort, City city, double timeScale) {
        MapBounds map = city.bounds;
        return "  " + zoneId + ":\n" +
                "    build: .\n" +
                "    image: " + IMAGE_NAME + "\n" +
                "    environment:\n" +
                "      ZONE_ROW: \"" + row + "\"\n" +
                "      ZONE_COL: \"" + col + "\"\n" +
                "      GRID_ROWS: \"" + city.rows + "\"\n" +
                "      GRID_COLS: \"" + city.cols + "\"\n" +
                String.format(Locale.ROOT, "      MAP_LAT_MIN: \"%.6f\"\n", map.latMin()) +
                String.format(Locale.ROOT, "      MAP_LAT_MAX: \"%.6f\"\n", map.latMax()) +
                String.format(Locale.ROOT, "      MAP_LON_MIN: \"%.6f\"\n", map.lonMin()) +
                String.format(Locale.ROOT, "      MAP_LON_MAX: \"%.6f\"\n", map.lonMax()) +
                "      HTTP_PORT: \"" + NODE_PORT + "\"\n" +
                "      TIME_SCALE: \"" + timeScale + "\"\n" +
                "      VEHICLES_CONFIG_PATH: /config/vehicles.json\n" +
                "      DB_PATH: /data/node.db\n" +
                "    ports:\n" +
                "      - \"" + hostPort + ":" + NODE_PORT + "\"\n" +
                "    volumes:\n" +
                "      - ./vehicles.json:/config/vehicles.json:ro\n" +
                "      - " + zoneId + "-data:/data\n";
    }

    private static String guiServiceYaml() {
        return "  " + GUI_SERVICE_NAME + ":\n" +
                "    image: " + GUI_IMAGE_NAME + "\n" +
                "    ports:\n" +
                "      - \"" + GUI_HOST_PORT + ":" + GUI_INTERNAL_PORT + "\"\n" +
                "    volumes:\n" +
                "      - ./gui:/usr/share/nginx/html:ro\n" +
                "      - ./nginx.conf:/etc/nginx/conf.d/default.conf:ro\n" +
                "      - ./grid.json:/config/grid.json:ro\n" +
                "      - ./vehicles.json:/config/vehicles.json:ro\n";
    }

    private static String gridJson(City city) {
        MapBounds map = city.bounds;
        List<String> zones = new ArrayList<>();
        for (int row = 0; row < city.rows; row++) {
            for (int col = 0; col < city.cols; col++) {
                zones.add(String.format(Locale.ROOT, "    {\"id\": \"%s\", \"row\": %d, \"col\": %d, \"port\": %d}", ZoneGridFactory.zoneIdOf(row, col).value(), row, col, hostPortOf(row, col, city)));
            }
        }
        return String.format(Locale.ROOT, "{\n  \"mapLatMin\": %.6f,\n  \"mapLatMax\": %.6f,\n  \"mapLonMin\": %.6f,\n  \"mapLonMax\": %.6f,\n  \"rows\": %d,\n  \"cols\": %d,\n  \"zones\": [\n%s\n  ]\n}\n", map.latMin(), map.latMax(), map.lonMin(), map.lonMax(), city.rows, city.cols, String.join(",\n", zones));
    }

    private static int hostPortOf(int row, int col, City city) {
        return FIRST_HOST_PORT + row * city.cols + col;
    }
}