package node.persistence;

import domain.common.Position;
import domain.emergency.EmergencyId;
import domain.vehicle.VehicleId;
import domain.vehicle.VehicleStatus;
import domain.zone.ZoneId;

import java.sql.*;
import java.util.ArrayList;
import java.util.List;

public class VehicleRepository {

    private final SqliteDatabase database;

    public VehicleRepository(SqliteDatabase database) {
        this.database = database;
        createTableIfNotExists();
    }

    private void createTableIfNotExists() {
        String sql = "CREATE TABLE IF NOT EXISTS vehicle_checkpoints" +
                "(vehicle_id TEXT PRIMARY KEY," +
                "status TEXT NOT NULL," +
                "lat REAL NOT NULL, " +
                "lon REAL NOT NULL," +
                "dest_lat REAL, " +
                "dest_lon REAL," +
                "checkpoint_at INTEGER NOT NULL," +
                "emergency_id TEXT, " +
                "requester_zone_id TEXT," +
                "on_scene_started_at INTEGER," +
                "on_scene_deadline INTEGER)";
        try (Connection conn = database.open();
             Statement stmt = conn.createStatement()) {
            stmt.execute(sql);
        } catch (SQLException e) {
            throw new IllegalStateException("Failed to initialize checkpoint persistence: " + e.getMessage(), e);
        }
    }

    public void save(VehicleId vehicleId, VehicleStatus status, Position position, Position destination, ActiveLoan loan, Long onSceneStartedAtMillis, Long onSceneDeadlineMillis) {
        try (Connection conn = database.open()) {
            save(conn, vehicleId, status, position, destination, loan, onSceneStartedAtMillis, onSceneDeadlineMillis);
        } catch (SQLException e) {
            throw new IllegalStateException("Failed to persist vehicle checkpoint: " + e.getMessage(), e);
        }
    }

    public void save(Connection conn, VehicleId vehicleId, VehicleStatus status, Position startPosition, Position destination, ActiveLoan loan, Long onSceneStartedAtMillis, Long onSceneDeadlineMillis) throws SQLException {
        String sql = "INSERT OR REPLACE INTO vehicle_checkpoints" +
                "(vehicle_id, status, lat, lon, dest_lat, dest_lon, checkpoint_at, emergency_id, requester_zone_id, on_scene_started_at, on_scene_deadline)" +
                "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)";
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, vehicleId.value());
            ps.setString(2, status.name());
            ps.setDouble(3, startPosition.latitude());
            ps.setDouble(4, startPosition.longitude());
            if (destination != null) {
                ps.setDouble(5, destination.latitude());
                ps.setDouble(6, destination.longitude());
            } else {
                ps.setNull(5, Types.DOUBLE);
                ps.setNull(6, Types.DOUBLE);
            }
            ps.setLong(7, System.currentTimeMillis());
            if (loan != null) {
                ps.setString(8, loan.emergencyId().value());
                ps.setString(9, loan.requesterZoneId().value());
            } else {
                ps.setNull(8, Types.VARCHAR);
                ps.setNull(9, Types.VARCHAR);
            }
            if (onSceneStartedAtMillis != null) {
                ps.setLong(10, onSceneStartedAtMillis);
            } else {
                ps.setNull(10, Types.BIGINT);
            }
            if (onSceneDeadlineMillis != null) {
                ps.setLong(11, onSceneDeadlineMillis);
            } else {
                ps.setNull(11, Types.BIGINT);
            }
            ps.executeUpdate();
        }
    }

    public void delete(VehicleId vehicleId) {
        try (Connection conn = database.open()) {
            delete(conn, vehicleId);
        } catch (SQLException e) {
            throw new IllegalStateException("Failed to delete vehicle checkpoint: " + e.getMessage(), e);
        }
    }

    public void delete(Connection conn, VehicleId vehicleId) throws SQLException {
        String sql = "DELETE FROM vehicle_checkpoints WHERE vehicle_id = ?";
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, vehicleId.value());
            ps.executeUpdate();
        }
    }

    public List<VehicleCheckpoint> loadAll() {
        List<VehicleCheckpoint> checkpoints = new ArrayList<>();
        String sql = "SELECT vehicle_id, status, lat, lon, dest_lat, dest_lon, checkpoint_at, emergency_id, requester_zone_id, on_scene_started_at, on_scene_deadline FROM vehicle_checkpoints";
        try (Connection conn = database.open();
             Statement stmt = conn.createStatement();
             ResultSet rs = stmt.executeQuery(sql)) {
            while (rs.next()) {
                Position destination = null;
                double destLat = rs.getDouble("dest_lat");
                if (!rs.wasNull()) {
                    destination = new Position(destLat, rs.getDouble("dest_lon"));
                }
                String emergencyId = rs.getString("emergency_id");
                Long onSceneStartedAt = rs.getLong("on_scene_started_at");
                if (rs.wasNull()) {
                    onSceneStartedAt = null;
                }
                Long onSceneDeadline = rs.getLong("on_scene_deadline");
                if (rs.wasNull()) {
                    onSceneDeadline = null;
                }
                checkpoints.add(new VehicleCheckpoint(
                        new VehicleId(rs.getString("vehicle_id")),
                        VehicleStatus.valueOf(rs.getString("status")),
                        new Position(rs.getDouble("lat"), rs.getDouble("lon")),
                        destination,
                        rs.getLong("checkpoint_at"),
                        emergencyId != null ? new EmergencyId(emergencyId) : null,
                        emergencyId != null ? new ZoneId(rs.getString("requester_zone_id")) : null,
                        onSceneStartedAt,
                        onSceneDeadline));
            }
        } catch (SQLException e) {
            throw new IllegalStateException("Failed to load vehicle checkpoints: " + e.getMessage(), e);
        }
        return checkpoints;
    }
}