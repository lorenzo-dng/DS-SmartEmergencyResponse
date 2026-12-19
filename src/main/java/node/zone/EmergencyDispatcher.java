package node.zone;

import domain.emergency.Emergency;
import domain.emergency.EmergencyId;
import domain.vehicle.VehicleCategory;
import domain.vehicle.VehicleId;
import domain.zone.ZoneId;
import io.vertx.core.Future;
import node.persistence.BorrowedVehicleInfo;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

public class EmergencyDispatcher {

    private final ZoneState zoneState;
    private final LocalAssignment localAssignment;
    private final CrossZoneAssignment crossZoneAssignment;
    private static final Logger log = LoggerFactory.getLogger(EmergencyDispatcher.class);

    private record ContractorCategory(ZoneId contractorZoneId, VehicleCategory category) {
    }

    public EmergencyDispatcher(ZoneState zoneState, LocalAssignment localAssignment, CrossZoneAssignment crossZoneAssignment) {
        this.zoneState = zoneState;
        this.localAssignment = localAssignment;
        this.crossZoneAssignment = crossZoneAssignment;
    }

    public Future<Void> dispatch(Emergency emergency) {
        List<VehicleCategory> stillUncovered = localAssignment.handleEmergency(emergency);
        List<Future<Void>> categoryFutures = new ArrayList<>();
        for (VehicleCategory category : stillUncovered) {
            categoryFutures.add(crossZoneAssignment.requestProposalsForCategory(emergency, category));
        }
        return Future.join(categoryFutures).mapEmpty();
    }

    public void resendUnconfirmedResolutions() {
        for (Map.Entry<EmergencyId, Map<VehicleId, BorrowedVehicleInfo>> emergencyEntry : zoneState.getBorrowedVehicles().entrySet()) {
            Map<ContractorCategory, List<VehicleId>> unconfirmed = new HashMap<>();
            for (Map.Entry<VehicleId, BorrowedVehicleInfo> entry : emergencyEntry.getValue().entrySet()) {
                BorrowedVehicleInfo info = entry.getValue();
                if (!info.confirmationAcked()) {
                    unconfirmed.computeIfAbsent(new ContractorCategory(info.contractorZoneId(), info.category()), k -> new ArrayList<>()).add(entry.getKey());
                }
            }
            for (Map.Entry<ContractorCategory, List<VehicleId>> group : unconfirmed.entrySet()) {
                crossZoneAssignment.deliverResolution(emergencyEntry.getKey(), group.getKey().category(), group.getKey().contractorZoneId(), group.getValue());
            }
        }
    }

    public void redispatchUncoveredEmergencies() {
        for (Emergency emergency : zoneState.getOpenEmergencies()) {
            boolean uncovered = emergency.getRequiredVehicles().stream()
                    .anyMatch(requirement -> zoneState.missingCount(emergency, requirement.category()) > 0);
            if (uncovered) {
                try {
                    dispatch(emergency).onFailure(err -> log.error("Re-dispatch failed for emergency {}", emergency.getId().value(), err));
                } catch (RuntimeException e) {
                    log.error("Re-dispatch failed for emergency {}", emergency.getId().value(), e);
                }
            }
        }
    }
}