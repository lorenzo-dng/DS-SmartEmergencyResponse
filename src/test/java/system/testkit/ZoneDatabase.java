package system.testkit;

import io.vertx.core.json.JsonArray;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.*;
import java.util.ArrayList;
import java.util.List;

public final class ZoneDatabase {

    private static final int ATTEMPTS = 3;
    private final DockerCompose compose;
    private final Path directory;

    @FunctionalInterface
    private interface SnapshotReader<T> {
        T read(Connection connection) throws SQLException;
    }

    public ZoneDatabase(DockerCompose compose, Path directory) {
        this.compose = compose;
        this.directory = directory;
    }

    public List<String> openEmergencyIds(String zoneId) throws Exception {
        return read(zoneId, connection -> {
            List<String> ids = new ArrayList<>();
            try (Statement statement = connection.createStatement(); ResultSet rows = statement.executeQuery("SELECT id FROM emergencies")) {
                while (rows.next()) {
                    ids.add(rows.getString("id"));
                }
            }
            return ids;
        });
    }

    private <T> T read(String zoneId, SnapshotReader<T> reader) throws Exception {
        SQLException lastFailure = null;
        for (int attempt = 0; attempt < ATTEMPTS; attempt++) {
            Path snapshot = directory.resolve(zoneId + ".db");
            Files.deleteIfExists(snapshot);
            compose.copyDatabase(zoneId, snapshot);
            try (Connection connection = DriverManager.getConnection("jdbc:sqlite:" + snapshot)) {
                return reader.read(connection);
            } catch (SQLException e) {
                lastFailure = e;
            }
        }
        throw lastFailure;
    }

    public int borrowedVehicleCount(String zoneId, String emergencyId) throws Exception {
        return read(zoneId, connection -> {
            try (PreparedStatement statement = connection.prepareStatement("SELECT borrowed_vehicles FROM emergencies WHERE id = ?")) {
                statement.setString(1, emergencyId);
                try (ResultSet rows = statement.executeQuery()) {
                    return rows.next() ? new JsonArray(rows.getString("borrowed_vehicles")).size() : 0;
                }
            }
        });
    }
}