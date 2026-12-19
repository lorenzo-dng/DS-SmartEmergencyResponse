package integration.testkit;

import communication.contractnet.ContractNetNodeClient;
import domain.zone.ZoneId;
import io.vertx.core.Vertx;
import node.contractor.Contractor;
import node.persistence.SqliteDatabase;
import node.persistence.VehicleRepository;
import node.server.NodeServer;
import node.vehicle.VehicleLifecycleManager;
import node.vehicle.VehicleRecovery;
import node.zone.CrossZoneAssignment;
import node.zone.EmergencyDispatcher;
import node.zone.LocalAssignment;
import node.zone.ZoneState;

import java.io.IOException;
import java.nio.file.Path;
import java.util.Set;

public final class TestNode {

    private static final int DEFAULT_RESERVATION_TIMEOUT_MS = 60_000;
    private static final int UNUSED_TIMEOUT_MS = 1;
    private static final double REAL_TIME_SCALE = 1.0;
    private static final Set<ZoneId> NEIGHBORS = Set.of();
    private final Vertx vertx;
    private final int port;
    private final ZoneState zoneState;
    private final NodeServer server;

    private TestNode(Vertx vertx, int port, ZoneState zoneState, NodeServer server) {
        this.vertx = vertx;
        this.port = port;
        this.zoneState = zoneState;
        this.server = server;
    }

    public static TestNode createNode(Vertx vertx, Path dbFile, ZoneId zoneId) throws IOException {
        return create(vertx, dbFile, zoneId, DEFAULT_RESERVATION_TIMEOUT_MS);
    }

    public static TestNode create(Vertx vertx, Path dbFile, ZoneId zoneId, int reservationTimeoutMs) throws IOException {
        int port = FreePort.find();
        ZoneState zoneState = ZoneStateFactory.create(dbFile, zoneId);
        LocalAssignment localAssignment = new LocalAssignment(zoneState);
        FakeLoanNodeClient nodeClient = new FakeLoanNodeClient(vertx);
        VehicleRepository vehicleRepository = new VehicleRepository(new SqliteDatabase(dbFile.toString()));
        Contractor contractor = new Contractor(zoneState, vehicleRepository, vertx, reservationTimeoutMs);
        VehicleLifecycleManager lifecycleManager = new VehicleLifecycleManager(zoneState, localAssignment, vertx, vehicleRepository, nodeClient, REAL_TIME_SCALE);
        ContractNetNodeClient contractNetClient = new ContractNetNodeClient(vertx, neighborId -> "unused", UNUSED_TIMEOUT_MS);
        CrossZoneAssignment crossZoneAssignment = new CrossZoneAssignment(zoneState, localAssignment, contractNetClient, NEIGHBORS);
        EmergencyDispatcher dispatcher = new EmergencyDispatcher(zoneState, localAssignment, crossZoneAssignment);
        VehicleRecovery recovery = new VehicleRecovery(zoneState, vertx, nodeClient, REAL_TIME_SCALE, lifecycleManager);
        return new TestNode(vertx, port, zoneState, new NodeServer(port, zoneState, localAssignment, contractor, lifecycleManager, dispatcher, recovery));
    }

    public void start() throws Exception {
        Await.await(vertx.deployVerticle(server));
    }

    public int port() {
        return port;
    }

    public ZoneState zoneState() {
        return zoneState;
    }

}