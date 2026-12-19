package domain.emergency;

import domain.vehicle.Vehicle;
import domain.vehicle.VehicleCategory;
import domain.vehicle.VehicleId;

public record VehicleAssignment(VehicleId vehicleId, VehicleCategory category) {

    public VehicleAssignment {
        if (vehicleId == null) {
            throw new IllegalArgumentException("VehicleId cannot be null");
        }
        if (category == null) {
            throw new IllegalArgumentException("Category cannot be null");
        }
    }

    public static VehicleAssignment of(Vehicle vehicle) {
        return new VehicleAssignment(vehicle.getId(), vehicle.getCategory());
    }
}
