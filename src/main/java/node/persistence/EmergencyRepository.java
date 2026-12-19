package node.persistence;

import domain.common.Position;
import domain.emergency.*;
import domain.vehicle.VehicleCategory;
import domain.vehicle.VehicleId;
import domain.zone.ZoneId;
import io.vertx.core.json.JsonArray;
import io.vertx.core.json.JsonObject;

import java.sql.*;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

public class EmergencyRepository {

    private final SqliteDatabase database;

    public EmergencyRepository(SqliteDatabase database) {
        this.database = database;
        createTableIfNotExists();
    }

    private void createTableIfNotExists() {
        String sql = "CREATE TABLE IF NOT EXISTS emergencies" +
                "(id TEXT PRIMARY KEY," +
                "type TEXT NOT NULL," +
                "lat REAL NOT NULL," +
                "lon REAL NOT NULL," +
                "zone_id TEXT NOT NULL," +
                "severity TEXT," +
                "status TEXT NOT NULL," +
                "completed_vehicles TEXT NOT NULL," +
                "aging_millis INTEGER NOT NULL," +
                "saved_at INTEGER NOT NULL," +
                "required_vehicles TEXT NOT NULL," +
                "assigned_vehicles TEXT NOT NULL," +
                "borrowed_vehicles TEXT NOT NULL," +
                "arrivals TEXT NOT NULL)";
        try (Connection conn = database.open();
             Statement stmt = conn.createStatement()) {
            stmt.execute(sql);
        } catch (SQLException e) {
            throw new IllegalStateException("Failed to initialize emergency persistence: " + e.getMessage(), e);
        }
    }

    public void save(Connection conn, Emergency emergency, Map<VehicleId, BorrowedVehicleInfo> borrowedVehicles, Map<VehicleCategory, List<VehicleId>> arrivals) throws SQLException {
        String sql = "INSERT OR REPLACE INTO emergencies" +
                "(id, type, lat, lon, zone_id, severity, status, completed_vehicles, aging_millis, saved_at, required_vehicles, assigned_vehicles, borrowed_vehicles, arrivals)" +
                "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)";
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, emergency.getId().value());
            ps.setString(2, emergency.getType().name());
            ps.setDouble(3, emergency.getPosition().latitude());
            ps.setDouble(4, emergency.getPosition().longitude());
            ps.setString(5, emergency.getZone().value());
            if (emergency.getSeverity() != null) {
                ps.setString(6, emergency.getSeverity().name());
            } else {
                ps.setNull(6, Types.VARCHAR);
            }
            ps.setString(7, emergency.getStatus().name());
            ps.setString(8, assignmentsToJson(emergency.getCompletedVehicles()));
            ps.setLong(9, emergency.getAgingTime());
            ps.setLong(10, System.currentTimeMillis());
            ps.setString(11, requirementsToJson(emergency.getRequiredVehicles()));
            ps.setString(12, assignmentsToJson(emergency.getAssignedVehicles()));
            ps.setString(13, borrowedToJson(borrowedVehicles));
            ps.setString(14, arrivalsToJson(arrivals));
            ps.executeUpdate();
        }
    }

    public void delete(Connection conn, EmergencyId emergencyId) throws SQLException {
        String sql = "DELETE FROM emergencies WHERE id = ?";
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, emergencyId.value());
            ps.executeUpdate();
        }
    }

    public List<EmergencySnapshot> loadAll() {
        List<EmergencySnapshot> snapshots = new ArrayList<>();
        String sql = "SELECT id, type, lat, lon, zone_id, severity, status, completed_vehicles, aging_millis, saved_at, required_vehicles, assigned_vehicles, borrowed_vehicles, arrivals FROM emergencies";
        try (Connection conn = database.open();
             Statement stmt = conn.createStatement();
             ResultSet rs = stmt.executeQuery(sql)) {
            while (rs.next()) {
                String severity = rs.getString("severity");
                Emergency emergency = Emergency.restore(
                        new EmergencyId(rs.getString("id")),
                        EmergencyType.valueOf(rs.getString("type")),
                        new Position(rs.getDouble("lat"), rs.getDouble("lon")),
                        new ZoneId(rs.getString("zone_id")),
                        severity != null ? Severity.valueOf(severity) : null,
                        requirementsFromJson(rs.getString("required_vehicles")),
                        assignmentsFromJson(rs.getString("assigned_vehicles")),
                        rs.getLong("aging_millis"),
                        rs.getLong("saved_at"),
                        EmergencyStatus.valueOf(rs.getString("status")),
                        assignmentsFromJson(rs.getString("completed_vehicles")));
                snapshots.add(new EmergencySnapshot(emergency, borrowedFromJson(rs.getString("borrowed_vehicles")), arrivalsFromJson(rs.getString("arrivals"))));
            }
        } catch (SQLException e) {
            throw new IllegalStateException("Failed to load emergencies: " + e.getMessage(), e);
        }
        return snapshots;
    }

    private static String assignmentsToJson(List<VehicleAssignment> assignments) {
        JsonArray array = new JsonArray();
        for (VehicleAssignment assignment : assignments) {
            array.add(new JsonObject().put("vehicleId", assignment.vehicleId().value()).put("category", assignment.category().name()));
        }
        return array.encode();
    }

    private static String requirementsToJson(List<VehicleRequirement> requirements) {
        JsonArray array = new JsonArray();
        for (VehicleRequirement requirement : requirements) {
            array.add(new JsonObject().put("category", requirement.category().name()).put("quantity", requirement.quantity()));
        }
        return array.encode();
    }

    private static String borrowedToJson(Map<VehicleId, BorrowedVehicleInfo> borrowedVehicles) {
        JsonArray array = new JsonArray();
        for (Map.Entry<VehicleId, BorrowedVehicleInfo> entry : borrowedVehicles.entrySet()) {
            BorrowedVehicleInfo info = entry.getValue();
            array.add(new JsonObject()
                    .put("vehicleId", entry.getKey().value())
                    .put("category", info.category().name())
                    .put("contractorZoneId", info.contractorZoneId().value())
                    .put("confirmationAcked", info.confirmationAcked())
                    .put("deadlineMillis", info.deadlineMillis())
                    .put("deadlineAcked", info.deadlineAcked()));
        }
        return array.encode();
    }

    private static String arrivalsToJson(Map<VehicleCategory, List<VehicleId>> arrivals) {
        JsonArray array = new JsonArray();
        for (Map.Entry<VehicleCategory, List<VehicleId>> entry : arrivals.entrySet()) {
            array.add(new JsonObject().put("category", entry.getKey().name()).put("vehicles", vehicleIdsToArray(entry.getValue())));
        }
        return array.encode();
    }

    private static JsonArray vehicleIdsToArray(List<VehicleId> vehicleIds) {
        JsonArray array = new JsonArray();
        for (VehicleId vehicleId : vehicleIds) {
            array.add(vehicleId.value());
        }
        return array;
    }

    private static List<VehicleRequirement> requirementsFromJson(String json) {
        JsonArray array = new JsonArray(json);
        List<VehicleRequirement> requirements = new ArrayList<>();
        for (int i = 0; i < array.size(); i++) {
            JsonObject object = array.getJsonObject(i);
            requirements.add(new VehicleRequirement(VehicleCategory.valueOf(object.getString("category")), object.getInteger("quantity")));
        }
        return requirements;
    }

    private static List<VehicleAssignment> assignmentsFromJson(String json) {
        JsonArray array = new JsonArray(json);
        List<VehicleAssignment> assignments = new ArrayList<>();
        for (int i = 0; i < array.size(); i++) {
            JsonObject object = array.getJsonObject(i);
            assignments.add(new VehicleAssignment(new VehicleId(object.getString("vehicleId")), VehicleCategory.valueOf(object.getString("category"))));
        }
        return assignments;
    }

    private static Map<VehicleId, BorrowedVehicleInfo> borrowedFromJson(String json) {
        JsonArray array = new JsonArray(json);
        Map<VehicleId, BorrowedVehicleInfo> borrowedVehicles = new HashMap<>();
        for (int i = 0; i < array.size(); i++) {
            JsonObject object = array.getJsonObject(i);
            borrowedVehicles.put(new VehicleId(object.getString("vehicleId")), new BorrowedVehicleInfo(
                    VehicleCategory.valueOf(object.getString("category")),
                    new ZoneId(object.getString("contractorZoneId")),
                    object.getBoolean("confirmationAcked", false),
                    object.getLong("deadlineMillis"),
                    object.getBoolean("deadlineAcked", false)));
        }
        return borrowedVehicles;
    }

    private static Map<VehicleCategory, List<VehicleId>> arrivalsFromJson(String json) {
        JsonArray array = new JsonArray(json);
        Map<VehicleCategory, List<VehicleId>> arrivals = new HashMap<>();
        for (int i = 0; i < array.size(); i++) {
            JsonObject object = array.getJsonObject(i);
            arrivals.put(VehicleCategory.valueOf(object.getString("category")), vehicleIdsFromJson(object.getJsonArray("vehicles")));
        }
        return arrivals;
    }

    private static List<VehicleId> vehicleIdsFromJson(JsonArray array) {
        List<VehicleId> vehicleIds = new ArrayList<>();
        for (int i = 0; i < array.size(); i++) {
            vehicleIds.add(new VehicleId(array.getString(i)));
        }
        return vehicleIds;
    }
}