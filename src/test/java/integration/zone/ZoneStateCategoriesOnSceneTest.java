package integration.zone;

import domain.common.Position;
import domain.emergency.*;
import domain.vehicle.Vehicle;
import domain.vehicle.VehicleCategory;
import domain.vehicle.VehicleId;
import domain.vehicle.VehicleStatus;
import domain.zone.ZoneId;
import integration.testkit.ZoneStateFactory;
import node.topology.ZoneGridFactory;
import node.zone.ZoneState;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

// integration tests
public class ZoneStateCategoriesOnSceneTest {

    private static final EmergencyId EMERGENCY_ID = new EmergencyId("e-1");
    private static final Position POSITION = new Position(44.5, 12.5);
    private static final ZoneId CONTRACTOR = ZoneGridFactory.zoneIdOf(0, 1);
    private static final VehicleId BORROWED_POLICE = new VehicleId("borrowed-police");
    private static final VehicleId BORROWED_AMBULANCE = new VehicleId("borrowed-ambulance");
    private static final long GROUP_DEADLINE_MS = 2_000L; // valore arbitrario: ZoneState lo salva soltanto
    private static final long UNUSED_START_TIME_MS = 0L; // non usato: i veicoli prestati non hanno un orario di inizio nel nodo che li riceve

    @TempDir
    Path tempDir;
    private ZoneState zoneState;
    private Emergency emergency;

    @BeforeEach
    void setUp() {
        zoneState = ZoneStateFactory.createZone(tempDir.resolve("node.db"));
        emergency = new Emergency(EMERGENCY_ID, EmergencyType.ROAD_ACCIDENT, POSITION, ZoneStateFactory.ZONE_ID);
        emergency.setSeverity(Severity.HIGH);
        emergency.setRequiredVehicles(List.of(new VehicleRequirement(VehicleCategory.POLICE, 1), new VehicleRequirement(VehicleCategory.AMBULANCE, 1)));
        zoneState.addEmergency(emergency);
    }

    // helper methods

    // registra un veicolo preso in prestito e lo assegna all'emergenza
    private void borrow(VehicleId vehicleId, VehicleCategory category) {
        zoneState.addBorrowedVehicle(vehicleId, EMERGENCY_ID, category, CONTRACTOR);
        emergency.addAssignedVehicle(new VehicleAssignment(vehicleId, category));
    }

    private List<VehicleId> arrive(VehicleId vehicleId, VehicleCategory category) {
        return zoneState.registerArrivalOnScene(EMERGENCY_ID, category, vehicleId);
    }

    // chiude il gruppo: fissa la scadenza dei veicoli arrivati
    private void closeGroup(VehicleCategory category, List<VehicleId> arrived) {
        zoneState.saveOnSceneGroupCompletion(emergency, category, arrived, GROUP_DEADLINE_MS, id -> UNUSED_START_TIME_MS);
    }

    // categorie sul posto

    @Test
    void arrivalInOpenGroup_onlyThatCategoryIsOnScene() {
        borrow(BORROWED_POLICE, VehicleCategory.POLICE);
        borrow(BORROWED_AMBULANCE, VehicleCategory.AMBULANCE);
        arrive(BORROWED_POLICE, VehicleCategory.POLICE);
        assertEquals(Set.of(VehicleCategory.POLICE), zoneState.categoriesOnScene(emergency));
    }

    @Test
    void closedGroup_categoryIsStillOnScene() {
        borrow(BORROWED_POLICE, VehicleCategory.POLICE);
        closeGroup(VehicleCategory.POLICE, arrive(BORROWED_POLICE, VehicleCategory.POLICE));
        assertEquals(Set.of(VehicleCategory.POLICE), zoneState.categoriesOnScene(emergency));
    }

    @Test
    void completedVehicle_categoryIsStillOnScene() {
        borrow(BORROWED_POLICE, VehicleCategory.POLICE);
        closeGroup(VehicleCategory.POLICE, arrive(BORROWED_POLICE, VehicleCategory.POLICE));
        emergency.markVehicleCompleted(BORROWED_POLICE); // la polizia ha completato, ma l'emergenza resta aperta perché manca l'ambulanza
        assertEquals(Set.of(VehicleCategory.POLICE), zoneState.categoriesOnScene(emergency)); // ha completato, ma non viene chiamato nessun metodo che lo fa tornare alla base, quindi è ancora sulla scena
    }

    @Test
    void localVehicles_onlyTheOneOnSceneCountsAsArrived() {
        Vehicle police = new Vehicle(new VehicleId("local-police"), VehicleCategory.POLICE, POSITION);
        Vehicle ambulance = new Vehicle(new VehicleId("local-ambulance"), VehicleCategory.AMBULANCE, POSITION);
        zoneState.addVehicle(police);
        zoneState.addVehicle(ambulance);
        police.setStatus(VehicleStatus.ON_SCENE);
        ambulance.setStatus(VehicleStatus.EN_ROUTE);
        emergency.addAssignedVehicle(VehicleAssignment.of(police));
        emergency.addAssignedVehicle(VehicleAssignment.of(ambulance));
        assertEquals(Set.of(VehicleCategory.POLICE), zoneState.categoriesOnScene(emergency));
    }

    // duplicato dopo l'arrivo

    @Test
    void duplicateReportAfterArrival_doesNotRaiseRequirement_soTheGroupCanComplete() {
        borrow(BORROWED_POLICE, VehicleCategory.POLICE);
        List<VehicleId> group = arrive(BORROWED_POLICE, VehicleCategory.POLICE);
        emergency.updateRequest(Severity.HIGH, List.of(new VehicleRequirement(VehicleCategory.POLICE, 2)), zoneState.categoriesOnScene(emergency)); // la polizia è già sul posto: il numero non cambia
        assertTrue(zoneState.isOnSceneGroupComplete(emergency, VehicleCategory.POLICE, group)); // il gruppo di veicoli è già al completo
    }
}