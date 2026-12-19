package integration.vehicle;

import domain.common.Position;
import domain.emergency.Emergency;
import domain.emergency.EmergencyId;
import domain.emergency.Severity;
import domain.vehicle.VehicleCategory;
import domain.vehicle.VehicleId;
import domain.zone.ZoneId;
import integration.testkit.Await;
import integration.testkit.EmergencyFactory;
import integration.testkit.FakeLoanNodeClient;
import integration.testkit.FakeLoanNodeClient.DeadlineNotification;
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
import java.util.List;

import static integration.testkit.Assignments.police;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

// Integration tests
public class OnSceneGroupBarrierTest {

    private static final Position EMERGENCY_POSITION = new Position(44.5, 12.5);
    private static final EmergencyId EMERGENCY_ID = new EmergencyId("e-1");
    private static final ZoneId CONTRACTOR_A = ZoneGridFactory.zoneIdOf(0, 1);
    private static final ZoneId CONTRACTOR_B = ZoneGridFactory.zoneIdOf(0, 2);
    private static final VehicleId VEHICLE_A = new VehicleId("borrowed-a");
    private static final VehicleId VEHICLE_B = new VehicleId("borrowed-b");
    private static final int REQUIRED_POLICE_VEHICLE = 2;
    private static final long FIRST_ARRIVAL_MS = 1_000L;
    private static final long LAST_ARRIVAL_MS = 5_000L;
    private static final long INTERVENTION_DURATION_MS = 2_000L;
    private static final double REAL_TIME_SCALE = 1.0;

    @TempDir
    Path tempDir;
    private Vertx vertx;
    private ZoneState zoneState;
    private FakeLoanNodeClient nodeClient;
    private VehicleLifecycleManager lifecycleManager;
    private Emergency emergency;

    @BeforeEach
    void setUp() {
        Path dbFile = tempDir.resolve("node.db");
        vertx = Vertx.vertx();
        zoneState = ZoneStateFactory.createZone(dbFile);
        LocalAssignment localAssignment = new LocalAssignment(zoneState);
        nodeClient = new FakeLoanNodeClient(vertx);
        VehicleRepository vehicleRepository = new VehicleRepository(new SqliteDatabase(dbFile.toString()));
        lifecycleManager = new VehicleLifecycleManager(zoneState, localAssignment, vertx, vehicleRepository, nodeClient, REAL_TIME_SCALE);
        emergency = EmergencyFactory.createOpenEmergency(zoneState, EMERGENCY_ID, Severity.HIGH, EMERGENCY_POSITION, REQUIRED_POLICE_VEHICLE);
        borrow(VEHICLE_A, CONTRACTOR_A);
        borrow(VEHICLE_B, CONTRACTOR_B);
    }

    @AfterEach
    void tearDown() throws Exception {
        Await.await(vertx.close());
    }

    // Helper methods

    private void borrow(VehicleId vehicleId, ZoneId contractor) {
        zoneState.addBorrowedVehicle(vehicleId, EMERGENCY_ID, VehicleCategory.POLICE, contractor);
        emergency.addAssignedVehicle(police(vehicleId));
    }

    @Test
    void firstArrival_ofIncompleteGroup_doesNotNotifyAnyDeadline() {
        lifecycleManager.handleArrivalOnScene(emergency, VehicleCategory.POLICE, VEHICLE_A, FIRST_ARRIVAL_MS);
        assertTrue(nodeClient.deadlineNotifications().isEmpty());
    }

    @Test
    void lastArrival_completesGroup_notifiesEveryContractorWithTheSameDeadline() {
        lifecycleManager.handleArrivalOnScene(emergency, VehicleCategory.POLICE, VEHICLE_A, FIRST_ARRIVAL_MS);
        lifecycleManager.handleArrivalOnScene(emergency, VehicleCategory.POLICE, VEHICLE_B, LAST_ARRIVAL_MS);
        List<DeadlineNotification> notifications = nodeClient.deadlineNotifications();
        long expectedDeadline = LAST_ARRIVAL_MS + INTERVENTION_DURATION_MS;
        assertEquals(List.of(CONTRACTOR_A, CONTRACTOR_B), notifications.stream().map(DeadlineNotification::contractorZoneId).toList());
        List<Long> actualDeadlines = notifications.stream().map(notification -> notification.message().deadlineMillis()).toList();
        assertEquals(List.of(expectedDeadline, expectedDeadline), actualDeadlines);
    }

    @Test
    void duplicateArrival_ofIncompleteGroup_isRegisteredOnceAndDoesNotCompleteTheGroup() {
        lifecycleManager.handleArrivalOnScene(emergency, VehicleCategory.POLICE, VEHICLE_A, FIRST_ARRIVAL_MS);
        lifecycleManager.handleArrivalOnScene(emergency, VehicleCategory.POLICE, VEHICLE_A, FIRST_ARRIVAL_MS + 500);
        assertTrue(nodeClient.deadlineNotifications().isEmpty());
        lifecycleManager.handleArrivalOnScene(emergency, VehicleCategory.POLICE, VEHICLE_B, LAST_ARRIVAL_MS);
        assertEquals(2, nodeClient.deadlineNotifications().size());
    }
}