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

// system tests: vengono avviati solo se viene indicato -Dsystem=true al momento dell'esecuzione dei test. Questo perché sono lenti da eseguire e richiedono Docker
@EnabledIfSystemProperty(named = "system", matches = "true")
public class EmergencyResponseSystemTest {

    private static final String CITY = "cesena"; // citta di riferimento
    private static final String ZONE = "zone-0-0"; // zona in cui si segnalano le emergenze
    private static final int HTTP_CREATED = 201;
    private static final double NEAR_BASE_OFFSET_DEGREES = 0.004; // 50 km/h il veicolo impiega circa 32 s ad arrivare all'emergenza
    private static final double SPACING_DEGREES = 0.01; // circa 1,1 km: le emergenze distinte sono molto più lontane del raggio dei duplicati (100 m)
    private static final Duration NODE_STARTUP_TIMEOUT = Duration.ofSeconds(60);
    private static final Duration PHASE_3_TIMEOUT = Duration.ofSeconds(30);
    private static final Duration CLOSURE_TIMEOUT = Duration.ofSeconds(90); // viaggio (circa 32 s) e intervento (2 s), con ampio margine per i controlli
    private static final long NODE_DOWNTIME_MS = 5_000; // durata di crash del nodo
    private static final String REAL_TIME_SCALE = "1"; // i test dipendono dalla durata reale dei viaggi

    @TempDir
    Path tempDir;
    private final DockerCompose compose = new DockerCompose();
    private final HttpNodeClient client = new HttpNodeClient();
    private Deployment deployment;
    private ZoneDatabase databases;

    // genera i file di configurazione
    @BeforeAll
    static void generateDeployment() throws IOException {
        DeploymentGenerator.main(new String[]{CITY, REAL_TIME_SCALE}); // genera docker-compose.yml, vehicles.json e grid.json
    }

    // avvia tutte i nodi (zone) della mappa
    @BeforeEach
    void startCluster() throws Exception {
        deployment = Deployment.read(); // legge i file di configurazione creati
        databases = new ZoneDatabase(compose, tempDir);
        compose.up(); // avvia i container
        for (String zoneId : deployment.zoneIds()) {
            waitUntilHealthy(zoneId); // attende che ogni zona risponda all'endpoint di health check
        }
    }

    // ferma tutti i nodi (zone) della mappa e rimuove anche i rispettivi volumi (db)
    @AfterEach
    void stopCluster() throws Exception {
        compose.down();
    }

    // helper methods

    private void waitUntilHealthy(String zoneId) throws Exception {
        Await.await(() -> client.isHealthy(deployment.portOf(zoneId)), NODE_STARTUP_TIMEOUT, "node " + zoneId + " is healthy");
    }

    // segnalazione di un'aggressione
    private static JsonObject assaultReport(Position position) {
        return new JsonObject()
                .put("type", EmergencyType.ASSAULT.name())
                .put("lat", position.latitude())
                .put("lon", position.longitude())
                .put("answers", new JsonObject().put("peopleInvolved", PeopleInvolved.TWO.name()).put("injuries", Answer.NO.name()));
    }

    // segnala l'emergenza al nodo della zona e restituisce il suo id
    private String reportEmergency(String zoneId, Position position) throws Exception {
        HttpResponse<String> response = client.postEmergency(deployment.portOf(zoneId), assaultReport(position));
        assertEquals(HTTP_CREATED, response.statusCode());
        return new JsonObject(response.body()).getString("emergencyId");
    }

    // verifica se un'emergenza è aperta
    private boolean isOpen(String zoneId, String emergencyId) throws Exception {
        return databases.openEmergencyIds(zoneId).contains(emergencyId);
    }

    // posizione vicina alla base della polizia della zona
    private Position nearPoliceBase(String zoneId) {
        Position base = deployment.baseOf(zoneId, VehicleCategory.POLICE);
        return new Position(base.latitude() + NEAR_BASE_OFFSET_DEGREES, base.longitude());
    }

    // genera una coordinata geografica lungo una linea nord-sud al centro della zona
    private static Position alongLatitude(Position center, int index, int count) {
        double offset = (index - (count - 1) / 2.0) * SPACING_DEGREES;
        return new Position(center.latitude() + offset, center.longitude());
    }

    // testa una sola emergenza a cui è assegnato un veicolo locale
    @Test
    void localEmergency_isServedByTheZone_andClosedAfterTheIntervention() throws Exception {
        String emergencyId = reportEmergency(ZONE, nearPoliceBase(ZONE));
        assertTrue(isOpen(ZONE, emergencyId)); // salvata nel db prima della risposta e ancora aperta: il veicolo è in viaggio
        Await.await(() -> !isOpen(ZONE, emergencyId), CLOSURE_TIMEOUT, "Intervention completed and emergency closed");
    }

    // testa piu emergenze a cui sono assegnate veicoli locali, con fase 3
    @Test
    void emergencyBeyondLocalCapacity_isCoveredByNeighborZone() throws Exception {
        int localPatrols = deployment.vehicleCount(ZONE, VehicleCategory.POLICE);
        Position center = deployment.centerOf(ZONE);
        for (int i = 0; i < localPatrols; i++) { // per ogni veicolo della polizia locale
            reportEmergency(ZONE, alongLatitude(center, i, localPatrols + 1)); // ogni pattuglia della zona parte per un'emergenza diversa
        }
        String beyondCapacityId = reportEmergency(ZONE, alongLatitude(center, localPatrols, localPatrols + 1)); // le pattuglie locali libere non bastano, è necessaria fase 3
        Await.await(() -> databases.borrowedVehicleCount(ZONE, beyondCapacityId) > 0, PHASE_3_TIMEOUT, "A neighbor zone lends a patrol");
    }

    @Test
    void nodeCrashDuringIntervention_isRecoveredAfterRestart() throws Exception {
        String emergencyId = reportEmergency(ZONE, nearPoliceBase(ZONE));
        compose.kill(ZONE); // crash del nodo mentre il veicolo è in viaggio
        assertTrue(isOpen(ZONE, emergencyId)); // il db sopravvive
        Thread.sleep(NODE_DOWNTIME_MS); // crash di 5 sec
        compose.start(ZONE); // avvia di nuovo il nodo
        waitUntilHealthy(ZONE); // attende che la zona risponda all'endpoint di health check
        Await.await(() -> !isOpen(ZONE, emergencyId), CLOSURE_TIMEOUT, "Restarted node completes the intervention and closes the emergency");
    }
}