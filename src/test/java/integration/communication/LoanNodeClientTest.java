package integration.communication;

import communication.loan.ArrivedOnScene;
import communication.loan.InterventionCompleted;
import communication.loan.LoanNodeClient;
import domain.emergency.EmergencyId;
import domain.vehicle.VehicleCategory;
import domain.vehicle.VehicleId;
import domain.zone.ZoneId;
import integration.testkit.Await;
import integration.testkit.FreePort;
import io.vertx.core.Vertx;
import node.topology.ZoneGridFactory;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.IntUnaryOperator;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

// Integration tests
public class LoanNodeClientTest {

    private static final int HTTP_NO_CONTENT = 204;
    private static final int HTTP_CONFLICT = 409;
    private static final int HTTP_INTERNAL_ERROR = 500;
    private static final ZoneId PEER_ZONE = ZoneGridFactory.zoneIdOf(0, 1);
    private static final EmergencyId EMERGENCY_ID = new EmergencyId("e-1");
    private static final VehicleId VEHICLE_ID = new VehicleId("v1");
    private static final int REQUEST_TIMEOUT_MS = 1_000;
    private static final int RETRY_INTERVAL_MS = 50;
    private static final long WAIT_MS = 5_000;
    private static final long RETRY_OBSERVATION_MS = 10L * RETRY_INTERVAL_MS;
    private Vertx vertx;
    private final AtomicInteger requestsReceived = new AtomicInteger();

    @BeforeEach
    void setUp() {
        vertx = Vertx.vertx();
    }

    @AfterEach
    void tearDown() throws Exception {
        Await.await(vertx.close());
    }

    // Helper methods

    private int startServer(IntUnaryOperator statusForRequestNumber) throws Exception {
        int port = FreePort.find();
        Await.await(vertx.createHttpServer().requestHandler(request -> {
            int status = statusForRequestNumber.applyAsInt(requestsReceived.incrementAndGet());
            request.response().setStatusCode(status).end();
        }).listen(port));
        return port;
    }

    private LoanNodeClient clientFor(int port) {
        return new LoanNodeClient(vertx, zoneId -> "localhost:" + port, REQUEST_TIMEOUT_MS, RETRY_INTERVAL_MS);
    }

    @Test
    void serverError_isRetriedUntilTheMessageIsAcknowledged() throws Exception {
        int port = startServer(requestNumber -> requestNumber == 1 ? HTTP_INTERNAL_ERROR : HTTP_NO_CONTENT);
        CountDownLatch acknowledged = new CountDownLatch(1);
        clientFor(port).notifyCompletion(PEER_ZONE, new InterventionCompleted(EMERGENCY_ID, VEHICLE_ID, VehicleCategory.POLICE), acknowledged::countDown);
        assertTrue(acknowledged.await(WAIT_MS, TimeUnit.MILLISECONDS));
        assertEquals(2, requestsReceived.get());
    }

    @Test
    void clientError_isNotRetried() throws Exception {
        int port = startServer(requestNumber -> HTTP_CONFLICT);
        CountDownLatch rejected = new CountDownLatch(1);
        clientFor(port).notifyArrival(PEER_ZONE, new ArrivedOnScene(EMERGENCY_ID, VEHICLE_ID, VehicleCategory.POLICE, PEER_ZONE), rejected::countDown);
        assertTrue(rejected.await(WAIT_MS, TimeUnit.MILLISECONDS));
        Thread.sleep(RETRY_OBSERVATION_MS);
        assertEquals(1, requestsReceived.get());
    }
}