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

import static org.junit.jupiter.api.Assertions.*;

// unit tests
public class AssignmentCostsTest {

    private static final double KM_PER_DEGREE_OF_LATITUDE = 111.195; // km per 1 grado di latitudine
    private static final Position VEHICLE_POSITION = new Position(44.5, 12.5);
    private static final ZoneId ZONE = new ZoneId("zone-0-0");
    private static final double WITHIN_THRESHOLD_KM = 5.0; // km coperti in 6 minuti
    private static final double BEYOND_THRESHOLD_KM = 12.0; // km coperti in 14,4 minuti
    private static final double LOW_BATTERY = 0.5;

    // helper methods

    private static Vehicle policeVehicle(double batteryLevel) {
        return new Vehicle(new VehicleId("v1"), VehicleCategory.POLICE, ZONE, VEHICLE_POSITION, batteryLevel);
    }

    // costo di dirottare il veicolo da un'emergenza LOW verso una HIGH
    private static double costOfDivertingToHighEmergency(Vehicle vehicle, Position highEmergencyPosition) {
        Emergency current = createOpenEmergency(Severity.LOW, VEHICLE_POSITION);
        Emergency target = createOpenEmergency(Severity.HIGH, highEmergencyPosition);
        return AssignmentCosts.buildReassignmentMatrix(List.of(vehicle), List.of(current), List.of(target), VehicleCategory.POLICE)[0][0];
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
        Vehicle vehicle = policeVehicle(Vehicle.MAX_BATTERY_LEVEL); // la batteria basta, quindi conta solo la distanza
        double cost = costOfDivertingToHighEmergency(vehicle, kmNorthOf(VEHICLE_POSITION, BEYOND_THRESHOLD_KM));
        assertFalse(AssignmentCosts.isFeasible(cost));
    }

    @Test
    void reassignment_withInsufficientBattery_isInfeasible() {
        Vehicle vehicle = policeVehicle(LOW_BATTERY);
        double cost = costOfDivertingToHighEmergency(vehicle, kmNorthOf(VEHICLE_POSITION, WITHIN_THRESHOLD_KM)); // la distanza è entro la soglia, quindi conta solo la batteria
        assertFalse(AssignmentCosts.isFeasible(cost));
    }
}