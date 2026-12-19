package node.persistence;

import domain.emergency.Emergency;
import domain.vehicle.VehicleCategory;
import domain.vehicle.VehicleId;

import java.util.List;
import java.util.Map;

public record EmergencySnapshot(Emergency emergency, Map<VehicleId, BorrowedVehicleInfo> borrowedVehicles,
                                Map<VehicleCategory, List<VehicleId>> arrivals) {
}