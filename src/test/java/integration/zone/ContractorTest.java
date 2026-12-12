package integration.zone;

import communication.contractnet.CallForProposal;
import communication.contractnet.ContractResolution;
import communication.contractnet.ProposalSubmission;
import communication.contractnet.VehicleOffer;
import domain.common.Position;
import domain.emergency.EmergencyId;
import domain.vehicle.Vehicle;
import domain.vehicle.VehicleCategory;
import domain.vehicle.VehicleId;
import domain.vehicle.VehicleStatus;
import domain.zone.ZoneId;
import integration.testkit.Await;
import integration.testkit.ZoneStateFactory;
import io.vertx.core.Vertx;
import node.persistence.SqliteDatabase;
import node.persistence.VehicleRepository;
import node.topology.ZoneGridFactory;
import node.contractor.Contractor;
import node.contractor.ResolutionOutcome;
import node.zone.ZoneState;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;

import static integration.testkit.Positions.kmNorthOf;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

// integration tests
public class ContractorTest {

    private static final Position EMERGENCY_POSITION = new Position(44.5, 12.5);
    private static final EmergencyId EMERGENCY_ID = new EmergencyId("e-1");
    private static final ZoneId FIRST_REQUESTER_ZONE = ZoneGridFactory.zoneIdOf(0, 1);
    private static final ZoneId SECOND_REQUESTER_ZONE = ZoneGridFactory.zoneIdOf(1, 1);
    private static final EmergencyId OTHER_EMERGENCY_ID = new EmergencyId("e-2");
    private static final double NEAR_KM = 2.0; // distanza vicina del veicolo dall'emergenza
    private static final double MODERATE_KM = 3.0; // distanza media del veicolo dall'emergenza
    private static final double FAR_KM = 5.0; // distanza lontana del veicolo dall'emergenza
    private static final double BEYOND_TOO_FAR_KM = 12.0; // circa 14,4 minuti: oltre la soglia
    private static final int SHORT_RESERVATION_TIMEOUT_MS = 300;
    private static final int LONG_RESERVATION_TIMEOUT_MS = 60_000; // i test che non verificano il timeout non devono mai vederlo scattare
    private static final long EXPIRY_WAIT_MS = 1_000;

    @TempDir
    Path tempDir;
    private Vertx vertx;
    private ZoneState zoneState;
    private VehicleRepository vehicleRepository;
    private Contractor contractor;

    @BeforeEach
    void setUp() {
        Path dbFile = tempDir.resolve("node.db");
        vertx = Vertx.vertx();
        zoneState = ZoneStateFactory.createZone(dbFile);
        vehicleRepository = new VehicleRepository(new SqliteDatabase(dbFile.toString()));
        contractor = new Contractor(zoneState, vehicleRepository, vertx, LONG_RESERVATION_TIMEOUT_MS);
    }

    @AfterEach
    void tearDown() throws Exception {
        Await.await(vertx.close());
    }

    // helper methods

    // crea un veicolo della polizia a una certa distanza dall'emergenza
    private Vehicle createPoliceVehicle(String id, double distanceKm) {
        Vehicle vehicle = new Vehicle(new VehicleId(id), VehicleCategory.POLICE, kmNorthOf(EMERGENCY_POSITION, distanceKm));
        zoneState.addVehicle(vehicle);
        return vehicle;
    }

    // richiesta di veicoli della polizia da parte di un initiator, senza limite di distanza
    private CallForProposal callForProposal(int requiredCount) {
        return new CallForProposal(EMERGENCY_ID, FIRST_REQUESTER_ZONE, EMERGENCY_POSITION, VehicleCategory.POLICE, requiredCount, false);
    }

    // richiesta per un'emergenza HIGH: i veicoli oltre la soglia di distanza non possono essere offerti
    private CallForProposal strictCallForProposal(int requiredCount) {
        return new CallForProposal(EMERGENCY_ID, FIRST_REQUESTER_ZONE, EMERGENCY_POSITION, VehicleCategory.POLICE, requiredCount, true);
    }

    // esito della negoziazione: conferma solo i veicoli indicati
    private ContractResolution resolution(VehicleId... confirmedVehicleIds) {
        return new ContractResolution(EMERGENCY_ID, VehicleCategory.POLICE, FIRST_REQUESTER_ZONE, List.of(confirmedVehicleIds));
    }

    private List<VehicleId> offeredVehicleIds(ProposalSubmission proposal) {
        return proposal.vehicleOffers().stream().map(VehicleOffer::vehicleId).toList();
    }

    // richiesta di un secondo initiator, per un'altra emergenza
    private CallForProposal otherInitiatorCallForProposal(int requiredCount) {
        return new CallForProposal(OTHER_EMERGENCY_ID, SECOND_REQUESTER_ZONE, EMERGENCY_POSITION, VehicleCategory.POLICE, requiredCount, false);
    }

    // proposta

    @Test
    void propose_offersClosestVehicles_andReservesThem() {
        Vehicle nearVehicle = createPoliceVehicle("near", NEAR_KM);
        Vehicle moderateVehicle = createPoliceVehicle("moderate", MODERATE_KM);
        Vehicle farVehicle = createPoliceVehicle("far", FAR_KM);
        ProposalSubmission proposal = contractor.propose(callForProposal(2)).orElseThrow();
        assertEquals(List.of(nearVehicle.getId(), moderateVehicle.getId()), offeredVehicleIds(proposal));
        assertEquals(VehicleStatus.RESERVED, nearVehicle.getStatus());
        assertEquals(VehicleStatus.RESERVED, moderateVehicle.getStatus());
        assertEquals(VehicleStatus.AVAILABLE, farVehicle.getStatus());
    }

    @Test
    void propose_withStrictDistanceLimit_excludesVehiclesBeyondThreshold() {
        Vehicle withinVehicle = createPoliceVehicle("within", FAR_KM);
        Vehicle beyondVehicle = createPoliceVehicle("beyond", BEYOND_TOO_FAR_KM);
        ProposalSubmission proposal = contractor.propose(strictCallForProposal(2)).orElseThrow();
        assertEquals(List.of(withinVehicle.getId()), offeredVehicleIds(proposal));
        assertEquals(VehicleStatus.AVAILABLE, beyondVehicle.getStatus());
    }

    // esito della negoziazione

    @Test
    void resolve_activatesConfirmedVehicles_andReleasesTheOthers() {
        Vehicle confirmedVehicle = createPoliceVehicle("confirmed", NEAR_KM);
        Vehicle releasedVehicle = createPoliceVehicle("released", MODERATE_KM);
        contractor.propose(callForProposal(2)); // prenota entrambi i veicoli
        ResolutionOutcome outcome = contractor.resolve(resolution(confirmedVehicle.getId()));
        assertEquals(ResolutionOutcome.ACTIVATED, outcome);
        assertEquals(VehicleStatus.EN_ROUTE, confirmedVehicle.getStatus());
        assertEquals(EMERGENCY_POSITION, confirmedVehicle.getDestination());
        assertTrue(zoneState.hasActiveLoan(confirmedVehicle.getId()));
        assertEquals(VehicleStatus.AVAILABLE, releasedVehicle.getStatus());
    }

    @Test
    void resolve_sentTwice_isAlreadyActivated() {
        Vehicle confirmedVehicle = createPoliceVehicle("confirmed", NEAR_KM);
        contractor.propose(callForProposal(1));
        contractor.resolve(resolution(confirmedVehicle.getId()));
        ResolutionOutcome secondOutcome = contractor.resolve(resolution(confirmedVehicle.getId())); // l'initiator rinvia la conferma perché non ha ricevuto la risposta
        assertEquals(ResolutionOutcome.ALREADY_ACTIVATED, secondOutcome);
    }

    // timeout della prenotazione

    @Test
    void reservation_withoutResolution_expiresAndReleasesVehicles() throws Exception {
        Contractor shortLivedReservations = new Contractor(zoneState, vehicleRepository, vertx, SHORT_RESERVATION_TIMEOUT_MS);
        Vehicle vehicle = createPoliceVehicle("v1", NEAR_KM);
        shortLivedReservations.propose(callForProposal(1));
        assertEquals(VehicleStatus.RESERVED, vehicle.getStatus());
        Await.until(() -> vehicle.getStatus() == VehicleStatus.AVAILABLE, EXPIRY_WAIT_MS, "Reservation expired and vehicle released");
    }

    @Test
    void propose_doesNotOfferAVehicleAlreadyReservedForAnotherInitiator() {
        createPoliceVehicle("only", NEAR_KM);
        assertTrue(contractor.propose(callForProposal(1)).isPresent()); // il primo initiator ottiene il veicolo
        assertTrue(contractor.propose(otherInitiatorCallForProposal(1)).isEmpty()); // il secondo non ottiene nulla (204)
    }

    @Test
    void expiredReservation_vehicleCanBeOfferedAgainToAnotherInitiator() throws Exception {
        Contractor shortLivedReservations = new Contractor(zoneState, vehicleRepository, vertx, SHORT_RESERVATION_TIMEOUT_MS);
        Vehicle vehicle = createPoliceVehicle("v1", NEAR_KM);
        shortLivedReservations.propose(callForProposal(1)); // il primo initiator non conferma mai
        Await.until(() -> vehicle.getStatus() == VehicleStatus.AVAILABLE, EXPIRY_WAIT_MS, "Reservation expired and vehicle released");
        assertTrue(shortLivedReservations.propose(otherInitiatorCallForProposal(1)).isPresent());
    }
}