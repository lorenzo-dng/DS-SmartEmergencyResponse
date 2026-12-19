package node.contractor;

import communication.contractnet.CallForProposal;
import communication.contractnet.ContractResolution;
import communication.contractnet.ProposalSubmission;
import communication.contractnet.VehicleOffer;
import domain.common.Position;
import domain.emergency.EmergencyId;
import domain.utils.GeoUtils;
import domain.vehicle.Vehicle;
import domain.vehicle.VehicleCategory;
import domain.vehicle.VehicleId;
import domain.vehicle.VehicleStatus;
import io.vertx.core.Vertx;
import node.persistence.ActiveLoan;
import node.persistence.VehicleRepository;
import node.zone.AssignmentCosts;
import node.zone.ZoneState;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.*;

public class Contractor {

    private final ZoneState zoneState;
    private final VehicleRepository vehicleRepository;
    private final Vertx vertx;
    private final int reservationTimeoutMs;
    private final Map<NegotiationKey, PendingReservation> pendingReservations;
    private static final Logger log = LoggerFactory.getLogger(Contractor.class);

    private record PendingReservation(List<VehicleId> vehicleIds, Position emergencyPosition) {
    }

    private record NegotiationKey(EmergencyId emergencyId, VehicleCategory category) {
    }

    public Contractor(ZoneState zoneState, VehicleRepository vehicleRepository, Vertx vertx, int reservationTimeoutMs) {
        this.zoneState = zoneState;
        this.vehicleRepository = vehicleRepository;
        this.vertx = vertx;
        this.reservationTimeoutMs = reservationTimeoutMs;
        this.pendingReservations = new HashMap<>();
    }

    public Optional<ProposalSubmission> propose(CallForProposal cfp) {
        List<Vehicle> available = zoneState.getAvailableVehicles(cfp.requiredVehicleCategory());
        List<Vehicle> selected = selectVehiclesToOffer(cfp, available);
        if (selected.isEmpty()) {
            return Optional.empty();
        }
        List<VehicleOffer> offers = reserveVehicles(cfp, selected);
        return Optional.of(new ProposalSubmission(cfp.emergencyId(), cfp.requiredVehicleCategory(), zoneState.getZoneId(), offers, available.size()));
    }

    public ResolutionOutcome resolve(ContractResolution resolution) {
        NegotiationKey key = new NegotiationKey(resolution.emergencyId(), resolution.category());
        PendingReservation reservation = pendingReservations.remove(key);
        if (reservation != null) {
            applyResolution(resolution, reservation);
            return ResolutionOutcome.ACTIVATED;
        }
        if (isAlreadyActivated(resolution)) {
            return ResolutionOutcome.ALREADY_ACTIVATED;
        }
        log.warn("ContractResolution arrived too late for emergency {} ({}): reservation already timed out", resolution.emergencyId().value(), resolution.category());
        return ResolutionOutcome.EXPIRED;
    }

    private List<VehicleOffer> reserveVehicles(CallForProposal cfp, List<Vehicle> selected) {
        List<VehicleOffer> offers = new ArrayList<>();
        List<VehicleId> reservedIds = new ArrayList<>();
        for (Vehicle vehicle : selected) {
            vehicle.setStatus(VehicleStatus.RESERVED);
            log.info("Vehicle {} reserved for emergency {}", vehicle.getId().value(), cfp.emergencyId().value());
            double distance = GeoUtils.haversine(vehicle.getPosition(), cfp.emergencyPosition());
            offers.add(new VehicleOffer(vehicle.getId(), distance));
            reservedIds.add(vehicle.getId());
        }
        NegotiationKey key = new NegotiationKey(cfp.emergencyId(), cfp.requiredVehicleCategory());
        pendingReservations.put(key, new PendingReservation(reservedIds, cfp.emergencyPosition()));
        scheduleReservationTimeout(key);
        return offers;
    }

    private void scheduleReservationTimeout(NegotiationKey key) {
        vertx.setTimer(reservationTimeoutMs, timerId -> {
            PendingReservation expired = pendingReservations.remove(key);
            if (expired != null) {
                for (VehicleId vehicleId : expired.vehicleIds()) {
                    zoneState.getVehicle(vehicleId).setStatus(VehicleStatus.AVAILABLE);
                }
                log.warn("Reservation timed out for emergency {} ({}): released {} vehicle(s), initiator presumed unreachable", key.emergencyId().value(), key.category(), expired.vehicleIds().size());
            }
        });
    }

    private List<Vehicle> selectVehiclesToOffer(CallForProposal cfp, List<Vehicle> available) {
        return available.stream()
                .filter(vehicle -> isEligible(vehicle, cfp))
                .sorted(Comparator.comparingDouble((Vehicle vehicle) -> GeoUtils.haversine(vehicle.getPosition(), cfp.emergencyPosition()))
                        .thenComparingInt(vehicle -> vehicle.getId().value().hashCode()))
                .limit(cfp.requiredCount())
                .toList();
    }

    private void applyResolution(ContractResolution resolution, PendingReservation reservation) {
        for (VehicleId vehicleId : reservation.vehicleIds()) {
            Vehicle vehicle = zoneState.getVehicle(vehicleId);
            if (resolution.confirmedVehicleIds().contains(vehicleId)) {
                Position destination = reservation.emergencyPosition();
                ActiveLoan loan = new ActiveLoan(resolution.emergencyId(), resolution.requesterZoneId(), resolution.category());
                vehicleRepository.save(vehicleId, VehicleStatus.EN_ROUTE, vehicle.getPosition(), destination, loan, null, null);
                vehicle.setStatus(VehicleStatus.EN_ROUTE);
                vehicle.setDestination(destination);
                log.info("Vehicle {} activated as loan to zone {} for emergency {}", vehicleId.value(), resolution.requesterZoneId().value(), resolution.emergencyId().value());
                zoneState.addActiveLoan(vehicleId, resolution.emergencyId(), resolution.requesterZoneId(), resolution.category());
            } else {
                vehicle.setStatus(VehicleStatus.AVAILABLE);
                log.info("Vehicle {} released: not selected for emergency {}", vehicleId.value(), resolution.emergencyId().value());
            }
        }
    }

    private boolean isAlreadyActivated(ContractResolution resolution) {
        return resolution.confirmedVehicleIds().stream().allMatch(vehicleId -> zoneState.getActiveLoan(vehicleId).map(loan -> loan.emergencyId().equals(resolution.emergencyId())).orElse(false));
    }

    private boolean isEligible(Vehicle vehicle, CallForProposal cfp) {
        double distance = GeoUtils.haversine(vehicle.getPosition(), cfp.emergencyPosition());
        return !cfp.strictDistanceLimit() || GeoUtils.estimatedArrivalMinutes(distance, cfp.requiredVehicleCategory()) <= AssignmentCosts.TOO_FAR_THRESHOLD_MIN;
    }
}