package integration.zone;

import domain.common.Position;
import domain.emergency.Emergency;
import domain.emergency.EmergencyId;
import domain.emergency.Severity;
import domain.vehicle.VehicleCategory;
import domain.vehicle.VehicleId;
import domain.zone.ZoneId;
import integration.testkit.EmergencyFactory;
import integration.testkit.ZoneStateFactory;
import node.topology.ZoneGridFactory;
import node.zone.ArrivalOutcome;
import node.zone.ZoneState;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;
import java.util.Optional;

import static integration.testkit.Assignments.police;
import static org.junit.jupiter.api.Assertions.assertEquals;

// integration tests
public class ZoneStateArrivalTest {

    private static final Position EMERGENCY_POSITION = new Position(44.5, 12.5);
    private static final EmergencyId EMERGENCY_ID = new EmergencyId("e-1");
    private static final ZoneId CONTRACTOR = ZoneGridFactory.zoneIdOf(0, 1);
    private static final VehicleId EXPECTED_VEHICLE = new VehicleId("expected");
    private static final VehicleId UNEXPECTED_VEHICLE = new VehicleId("unexpected");
    private static final long ARBITRARY_DEADLINE_MS = 100L; // istante arbitrario di completamento dell'intervento

    @TempDir
    Path tempDir;
    private ZoneState zoneState;

    @BeforeEach
    void setUp() {
        zoneState = ZoneStateFactory.createZone(tempDir.resolve("node.db"));
    }

    // helper methods

    // registra un'emergenza HIGH che richiede un veicolo della polizia
    private Emergency createOpenEmergency() {
        return EmergencyFactory.createOpenEmergency(zoneState, EMERGENCY_ID, Severity.HIGH, EMERGENCY_POSITION, 1);
    }

    @Test
    void unexpectedVehicle_withUncoveredSlot_isAdmittedAndRegisteredAsBorrowed() {
        Emergency emergency = createOpenEmergency();
        ArrivalOutcome outcome = zoneState.admitArrival(emergency, UNEXPECTED_VEHICLE, VehicleCategory.POLICE, CONTRACTOR);
        assertEquals(ArrivalOutcome.ADMITTED, outcome);
        assertEquals(List.of(police(UNEXPECTED_VEHICLE)), emergency.getAssignedVehicles());
        assertEquals(Optional.of(CONTRACTOR), zoneState.getBorrowedVehicleContractorZone(UNEXPECTED_VEHICLE, EMERGENCY_ID));
    }

    @Test
    void unexpectedVehicle_withNoUncoveredSlot_isRejected() {
        Emergency emergency = createOpenEmergency();
        zoneState.addBorrowedVehicle(EXPECTED_VEHICLE, EMERGENCY_ID, VehicleCategory.POLICE, CONTRACTOR);
        emergency.addAssignedVehicle(police(EXPECTED_VEHICLE));
        ArrivalOutcome outcome = zoneState.admitArrival(emergency, UNEXPECTED_VEHICLE, VehicleCategory.POLICE, CONTRACTOR);
        assertEquals(ArrivalOutcome.REJECTED, outcome);
    }

    @Test
    void arrivalAfterDeadlineWasSet_isAlreadyRegistered() {
        Emergency emergency = createOpenEmergency();
        zoneState.addBorrowedVehicle(EXPECTED_VEHICLE, EMERGENCY_ID, VehicleCategory.POLICE, CONTRACTOR);
        emergency.addAssignedVehicle(police(EXPECTED_VEHICLE));
        List<VehicleId> arrived = zoneState.registerArrivalOnScene(EMERGENCY_ID, VehicleCategory.POLICE, EXPECTED_VEHICLE);
        zoneState.saveOnSceneGroupCompletion(emergency, VehicleCategory.POLICE, arrived, ARBITRARY_DEADLINE_MS, vehicleId -> null); // il primo arrivo ha già fissato la scadenza
        ArrivalOutcome outcome = zoneState.admitArrival(emergency, EXPECTED_VEHICLE, VehicleCategory.POLICE, CONTRACTOR); // il contractor non ha ricevuto l'ack e notifica di nuovo l'arrivo
        assertEquals(ArrivalOutcome.ALREADY_REGISTERED, outcome);
    }
}