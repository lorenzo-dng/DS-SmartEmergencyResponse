package domain.emergency;

import domain.common.Position;
import domain.vehicle.VehicleCategory;
import domain.vehicle.VehicleId;
import domain.zone.ZoneId;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.*;

// unit tests
public class EmergencyTest {

    private static final long MINUTE_MS = 60_000L;
    private static final EmergencyId ID = new EmergencyId("e-1");
    private static final Position POSITION = new Position(44.14, 12.24);
    private static final ZoneId ZONE = new ZoneId("zone-0-0");
    private static final VehicleId V1 = new VehicleId("v1");
    private static final VehicleId V2 = new VehicleId("v2");
    private static final Set<VehicleCategory> NO_CATEGORY_ON_SCENE = Set.of();
    private static final long AGING_OBSERVATION_MS = 50; // attesa per verificare se l'aging cresce o resta fermo
    private static final long AGING_AT_SAVE_MS = 5 * MINUTE_MS; // aging accumulato al salvataggio
    private static final long CRASH_DURATION_MS = 2 * MINUTE_MS; // tempo tra salvataggio e ripristino
    private static final long TEST_EXECUTION_TOLERANCE_MS = 1_000; // ritardo dovuto all'esecuzione del test stesso

    // helper methods

    private static Emergency createOpenEmergency(Severity severity, VehicleRequirement... requirements) {
        Emergency emergency = new Emergency(ID, EmergencyType.ASSAULT, POSITION, ZONE);
        emergency.setSeverity(severity);
        emergency.setRequiredVehicles(List.of(requirements));
        return emergency;
    }

    private static VehicleRequirement need(VehicleCategory category, int quantity) {
        return new VehicleRequirement(category, quantity);
    }

    private static VehicleAssignment police(VehicleId vehicleId) {
        return new VehicleAssignment(vehicleId, VehicleCategory.POLICE);
    }

    private static VehicleAssignment ambulance(VehicleId vehicleId) {
        return new VehicleAssignment(vehicleId, VehicleCategory.AMBULANCE);
    }

    // emergency intervention completion

    @Test
    void partialCompletion_keepsEmergencyOpen_andCountsCompletedVehicle() {
        Emergency emergency = createOpenEmergency(Severity.HIGH, need(VehicleCategory.POLICE, 2));
        emergency.addAssignedVehicle(police(V1));
        emergency.addAssignedVehicle(police(V2));
        emergency.markVehicleCompleted(V1);
        assertNotEquals(EmergencyStatus.CLOSED, emergency.getStatus());
        assertEquals(1, emergency.getCompletedCount(VehicleCategory.POLICE));
        assertEquals(List.of(police(V2)), emergency.getAssignedVehicles());
    }

    @Test
    void allRequiredCategoriesCompleted_closesEmergency() {
        Emergency emergency = createOpenEmergency(Severity.HIGH, need(VehicleCategory.POLICE, 1), need(VehicleCategory.AMBULANCE, 1));
        emergency.addAssignedVehicle(police(V1));
        emergency.addAssignedVehicle(ambulance(V2));
        emergency.markVehicleCompleted(V1);
        assertNotEquals(EmergencyStatus.CLOSED, emergency.getStatus(), "The AMBULANCE category is still missing");
        emergency.markVehicleCompleted(V2);
        assertEquals(EmergencyStatus.CLOSED, emergency.getStatus());
    }

    @Test
    void completionOfUnassignedVehicle_isIgnored() {
        Emergency emergency = createOpenEmergency(Severity.HIGH, need(VehicleCategory.POLICE, 1));
        emergency.addAssignedVehicle(police(V1));
        emergency.markVehicleCompleted(V2); // V2 non è assegnato
        assertEquals(0, emergency.getCompletedCount(VehicleCategory.POLICE));
        assertNotEquals(EmergencyStatus.CLOSED, emergency.getStatus());
        assertEquals(List.of(police(V1)), emergency.getAssignedVehicles());
    }

    // second report for the same emergency

    @Test
    void updateRequest_severityIsAveraged() {
        Emergency emergency = createOpenEmergency(Severity.LOW, need(VehicleCategory.POLICE, 1));
        emergency.updateRequest(Severity.HIGH, List.of(need(VehicleCategory.POLICE, 1)), NO_CATEGORY_ON_SCENE);
        assertEquals(Severity.MEDIUM, emergency.getSeverity());
    }

    @Test
    void updateRequest_severityAverageIsRoundedDown() {
        Emergency emergency = createOpenEmergency(Severity.MEDIUM, need(VehicleCategory.POLICE, 1));
        emergency.updateRequest(Severity.HIGH, List.of(need(VehicleCategory.POLICE, 1)), NO_CATEGORY_ON_SCENE);
        assertEquals(Severity.MEDIUM, emergency.getSeverity()); // (2 + 3) / 2 = 2
    }

    @Test
    void updateRequest_mergesRequirementsTakingMaxPerCategory() {
        Emergency emergency = createOpenEmergency(Severity.HIGH, need(VehicleCategory.POLICE, 2), need(VehicleCategory.AMBULANCE, 1));
        emergency.updateRequest(Severity.HIGH, List.of(need(VehicleCategory.POLICE, 1), need(VehicleCategory.AMBULANCE, 3), need(VehicleCategory.HELICOPTER, 1)), NO_CATEGORY_ON_SCENE); // quantità minore: non riduce quella già richiesta; quantità maggiore: sostituisce quella già richiesta; categoria nuova: viene aggiunta
        Map<VehicleCategory, Integer> byCategory = emergency.getRequiredVehicles().stream().collect(Collectors.toMap(VehicleRequirement::category, VehicleRequirement::quantity));
        assertEquals(Map.of(VehicleCategory.POLICE, 2, VehicleCategory.AMBULANCE, 3, VehicleCategory.HELICOPTER, 1), byCategory);
    }

    @Test
    void updateRequest_categoryWithVehicleOnScene_keepsItsQuantity_whileOtherCategoriesCanGrow() {
        Emergency emergency = createOpenEmergency(Severity.LOW, need(VehicleCategory.POLICE, 1), need(VehicleCategory.AMBULANCE, 1));
        emergency.updateRequest(Severity.MEDIUM, List.of(need(VehicleCategory.POLICE, 2), need(VehicleCategory.AMBULANCE, 2)), Set.of(VehicleCategory.POLICE));
        assertEquals(List.of(need(VehicleCategory.POLICE, 1), need(VehicleCategory.AMBULANCE, 2)), emergency.getRequiredVehicles()); // la polizia è già sul posto
        assertEquals(Severity.LOW, emergency.getSeverity()); // media per difetto tra LOW (1) e MEDIUM (2)
    }

    @Test
    void updateRequest_vehicleOnScene_newCategoryIsNotAdded() {
        Emergency emergency = createOpenEmergency(Severity.LOW, need(VehicleCategory.POLICE, 1), need(VehicleCategory.AMBULANCE, 1));
        emergency.updateRequest(Severity.LOW, List.of(need(VehicleCategory.HELICOPTER, 1)), Set.of(VehicleCategory.POLICE));
        assertEquals(List.of(need(VehicleCategory.POLICE, 1), need(VehicleCategory.AMBULANCE, 1)), emergency.getRequiredVehicles());
    }

    @Test
    void updateRequest_allRequiredCategoriesOnScene_hasNoEffect() {
        Emergency emergency = createOpenEmergency(Severity.LOW, need(VehicleCategory.POLICE, 1), need(VehicleCategory.AMBULANCE, 1));
        emergency.updateRequest(Severity.HIGH, List.of(need(VehicleCategory.POLICE, 3), need(VehicleCategory.AMBULANCE, 3), need(VehicleCategory.HELICOPTER, 1)), Set.of(VehicleCategory.POLICE, VehicleCategory.AMBULANCE));
        assertEquals(List.of(need(VehicleCategory.POLICE, 1), need(VehicleCategory.AMBULANCE, 1)), emergency.getRequiredVehicles());
        assertEquals(Severity.LOW, emergency.getSeverity());
    }

    // aging

    @Test
    void aging_stopsWhenEmergencyIsCovered() throws InterruptedException {
        Emergency emergency = createOpenEmergency(Severity.LOW, need(VehicleCategory.POLICE, 1));
        emergency.addAssignedVehicle(police(V1));
        long agingWhenCovered = emergency.getAgingTime();
        Thread.sleep(AGING_OBSERVATION_MS);
        assertEquals(agingWhenCovered, emergency.getAgingTime());
    }

    @Test
    void aging_resumesWhenVehicleIsRemoved() throws InterruptedException {
        Emergency emergency = createOpenEmergency(Severity.LOW, need(VehicleCategory.POLICE, 1));
        emergency.addAssignedVehicle(police(V1));
        emergency.removeAssignedVehicle(V1); // veicolo dirottato: l'emergenza torna ad aspettare
        long agingAtRemoval = emergency.getAgingTime();
        Thread.sleep(AGING_OBSERVATION_MS);
        assertTrue(emergency.getAgingTime() > agingAtRemoval, "Aging should resume increasing");
    }

    // recovery after crash

    @Test
    void restore_waitingEmergency_agingIncludesTimeElapsedDuringCrash() {
        long savedAt = System.currentTimeMillis() - CRASH_DURATION_MS; // il salvataggio dell'emergenza è avvenuto 2 minuti fa
        Emergency restored = Emergency.restore(ID, EmergencyType.ASSAULT, POSITION, ZONE, Severity.LOW, List.of(need(VehicleCategory.POLICE, 1)), List.of(), AGING_AT_SAVE_MS, savedAt, EmergencyStatus.QUEUED, List.of()); // l'emergenza viene ripristinata
        long expected = AGING_AT_SAVE_MS + CRASH_DURATION_MS; // 5 minuti + 2 minuti = 7 minuti
        long actual = restored.getAgingTime();
        assertTrue(Math.abs(actual - expected) < TEST_EXECUTION_TOLERANCE_MS, "Expected aging around " + expected + " ms, got " + actual + " ms");
    }

    @Test
    void restore_coveredEmergency_agingStaysFrozen() {
        long savedAt = System.currentTimeMillis() - CRASH_DURATION_MS; // il salvataggio dell'emergenza è avvenuto 2 minuti fa
        Emergency restored = Emergency.restore(ID, EmergencyType.ASSAULT, POSITION, ZONE, Severity.LOW, List.of(need(VehicleCategory.POLICE, 1)), List.of(police(V1)), AGING_AT_SAVE_MS, savedAt, EmergencyStatus.ASSIGNED, List.of()); // l'emergenza viene ripristinata
        assertEquals(AGING_AT_SAVE_MS, restored.getAgingTime());
    }
}
