package node.zone;

import domain.emergency.Emergency;
import domain.emergency.Severity;
import domain.utils.GeoUtils;
import domain.vehicle.Vehicle;
import domain.vehicle.VehicleCategory;

import java.util.List;

// costi di assegnazione dei veicoli agli slot delle emergenze
public final class AssignmentCosts {

    public static final double TOO_FAR_THRESHOLD_MIN = 10.0; // oltre questo tempo di arrivo un veicolo non viene assegnato subito a un'emergenza HIGH (si tenta prima la fase 3)
    private static final double BATTERY_EPSILON = 1e-9;
    private static final double ID_EPSILON = 1e-15;
    private static final double INFEASIBLE_COST = 1_000_000.0; // Double.MAX_VALUE è rischioso con l'algoritmo ungherese

    // costruisce la matrice dei costi di assegnazione
    public static double[][] buildAssignmentMatrix(List<Vehicle> vehicles, List<Emergency> slots, VehicleCategory category) {
        double[][] matrix = new double[vehicles.size()][slots.size()]; // crea una matrice con una riga per ogni veicolo e una colonna per ogni slot
        for (int i = 0; i < vehicles.size(); i++) { // per ogni riga della matrice
            for (int j = 0; j < slots.size(); j++) { // per ogni colonna della matrice
                matrix[i][j] = assignmentCost(vehicles.get(i), slots.get(j), category); // calcola quanto costa assegnare il veicolo i allo slot j, e salva questo costo nella matrice
            }
        }
        return matrix; // restituisce la matrice calcolata
    }

    // costruisce la matrice dei costi di riassegnazione
    public static double[][] buildReassignmentMatrix(List<Vehicle> candidates, List<Emergency> currentEmergencies, List<Emergency> slots, VehicleCategory category) {
        double[][] matrix = new double[candidates.size()][slots.size()];
        for (int i = 0; i < candidates.size(); i++) {
            for (int j = 0; j < slots.size(); j++) {
                matrix[i][j] = reassignmentCost(candidates.get(i), currentEmergencies.get(i), slots.get(j), category);
            }
        }
        return matrix;
    }

    // vero se il costo indica un'assegnazione possibile (quelle impossibili hanno costo INFEASIBLE_COST)
    public static boolean isFeasible(double cost) {
        return cost < INFEASIBLE_COST;
    }

    // vero se l'emergenza ha gravità HIGH e il veicolo la raggiungerebbe oltre la soglia di distanza (in minuti di viaggio)
    public static boolean isTooFar(Emergency emergency, double arrivalMinutes) {
        return emergency.getEffectiveSeverity() == Severity.HIGH && arrivalMinutes > TOO_FAR_THRESHOLD_MIN;
    }

    // calcola il costo di assegnare un veicolo libero a un'emergenza
    private static double assignmentCost(Vehicle vehicle, Emergency emergency, VehicleCategory category) {
        double distanceKm = GeoUtils.haversine(vehicle.getPosition(), emergency.getPosition()); // calcola la distanza tra la posizione del veicolo e la posizione dell'emergenza
        if (vehicle.getBatteryLevel() < GeoUtils.estimatedBatteryConsumptionPercent(distanceKm, category)) {
            return INFEASIBLE_COST; // batteria insufficiente per raggiungere l'emergenza (sola andata)
        }
        double arrivalMinutes = GeoUtils.estimatedArrivalMinutes(distanceKm, category); // calcola il tempo stimato di arrivo in minuti
        return withTieBreakers(arrivalMinutes / emergency.getEffectiveSeverity().getWeight(), vehicle); // considera il tie-braker
    }

    // tie-breaker
    private static double withTieBreakers(double baseCost, Vehicle vehicle) {
        double batteryTerm = vehicle.getBatteryLevel() * BATTERY_EPSILON; // recupera il valore di batteria trasformandolo in una quantità piccolissima (necessario per evitare un numero troppo grande, che avrebbe molta influenza nel calcolo finale)
        double idTerm = vehicle.getId().value().hashCode() * ID_EPSILON; // recupera il valore (numerico) dell'id trasformandolo in una quantità piccolissima (necessario per evitare un numero troppo grande, che avrebbe molta influenza nel calcolo finale)
        return baseCost - batteryTerm - idTerm; // calcola il costo finale
    }

    // calcola costo di riassegnare un veicolo in viaggio da un'emergenza di origine a una scoperta
    private static double reassignmentCost(Vehicle vehicle, Emergency currentEmergency, Emergency newEmergency, VehicleCategory category) {
        if (currentEmergency.getEffectiveSeverity().getWeight() >= newEmergency.getEffectiveSeverity().getWeight()) {
            return INFEASIBLE_COST; // il dirottamento è consentito solo verso un'emergenza più grave
        }
        double distanceKm = GeoUtils.haversine(vehicle.getPosition(), newEmergency.getPosition());
        if (vehicle.getBatteryLevel() < GeoUtils.estimatedBatteryConsumptionPercent(distanceKm, category)) {
            return INFEASIBLE_COST; // batteria insufficiente per raggiungere la nuova emergenza
        }
        double arrivalMinutes = GeoUtils.estimatedArrivalMinutes(distanceKm, category);
        if (isTooFar(newEmergency, arrivalMinutes)) {
            return INFEASIBLE_COST; // dirottamento verso un'emergenza HIGH consentito solo entro la soglia
        }
        return withTieBreakers(arrivalMinutes / newEmergency.getEffectiveSeverity().getWeight(), vehicle);
    }
}