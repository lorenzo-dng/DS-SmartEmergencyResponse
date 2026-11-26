package system.testkit;

import io.vertx.core.json.JsonArray;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;

// legge lo stato salvato nel db di un nodo
public final class ZoneDatabase {

    private static final int ATTEMPTS = 3; // la copia di un db in uso può cogliere una scrittura a metà: in quel caso si riprova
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

    // recupera dal db l'id delle emergenze aperte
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
        for (int attempt = 0; attempt < ATTEMPTS; attempt++) { // riprova fino a 3 volte in caso di errore
            Path snapshot = directory.resolve(zoneId + ".db"); // crea la cartella in cui copiare il db del container (nodo)
            Files.deleteIfExists(snapshot); // elimina l'eventuale copia locale precedente
            compose.copyDatabase(zoneId, snapshot); // genera una copia locale del db del nodo
            try (Connection connection = DriverManager.getConnection("jdbc:sqlite:" + snapshot)) {
                return reader.read(connection); // esegue la query passata come parametro
            } catch (SQLException e) {
                lastFailure = e;
            }
        }
        throw lastFailure;
    }

    // recupera dal db il numero di veicoli presi in prestito da altre zone per un'emergenza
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