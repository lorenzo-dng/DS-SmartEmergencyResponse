package integration.vehicle;

import domain.common.Position;
import domain.emergency.EmergencyId;
import domain.vehicle.Vehicle;
import domain.vehicle.VehicleCategory;
import domain.vehicle.VehicleId;
import domain.vehicle.VehicleStatus;
import domain.zone.ZoneId;
import integration.testkit.Await;
import integration.testkit.FakeLoanNodeClient;
import integration.testkit.ZoneStateFactory;
import io.vertx.core.Vertx;
import node.persistence.SqliteDatabase;
import node.persistence.VehicleRepository;
import node.topology.ZoneGridFactory;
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
import static org.junit.jupiter.api.Assertions.assertFalse;

// integration tests
public class BorrowedArrivalRejectionTest {

    private static final Position EMERGENCY_POSITION = new Position(44.5, 12.5);
    private static final Position BASE_POSITION = kmNorthOf(EMERGENCY_POSITION, 0.03); // base a circa 30 m dall'emergenza
    private static final EmergencyId EMERGENCY_ID = new EmergencyId("e-1");
    private static final ZoneId REQUESTER_ZONE = ZoneGridFactory.zoneIdOf(0, 1);
    private static final long CYCLE_TIMEOUT_MS = 10_000;
    private static final double REAL_TIME_SCALE = 1.0;

    @TempDir
    Path tempDir;
    private Vertx vertx;
    private ZoneState zoneState;
    private FakeLoanNodeClient nodeClient;
    private VehicleLifecycleManager lifecycleManager;

    @BeforeEach
    void setUp() {
        Path dbFile = tempDir.resolve("node.db");
        vertx = Vertx.vertx();
        zoneState = ZoneStateFactory.createZone(dbFile);
        LocalAssignment localAssignment = new LocalAssignment(zoneState);
        nodeClient = new FakeLoanNodeClient(vertx);
        VehicleRepository vehicleRepository = new VehicleRepository(new SqliteDatabase(dbFile.toString()));
        lifecycleManager = new VehicleLifecycleManager(zoneState, localAssignment, vertx, vehicleRepository, nodeClient, REAL_TIME_SCALE);
    }

    @AfterEach
    void tearDown() throws Exception {
        Await.await(vertx.close());
    }

    // helper methods

    // crea un veicolo prestato che sta per arrivare sull'emergenza
    private Vehicle createLentVehicleArrivingNow() {
        Vehicle vehicle = new Vehicle(new VehicleId("lent"), VehicleCategory.POLICE, BASE_POSITION);
        vehicle.setPosition(EMERGENCY_POSITION);
        vehicle.setStatus(VehicleStatus.EN_ROUTE);
        vehicle.setDestination(EMERGENCY_POSITION);
        zoneState.addVehicle(vehicle);
        zoneState.addActiveLoan(vehicle.getId(), EMERGENCY_ID, REQUESTER_ZONE, VehicleCategory.POLICE);
        return vehicle;
    }

    @Test
    void rejectedArrival_endsTheLoanAtOnce_andVehicleReturnsToBase() throws InterruptedException {
        nodeClient.rejectArrivals(); // l'initiator risponde 409: il veicolo non serve più
        Vehicle vehicle = createLentVehicleArrivingNow();
        lifecycleManager.start(); // avanza la posizione del veicolo
        Await.until(() -> vehicle.isAtBase() && vehicle.getStatus() == VehicleStatus.AVAILABLE, CYCLE_TIMEOUT_MS, "Rejected vehicle is back at base and available");
        assertEquals(BASE_POSITION, vehicle.getPosition());
        assertFalse(zoneState.hasActiveLoan(vehicle.getId())); // il prestito è terminato: la zona può riassegnare il veicolo
        assertEquals(1, nodeClient.arrivalNotifications().size()); // l'arrivo è stato notificato una sola volta, alla zona che aveva richiesto il veicolo
        assertEquals(REQUESTER_ZONE, nodeClient.arrivalNotifications().getFirst().requesterZoneId());
    }
}