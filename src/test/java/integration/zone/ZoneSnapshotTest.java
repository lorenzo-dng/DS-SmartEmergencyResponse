package integration.zone;

import domain.common.Position;
import domain.emergency.EmergencyId;
import domain.emergency.Severity;
import domain.vehicle.Vehicle;
import domain.vehicle.VehicleCategory;
import domain.vehicle.VehicleId;
import domain.vehicle.VehicleStatus;
import integration.testkit.EmergencyFactory;
import integration.testkit.ZoneStateFactory;
import io.vertx.core.json.JsonObject;
import node.server.ZoneSnapshotFactory;
import node.zone.ZoneState;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

// integration tests
public class ZoneSnapshotTest {

    private static final Position POSITION = new Position(44.5, 12.5);
    private static final Position DESTINATION = new Position(44.51, 12.51);

    @TempDir
    Path tempDir;
    private ZoneState zoneState;

    @BeforeEach
    void setUp() {
        zoneState = ZoneStateFactory.createZone(tempDir.resolve("node.db"));
    }

    // restituisce l'unico veicolo dello snapshot
    private JsonObject onlyVehicle() {
        return ZoneSnapshotFactory.create(zoneState).getJsonArray("vehicles").getJsonObject(0);
    }

    @Test
    void idleVehicle_hasNoDestination() {
        zoneState.addVehicle(new Vehicle(new VehicleId("v1"), VehicleCategory.POLICE, POSITION));
        JsonObject vehicle = onlyVehicle();
        assertEquals("v1", vehicle.getString("id"));
        assertEquals("POLICE", vehicle.getString("category"));
        assertEquals("AVAILABLE", vehicle.getString("status"));
        assertNull(vehicle.getJsonObject("destination"));
    }

    @Test
    void movingVehicle_exposesStatusAndDestination() {
        Vehicle vehicle = new Vehicle(new VehicleId("v1"), VehicleCategory.POLICE, POSITION);
        vehicle.setStatus(VehicleStatus.EN_ROUTE);
        vehicle.setDestination(DESTINATION);
        zoneState.addVehicle(vehicle);
        JsonObject json = onlyVehicle();
        assertEquals("EN_ROUTE", json.getString("status"));
        assertEquals(DESTINATION.latitude(), json.getJsonObject("destination").getDouble("lat"));
        assertEquals(DESTINATION.longitude(), json.getJsonObject("destination").getDouble("lon"));
    }

    @Test
    void openEmergency_exposesIdPositionAndEffectiveSeverity() {
        EmergencyFactory.createOpenEmergency(zoneState, new EmergencyId("e-1"), Severity.HIGH, POSITION, 1);
        JsonObject emergency = ZoneSnapshotFactory.create(zoneState).getJsonArray("emergencies").getJsonObject(0);
        assertEquals("e-1", emergency.getString("id"));
        assertEquals(POSITION.latitude(), emergency.getDouble("lat"));
        assertEquals("HIGH", emergency.getString("severity"));
    }
}