package integration.zone;

import domain.common.Position;
import domain.emergency.*;
import domain.vehicle.Vehicle;
import domain.vehicle.VehicleCategory;
import domain.vehicle.VehicleId;
import domain.vehicle.VehicleStatus;
import integration.testkit.EmergencyFactory;
import integration.testkit.ZoneStateFactory;
import node.zone.LocalAssignment;
import node.zone.ZoneState;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import static integration.testkit.Positions.kmNorthOf;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

// integration tests
public class LocalAssignmentTest {

    private static final Position EMERGENCY_POSITION = new Position(44.5, 12.5);
    private static final double NEAR_KM = 2.0;
    private static final double MODERATE_KM = 3.0;
    private static final double FAR_KM = 5.0;
    private static final double BEYOND_TOO_FAR_KM = 12.0; // distanza troppo lontana del veicolo locale dall'emergenza
    private static final double ABOUT_TO_ARRIVE_KM = 1.0;

    @TempDir
    Path tempDir;
    private ZoneState zoneState;
    private LocalAssignment localAssignment;

    @BeforeEach
    void setUp() {
        zoneState = ZoneStateFactory.createZone(tempDir.resolve("node.db"));
        localAssignment = new LocalAssignment(zoneState);
    }

    // helper methods

    // registra un'emergenza che richiede un veicolo della polizia
    private Emergency createOpenEmergency(String id, Severity severity, Position position) {
        return EmergencyFactory.createOpenEmergency(zoneState, new EmergencyId(id), severity, position, 1);
    }

    // crea un veicolo di una categoria qualsiasi
    private Vehicle createVehicle(String id, VehicleCategory category, Position position) {
        Vehicle vehicle = new Vehicle(new VehicleId(id), category, position);
        zoneState.addVehicle(vehicle);
        return vehicle;
    }

    // porta il veicolo in viaggio verso l'emergenza, come se la fase 1 lo avesse già assegnato
    private void sendEnRoute(Vehicle vehicle, Emergency emergency) {
        vehicle.setStatus(VehicleStatus.EN_ROUTE);
        vehicle.setDestination(emergency.getPosition());
        emergency.addAssignedVehicle(VehicleAssignment.of(vehicle));
    }

    // registra un'emergenza HIGH che richiede un veicolo della polizia e un'ambulanza
    private Emergency createOpenEmergencyNeedingPoliceAndAmbulance() {
        Emergency emergency = new Emergency(new EmergencyId("e-1"), EmergencyType.ASSAULT, EMERGENCY_POSITION, ZoneStateFactory.ZONE_ID);
        emergency.setSeverity(Severity.HIGH);
        emergency.setRequiredVehicles(List.of(new VehicleRequirement(VehicleCategory.POLICE, 1), new VehicleRequirement(VehicleCategory.AMBULANCE, 1)));
        zoneState.addEmergency(emergency);
        return emergency;
    }

    // fase 1: assegnazione dei veicoli liberi

    @Test
    void emergencyNeedingTwoCategories_eachSlotIsCoveredByAVehicleOfThatCategory() {
        Emergency emergency = createOpenEmergencyNeedingPoliceAndAmbulance();
        Vehicle police = createVehicle("police", VehicleCategory.POLICE, kmNorthOf(EMERGENCY_POSITION, FAR_KM));
        Vehicle ambulance = createVehicle("ambulance", VehicleCategory.AMBULANCE, kmNorthOf(EMERGENCY_POSITION, NEAR_KM));
        List<VehicleCategory> uncovered = localAssignment.handleEmergency(emergency);
        assertEquals(VehicleStatus.EN_ROUTE, police.getStatus());
        assertEquals(VehicleStatus.EN_ROUTE, ambulance.getStatus());
        assertEquals(Set.of(VehicleAssignment.of(police), VehicleAssignment.of(ambulance)), new HashSet<>(emergency.getAssignedVehicles()));
        assertTrue(uncovered.isEmpty());
    }

    @Test
    void twoVehiclesOneSlot_closestIsAssigned_otherStaysAvailable() {
        Emergency emergency = createOpenEmergency("e-1", Severity.HIGH, EMERGENCY_POSITION);
        Vehicle nearVehicle = createVehicle("near", VehicleCategory.POLICE, kmNorthOf(EMERGENCY_POSITION, NEAR_KM));
        Vehicle farVehicle = createVehicle("far", VehicleCategory.POLICE, kmNorthOf(EMERGENCY_POSITION, FAR_KM));
        localAssignment.handleEmergency(emergency);
        assertEquals(VehicleStatus.EN_ROUTE, nearVehicle.getStatus());
        assertEquals(VehicleStatus.AVAILABLE, farVehicle.getStatus());
        assertEquals(List.of(VehicleAssignment.of(nearVehicle)), emergency.getAssignedVehicles());
    }

    @Test
    void oneVehicleTwoEmergencies_goesToMoreSevereEvenIfFarther() {
        Position vehiclePosition = EMERGENCY_POSITION;
        Emergency emergencyLow = createOpenEmergency("e-low", Severity.LOW, kmNorthOf(vehiclePosition, NEAR_KM));
        Emergency emergencyHigh = createOpenEmergency("e-high", Severity.HIGH, kmNorthOf(vehiclePosition, -MODERATE_KM));
        Vehicle vehicle = createVehicle("v1", VehicleCategory.POLICE, vehiclePosition);
        localAssignment.handleEmergency(emergencyHigh);
        assertEquals(List.of(VehicleAssignment.of(vehicle)), emergencyHigh.getAssignedVehicles());
        assertTrue(emergencyLow.getAssignedVehicles().isEmpty());
        assertEquals(emergencyHigh.getPosition(), vehicle.getDestination());
    }

    @Test
    void highEmergency_vehicleBeyondTenMinutes_isHeldAsBackup() {
        Emergency emergency = createOpenEmergency("e-1", Severity.HIGH, EMERGENCY_POSITION);
        Vehicle vehicle = createVehicle("v1", VehicleCategory.POLICE, kmNorthOf(EMERGENCY_POSITION, BEYOND_TOO_FAR_KM));
        List<VehicleCategory> uncovered = localAssignment.handleEmergency(emergency);
        assertEquals(VehicleStatus.RESERVED, vehicle.getStatus());
        assertTrue(emergency.getAssignedVehicles().isEmpty());
        assertEquals(List.of(VehicleCategory.POLICE), uncovered); // in attesa dell'esito della fase 3
        assertEquals(1, localAssignment.backupCount(emergency.getId(), VehicleCategory.POLICE));
    }

    // fase 2: dirottamento dei veicoli in viaggio

    @Test
    void enRouteVehicle_isDivertedToMoreSevereEmergency() {
        Emergency emergencyLow = createOpenEmergency("e-low", Severity.LOW, EMERGENCY_POSITION);
        Vehicle vehicle = createVehicle("v1", VehicleCategory.POLICE, kmNorthOf(EMERGENCY_POSITION, FAR_KM));
        sendEnRoute(vehicle, emergencyLow);
        Emergency emergencyHigh = createOpenEmergency("e-high", Severity.HIGH, kmNorthOf(vehicle.getPosition(), NEAR_KM));
        localAssignment.handleEmergency(emergencyHigh);
        assertEquals(emergencyHigh.getPosition(), vehicle.getDestination());
        assertEquals(List.of(VehicleAssignment.of(vehicle)), emergencyHigh.getAssignedVehicles());
        assertTrue(emergencyLow.getAssignedVehicles().isEmpty());
    }

    @Test
    void enRouteVehicle_isNotDivertedToEqualSeverityEmergency() {
        Emergency firstEmergencyHigh = createOpenEmergency("e-firstHigh", Severity.HIGH, EMERGENCY_POSITION);
        Vehicle vehicle = createVehicle("v1", VehicleCategory.POLICE, kmNorthOf(EMERGENCY_POSITION, FAR_KM));
        sendEnRoute(vehicle, firstEmergencyHigh);
        Emergency secondEmergencyHigh = createOpenEmergency("e-secondHigh", Severity.HIGH, kmNorthOf(vehicle.getPosition(), NEAR_KM));
        List<VehicleCategory> uncovered = localAssignment.handleEmergency(secondEmergencyHigh);
        assertEquals(firstEmergencyHigh.getPosition(), vehicle.getDestination());
        assertEquals(List.of(VehicleAssignment.of(vehicle)), firstEmergencyHigh.getAssignedVehicles());
        assertTrue(secondEmergencyHigh.getAssignedVehicles().isEmpty());
        assertEquals(List.of(VehicleCategory.POLICE), uncovered);
    }

    @Test
    void enRouteVehicleAboutToArrive_isNotDiverted() {
        Emergency emergencyLow = createOpenEmergency("e-low", Severity.LOW, EMERGENCY_POSITION);
        Vehicle vehicle = createVehicle("v1", VehicleCategory.POLICE, kmNorthOf(EMERGENCY_POSITION, ABOUT_TO_ARRIVE_KM));
        sendEnRoute(vehicle, emergencyLow);
        Emergency emergencyHigh = createOpenEmergency("e-high", Severity.HIGH, kmNorthOf(vehicle.getPosition(), NEAR_KM));
        localAssignment.handleEmergency(emergencyHigh);
        assertEquals(emergencyLow.getPosition(), vehicle.getDestination());
        assertEquals(List.of(VehicleAssignment.of(vehicle)), emergencyLow.getAssignedVehicles());
        assertTrue(emergencyHigh.getAssignedVehicles().isEmpty());
    }
}