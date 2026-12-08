package integration.zone;

import communication.contractnet.ProposalSubmission;
import communication.contractnet.VehicleOffer;
import domain.common.Position;
import domain.emergency.*;
import domain.vehicle.Vehicle;
import domain.vehicle.VehicleCategory;
import domain.vehicle.VehicleId;
import domain.vehicle.VehicleStatus;
import domain.zone.ZoneId;
import integration.testkit.Assignments;
import integration.testkit.Await;
import integration.testkit.FakeContractNetNodeClient;
import integration.testkit.ZoneStateFactory;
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

import java.nio.file.Path;
import java.util.List;
import java.util.Set;

import static integration.testkit.Positions.kmNorthOf;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

// integration tests
public class EmergencyDispatcherTest {

    private static final Position EMERGENCY_POSITION = new Position(44.5, 12.5);
    private static final EmergencyId EMERGENCY_ID = new EmergencyId("e-1");
    private static final ZoneId ZONE_A = ZoneGridFactory.zoneIdOf(0, 1);
    private static final ZoneId ZONE_B = ZoneGridFactory.zoneIdOf(0, 2);
    private static final Set<ZoneId> NEIGHBORS = Set.of(ZONE_A, ZONE_B);
    private static final VehicleId OFFERED_BY_A = new VehicleId("offered-a");
    private static final VehicleId OFFERED_BY_B = new VehicleId("offered-b");
    private static final double CLOSE_OFFER_KM = 3.0; // distanza dell'offerta più vicina dall'emergenza
    private static final double DISTANT_OFFER_KM = 5.0; // distanza dell'offerta più lontana dall'emergenza
    private static final double BEYOND_TOO_FAR_KM = 12.0; // distanza troppo lontana del veicolo locale dall'emergenza
    private static final int OFFERED_FLEET_COUNT = 1;
    private static final double NEAR_LOCAL_KM = 1.0;

    @TempDir
    Path tempDir;
    private Path dbFile;
    private Vertx vertx;
    private ZoneState zoneState;
    private FakeContractNetNodeClient client;
    private EmergencyDispatcher dispatcher;
    private CrossZoneAssignment crossZoneAssignment;

    @BeforeEach
    void setUp() {
        dbFile = tempDir.resolve("node.db"); // cartella temporanea creata automaticamente
        vertx = Vertx.vertx(); // serve solo al costruttore del client finto
        zoneState = ZoneStateFactory.createZone(dbFile);
        LocalAssignment localAssignment = new LocalAssignment(zoneState);
        client = new FakeContractNetNodeClient(vertx);
        crossZoneAssignment = new CrossZoneAssignment(zoneState, localAssignment, client, NEIGHBORS);
        dispatcher = new EmergencyDispatcher(zoneState, localAssignment, crossZoneAssignment);
    }

    @AfterEach
    void tearDown() throws Exception {
        Await.await(vertx.close());
    }

    // helper methods

    // registra un'emergenza HIGH che richiede un certo numero di veicoli della polizia
    private Emergency createOpenEmergency(int policeQuantity) {
        Emergency emergency = new Emergency(EMERGENCY_ID, EmergencyType.ASSAULT, EMERGENCY_POSITION, ZoneStateFactory.ZONE_ID);
        emergency.setSeverity(Severity.HIGH);
        emergency.setRequiredVehicles(List.of(new VehicleRequirement(VehicleCategory.POLICE, policeQuantity)));
        zoneState.addEmergency(emergency);
        return emergency;
    }

    // offerta di un veicolo
    private ProposalSubmission offer(ZoneId contractor, VehicleId vehicleId, double distanceKm) {
        return new ProposalSubmission(EMERGENCY_ID, VehicleCategory.POLICE, contractor, List.of(new VehicleOffer(vehicleId, distanceKm)), OFFERED_FLEET_COUNT);
    }

    // veicolo locale troppo lontano per un'emergenza HIGH: la fase 1 lo tiene come backup
    private Vehicle localVehicleBeyondTooFar() {
        Vehicle vehicle = new Vehicle(new VehicleId("local"), VehicleCategory.POLICE, kmNorthOf(EMERGENCY_POSITION, BEYOND_TOO_FAR_KM));
        zoneState.addVehicle(vehicle);
        return vehicle;
    }

    // registra un veicolo preso in prestito da un contractor e lo assegna all'emergenza
    private void borrow(Emergency emergency, VehicleId vehicleId, ZoneId contractor) {
        zoneState.addBorrowedVehicle(vehicleId, emergency.getId(), VehicleCategory.POLICE, contractor);
        emergency.addAssignedVehicle(Assignments.police(vehicleId));
    }

    // fase 3: scelta delle offerte

    @Test
    void closestOffer_isConfirmed_otherContractorReceivesEmptyConfirmation() throws Exception {
        Emergency emergency = createOpenEmergency(1);
        client.respondWith(offer(ZONE_A, OFFERED_BY_A, CLOSE_OFFER_KM), offer(ZONE_B, OFFERED_BY_B, DISTANT_OFFER_KM));
        Await.await(dispatcher.dispatch(emergency));
        assertEquals(List.of(Assignments.police(OFFERED_BY_A)), emergency.getAssignedVehicles());
        assertEquals(List.of(OFFERED_BY_A), client.resolutions().get(ZONE_A).confirmedVehicleIds());
        assertEquals(List.of(), client.resolutions().get(ZONE_B).confirmedVehicleIds()); // a zone B viene inviata una lista vuota perchè il veicolo è stato preso dalla zona A
    }

    @Test
    void failedConfirmation_withdrawsVehicle_andSlotBecomesUncoveredAgain() throws Exception {
        Emergency emergency = createOpenEmergency(1);
        client.respondWith(offer(ZONE_A, OFFERED_BY_A, CLOSE_OFFER_KM));
        client.failResolutionsTo(ZONE_A); // il contractor è irraggiungibile: l'initiator ritira il veicolo
        Await.await(dispatcher.dispatch(emergency));
        assertTrue(emergency.getAssignedVehicles().isEmpty());
        assertTrue(zoneState.getBorrowedVehicles().isEmpty());
        assertEquals(1, zoneState.missingCount(emergency, VehicleCategory.POLICE));
    }

    // fase 3: veicoli di backup

    @Test
    void noOffers_activatesLocalBackup() throws Exception {
        Emergency emergency = createOpenEmergency(1);
        Vehicle backup = localVehicleBeyondTooFar();
        client.respondWith(); // nessun vicino ha veicoli da offrire
        Await.await(dispatcher.dispatch(emergency));
        assertEquals(VehicleStatus.EN_ROUTE, backup.getStatus());
        assertEquals(List.of(VehicleAssignment.of(backup)), emergency.getAssignedVehicles());
    }

    @Test
    void closerOffer_releasesLocalBackup() throws Exception {
        Emergency emergency = createOpenEmergency(1);
        Vehicle backup = localVehicleBeyondTooFar();
        client.respondWith(offer(ZONE_A, OFFERED_BY_A, CLOSE_OFFER_KM));
        Await.await(dispatcher.dispatch(emergency));
        assertEquals(VehicleStatus.AVAILABLE, backup.getStatus());
        assertEquals(List.of(Assignments.police(OFFERED_BY_A)), emergency.getAssignedVehicles());
    }

    // recovery after crash

    @Test
    void afterRestart_onlyUnacknowledgedConfirmationsAreResent() {
        Emergency emergency = createOpenEmergency(2);
        borrow(emergency, OFFERED_BY_A, ZONE_A);
        borrow(emergency, OFFERED_BY_B, ZONE_B);
        zoneState.markConfirmationAcked(EMERGENCY_ID, List.of(OFFERED_BY_A)); // l'ack è arrivato solo per il veicolo della zona A (lo stato viene salvato nel db)
        ZoneState restarted = ZoneStateFactory.createZone(dbFile); // simula il riavvio del nodo
        restarted.restoreEmergencies(); // ripopola le mappe del nodo
        new EmergencyDispatcher(restarted, new LocalAssignment(restarted), crossZoneAssignment).resendUnconfirmedResolutions();
        assertEquals(Set.of(ZONE_B), client.resolutions().keySet());
        assertEquals(List.of(OFFERED_BY_B), client.resolutions().get(ZONE_B).confirmedVehicleIds());
    }

    @Test
    void afterRestart_uncoveredEmergencyIsRedispatchedToLocalVehicle() {
        createOpenEmergency(1);
        ZoneState restarted = ZoneStateFactory.createZone(dbFile); // simula il riavvio del nodo
        Vehicle police = new Vehicle(new VehicleId("local"), VehicleCategory.POLICE, kmNorthOf(EMERGENCY_POSITION, NEAR_LOCAL_KM));
        restarted.addVehicle(police);
        restarted.restoreEmergencies();
        new EmergencyDispatcher(restarted, new LocalAssignment(restarted), crossZoneAssignment).redispatchUncoveredEmergencies();
        assertEquals(VehicleStatus.EN_ROUTE, police.getStatus());
        assertEquals(List.of(VehicleAssignment.of(police)), restarted.getEmergency(EMERGENCY_ID).orElseThrow().getAssignedVehicles());
    }

    @Test
    void afterRestart_coveredEmergencyIsNotRedispatched() {
        Emergency emergency = createOpenEmergency(1);
        borrow(emergency, OFFERED_BY_A, ZONE_A);
        zoneState.markConfirmationAcked(EMERGENCY_ID, List.of(OFFERED_BY_A));
        ZoneState restarted = ZoneStateFactory.createZone(dbFile);
        Vehicle police = new Vehicle(new VehicleId("local"), VehicleCategory.POLICE, kmNorthOf(EMERGENCY_POSITION, NEAR_LOCAL_KM));
        restarted.addVehicle(police);
        restarted.restoreEmergencies();
        new EmergencyDispatcher(restarted, new LocalAssignment(restarted), crossZoneAssignment).redispatchUncoveredEmergencies();
        assertEquals(VehicleStatus.AVAILABLE, police.getStatus()); // il veicolo locale non viene usato
        assertEquals(List.of(Assignments.police(OFFERED_BY_A)), restarted.getEmergency(EMERGENCY_ID).orElseThrow().getAssignedVehicles());
    }
}