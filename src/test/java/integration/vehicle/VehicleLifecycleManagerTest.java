package integration.vehicle;

import communication.loan.LoanNodeClient;
import domain.common.Position;
import domain.emergency.Emergency;
import domain.emergency.EmergencyId;
import domain.emergency.EmergencyStatus;
import domain.emergency.Severity;
import domain.vehicle.Vehicle;
import domain.vehicle.VehicleCategory;
import domain.vehicle.VehicleId;
import integration.testkit.Await;
import integration.testkit.EmergencyFactory;
import integration.testkit.ZoneStateFactory;
import io.vertx.core.Vertx;
import node.persistence.SqliteDatabase;
import node.persistence.VehicleRepository;
import node.vehicle.VehicleLifecycleManager;
import node.zone.LocalAssignment;
import node.zone.ZoneState;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;

import static integration.testkit.Positions.kmNorthOf;
import static org.junit.jupiter.api.Assertions.assertEquals;

// integration tests
public class VehicleLifecycleManagerTest {

    private static final Position EMERGENCY_POSITION = new Position(44.5, 12.5);
    private static final double ADJACENT_KM = 0.03;
    private static final long CYCLE_TIMEOUT_MS = 10_000;
    private static final int UNUSED_TIMEOUT_MS = 1;
    private static final int UNUSED_RETRY_MS = 1;
    private static final double REAL_TIME_SCALE = 1.0;

    @TempDir
    Path tempDir;
    private Vertx vertx;
    private ZoneState zoneState;
    private LocalAssignment localAssignment;
    private VehicleLifecycleManager lifecycleManager;

    @BeforeEach
    void setUp() {
        Path dbFile = tempDir.resolve("node.db");
        vertx = Vertx.vertx();
        zoneState = ZoneStateFactory.createZone(dbFile);
        localAssignment = new LocalAssignment(zoneState);
        VehicleRepository vehicleRepository = new VehicleRepository(new SqliteDatabase(dbFile.toString()));
        LoanNodeClient loanNodeClient = new LoanNodeClient(vertx, zoneId -> "unused", UNUSED_TIMEOUT_MS, UNUSED_RETRY_MS); // non viene usato, serve solo per il costruttore successivo
        lifecycleManager = new VehicleLifecycleManager(zoneState, localAssignment, vertx, vehicleRepository, loanNodeClient, REAL_TIME_SCALE);
    }

    @AfterEach
    void tearDown() throws Exception {
        Await.await(vertx.close());
    }

    // helper methods

    // registra in una zona un'emergenza HIGH che richiede un veicolo della polizia
    private Emergency createOpenEmergency() {
        return EmergencyFactory.createOpenEmergency(zoneState, new EmergencyId("e-1"), Severity.HIGH, EMERGENCY_POSITION, 1);
    }

    // crea un veicolo della polizia
    private Vehicle createPoliceVehicle(Position basePosition) {
        Vehicle vehicle = new Vehicle(new VehicleId("v1"), VehicleCategory.POLICE, basePosition);
        zoneState.addVehicle(vehicle);
        return vehicle;
    }

    @Test
    void localIntervention_closesEmergency_andVehicleReturnsToBase() throws Exception {
        Position base = kmNorthOf(EMERGENCY_POSITION, ADJACENT_KM);
        Emergency emergency = createOpenEmergency();
        Vehicle vehicle = createPoliceVehicle(base);
        localAssignment.handleEmergency(emergency); // fase 1: il veicolo parte verso l'emergenza
        lifecycleManager.start(); // avanza la posizione del veicolo
        Await.until(() -> emergency.getStatus() == EmergencyStatus.CLOSED && vehicle.isAtBase(), CYCLE_TIMEOUT_MS, "Intervention completed and vehicle back at base"); // legge lo stato a intervalli regolari
        assertEquals(base, vehicle.getPosition());
    }
}