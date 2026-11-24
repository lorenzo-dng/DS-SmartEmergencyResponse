package integration.communication;

import communication.NeighborHealth;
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
import node.zone.EmergencyDispatcher;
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
    private static final int NEIGHBOR_TIMEOUT_MS = 2_000; // anche il vicino irraggiungibile non può bloccare la negoziazione oltre questo tempo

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
        node.zoneState().addVehicle(new Vehicle(vehicleId, VehicleCategory.POLICE, zone, kmNorthOf(EMERGENCY_POSITION, distanceKm), Vehicle.MAX_BATTERY_LEVEL));
        node.start();
        return node;
    }

    // crea il dispatcher dell'initiator, con client Contract Net reale che raggiunge i due contractor (e un vicino irraggiungibile)
    private EmergencyDispatcher createInitiator(ZoneState initiatorState, int closePort, int distantPort) throws IOException {
        Map<ZoneId, Integer> ports = Map.of(CLOSE_CONTRACTOR, closePort, DISTANT_CONTRACTOR, distantPort, UNREACHABLE_NEIGHBOR, FreePort.find());
        Set<ZoneId> neighbors = ports.keySet();
        ContractNetNodeClient client = new ContractNetNodeClient(vertx, zone -> "localhost:" + ports.get(zone), new NeighborHealth(neighbors), NEIGHBOR_TIMEOUT_MS);
        return new EmergencyDispatcher(initiatorState, client, neighbors);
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
}