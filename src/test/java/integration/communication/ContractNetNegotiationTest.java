package integration.communication;

import communication.contractnet.ContractNetNodeClient;
import domain.common.Position;
import domain.emergency.Emergency;
import domain.emergency.EmergencyId;
import domain.emergency.Severity;
import domain.emergency.VehicleAssignment;
import domain.vehicle.Vehicle;
import domain.vehicle.VehicleCategory;
import domain.vehicle.VehicleId;
import domain.vehicle.VehicleStatus;
import domain.zone.ZoneId;
import integration.testkit.*;
import io.vertx.core.Vertx;
import node.topology.ZoneGridFactory;
import node.zone.CrossZoneAssignment;
import node.zone.EmergencyDispatcher;
import node.zone.LocalAssignment;
import node.zone.ZoneState;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static integration.testkit.Positions.kmNorthOf;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

// integration tests
public class ContractNetNegotiationTest {

    private static final Position EMERGENCY_POSITION = new Position(44.5, 12.5);
    private static final EmergencyId EMERGENCY_ID = new EmergencyId("e-1");
    private static final ZoneId INITIATOR_ZONE = ZoneGridFactory.zoneIdOf(0, 1);
    private static final ZoneId CLOSE_CONTRACTOR = ZoneGridFactory.zoneIdOf(0, 0);
    private static final ZoneId DISTANT_CONTRACTOR = ZoneGridFactory.zoneIdOf(0, 2);
    private static final ZoneId UNREACHABLE_NEIGHBOR = ZoneGridFactory.zoneIdOf(1, 1); // zona vicina senza nessun server in ascolto
    private static final VehicleId CLOSE_VEHICLE = new VehicleId("close");
    private static final VehicleId DISTANT_VEHICLE = new VehicleId("distant");
    private static final double CLOSE_KM = 3.0; // distanza dall'emergenza (entro la soglia dei 10 minuti per le HIGH)
    private static final double DISTANT_KM = 5.0;
    private static final double BEYOND_TOO_FAR_KM = 12.0; // oltre la soglia dei 10 minuti per le HIGH (a 50 km/h)
    private static final int NEIGHBOR_TIMEOUT_MS = 2_000; // anche il vicino irraggiungibile non può bloccare la negoziazione oltre questo tempo
    private static final long TIMEOUT_TOLERANCE_MS = 300; // margine di misura sul tempo trascorso

    @TempDir
    Path tempDir;
    private Vertx vertx;

    @BeforeEach
    void setUp() {
        vertx = Vertx.vertx();
    }

    @AfterEach
    void tearDown() throws Exception {
        Await.await(vertx.close());
    }

    // helper methods

    // avvia un nodo contractor con un solo veicolo della polizia, a una certa distanza dall'emergenza nella zona dell'initiator
    private TestNode startContractor(ZoneId zone, VehicleId vehicleId, double distanceKm) throws Exception {
        TestNode node = TestNode.createNode(vertx, tempDir.resolve(zone.value() + ".db"), zone);
        node.zoneState().addVehicle(new Vehicle(vehicleId, VehicleCategory.POLICE, kmNorthOf(EMERGENCY_POSITION, distanceKm)));
        node.start();
        return node;
    }

    // crea il dispatcher dell'initiator, con client Contract Net reale che raggiunge i due contractor (e un vicino irraggiungibile)
    private EmergencyDispatcher createInitiator(ZoneState initiatorState, int closePort, int distantPort) throws IOException {
        Map<ZoneId, Integer> ports = Map.of(CLOSE_CONTRACTOR, closePort, DISTANT_CONTRACTOR, distantPort, UNREACHABLE_NEIGHBOR, FreePort.find());
        Set<ZoneId> neighbors = ports.keySet();
        ContractNetNodeClient client = new ContractNetNodeClient(vertx, zone -> "localhost:" + ports.get(zone), NEIGHBOR_TIMEOUT_MS);
        LocalAssignment localAssignment = new LocalAssignment(initiatorState);
        CrossZoneAssignment crossZoneAssignment = new CrossZoneAssignment(initiatorState, localAssignment, client, neighbors);
        return new EmergencyDispatcher(initiatorState, localAssignment, crossZoneAssignment);
    }

    // avvia un server che accetta le richieste ma non risponde mai: simula un nodo bloccato o una partizione di rete
    private int startMuteServer() throws Exception {
        int port = FreePort.find();
        Await.await(vertx.createHttpServer().requestHandler(request -> { }).listen(port));
        return port;
    }

    @Test
    void negotiation_activatesClosestOffer_andReleasesTheOther_evenIfOneNeighborIsUnreachable() throws Exception {
        TestNode closeContractor = startContractor(CLOSE_CONTRACTOR, CLOSE_VEHICLE, CLOSE_KM);
        TestNode distantContractor = startContractor(DISTANT_CONTRACTOR, DISTANT_VEHICLE, DISTANT_KM);
        ZoneState initiatorState = ZoneStateFactory.create(tempDir.resolve("initiator.db"), INITIATOR_ZONE);
        EmergencyDispatcher initiator = createInitiator(initiatorState, closeContractor.port(), distantContractor.port());
        Emergency emergency = EmergencyFactory.createOpenEmergency(initiatorState, EMERGENCY_ID, Severity.HIGH, EMERGENCY_POSITION, 1);
        Await.await(initiator.dispatch(emergency)); // avvia il dispatch dell'emergenza e attende fino alla restituzione della future
        assertEquals(List.of(VehicleAssignment.of(closeContractor.zoneState().getVehicle(CLOSE_VEHICLE))), emergency.getAssignedVehicles());
        assertEquals(VehicleStatus.EN_ROUTE, closeContractor.zoneState().getVehicle(CLOSE_VEHICLE).getStatus());
        assertTrue(closeContractor.zoneState().hasActiveLoan(CLOSE_VEHICLE));
        assertEquals(VehicleStatus.AVAILABLE, distantContractor.zoneState().getVehicle(DISTANT_VEHICLE).getStatus());
    }

    @Test
    void highEmergency_withoutLocalBackup_borrowsVehicleBeyondTenMinutes() throws Exception {
        TestNode contractor = startContractor(DISTANT_CONTRACTOR, DISTANT_VEHICLE, BEYOND_TOO_FAR_KM);
        ZoneState initiatorState = ZoneStateFactory.create(tempDir.resolve("initiator.db"), INITIATOR_ZONE);
        EmergencyDispatcher initiator = createInitiator(initiatorState, FreePort.find(), contractor.port()); // l'altro vicino non ha nessun server in ascolto
        Emergency emergency = EmergencyFactory.createOpenEmergency(initiatorState, EMERGENCY_ID, Severity.HIGH, EMERGENCY_POSITION, 1);
        Await.await(initiator.dispatch(emergency));
        assertEquals(List.of(VehicleAssignment.of(contractor.zoneState().getVehicle(DISTANT_VEHICLE))), emergency.getAssignedVehicles()); // senza riserve il limite dei 10 minuti non vale
    }

    @Test
    void highEmergency_withLocalBackup_keepsTheTenMinuteLimitForNeighbors() throws Exception {
        TestNode contractor = startContractor(DISTANT_CONTRACTOR, DISTANT_VEHICLE, BEYOND_TOO_FAR_KM);
        ZoneState initiatorState = ZoneStateFactory.create(tempDir.resolve("initiator.db"), INITIATOR_ZONE);
        Vehicle localBackup = new Vehicle(new VehicleId("local"), VehicleCategory.POLICE, kmNorthOf(EMERGENCY_POSITION, BEYOND_TOO_FAR_KM));
        initiatorState.addVehicle(localBackup); // oltre i 10 minuti: la fase 1 lo tiene come riserva
        EmergencyDispatcher initiator = createInitiator(initiatorState, FreePort.find(), contractor.port());
        Emergency emergency = EmergencyFactory.createOpenEmergency(initiatorState, EMERGENCY_ID, Severity.HIGH, EMERGENCY_POSITION, 1);
        Await.await(initiator.dispatch(emergency));
        assertEquals(List.of(VehicleAssignment.of(localBackup)), emergency.getAssignedVehicles()); // il vicino è oltre i 10 minuti e non offre nulla: viene attivata la riserva
    }

    @Test
    void neighborThatNeverAnswers_isIgnoredAfterTheTimeout_andTheOtherOfferIsUsed() throws Exception {
        int mutePort = startMuteServer(); // CLOSE_CONTRACTOR accetta la connessione ma non risponde
        TestNode contractor = startContractor(DISTANT_CONTRACTOR, DISTANT_VEHICLE, DISTANT_KM);
        ZoneState initiatorState = ZoneStateFactory.create(tempDir.resolve("initiator.db"), INITIATOR_ZONE);
        EmergencyDispatcher initiator = createInitiator(initiatorState, mutePort, contractor.port());
        Emergency emergency = EmergencyFactory.createOpenEmergency(initiatorState, EMERGENCY_ID, Severity.HIGH, EMERGENCY_POSITION, 1);
        long startedAt = System.currentTimeMillis();
        Await.await(initiator.dispatch(emergency));
        long elapsedMs = System.currentTimeMillis() - startedAt;
        assertEquals(List.of(VehicleAssignment.of(contractor.zoneState().getVehicle(DISTANT_VEHICLE))), emergency.getAssignedVehicles());
        assertTrue(elapsedMs >= NEIGHBOR_TIMEOUT_MS - TIMEOUT_TOLERANCE_MS, "The negotiation ended before the timeout: " + elapsedMs + " ms"); // ha atteso il vicino fino al timeout
    }
}