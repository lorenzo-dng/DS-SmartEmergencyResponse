package integration.testkit;

import domain.emergency.VehicleAssignment;
import domain.vehicle.VehicleCategory;
import domain.vehicle.VehicleId;

public final class Assignments {

    public static VehicleAssignment police(VehicleId vehicleId) {
        return new VehicleAssignment(vehicleId, VehicleCategory.POLICE);
    }
}