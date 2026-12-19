package node.zone;

import communication.contractnet.*;
import domain.emergency.Emergency;
import domain.emergency.EmergencyId;
import domain.emergency.Severity;
import domain.emergency.VehicleAssignment;
import domain.vehicle.VehicleCategory;
import domain.vehicle.VehicleId;
import domain.zone.ZoneId;
import io.vertx.core.Future;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.*;
import java.util.stream.Collectors;

public class CrossZoneAssignment {

    private final ZoneState zoneState;
    private final LocalAssignment localAssignment;
    private final ContractNetNodeClient contractNetClient;
    private final Set<ZoneId> neighbors;
    private static final Logger log = LoggerFactory.getLogger(CrossZoneAssignment.class);

    private record FlatOffer(ZoneId contractorZoneId, VehicleId vehicleId, double distanceKm, int availableFleetCount) {
    }

    public CrossZoneAssignment(ZoneState zoneState, LocalAssignment localAssignment, ContractNetNodeClient contractNetClient, Set<ZoneId> neighbors) {
        this.zoneState = zoneState;
        this.localAssignment = localAssignment;
        this.contractNetClient = contractNetClient;
        this.neighbors = neighbors;
    }

    // Phase 3

    public Future<Void> requestProposalsForCategory(Emergency emergency, VehicleCategory category) {
        int missing = zoneState.missingCount(emergency, category);
        if (missing == 0) {
            return Future.succeededFuture();
        }
        boolean strictDistanceLimit = emergency.getEffectiveSeverity() == Severity.HIGH && localAssignment.backupCount(emergency.getId(), category) >= missing;
        CallForProposal cfp = new CallForProposal(emergency.getId(), zoneState.getZoneId(), emergency.getPosition(), category, missing, strictDistanceLimit);
        log.info("Phase 3 for emergency {}: {} x {} still uncovered, asking neighbors", emergency.getId().value(), missing, category);
        return contractNetClient.callForProposals(cfp, neighbors).compose(submissions -> resolveAndConfirm(emergency, category, submissions));
    }

    private Future<Void> resolveAndConfirm(Emergency emergency, VehicleCategory category, List<ProposalSubmission> submissions) {
        Set<VehicleId> selectedIds = borrowClosestVehicles(emergency, category, submissions);
        localAssignment.resolveVehicleBackup(emergency.getId(), category);
        return deliverResolutionToAll(emergency, category, submissions, selectedIds);
    }

    private Set<VehicleId> borrowClosestVehicles(Emergency emergency, VehicleCategory category, List<ProposalSubmission> submissions) {
        int stillMissing = zoneState.missingCount(emergency, category);
        if (stillMissing > 0 && !submissions.isEmpty()) {
            Set<VehicleId> selectedIds = new HashSet<>();
            for (FlatOffer offer : selectClosestOffers(submissions, stillMissing)) {
                zoneState.addBorrowedVehicle(offer.vehicleId(), emergency.getId(), category, offer.contractorZoneId());
                log.info("Vehicle {} borrowed from zone {} for emergency {} ({} km from the emergency)", offer.vehicleId().value(), offer.contractorZoneId().value(), emergency.getId().value(), String.format(Locale.ROOT, "%.1f", offer.distanceKm()));
                emergency.addAssignedVehicle(new VehicleAssignment(offer.vehicleId(), category));
                selectedIds.add(offer.vehicleId());
            }
            zoneState.saveEmergency(emergency);
            return selectedIds;
        }
        return Set.of();
    }

    private static List<FlatOffer> selectClosestOffers(List<ProposalSubmission> submissions, int count) {
        return getFlatOffers(submissions).stream()
                .sorted(Comparator.comparingDouble(FlatOffer::distanceKm)
                        .thenComparing(Comparator.comparingInt(FlatOffer::availableFleetCount).reversed())
                        .thenComparingInt(offer -> offer.vehicleId().value().hashCode()))
                .limit(count)
                .toList();
    }

    private static List<FlatOffer> getFlatOffers(List<ProposalSubmission> submissions) {
        List<FlatOffer> flatOffers = new ArrayList<>();
        for (ProposalSubmission submission : submissions) {
            for (VehicleOffer offer : submission.vehicleOffers()) {
                flatOffers.add(new FlatOffer(submission.contractorZoneId(), offer.vehicleId(), offer.distanceKm(), submission.availableFleetCount()));
            }
        }
        return flatOffers;
    }

    private Future<Void> deliverResolutionToAll(Emergency emergency, VehicleCategory category, List<ProposalSubmission> submissions, Set<VehicleId> selectedIds) {
        List<Future<Void>> sendFutures = new ArrayList<>();
        for (ProposalSubmission submission : submissions) {
            List<VehicleId> confirmed = submission.vehicleOffers().stream()
                    .map(VehicleOffer::vehicleId)
                    .filter(selectedIds::contains)
                    .collect(Collectors.toList());
            sendFutures.add(deliverResolution(emergency.getId(), category, submission.contractorZoneId(), confirmed));
        }
        return Future.join(sendFutures).mapEmpty();
    }

    public Future<Void> deliverResolution(EmergencyId emergencyId, VehicleCategory category, ZoneId contractorZoneId, List<VehicleId> confirmed) {
        ContractResolution resolution = new ContractResolution(emergencyId, category, zoneState.getZoneId(), confirmed);
        return contractNetClient.sendResolution(resolution, contractorZoneId)
                .onSuccess(v -> zoneState.markConfirmationAcked(emergencyId, confirmed))
                .onFailure(err -> {
                    int withdrawn = zoneState.withdrawUnconfirmedVehicles(emergencyId, contractorZoneId, category);
                    if (withdrawn > 0) {
                        log.warn("Resolution not confirmed by zone {} for emergency {} ({}): withdrawn {} vehicle(s)", contractorZoneId.value(), emergencyId.value(), category, withdrawn);
                    }
                })
                .recover(err -> Future.succeededFuture());
    }
}