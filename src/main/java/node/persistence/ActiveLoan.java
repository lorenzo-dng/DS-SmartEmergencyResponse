package node.persistence;

import domain.emergency.EmergencyId;
import domain.vehicle.VehicleCategory;
import domain.zone.ZoneId;

public record ActiveLoan(EmergencyId emergencyId, ZoneId requesterZoneId, VehicleCategory category) {
}