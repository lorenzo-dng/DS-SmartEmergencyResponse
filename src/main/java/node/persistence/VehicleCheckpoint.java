package node.persistence;

import domain.common.Position;
import domain.emergency.EmergencyId;
import domain.vehicle.VehicleId;
import domain.vehicle.VehicleStatus;
import domain.zone.ZoneId;

public record VehicleCheckpoint(VehicleId vehicleId, VehicleStatus status, Position currentPosition,
                                Position destination, long checkpointAtMillis, EmergencyId emergencyId,
                                ZoneId requesterZoneId, Long onSceneStartedAtMillis, Long onSceneDeadlineMillis) {
}