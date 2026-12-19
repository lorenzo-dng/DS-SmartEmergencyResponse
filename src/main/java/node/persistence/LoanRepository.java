package node.persistence;

import domain.emergency.EmergencyId;
import domain.vehicle.VehicleCategory;
import domain.vehicle.VehicleId;
import domain.zone.ZoneId;

import java.sql.*;
import java.util.ArrayList;
import java.util.List;

public class LoanRepository {

    private final SqliteDatabase database;

    public LoanRepository(SqliteDatabase database) {
        this.database = database;
        createTableIfNotExists();
    }

    private void createTableIfNotExists() {
        String sql = "CREATE TABLE IF NOT EXISTS pending_loans" +
                "(vehicle_id TEXT NOT NULL," +
                "emergency_id TEXT NOT NULL," +
                "requester_zone_id TEXT NOT NULL," +
                "category TEXT NOT NULL," +
                "PRIMARY KEY (vehicle_id, emergency_id))";
        try (Connection conn = database.open();
             Statement stmt = conn.createStatement()) {
            stmt.execute(sql);
        } catch (SQLException e) {
            throw new IllegalStateException("Failed to initialize loan persistence: " + e.getMessage(), e);
        }
    }

    public void save(VehicleId vehicleId, EmergencyId emergencyId, ZoneId requesterZoneId, VehicleCategory category) {
        String sql = "INSERT OR REPLACE INTO pending_loans" +
                "(vehicle_id, emergency_id, requester_zone_id, category)" +
                "VALUES (?, ?, ?, ?)";
        try (Connection conn = database.open();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, vehicleId.value());
            ps.setString(2, emergencyId.value());
            ps.setString(3, requesterZoneId.value());
            ps.setString(4, category.name());
            ps.executeUpdate();
        } catch (SQLException e) {
            throw new IllegalStateException("Failed to persist active loan: " + e.getMessage(), e);
        }
    }

    public void delete(VehicleId vehicleId, EmergencyId emergencyId) {
        String sql = "DELETE FROM pending_loans WHERE vehicle_id = ? AND emergency_id = ?";
        try (Connection conn = database.open();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, vehicleId.value());
            ps.setString(2, emergencyId.value());
            ps.executeUpdate();
        } catch (SQLException e) {
            throw new IllegalStateException("Failed to delete active loan: " + e.getMessage(), e);
        }
    }

    public List<PendingLoan> loadAll() {
        List<PendingLoan> loans = new ArrayList<>();
        String sql = "SELECT vehicle_id, emergency_id, requester_zone_id, category FROM pending_loans";
        try (Connection conn = database.open();
             Statement stmt = conn.createStatement();
             ResultSet rs = stmt.executeQuery(sql)) {
            while (rs.next()) {
                loans.add(new PendingLoan(new VehicleId(rs.getString("vehicle_id")), new EmergencyId(rs.getString("emergency_id")), new ZoneId(rs.getString("requester_zone_id")), VehicleCategory.valueOf(rs.getString("category"))));
            }
        } catch (SQLException e) {
            throw new IllegalStateException("Failed to load active loans: " + e.getMessage(), e);
        }
        return loans;
    }

}