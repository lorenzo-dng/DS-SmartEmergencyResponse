package node.zone;

import domain.emergency.Emergency;
import domain.emergency.Severity;
import domain.utils.GeoUtils;
import domain.vehicle.Vehicle;
import domain.vehicle.VehicleCategory;

import java.util.List;

public final class AssignmentCosts {

    public static final double TOO_FAR_THRESHOLD_MIN = 10.0;
    private static final double ID_EPSILON = 1e-15;
    private static final double INFEASIBLE_COST = 1_000_000.0;

    public static double[][] buildAssignmentMatrix(List<Vehicle> vehicles, List<Emergency> slots, VehicleCategory category) {
        double[][] matrix = new double[vehicles.size()][slots.size()];
        for (int i = 0; i < vehicles.size(); i++) {
            for (int j = 0; j < slots.size(); j++) {
                matrix[i][j] = assignmentCost(vehicles.get(i), slots.get(j), category);
            }
        }
        return matrix;
    }

    public static double[][] buildReassignmentMatrix(List<Vehicle> candidates, List<Emergency> currentEmergencies, List<Emergency> slots, VehicleCategory category) {
        double[][] matrix = new double[candidates.size()][slots.size()];
        for (int i = 0; i < candidates.size(); i++) {
            for (int j = 0; j < slots.size(); j++) {
                matrix[i][j] = reassignmentCost(candidates.get(i), currentEmergencies.get(i), slots.get(j), category);
            }
        }
        return matrix;
    }

    public static boolean isFeasible(double cost) {
        return cost < INFEASIBLE_COST;
    }

    public static boolean isTooFar(Emergency emergency, double arrivalMinutes) {
        return emergency.getEffectiveSeverity() == Severity.HIGH && arrivalMinutes > TOO_FAR_THRESHOLD_MIN;
    }

    private static double assignmentCost(Vehicle vehicle, Emergency emergency, VehicleCategory category) {
        double distanceKm = GeoUtils.haversine(vehicle.getPosition(), emergency.getPosition());
        double arrivalMinutes = GeoUtils.estimatedArrivalMinutes(distanceKm, category);
        return withTieBreakers(arrivalMinutes / emergency.getEffectiveSeverity().getWeight(), vehicle);
    }

    private static double withTieBreakers(double baseCost, Vehicle vehicle) {
        double idTerm = vehicle.getId().value().hashCode() * ID_EPSILON;
        return baseCost - idTerm;
    }

    private static double reassignmentCost(Vehicle vehicle, Emergency currentEmergency, Emergency newEmergency, VehicleCategory category) {
        if (currentEmergency.getEffectiveSeverity().getWeight() >= newEmergency.getEffectiveSeverity().getWeight()) {
            return INFEASIBLE_COST;
        }
        double distanceKm = GeoUtils.haversine(vehicle.getPosition(), newEmergency.getPosition());
        double arrivalMinutes = GeoUtils.estimatedArrivalMinutes(distanceKm, category);
        if (isTooFar(newEmergency, arrivalMinutes)) {
            return INFEASIBLE_COST;
        }
        return withTieBreakers(arrivalMinutes / newEmergency.getEffectiveSeverity().getWeight(), vehicle);
    }
}