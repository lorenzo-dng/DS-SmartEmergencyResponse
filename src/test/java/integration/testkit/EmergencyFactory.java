package integration.testkit;

import domain.common.Position;
import domain.emergency.*;
import domain.vehicle.VehicleCategory;
import node.zone.ZoneState;

import java.time.Instant;
import java.util.List;

// creazione di emergenze
public final class EmergencyFactory {

    // crea un emergenza di tipo ASSAULT che richiede il numero indicato di veicoli della polizia
    public static Emergency createOpenEmergency(ZoneState zoneState, EmergencyId id, Severity severity, Position position, int policeQuantity) {
        return createOpenEmergency(zoneState, id, EmergencyType.ASSAULT, severity, position, policeQuantity);
    }

    // crea un emergenza che richiede il numero indicato di veicoli della polizia
    public static Emergency createOpenEmergency(ZoneState zoneState, EmergencyId id, EmergencyType type, Severity severity, Position position, int policeQuantity) {
        Emergency emergency = new Emergency(id, type, position, ZoneStateFactory.ZONE_ID, Instant.now());
        emergency.setSeverity(severity);
        emergency.setRequiredVehicles(List.of(new VehicleRequirement(VehicleCategory.POLICE, policeQuantity)));
        zoneState.addEmergency(emergency);
        return emergency;
    }
}