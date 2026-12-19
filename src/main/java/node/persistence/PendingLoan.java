package node.persistence;

import domain.emergency.EmergencyId;
import domain.vehicle.VehicleCategory;
import domain.vehicle.VehicleId;
import domain.zone.ZoneId;

public record PendingLoan(VehicleId vehicleId, EmergencyId emergencyId, ZoneId requesterZoneId,
                          VehicleCategory category) {

}