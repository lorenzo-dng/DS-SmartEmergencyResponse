package integration.vehicle;

import communication.loan.LoanNodeClient;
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
import node.vehicle.VehicleRecovery;
import node.zone.LocalAssignment;
import node.zone.ZoneState;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import static integration.testkit.Positions.kmNorthOf;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

// integration tests
public class VehicleRecoveryTest {

    private static final Position EMERGENCY_POSITION = new Position(44.5, 12.5);
    private static final double TRAVEL_KM = 5.0; // il viaggio di andata dura 6 min
    private static final double HALF_TRAVEL_KM = TRAVEL_KM / 2;
    private static final double POSITION_TOLERANCE_KM = 0.05; // tolleranza di 50 metri
    private static final long MINUTE_MS = 60_000L; // ms di viaggio
    private static final long CRASH_DURING_TRAVEL_MS = 3 * MINUTE_MS; // durata del crash: 3 min (metà della durata del viaggio di andata)
    private static final long LONG_CRASH_MS = 20 * MINUTE_MS; // durata del crash: 20 min (più del viaggio di andata e ritorno)
    private static final long SHORT_CRASH_MS = 1_000L;
    private static final long LONG_INTERVENTION_MS = 10 * MINUTE_MS;
    private static final int UNUSED_TIMEOUT_MS = 1;
    private static final int UNUSED_RETRY_MS = 1;
    private static final long EVENT_LOOP_TIMEOUT_SECONDS = 5;
    private static final double REAL_TIME_SCALE = 1.0;

    @TempDir
    Path tempDir;
    private Vertx vertx;
    private ZoneState zoneState;
    private VehicleRecovery recovery;

    @BeforeEach
    void setUp() {
        Path dbFile = tempDir.resolve("node.db");
        vertx = Vertx.vertx();
        zoneState = ZoneStateFactory.createZone(dbFile);
        LocalAssignment localAssignment = new LocalAssignment(zoneState);
        VehicleRepository vehicleRepository = new VehicleRepository(new SqliteDatabase(dbFile.toString()));
        LoanNodeClient loanNodeClient = new LoanNodeClient(vertx, zoneId -> "unused", UNUSED_TIMEOUT_MS, UNUSED_RETRY_MS);
        VehicleLifecycleManager lifecycleManager = new VehicleLifecycleManager(zoneState, localAssignment, vertx, vehicleRepository, loanNodeClient, REAL_TIME_SCALE);
        recovery = new VehicleRecovery(zoneState, vertx, loanNodeClient, REAL_TIME_SCALE, lifecycleManager);
    }

    @AfterEach
    void tearDown() throws Exception {
        Await.await(vertx.close());
    }

    // helper methods

    private Emergency createOpenEmergency() {
        return EmergencyFactory.createOpenEmergency(zoneState, new EmergencyId("e-1"), Severity.HIGH, EMERGENCY_POSITION, 1);
    }

    private Vehicle createPoliceVehicle(Position basePosition) {
        Vehicle vehicle = new Vehicle(new VehicleId("v1"), VehicleCategory.POLICE, basePosition);
        zoneState.addVehicle(vehicle);
        return vehicle;
    }

    // checkpoint di un veicolo locale in viaggio verso l'emergenza
    private VehicleCheckpoint enRouteCheckpoint(Vehicle vehicle, Position position, long elapsedMs) {
        return new VehicleCheckpoint(vehicle.getId(), VehicleStatus.EN_ROUTE, position, EMERGENCY_POSITION, System.currentTimeMillis() - elapsedMs, null, null, null, null);
    }

    // esegue l'azione sull'event loop di Vert.x, così i timer impostati dall'azione partono solo a azione finita
    private void runOnEventLoop(Runnable action) throws Exception {
        CompletableFuture<Void> done = new CompletableFuture<>();
        vertx.getOrCreateContext().runOnContext(unused -> {
            try {
                action.run();
                done.complete(null);
            } catch (Throwable error) {
                done.completeExceptionally(error);
            }
        });
        done.get(EVENT_LOOP_TIMEOUT_SECONDS, TimeUnit.SECONDS);
    }

    @Test
    void crashDuringTravel_vehiclePositionAdvancesProportionallyToElapsedTime() throws Exception {
        Position start = kmNorthOf(EMERGENCY_POSITION, TRAVEL_KM);
        Vehicle vehicle = createPoliceVehicle(start);
        recovery.restoreVehicles(List.of(enRouteCheckpoint(vehicle, start, CRASH_DURING_TRAVEL_MS)));
        runOnEventLoop(recovery::recoverAfterCrash);
        assertEquals(VehicleStatus.EN_ROUTE, vehicle.getStatus());
        assertEquals(HALF_TRAVEL_KM, GeoUtils.haversine(vehicle.getPosition(), EMERGENCY_POSITION), POSITION_TOLERANCE_KM);
    }

    @Test
    void longCrash_arrivalInterventionAndReturnAreReconstructed() throws Exception {
        Position base = kmNorthOf(EMERGENCY_POSITION, TRAVEL_KM);
        Emergency emergency = createOpenEmergency();
        Vehicle vehicle = createPoliceVehicle(base);
        emergency.addAssignedVehicle(VehicleAssignment.of(vehicle));
        recovery.restoreVehicles(List.of(enRouteCheckpoint(vehicle, base, LONG_CRASH_MS)));
        runOnEventLoop(recovery::recoverAfterCrash);
        assertEquals(EmergencyStatus.CLOSED, emergency.getStatus());
        assertEquals(VehicleStatus.AVAILABLE, vehicle.getStatus());
        assertNull(vehicle.getDestination());
        assertEquals(base, vehicle.getPosition());
    }

    @Test
    void crashDuringIntervention_withKnownDeadline_vehicleStaysOnSceneForTheRemainingTime() throws Exception {
        Vehicle vehicle = createPoliceVehicle(EMERGENCY_POSITION);
        long startedAt = System.currentTimeMillis() - SHORT_CRASH_MS;
        VehicleCheckpoint checkpoint = new VehicleCheckpoint(vehicle.getId(), VehicleStatus.ON_SCENE, EMERGENCY_POSITION, null, startedAt, null, null, startedAt, startedAt + LONG_INTERVENTION_MS);
        recovery.restoreVehicles(List.of(checkpoint));
        runOnEventLoop(recovery::recoverAfterCrash);
        assertEquals(VehicleStatus.ON_SCENE, vehicle.getStatus()); // il veicolo sta ancora eseguendo l'intervento sull'emergenza
    }
}