package integration.testkit;

import domain.common.Position;
import domain.emergency.*;
import domain.vehicle.VehicleCategory;
import node.zone.ZoneState;

import java.util.List;

public final class EmergencyFactory {

    public static Emergency createOpenEmergency(ZoneState zoneState, EmergencyId id, Severity severity, Position position, int policeQuantity) {
        return createOpenEmergency(zoneState, id, EmergencyType.ASSAULT, severity, position, policeQuantity);
    }

    public static Emergency createOpenEmergency(ZoneState zoneState, EmergencyId id, EmergencyType type, Severity severity, Position position, int policeQuantity) {
        Emergency emergency = new Emergency(id, type, position, ZoneStateFactory.ZONE_ID);
        emergency.setSeverity(severity);
        emergency.setRequiredVehicles(List.of(new VehicleRequirement(VehicleCategory.POLICE, policeQuantity)));
        zoneState.addEmergency(emergency);
        return emergency;
    }
}