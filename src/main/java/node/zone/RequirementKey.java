package node.zone;

import domain.emergency.EmergencyId;
import domain.vehicle.VehicleCategory;

record RequirementKey(EmergencyId emergencyId, VehicleCategory category) {
}