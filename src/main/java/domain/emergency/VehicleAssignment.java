package domain.emergency;

import domain.vehicle.Vehicle;
import domain.vehicle.VehicleCategory;
import domain.vehicle.VehicleId;

// veicolo assegnato a un'emergenza
public record VehicleAssignment(VehicleId vehicleId, VehicleCategory category) {
    public VehicleAssignment {
        if (vehicleId == null) {
            throw new IllegalArgumentException("VehicleId cannot be null");
        }
        if (category == null) {
            throw new IllegalArgumentException("Category cannot be null");
        }
    }

    // per i veicoli della zona, che hanno già identità e categoria: evita di spezzare l'oggetto e ricomporlo
    public static VehicleAssignment of(Vehicle vehicle) {
        return new VehicleAssignment(vehicle.getId(), vehicle.getCategory());
    }
}
