package domain.triage;

import domain.emergency.Severity;
import domain.emergency.VehicleRequirement;
import domain.triage.common.Answer;
import domain.triage.common.TriageResult;
import domain.triage.fire.FireSize;
import domain.triage.fire.FireTriage;
import domain.triage.fire.FireType;
import domain.vehicle.VehicleCategory;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

// unit tests
public class FireTriageTest {

    private static void assertCategory(TriageResult result, VehicleCategory category, int expectedQuantity) {
        long actual = result.vehiclesNeeded().stream()
                .filter(v -> v.category() == category)
                .mapToInt(VehicleRequirement::quantity)
                .sum();
        assertEquals(expectedQuantity, actual, "Categoria " + category + " con quantità inattesa");
    }

    private static void assertAbsent(TriageResult result, VehicleCategory category) {
        boolean present = result.vehiclesNeeded().stream().anyMatch(v -> v.category() == category);
        assertFalse(present, "Categoria " + category + " non dovrebbe essere presente");
    }

    // BUILDING / OTHER / DONT_KNOW

    @Test
    void building_dangerYes_containedSize() {
        TriageResult result = FireTriage.evaluate(FireType.BUILDING, FireSize.CONTAINED, Answer.YES);
        assertEquals(Severity.HIGH, result.severity());
        assertCategory(result, VehicleCategory.FIRE_SERVICE, 1);
        assertCategory(result, VehicleCategory.AMBULANCE, 1);
        assertCategory(result, VehicleCategory.POLICE, 1);
    }

    @Test
    void building_dangerYes_mediumSize() {
        TriageResult result = FireTriage.evaluate(FireType.BUILDING, FireSize.MEDIUM, Answer.YES);
        assertEquals(Severity.HIGH, result.severity());
        assertCategory(result, VehicleCategory.FIRE_SERVICE, 2);
        assertCategory(result, VehicleCategory.AMBULANCE, 1);
    }

    @Test
    void building_dangerYes_largeSize() {
        TriageResult result = FireTriage.evaluate(FireType.BUILDING, FireSize.LARGE, Answer.YES);
        assertEquals(Severity.HIGH, result.severity());
        assertCategory(result, VehicleCategory.FIRE_SERVICE, 3);
        assertCategory(result, VehicleCategory.AMBULANCE, 1);
    }

    @Test
    void building_dangerYes_unknownSize() {
        TriageResult result = FireTriage.evaluate(FireType.OTHER, FireSize.DONT_KNOW, Answer.YES);
        assertEquals(Severity.HIGH, result.severity());
        assertCategory(result, VehicleCategory.FIRE_SERVICE, 1);
        assertCategory(result, VehicleCategory.AMBULANCE, 1);
    }

    @Test
    void building_dangerNo_largeSize() {
        TriageResult result = FireTriage.evaluate(FireType.BUILDING, FireSize.LARGE, Answer.NO);
        assertEquals(Severity.HIGH, result.severity());
        assertCategory(result, VehicleCategory.FIRE_SERVICE, 3);
        assertCategory(result, VehicleCategory.POLICE, 1);
        assertAbsent(result, VehicleCategory.AMBULANCE);
    }

    @Test
    void building_dangerNo_mediumSize() {
        TriageResult result = FireTriage.evaluate(FireType.OTHER, FireSize.MEDIUM, Answer.NO);
        assertEquals(Severity.MEDIUM, result.severity());
        assertCategory(result, VehicleCategory.FIRE_SERVICE, 2);
        assertCategory(result, VehicleCategory.POLICE, 1);
    }

    @Test
    void building_dangerNo_unknownSize() {
        TriageResult result = FireTriage.evaluate(FireType.OTHER, FireSize.DONT_KNOW, Answer.NO);
        assertEquals(Severity.MEDIUM, result.severity());
        assertCategory(result, VehicleCategory.FIRE_SERVICE, 1);
        assertCategory(result, VehicleCategory.POLICE, 1);
    }

    @Test
    void building_dangerNo_containedSize() {
        TriageResult result = FireTriage.evaluate(FireType.OTHER, FireSize.CONTAINED, Answer.NO);
        assertEquals(Severity.LOW, result.severity());
        assertCategory(result, VehicleCategory.FIRE_SERVICE, 1);
        assertAbsent(result, VehicleCategory.POLICE);
        assertAbsent(result, VehicleCategory.AMBULANCE);
    }

    @Test
    void building_dangerDontKnow_largeSize() {
        TriageResult result = FireTriage.evaluate(FireType.OTHER, FireSize.LARGE, Answer.DONT_KNOW);
        assertEquals(Severity.HIGH, result.severity());
        assertCategory(result, VehicleCategory.FIRE_SERVICE, 3);
        assertCategory(result, VehicleCategory.POLICE, 1);
        assertAbsent(result, VehicleCategory.AMBULANCE);
    }

    @Test
    void building_dangerDontKnow_mediumSize() {
        TriageResult result = FireTriage.evaluate(FireType.OTHER, FireSize.MEDIUM, Answer.DONT_KNOW);
        assertEquals(Severity.MEDIUM, result.severity());
        assertCategory(result, VehicleCategory.FIRE_SERVICE, 2);
        assertCategory(result, VehicleCategory.POLICE, 1);
    }

    @Test
    void building_dangerDontKnow_containedSize() {
        TriageResult result = FireTriage.evaluate(FireType.OTHER, FireSize.CONTAINED, Answer.DONT_KNOW);
        assertEquals(Severity.MEDIUM, result.severity());
        assertCategory(result, VehicleCategory.FIRE_SERVICE, 1);
        assertCategory(result, VehicleCategory.POLICE, 1);
    }

    // WILDFIRE

    @Test
    void wildfire_dangerYes_largeSize_hasHelicopterAndAmbulance() {
        TriageResult result = FireTriage.evaluate(FireType.WILDFIRE, FireSize.LARGE, Answer.YES);
        assertEquals(Severity.HIGH, result.severity());
        assertCategory(result, VehicleCategory.AMBULANCE, 1);
        assertCategory(result, VehicleCategory.HELICOPTER, 1);
    }

    @Test
    void wildfire_dangerNo_largeSize_hasHelicopterNoAmbulance() {
        TriageResult result = FireTriage.evaluate(FireType.WILDFIRE, FireSize.LARGE, Answer.NO);
        assertEquals(Severity.HIGH, result.severity());
        assertCategory(result, VehicleCategory.HELICOPTER, 1);
        assertAbsent(result, VehicleCategory.AMBULANCE);
    }

    @Test
    void wildfire_dangerDontKnow_largeSize_hasHelicopterNoAmbulance() {
        TriageResult result = FireTriage.evaluate(FireType.WILDFIRE, FireSize.LARGE, Answer.DONT_KNOW);
        assertEquals(Severity.HIGH, result.severity());
        assertCategory(result, VehicleCategory.HELICOPTER, 1);
        assertAbsent(result, VehicleCategory.AMBULANCE);
    }

    @Test
    void wildfire_nonLargeSize_neverHasHelicopter() {
        TriageResult result = FireTriage.evaluate(FireType.WILDFIRE, FireSize.MEDIUM, Answer.YES);
        assertEquals(Severity.HIGH, result.severity());
        assertAbsent(result, VehicleCategory.HELICOPTER);
    }
}