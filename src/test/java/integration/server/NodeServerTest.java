package integration.server;

import communication.contractnet.CallForProposal;
import communication.contractnet.ContractResolution;
import communication.handoff.ArrivedOnScene;
import domain.common.Position;
import domain.emergency.*;
import domain.triage.assault.PeopleInvolved;
import domain.triage.common.Answer;
import domain.vehicle.Vehicle;
import domain.vehicle.VehicleCategory;
import domain.vehicle.VehicleId;
import domain.vehicle.VehicleStatus;
import domain.zone.ZoneId;
import integration.testkit.*;
import io.vertx.core.Vertx;
import io.vertx.core.buffer.Buffer;
import io.vertx.core.json.JsonObject;
import io.vertx.ext.web.client.HttpResponse;
import node.topology.ZoneGridFactory;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;

import static integration.testkit.Assignments.police;
import static integration.testkit.Positions.kmNorthOf;
import static org.junit.jupiter.api.Assertions.assertEquals;

// integration tests
public class NodeServerTest {

    private static final int HTTP_OK = 200;
    private static final int HTTP_CREATED = 201;
    private static final int HTTP_NO_CONTENT = 204;
    private static final int HTTP_CONFLICT = 409;
    private static final int HTTP_EXPIRED = 410;
    private static final Position EMERGENCY_POSITION = new Position(44.5, 12.5);
    private static final EmergencyId EMERGENCY_ID = new EmergencyId("e-1");
    private static final ZoneId NEIGHBOR_ZONE = ZoneGridFactory.zoneIdOf(0, 1);
    private static final VehicleId BORROWED_VEHICLE = new VehicleId("borrowed");
    private static final VehicleId UNEXPECTED_VEHICLE = new VehicleId("unexpected");
    private static final double NEAR_KM = 2.0;
    private static final int SHORT_RESERVATION_TIMEOUT_MS = 300;
    private static final long EXPIRY_WAIT_MS = 5_000;

    @TempDir
    Path tempDir;
    private Vertx vertx;
    private HttpNodeClient client;

    @BeforeEach
    void setUp() {
        vertx = Vertx.vertx();
        client = new HttpNodeClient(vertx);
    }

    @AfterEach
    void tearDown() throws Exception {
        Await.await(vertx.close());
    }

    // helper methods

    // crea un nodo
    private TestNode createNode() throws IOException {
        return TestNode.createNode(vertx, tempDir.resolve("node.db"), ZoneStateFactory.ZONE_ID);
    }

    // aggiunge al nodo un veicolo della polizia a una certa distanza dall'emergenza
    private Vehicle addPoliceVehicle(TestNode node, double distanceKm) {
        Vehicle vehicle = new Vehicle(new VehicleId("v1"), VehicleCategory.POLICE, ZoneStateFactory.ZONE_ID, kmNorthOf(EMERGENCY_POSITION, distanceKm), Vehicle.MAX_BATTERY_LEVEL);
        node.zoneState().addVehicle(vehicle);
        return vehicle;
    }

    // segnalazione di un'aggressione
    private static JsonObject assaultReport() {
        return new JsonObject()
                .put("type", EmergencyType.ASSAULT.name())
                .put("lat", EMERGENCY_POSITION.latitude())
                .put("lon", EMERGENCY_POSITION.longitude())
                .put("answers", new JsonObject().put("peopleInvolved", PeopleInvolved.TWO.name()).put("injuries", Answer.NO.name()));
    }

    // emergenza che richiede una pattuglia, coperta da un veicolo preso in prestito
    private void addEmergencyCoveredByBorrowedVehicle(TestNode node) {
        Emergency emergency = EmergencyFactory.createOpenEmergency(node.zoneState(), EMERGENCY_ID, Severity.HIGH, EMERGENCY_POSITION, 1);
        node.zoneState().addBorrowedVehicle(BORROWED_VEHICLE, EMERGENCY_ID, VehicleCategory.POLICE, NEIGHBOR_ZONE);
        emergency.addAssignedVehicle(police(BORROWED_VEHICLE));
    }

    private static JsonObject arrivalOf(VehicleId vehicleId) {
        return new ArrivedOnScene(EMERGENCY_ID, vehicleId, VehicleCategory.POLICE, NEIGHBOR_ZONE).toJson();
    }

    // richieste di emergenza

    @Test
    void validReport_createsEmergency_andAssignsClosestVehicle() throws Exception {
        TestNode node = createNode();
        Vehicle vehicle = addPoliceVehicle(node, NEAR_KM);
        node.start();
        HttpResponse<Buffer> response = client.post(node.port(), "/emergencies", assaultReport());
        assertEquals(HTTP_CREATED, response.statusCode());
        EmergencyId createdEmergencyId = new EmergencyId(response.bodyAsJsonObject().getString("emergencyId"));
        Emergency createdEmergency = node.zoneState().getEmergency(createdEmergencyId).orElseThrow();
        assertEquals(List.of(VehicleAssignment.of(vehicle)), createdEmergency.getAssignedVehicles());
    }

    @Test
    void duplicateReport_isRecognized_andReturnsTheSameEmergencyId() throws Exception {
        TestNode node = createNode();
        node.start();
        String firstEmergencyId = client.post(node.port(), "/emergencies", assaultReport()).bodyAsJsonObject().getString("emergencyId");
        HttpResponse<Buffer> secondEmergencyId = client.post(node.port(), "/emergencies", assaultReport()); // stessa segnalazione, nello stesso punto
        assertEquals(HTTP_OK, secondEmergencyId.statusCode());
        assertEquals(firstEmergencyId, secondEmergencyId.bodyAsJsonObject().getString("emergencyId"));
    }

    // Contract Net: nodo come contractor

    @Test
    void resolutionAfterReservationTimeout_isRejectedWithExpired() throws Exception {
        TestNode node = TestNode.create(vertx, tempDir.resolve("node.db"), ZoneStateFactory.ZONE_ID, SHORT_RESERVATION_TIMEOUT_MS);
        Vehicle vehicle = addPoliceVehicle(node, NEAR_KM);
        node.start();
        CallForProposal cfp = new CallForProposal(EMERGENCY_ID, NEIGHBOR_ZONE, EMERGENCY_POSITION, VehicleCategory.POLICE, 1, false);
        client.post(node.port(), "/contract-net/call-for-proposal", cfp.toJson()); // emette una richiesta
        Await.until(() -> vehicle.getStatus() == VehicleStatus.AVAILABLE, EXPIRY_WAIT_MS, "Reservation expired and vehicle is released"); // dopo EXPIRY_WAIT_MS il veicolo del contractor torna AVAILABLE
        ContractResolution resolution = new ContractResolution(EMERGENCY_ID, VehicleCategory.POLICE, NEIGHBOR_ZONE, List.of(vehicle.getId()));
        HttpResponse<Buffer> response = client.post(node.port(), "/contract-net/resolution", resolution.toJson()); // emetta la risposta
        assertEquals(HTTP_EXPIRED, response.statusCode());
    }

    // Contract Net: nodo come initiator

    @Test
    void arrivalOfUnexpectedVehicle_whenNoSlotIsUncovered_isRejectedWithConflict() throws Exception {
        TestNode node = createNode();
        addEmergencyCoveredByBorrowedVehicle(node);
        node.start();
        HttpResponse<Buffer> response = client.post(node.port(), "/contract-net/arrived-on-scene", arrivalOf(UNEXPECTED_VEHICLE));
        assertEquals(HTTP_CONFLICT, response.statusCode());
    }

    @Test
    void arrivalOfExpectedVehicle_isAcknowledged() throws Exception {
        TestNode node = createNode();
        addEmergencyCoveredByBorrowedVehicle(node);
        node.start();
        HttpResponse<Buffer> response = client.post(node.port(), "/contract-net/arrived-on-scene", arrivalOf(BORROWED_VEHICLE));
        assertEquals(HTTP_NO_CONTENT, response.statusCode());
    }
}