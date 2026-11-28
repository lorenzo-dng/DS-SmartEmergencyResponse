package node.zone;

import domain.common.Position;
import domain.emergency.Emergency;
import domain.emergency.EmergencyId;
import domain.emergency.EmergencyType;
import domain.emergency.Severity;
import domain.vehicle.Vehicle;
import domain.vehicle.VehicleCategory;
import domain.vehicle.VehicleId;
import domain.zone.ZoneId;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

// unit tests
public class AssignmentCostsTest {

    private static final double KM_PER_DEGREE_OF_LATITUDE = 111.195; // km per 1 grado di latitudine
    private static final Position VEHICLE_POSITION = new Position(44.5, 12.5);
    private static final ZoneId ZONE = new ZoneId("zone-0-0");
    private static final double WITHIN_THRESHOLD_KM = 5.0; // km coperti in 6 minuti
    private static final double BEYOND_THRESHOLD_KM = 12.0; // km coperti in 14,4 minuti

    // helper methods

    private static Vehicle policeVehicle() {
        return new Vehicle(new VehicleId("v1"), VehicleCategory.POLICE, VEHICLE_POSITION);
    }

    // costo di dirottare il veicolo da un'emergenza verso un'altra
    private static double costOfDiverting(Vehicle vehicle, Severity currentSeverity, Severity targetSeverity, Position targetPosition) {
        Emergency current = createOpenEmergency(currentSeverity, VEHICLE_POSITION);
        Emergency target = createOpenEmergency(targetSeverity, targetPosition);
        return AssignmentCosts.buildReassignmentMatrix(List.of(vehicle), List.of(current), List.of(target), VehicleCategory.POLICE)[0][0];
    }

    // costo di dirottare il veicolo da un'emergenza LOW verso una HIGH
    private static double costOfDivertingToHighEmergency(Vehicle vehicle, Position highEmergencyPosition) {
        return costOfDiverting(vehicle, Severity.LOW, Severity.HIGH, highEmergencyPosition);
    }
    // crea un emergenza di tipo ASSAULT
    private static Emergency createOpenEmergency(Severity severity, Position position) {
        Emergency emergency = new Emergency(new EmergencyId("e"), EmergencyType.ASSAULT, position, ZONE, Instant.now());
        emergency.setSeverity(severity);
        return emergency;
    }

    // posizione a nord di quella indicata, alla distanza in km richiesta
    private static Position kmNorthOf(Position origin, double km) {
        return new Position(origin.latitude() + km / KM_PER_DEGREE_OF_LATITUDE, origin.longitude());
    }

    @Test
    void reassignment_toHighEmergencyBeyondThreshold_isInfeasible() {
        Vehicle vehicle = policeVehicle();
        double cost = costOfDivertingToHighEmergency(vehicle, kmNorthOf(VEHICLE_POSITION, BEYOND_THRESHOLD_KM));
        assertFalse(AssignmentCosts.isFeasible(cost));
    }

    @Test
    void reassignment_toHighEmergencyWithinThreshold_isFeasible() {
        Vehicle vehicle = policeVehicle();
        double cost = costOfDivertingToHighEmergency(vehicle, kmNorthOf(VEHICLE_POSITION, WITHIN_THRESHOLD_KM)); // la distanza è entro la soglia
        assertTrue(AssignmentCosts.isFeasible(cost));
    }

    @Test
    void reassignment_toEqualSeverityEmergency_isInfeasible() {
        Vehicle vehicle = policeVehicle();
        double cost = costOfDiverting(vehicle, Severity.HIGH, Severity.HIGH, kmNorthOf(VEHICLE_POSITION, WITHIN_THRESHOLD_KM));
        assertFalse(AssignmentCosts.isFeasible(cost));
    }
}