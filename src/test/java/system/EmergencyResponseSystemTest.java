package system;

import domain.common.Position;
import domain.emergency.EmergencyType;
import domain.triage.assault.PeopleInvolved;
import domain.triage.common.Answer;
import domain.vehicle.VehicleCategory;
import io.vertx.core.json.JsonObject;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.io.TempDir;
import system.testkit.*;
import tools.DeploymentGenerator;

import java.io.IOException;
import java.net.http.HttpResponse;
import java.nio.file.Path;
import java.time.Duration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

// System tests: run with -Dsystem=true
@EnabledIfSystemProperty(named = "system", matches = "true")
public class EmergencyResponseSystemTest {

    private static final String CITY = "cesena";
    private static final String ZONE = "zone-0-0";
    private static final int HTTP_CREATED = 201;
    private static final double NEAR_BASE_OFFSET_DEGREES = 0.004;
    private static final double SPACING_DEGREES = 0.01;
    private static final Duration NODE_STARTUP_TIMEOUT = Duration.ofSeconds(60);
    private static final Duration PHASE_3_TIMEOUT = Duration.ofSeconds(30);
    private static final Duration CLOSURE_TIMEOUT = Duration.ofSeconds(90);
    private static final long NODE_DOWNTIME_MS = 5_000;
    private static final String REAL_TIME_SCALE = "1";

    @TempDir
    Path tempDir;
    private final DockerCompose compose = new DockerCompose();
    private final HttpNodeClient client = new HttpNodeClient();
    private Deployment deployment;
    private ZoneDatabase databases;

    @BeforeAll
    static void generateDeployment() throws IOException {
        DeploymentGenerator.main(new String[]{CITY, REAL_TIME_SCALE});
    }

    @BeforeEach
    void startCluster() throws Exception {
        deployment = Deployment.read();
        databases = new ZoneDatabase(compose, tempDir);
        compose.up();
        for (String zoneId : deployment.zoneIds()) {
            waitUntilHealthy(zoneId);
        }
    }

    @AfterEach
    void stopCluster() throws Exception {
        compose.down();
    }

    // Helper methods

    private void waitUntilHealthy(String zoneId) throws Exception {
        Await.await(() -> client.isHealthy(deployment.portOf(zoneId)), NODE_STARTUP_TIMEOUT, "node " + zoneId + " is healthy");
    }

    private static JsonObject assaultReport(Position position) {
        return new JsonObject()
                .put("type", EmergencyType.ASSAULT.name())
                .put("lat", position.latitude())
                .put("lon", position.longitude())
                .put("answers", new JsonObject().put("peopleInvolved", PeopleInvolved.TWO.name()).put("injuries", Answer.NO.name()));
    }

    private String reportEmergency(String zoneId, Position position) throws Exception {
        HttpResponse<String> response = client.postEmergency(deployment.portOf(zoneId), assaultReport(position));
        assertEquals(HTTP_CREATED, response.statusCode());
        return new JsonObject(response.body()).getString("emergencyId");
    }

    private boolean isOpen(String zoneId, String emergencyId) throws Exception {
        return databases.openEmergencyIds(zoneId).contains(emergencyId);
    }

    private Position nearPoliceBase(String zoneId) {
        Position base = deployment.baseOf(zoneId, VehicleCategory.POLICE);
        return new Position(base.latitude() + NEAR_BASE_OFFSET_DEGREES, base.longitude());
    }

    private static Position alongLatitude(Position center, int index, int count) {
        double offset = (index - (count - 1) / 2.0) * SPACING_DEGREES;
        return new Position(center.latitude() + offset, center.longitude());
    }

    @Test
    void localEmergency_isServedByTheZone_andClosedAfterTheIntervention() throws Exception {
        String emergencyId = reportEmergency(ZONE, nearPoliceBase(ZONE));
        assertTrue(isOpen(ZONE, emergencyId));
        Await.await(() -> !isOpen(ZONE, emergencyId), CLOSURE_TIMEOUT, "Intervention completed and emergency closed");
    }

    @Test
    void emergencyBeyondLocalCapacity_isCoveredByNeighborZone() throws Exception {
        int localPatrols = deployment.vehicleCount(ZONE, VehicleCategory.POLICE);
        Position center = deployment.centerOf(ZONE);
        for (int i = 0; i < localPatrols; i++) {
            reportEmergency(ZONE, alongLatitude(center, i, localPatrols + 1));
        }
        String beyondCapacityId = reportEmergency(ZONE, alongLatitude(center, localPatrols, localPatrols + 1));
        Await.await(() -> databases.borrowedVehicleCount(ZONE, beyondCapacityId) > 0, PHASE_3_TIMEOUT, "A neighbor zone lends a patrol");
    }

    @Test
    void nodeCrashDuringIntervention_isRecoveredAfterRestart() throws Exception {
        String emergencyId = reportEmergency(ZONE, nearPoliceBase(ZONE));
        compose.kill(ZONE);
        assertTrue(isOpen(ZONE, emergencyId));
        Thread.sleep(NODE_DOWNTIME_MS);
        compose.start(ZONE);
        waitUntilHealthy(ZONE);
        Await.await(() -> !isOpen(ZONE, emergencyId), CLOSURE_TIMEOUT, "Restarted node completes the intervention and closes the emergency");
    }
}