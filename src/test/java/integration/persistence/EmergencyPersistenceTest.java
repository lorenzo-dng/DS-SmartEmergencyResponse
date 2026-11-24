package integration.persistence;

import domain.common.Position;
import domain.emergency.Emergency;
import domain.emergency.EmergencyId;
import domain.emergency.EmergencyType;
import domain.emergency.Severity;
import domain.vehicle.VehicleCategory;
import domain.vehicle.VehicleId;
import domain.zone.ZoneId;
import integration.testkit.Assignments;
import integration.testkit.EmergencyFactory;
import integration.testkit.ZoneStateFactory;
import node.persistence.BorrowedVehicleInfo;
import node.topology.ZoneGridFactory;
import node.zone.ZoneState;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

// integration tests
public class EmergencyPersistenceTest {

    private static final Position EMERGENCY_POSITION = new Position(44.5, 12.5);
    private static final EmergencyId EMERGENCY_ID = new EmergencyId("e-1");
    private static final EmergencyType EMERGENCY_TYPE = EmergencyType.ASSAULT;
    private static final Severity EMERGENCY_SEVERITY = Severity.MEDIUM;
    private static final ZoneId CONTRACTOR_A = ZoneGridFactory.zoneIdOf(0, 1);
    private static final ZoneId CONTRACTOR_B = ZoneGridFactory.zoneIdOf(0, 2);
    private static final VehicleId BORROWED = new VehicleId("borrowed");
    private static final VehicleId VEHICLE_BORROWED_WITH_DEADLINE = new VehicleId("borrowed-with-deadline");
    private static final VehicleId VEHICLE_BORROWED_WITHOUT_DEADLINE =  new VehicleId("borrowed-without-deadline");
    private static final VehicleId VEHICLE_COMPLETED = new VehicleId("completed");
    private static final VehicleId VEHICLE_ARRIVED = new VehicleId("arrived");
    private static final VehicleId VEHICLE_ARRIVING_AFTER_RESTART = new VehicleId("arriving-after-restart");
    private static final long ARBITRARY_DEADLINE_MS = 100L; // istante arbitrario di completamento dell'intervento del vicolo sull'emergenza

    @TempDir
    Path tempDir;
    private Path dbFile;
    private ZoneState zoneState;

    @BeforeEach
    void setUp() {
        dbFile = tempDir.resolve("node.db");
        zoneState = ZoneStateFactory.createZone(dbFile);
    }

    // helper methods

    // simula il riavvio del nodo (ripopolando le mappe)
    private ZoneState restart() {
        ZoneState restarted = ZoneStateFactory.createZone(dbFile);
        restarted.restoreEmergencies();
        return restarted;
    }

    // crea un'emergenza che richiede il numero indicato di veicoli della polizia
    private Emergency createOpenEmergency(int policeQuantity) {
        return EmergencyFactory.createOpenEmergency(zoneState, EMERGENCY_ID, EMERGENCY_TYPE, EMERGENCY_SEVERITY, EMERGENCY_POSITION, policeQuantity);
    }

    @Test
    void emergencyAttributes_surviveRestart() {
        createOpenEmergency(1);
        Emergency restored = restart().getEmergency(EMERGENCY_ID).orElseThrow();
        assertEquals(EMERGENCY_TYPE, restored.getType());
        assertEquals(EMERGENCY_POSITION, restored.getPosition());
        assertEquals(EMERGENCY_SEVERITY, restored.getSeverity());
    }

    @Test
    void missingVehicleCount_survivesRestart() {
        Emergency emergency = createOpenEmergency(3);
        emergency.addAssignedVehicle(Assignments.police(VEHICLE_COMPLETED));
        emergency.markVehicleCompleted(VEHICLE_COMPLETED);
        zoneState.addBorrowedVehicle(BORROWED, EMERGENCY_ID, VehicleCategory.POLICE, CONTRACTOR_A);
        emergency.addAssignedVehicle(Assignments.police(BORROWED));
        zoneState.saveEmergency(emergency);
        ZoneState restarted = restart();
        Emergency restored = restarted.getEmergency(EMERGENCY_ID).orElseThrow();
        int stillMissingPoliceVehicle = 1;
        assertEquals(stillMissingPoliceVehicle, restarted.missingCount(restored, VehicleCategory.POLICE));
    }

    @Test
    void borrowedVehicles_surviveRestart_withAndWithoutDeadline() {
        Emergency emergency = createOpenEmergency(2);
        zoneState.addBorrowedVehicle(VEHICLE_BORROWED_WITH_DEADLINE, EMERGENCY_ID, VehicleCategory.POLICE, CONTRACTOR_A);
        zoneState.addBorrowedVehicle(VEHICLE_BORROWED_WITHOUT_DEADLINE, EMERGENCY_ID, VehicleCategory.POLICE, CONTRACTOR_B);
        emergency.addAssignedVehicle(Assignments.police(VEHICLE_BORROWED_WITH_DEADLINE));
        emergency.addAssignedVehicle(Assignments.police(VEHICLE_BORROWED_WITHOUT_DEADLINE));
        zoneState.saveOnSceneGroupCompletion(emergency, VehicleCategory.POLICE, List.of(VEHICLE_BORROWED_WITH_DEADLINE), ARBITRARY_DEADLINE_MS, vehicleId -> null); // fissa la scadenza solo per il primo
        zoneState.markDeadlineAcked(EMERGENCY_ID, VEHICLE_BORROWED_WITH_DEADLINE);
        Map<VehicleId, BorrowedVehicleInfo> borrowed = restart().getBorrowedVehicles().get(EMERGENCY_ID);
        assertEquals(ARBITRARY_DEADLINE_MS, borrowed.get(VEHICLE_BORROWED_WITH_DEADLINE).deadlineMillis());
        assertTrue(borrowed.get(VEHICLE_BORROWED_WITH_DEADLINE).deadlineAcked());
        assertNull(borrowed.get(VEHICLE_BORROWED_WITHOUT_DEADLINE).deadlineMillis());
    }

    @Test
    void arrivalsOnScene_surviveRestart() {
        createOpenEmergency(2);
        zoneState.registerArrivalOnScene(EMERGENCY_ID, VehicleCategory.POLICE, VEHICLE_ARRIVED);
        ZoneState restarted = restart();
        assertEquals(List.of(VEHICLE_ARRIVED, VEHICLE_ARRIVING_AFTER_RESTART), restarted.registerArrivalOnScene(EMERGENCY_ID, VehicleCategory.POLICE, VEHICLE_ARRIVING_AFTER_RESTART));
    }

    @Test
    void closedEmergency_doesNotSurviveRestart() {
        Emergency emergency = createOpenEmergency(1);
        emergency.addAssignedVehicle(Assignments.police(VEHICLE_COMPLETED));
        emergency.markVehicleCompleted(VEHICLE_COMPLETED);
        zoneState.saveEmergency(emergency);
        assertTrue(restart().getEmergency(EMERGENCY_ID).isEmpty());
    }
}