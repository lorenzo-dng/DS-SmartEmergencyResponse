package integration.zone;

import domain.common.Position;
import domain.emergency.Emergency;
import domain.emergency.EmergencyId;
import domain.emergency.Severity;
import domain.emergency.VehicleAssignment;
import domain.vehicle.Vehicle;
import domain.vehicle.VehicleCategory;
import domain.vehicle.VehicleId;
import domain.vehicle.VehicleStatus;
import integration.testkit.EmergencyFactory;
import integration.testkit.ZoneStateFactory;
import node.zone.ZoneState;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;

import static integration.testkit.Positions.kmNorthOf;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

// integration tests
public class ZoneStateAssignmentTest {

    private static final Position EMERGENCY_POSITION = new Position(44.5, 12.5);
    private static final double NEAR_KM = 2.0;
    private static final double MODERATE_KM = 3.0;
    private static final double FAR_KM = 5.0;
    private static final double BEYOND_TOO_FAR_KM = 12.0; // distanza troppo lontana del veicolo locale dall'emergenza
    private static final double LOW_BATTERY = 0.5;

    @TempDir
    Path tempDir;
    private ZoneState zoneState;

    @BeforeEach
    void setUp() {
        zoneState = ZoneStateFactory.createZone(tempDir.resolve("node.db"));
    }

    // helper methods

    // registra un'emergenza che richiede un veicolo della polizia
    private Emergency createOpenEmergency(String id, Severity severity, Position position) {
        return EmergencyFactory.createOpenEmergency(zoneState, new EmergencyId(id), severity, position, 1);
    }

    // crea un veicolo della polizia
    private Vehicle createPoliceVehicle(String id, Position position, double batteryLevel) {
        Vehicle vehicle = new Vehicle(new VehicleId(id), VehicleCategory.POLICE, ZoneStateFactory.ZONE_ID, position, batteryLevel);
        zoneState.addVehicle(vehicle);
        return vehicle;
    }

    // porta il veicolo in viaggio verso l'emergenza, come se la fase 1 lo avesse già assegnato
    private void sendEnRoute(Vehicle vehicle, Emergency emergency) {
        vehicle.setStatus(VehicleStatus.EN_ROUTE);
        vehicle.setDestination(emergency.getPosition());
        emergency.addAssignedVehicle(VehicleAssignment.of(vehicle));
    }

    // fase 1: assegnazione dei veicoli liberi

    @Test
    void twoVehiclesOneSlot_closestIsAssigned_otherStaysAvailable() {
        Emergency emergency = createOpenEmergency("e-1", Severity.HIGH, EMERGENCY_POSITION);
        Vehicle nearVehicle = createPoliceVehicle("near", kmNorthOf(EMERGENCY_POSITION, NEAR_KM), Vehicle.MAX_BATTERY_LEVEL);
        Vehicle farVehicle = createPoliceVehicle("far", kmNorthOf(EMERGENCY_POSITION, FAR_KM), Vehicle.MAX_BATTERY_LEVEL);
        zoneState.handleEmergency(emergency);
        assertEquals(VehicleStatus.EN_ROUTE, nearVehicle.getStatus());
        assertEquals(VehicleStatus.AVAILABLE, farVehicle.getStatus());
        assertEquals(List.of(VehicleAssignment.of(nearVehicle)), emergency.getAssignedVehicles());
    }

    @Test
    void oneVehicleTwoEmergencies_goesToMoreSevereEvenIfFarther() {
        Position vehiclePosition = EMERGENCY_POSITION;
        Emergency emergencyLow = createOpenEmergency("e-low", Severity.LOW, kmNorthOf(vehiclePosition, NEAR_KM));
        Emergency emergencyHigh = createOpenEmergency("e-high", Severity.HIGH, kmNorthOf(vehiclePosition, -MODERATE_KM));
        Vehicle vehicle = createPoliceVehicle("v1", vehiclePosition, Vehicle.MAX_BATTERY_LEVEL);
        zoneState.handleEmergency(emergencyHigh);
        assertEquals(List.of(VehicleAssignment.of(vehicle)), emergencyHigh.getAssignedVehicles());
        assertTrue(emergencyLow.getAssignedVehicles().isEmpty());
        assertEquals(emergencyHigh.getPosition(), vehicle.getDestination());
    }

    @Test
    void insufficientBattery_vehicleIsNotAssigned_categoryStaysUncovered() {
        Emergency emergency = createOpenEmergency("e-1", Severity.MEDIUM, EMERGENCY_POSITION);
        Vehicle vehicle = createPoliceVehicle("v1", kmNorthOf(EMERGENCY_POSITION, FAR_KM), LOW_BATTERY);
        List<VehicleCategory> uncovered = zoneState.handleEmergency(emergency);
        assertEquals(VehicleStatus.AVAILABLE, vehicle.getStatus());
        assertTrue(emergency.getAssignedVehicles().isEmpty());
        assertEquals(List.of(VehicleCategory.POLICE), uncovered);
    }

    @Test
    void highEmergency_vehicleBeyondTenMinutes_isHeldAsBackup() {
        Emergency emergency = createOpenEmergency("e-1", Severity.HIGH, EMERGENCY_POSITION);
        Vehicle vehicle = createPoliceVehicle("v1", kmNorthOf(EMERGENCY_POSITION, BEYOND_TOO_FAR_KM), Vehicle.MAX_BATTERY_LEVEL);
        List<VehicleCategory> uncovered = zoneState.handleEmergency(emergency);
        assertEquals(VehicleStatus.RESERVED, vehicle.getStatus());
        assertTrue(emergency.getAssignedVehicles().isEmpty());
        assertEquals(List.of(VehicleCategory.POLICE), uncovered); // in attesa dell'esito della fase 3
    }

    // fase 2: dirottamento dei veicoli in viaggio

    @Test
    void enRouteVehicle_isDivertedToMoreSevereEmergency() {
        Emergency emergencyLow = createOpenEmergency("e-low", Severity.LOW, EMERGENCY_POSITION);
        Vehicle vehicle = createPoliceVehicle("v1", kmNorthOf(EMERGENCY_POSITION, FAR_KM), Vehicle.MAX_BATTERY_LEVEL);
        sendEnRoute(vehicle, emergencyLow);
        Emergency emergencyHigh = createOpenEmergency("e-high", Severity.HIGH, kmNorthOf(vehicle.getPosition(), NEAR_KM));
        zoneState.handleEmergency(emergencyHigh);
        assertEquals(emergencyHigh.getPosition(), vehicle.getDestination());
        assertEquals(List.of(VehicleAssignment.of(vehicle)), emergencyHigh.getAssignedVehicles());
        assertTrue(emergencyLow.getAssignedVehicles().isEmpty());
    }

    @Test
    void enRouteVehicle_isNotDivertedToEqualSeverityEmergency() {
        Emergency firstEmergencyHigh = createOpenEmergency("e-firstHigh", Severity.HIGH, EMERGENCY_POSITION);
        Vehicle vehicle = createPoliceVehicle("v1", kmNorthOf(EMERGENCY_POSITION, FAR_KM), Vehicle.MAX_BATTERY_LEVEL);
        sendEnRoute(vehicle, firstEmergencyHigh);
        Emergency secondEmergencyHigh = createOpenEmergency("e-secondHigh", Severity.HIGH, kmNorthOf(vehicle.getPosition(), NEAR_KM));
        List<VehicleCategory> uncovered = zoneState.handleEmergency(secondEmergencyHigh);
        assertEquals(firstEmergencyHigh.getPosition(), vehicle.getDestination());
        assertEquals(List.of(VehicleAssignment.of(vehicle)), firstEmergencyHigh.getAssignedVehicles());
        assertTrue(secondEmergencyHigh.getAssignedVehicles().isEmpty());
        assertEquals(List.of(VehicleCategory.POLICE), uncovered);
    }
}