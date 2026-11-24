package integration.testkit;

import communication.NeighborHealth;
import communication.contractnet.ContractNetNodeClient;
import domain.zone.ZoneId;
import io.vertx.core.Vertx;
import node.persistence.SqliteDatabase;
import node.persistence.VehicleRepository;
import node.server.NodeServer;
import node.vehicle.VehicleLifecycleManager;
import node.zone.Contractor;
import node.zone.EmergencyDispatcher;
import node.zone.ZoneState;

import java.io.IOException;
import java.nio.file.Path;
import java.util.Set;

// nodo per i test
public final class TestNode {

    private static final int DEFAULT_RESERVATION_TIMEOUT_MS = 60_000; // i test che non verificano il timeout non devono mai vederlo scattare
    private static final int UNUSED_TIMEOUT_MS = 1; // il client Contract Net non viene mai usato: senza vicini la fase 3 non invia nulla
    private final Vertx vertx;
    private final int port;
    private final ZoneState zoneState;
    private final FakeNodeClient nodeClient;
    private final NodeServer server;

    private TestNode(Vertx vertx, int port, ZoneState zoneState, FakeNodeClient nodeClient, NodeServer server) {
        this.vertx = vertx;
        this.port = port;
        this.zoneState = zoneState;
        this.nodeClient = nodeClient;
        this.server = server;
    }

    public static TestNode createNode(Vertx vertx, Path dbFile, ZoneId zoneId) throws IOException {
        return create(vertx, dbFile, zoneId, DEFAULT_RESERVATION_TIMEOUT_MS);
    }

    // crea un nodo
    public static TestNode create(Vertx vertx, Path dbFile, ZoneId zoneId, int reservationTimeoutMs) throws IOException {
        int port = FreePort.find();
        ZoneState zoneState = ZoneStateFactory.create(dbFile, zoneId); // crea la zona
        FakeNodeClient nodeClient = new FakeNodeClient(vertx);
        VehicleRepository vehicleRepository = new VehicleRepository(new SqliteDatabase(dbFile.toString()));
        Contractor contractor = new Contractor(zoneState, vehicleRepository, vertx, reservationTimeoutMs);
        VehicleLifecycleManager lifecycleManager = new VehicleLifecycleManager(zoneState, vertx, vehicleRepository, nodeClient);
        ContractNetNodeClient contractNetClient = new ContractNetNodeClient(vertx, neighborId -> "unused", new NeighborHealth(Set.of()), UNUSED_TIMEOUT_MS);
        EmergencyDispatcher dispatcher = new EmergencyDispatcher(zoneState, contractNetClient, Set.of());
        return new TestNode(vertx, port, zoneState, nodeClient, new NodeServer(port, zoneState, contractor, lifecycleManager, dispatcher));
    }

    // avvia il server HTTP
    public void start() throws Exception {
        Await.await(vertx.deployVerticle(server));
    }

    public int port() {
        return port;
    }

    public ZoneState zoneState() {
        return zoneState;
    }

    public FakeNodeClient nodeClient() {
        return nodeClient;
    }
}