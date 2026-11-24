package integration.vehicle;

import communication.NeighborHealth;
import communication.handoff.NodeClient;
import domain.common.Position;
import domain.emergency.*;
import domain.utils.GeoUtils;
import domain.vehicle.Vehicle;
import domain.vehicle.VehicleCategory;
import domain.vehicle.VehicleId;
import domain.vehicle.VehicleStatus;
import integration.testkit.Await;
import integration.testkit.EmergencyFactory;
import integration.testkit.ZoneStateFactory;
import io.vertx.core.Vertx;
import node.persistence.SqliteDatabase;
import node.persistence.VehicleCheckpoint;
import node.persistence.VehicleRepository;
import node.vehicle.VehicleLifecycleManager;
import node.zone.ZoneState;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import static integration.testkit.Positions.kmNorthOf;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

// integration tests
public class VehicleLifecycleManagerTest {

    private static final Position EMERGENCY_POSITION = new Position(44.5, 12.5);
    private static final double ADJACENT_KM = 0.03;
    private static final double TRAVEL_KM = 5.0; // il viaggio di andata dura 6 min
    private static final double HALF_TRAVEL_KM = TRAVEL_KM / 2;
    private static final double POSITION_TOLERANCE_KM = 0.05; // tolleranza di 50 metri
    private static final long MINUTE_MS = 60_000L; // ms di viaggio
    private static final long CRASH_DURING_TRAVEL_MS = 3 * MINUTE_MS; // durata del crash: 3 min (metà della durata del viaggio di andata)
    private static final long LONG_CRASH_MS = 20 * MINUTE_MS; // durata del crash: 20 min (più del viaggio di andata e ritorno)
    private static final long CYCLE_TIMEOUT_MS = 10_000;
    private static final int UNUSED_TIMEOUT_MS = 1;
    private static final int UNUSED_RETRY_MS = 1;
    private static final long EVENT_LOOP_TIMEOUT_SECONDS = 5;

    @TempDir
    Path tempDir;
    private Vertx vertx;
    private ZoneState zoneState;
    private VehicleLifecycleManager lifecycleManager;

    @BeforeEach
    void setUp() {
        Path dbFile = tempDir.resolve("node.db");
        vertx = Vertx.vertx();
        zoneState = ZoneStateFactory.createZone(dbFile);
        VehicleRepository vehicleRepository = new VehicleRepository(new SqliteDatabase(dbFile.toString()));
        NodeClient nodeClient = new NodeClient(vertx, zoneId -> "unused", new NeighborHealth(Set.of()), UNUSED_TIMEOUT_MS, UNUSED_RETRY_MS); // non viene usato, serve solo per il costruttore successivo
        lifecycleManager = new VehicleLifecycleManager(zoneState, vertx, vehicleRepository, nodeClient);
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
        Vehicle vehicle = new Vehicle(new VehicleId("v1"), VehicleCategory.POLICE, ZoneStateFactory.ZONE_ID, basePosition, Vehicle.MAX_BATTERY_LEVEL);
        zoneState.addVehicle(vehicle);
        return vehicle;
    }

    // checkpoint di un veicolo locale in viaggio verso l'emergenza
    private VehicleCheckpoint enRouteCheckpoint(Vehicle vehicle, Position position, long elapsedMs) {
        return new VehicleCheckpoint(vehicle.getId(), VehicleStatus.EN_ROUTE, position, EMERGENCY_POSITION, Vehicle.MAX_BATTERY_LEVEL, System.currentTimeMillis() - elapsedMs, null, null, null, null);
    }

    // esegue l'azione sull'event loop di Vert.x, in modo che i timer impostati dall'azione partano solo quando l'azione è finita, quindi non possono interferire da un altro thread
    private void runOnEventLoop(Runnable action) throws Exception {
        CompletableFuture<Void> done = new CompletableFuture<>();
        vertx.getOrCreateContext().runOnContext(unused -> {
            try {
                action.run();
                done.complete(null); // segna che l'azione è completata
            } catch (Throwable error) {
                done.completeExceptionally(error);
            }
        });
        done.get(EVENT_LOOP_TIMEOUT_SECONDS, TimeUnit.SECONDS); // aspetta al massimo 5 secondi per far terminare l'azione. Se l'azione impiega più di 5 sec, lancia un'eccezione
    }

    @Test
    void localIntervention_closesEmergency_andVehicleReturnsToBase() throws Exception {
        Position base = kmNorthOf(EMERGENCY_POSITION, ADJACENT_KM);
        Emergency emergency = createOpenEmergency();
        Vehicle vehicle = createPoliceVehicle(base);
        zoneState.handleEmergency(emergency); // fase 1: il veicolo parte verso l'emergenza
        lifecycleManager.start(); // avanza la posizione del veicolo
        Await.until(() -> emergency.getStatus() == EmergencyStatus.CLOSED && vehicle.getStatus() == VehicleStatus.AVAILABLE && vehicle.getDestination() == null, CYCLE_TIMEOUT_MS, "Intervention completed and vehicle back at base"); // legge lo stato a intervalli regolari
        assertEquals(base, vehicle.getPosition());
    }

    // recovery after crash

    @Test
    void crashDuringTravel_vehiclePositionAdvancesProportionallyToElapsedTime() throws Exception {
        Position start = kmNorthOf(EMERGENCY_POSITION, TRAVEL_KM);
        Vehicle vehicle = createPoliceVehicle(start);
        lifecycleManager.restoreVehicles(List.of(enRouteCheckpoint(vehicle, start, CRASH_DURING_TRAVEL_MS)));
        runOnEventLoop(lifecycleManager::recoverAfterCrash);
        assertEquals(VehicleStatus.EN_ROUTE, vehicle.getStatus());
        assertEquals(HALF_TRAVEL_KM, GeoUtils.haversine(vehicle.getPosition(), EMERGENCY_POSITION), POSITION_TOLERANCE_KM);
    }

    @Test
    void longCrash_arrivalInterventionAndReturnAreReconstructed() throws Exception {
        Position base = kmNorthOf(EMERGENCY_POSITION, TRAVEL_KM);
        Emergency emergency = createOpenEmergency();
        Vehicle vehicle = createPoliceVehicle(base);
        emergency.addAssignedVehicle(VehicleAssignment.of(vehicle));
        lifecycleManager.restoreVehicles(List.of(enRouteCheckpoint(vehicle, base, LONG_CRASH_MS)));
        runOnEventLoop(lifecycleManager::recoverAfterCrash);
        assertEquals(EmergencyStatus.CLOSED, emergency.getStatus());
        assertEquals(VehicleStatus.AVAILABLE, vehicle.getStatus());
        assertNull(vehicle.getDestination());
        assertEquals(base, vehicle.getPosition());
    }
}