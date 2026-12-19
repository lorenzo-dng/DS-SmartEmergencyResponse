package node.vehicle;

import communication.loan.ArrivedOnScene;
import communication.loan.InterventionCompleted;
import communication.loan.LoanNodeClient;
import communication.loan.OnSceneDeadline;
import domain.common.Position;
import domain.emergency.Emergency;
import domain.utils.GeoUtils;
import domain.vehicle.Vehicle;
import domain.vehicle.VehicleCategory;
import domain.vehicle.VehicleId;
import domain.vehicle.VehicleStatus;
import domain.zone.ZoneId;
import io.vertx.core.Vertx;
import node.persistence.ActiveLoan;
import node.persistence.VehicleRepository;
import node.zone.LocalAssignment;
import node.zone.ZoneState;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.List;
import java.util.Optional;

public class VehicleLifecycleManager {

    private static final long POSITION_UPDATE_INTERVAL_MS = 250;
    static final double MILLIS_PER_HOUR = 3_600_000.0;
    private static final long CHECKPOINT_INTERVAL_MS = 2000;
    private static final long ON_SCENE_DURATION_MS = 2000;
    private final OnSceneTimes onSceneTimes = new OnSceneTimes();
    private final ZoneState zoneState;
    private final LocalAssignment localAssignment;
    private final Vertx vertx;
    private final VehicleRepository vehicleRepository;
    private final LoanNodeClient loanNodeClient;
    private final double timeScale;
    private static final Logger log = LoggerFactory.getLogger(VehicleLifecycleManager.class);

    public VehicleLifecycleManager(ZoneState zoneState, LocalAssignment localAssignment, Vertx vertx, VehicleRepository vehicleRepository, LoanNodeClient loanNodeClient, double timeScale) {
        this.zoneState = zoneState;
        this.localAssignment = localAssignment;
        this.vertx = vertx;
        this.vehicleRepository = vehicleRepository;
        this.loanNodeClient = loanNodeClient;
        this.timeScale = timeScale;
    }

    OnSceneTimes getOnSceneTimes() {
        return onSceneTimes;
    }

    public void start() {
        vertx.setPeriodic(POSITION_UPDATE_INTERVAL_MS, id -> advanceAllVehicles());
    }

    private void advanceAllVehicles() {
        for (Vehicle vehicle : zoneState.getVehicles()) {
            if (vehicle.isTravelling()) {
                double remainingKm = GeoUtils.haversine(vehicle.getPosition(), vehicle.getDestination());
                double stepKm = GeoUtils.averageSpeedKmh(vehicle.getCategory()) * timeScale * (POSITION_UPDATE_INTERVAL_MS / MILLIS_PER_HOUR);
                if (remainingKm <= stepKm) {
                    vehicle.setPosition(vehicle.getDestination());
                    onArrival(vehicle, System.currentTimeMillis());
                } else {
                    double fraction = stepKm / remainingKm;
                    double newLat = vehicle.getPosition().latitude() + fraction * (vehicle.getDestination().latitude() - vehicle.getPosition().latitude());
                    double newLon = vehicle.getPosition().longitude() + fraction * (vehicle.getDestination().longitude() - vehicle.getPosition().longitude());
                    vehicle.setPosition(new Position(newLat, newLon));
                }
            }
        }
    }

    void onArrival(Vehicle vehicle, long arrivalTime) {
        if (vehicle.getStatus() == VehicleStatus.EN_ROUTE) {
            onArrivalOnScene(vehicle, arrivalTime);
        } else {
            onReturnedToBase(vehicle);
        }
    }

    private void onArrivalOnScene(Vehicle vehicle, long arrivalTime) {
        Optional<ActiveLoan> loan = zoneState.getActiveLoan(vehicle.getId());
        vehicleRepository.save(vehicle.getId(), VehicleStatus.ON_SCENE, vehicle.getPosition(), null, loan.orElse(null), arrivalTime, null);
        onSceneTimes.setStartedAt(vehicle.getId(), arrivalTime);
        vehicle.setStatus(VehicleStatus.ON_SCENE);
        log.info("Vehicle {} ({}) arrived on scene", vehicle.getId().value(), vehicle.getCategory());
        if (loan.isPresent()) {
            notifyBorrowedArrival(vehicle, loan.get());
        } else {
            Emergency emergency = zoneState.findAssignedEmergency(vehicle.getId())
                    .orElseThrow(() -> new IllegalStateException("No emergency found for local vehicle on scene: " + vehicle.getId().value()));
            handleArrivalOnScene(emergency, vehicle.getCategory(), vehicle.getId(), arrivalTime);
        }
    }

    private void onReturnedToBase(Vehicle vehicle) {
        log.info("Vehicle {} back at base", vehicle.getId().value());
        vehicle.setDestination(null);
        vehicleRepository.delete(vehicle.getId());
    }

    void notifyBorrowedArrival(Vehicle vehicle, ActiveLoan loan) {
        ArrivedOnScene arrivalMessage = new ArrivedOnScene(loan.emergencyId(), vehicle.getId(), loan.category(), zoneState.getZoneId());
        loanNodeClient.notifyArrival(loan.requesterZoneId(), arrivalMessage, () -> scheduleBorrowedCompletion(vehicle.getId(), System.currentTimeMillis()));
    }

    public void startCheckpointing() {
        vertx.setPeriodic(CHECKPOINT_INTERVAL_MS, id -> checkpointAllVehicles());
    }

    private void checkpointAllVehicles() {
        for (Vehicle vehicle : zoneState.getVehicles()) {
            if (vehicle.getStatus() == VehicleStatus.RESERVED || vehicle.isAtBase()) {
                vehicleRepository.delete(vehicle.getId());
            } else {
                Optional<ActiveLoan> loan = zoneState.getActiveLoan(vehicle.getId());
                vehicleRepository.save(vehicle.getId(), vehicle.getStatus(), vehicle.getPosition(), vehicle.getDestination(), loan.orElse(null), onSceneTimes.startedAt(vehicle.getId()), onSceneTimes.deadline(vehicle.getId()));
            }
        }
    }

    public void handleArrivalOnScene(Emergency emergency, VehicleCategory category, VehicleId vehicleId, long arrivalTimeForDeadline) {
        List<VehicleId> arrived = zoneState.registerArrivalOnScene(emergency.getId(), category, vehicleId);
        if (zoneState.isOnSceneGroupComplete(emergency, category, arrived)) {
            completeOnSceneGroup(emergency, category, arrived, arrivalTimeForDeadline);
        }
    }

    private void completeOnSceneGroup(Emergency emergency, VehicleCategory category, List<VehicleId> arrived, long completingArrivalTime) {
        long deadlineMillis = completingArrivalTime + ON_SCENE_DURATION_MS;
        log.info("All {} vehicle(s) ({}) on scene for emergency {}: intervention ends in {} ms", arrived.size(), category, emergency.getId().value(), deadlineMillis - System.currentTimeMillis());
        zoneState.saveOnSceneGroupCompletion(emergency, category, arrived, deadlineMillis, onSceneTimes::startedAt);
        for (VehicleId vehicleId : arrived) {
            if (zoneState.hasVehicle(vehicleId)) {
                scheduleLocalCompletion(vehicleId, deadlineMillis);
            } else {
                sendDeadlineToLender(emergency, vehicleId, deadlineMillis);
            }
        }
    }

    private void scheduleLocalCompletion(VehicleId vehicleId, long deadlineMillis) {
        onSceneTimes.setDeadline(vehicleId, deadlineMillis);
        Vehicle vehicle = zoneState.getVehicle(vehicleId);
        long delay = Math.max(1, deadlineMillis - System.currentTimeMillis());
        vertx.setTimer(delay, id -> onInterventionComplete(vehicle));
    }

    private void sendDeadlineToLender(Emergency emergency, VehicleId vehicleId, long deadlineMillis) {
        ZoneId contractorZoneId = zoneState.getBorrowedVehicleContractorZone(vehicleId, emergency.getId()).orElseThrow(() -> new IllegalStateException("No contractor zone found for borrowed vehicle: " + vehicleId.value()));
        OnSceneDeadline deadlineMessage = new OnSceneDeadline(emergency.getId(), vehicleId, deadlineMillis);
        loanNodeClient.notifyDeadline(contractorZoneId, deadlineMessage, () -> zoneState.markDeadlineAcked(emergency.getId(), vehicleId));
    }

    public void scheduleBorrowedCompletion(VehicleId vehicleId, long deadlineMillis) {
        Vehicle vehicle = zoneState.getVehicle(vehicleId);
        if (vehicle.getStatus() == VehicleStatus.ON_SCENE && !onSceneTimes.hasDeadline(vehicleId)) {
            onSceneTimes.setDeadline(vehicleId, deadlineMillis);
            vehicleRepository.save(vehicleId, VehicleStatus.ON_SCENE, vehicle.getPosition(), null, zoneState.getActiveLoan(vehicleId).orElse(null), onSceneTimes.startedAt(vehicleId), deadlineMillis);
            long delay = Math.max(1, deadlineMillis - System.currentTimeMillis());
            vertx.setTimer(delay, id -> onInterventionComplete(vehicle));
        }
    }

    void onInterventionComplete(Vehicle vehicle) {
        if (vehicle.getStatus() != VehicleStatus.ON_SCENE) {
            return;
        }
        log.info("Vehicle {} ({}) completed its intervention", vehicle.getId().value(), vehicle.getCategory());
        onSceneTimes.clear(vehicle.getId());
        Optional<ActiveLoan> loan = zoneState.getActiveLoan(vehicle.getId());
        if (loan.isPresent()) {
            completeBorrowedIntervention(vehicle, loan.get());
        } else {
            completeLocalIntervention(vehicle);
        }
        localAssignment.handleVehicleAvailable(vehicle.getCategory());
    }

    private void completeBorrowedIntervention(Vehicle vehicle, ActiveLoan loan) {
        zoneState.savePendingLoan(vehicle.getId());
        zoneState.closeActiveLoan(vehicle.getId());
        prepareForReturn(vehicle, null);
        InterventionCompleted completionMessage = new InterventionCompleted(loan.emergencyId(), vehicle.getId(), loan.category());
        loanNodeClient.notifyCompletion(loan.requesterZoneId(), completionMessage, () -> zoneState.deletePendingLoan(vehicle.getId(), loan.emergencyId()));
    }

    private void completeLocalIntervention(Vehicle vehicle) {
        Emergency emergency = zoneState.findAssignedEmergency(vehicle.getId()).orElseThrow(() -> new IllegalStateException("No emergency found for local vehicle completing intervention: " + vehicle.getId().value()));
        emergency.markVehicleCompleted(vehicle.getId());
        prepareForReturn(vehicle, emergency);
    }

    private void prepareForReturn(Vehicle vehicle, Emergency completedEmergency) {
        ActiveLoan loan = zoneState.getActiveLoan(vehicle.getId()).orElse(null);
        if (completedEmergency != null) {
            zoneState.saveVehicleAndEmergencies(vehicle.getId(), VehicleStatus.AVAILABLE, vehicle.getPosition(), vehicle.getBasePosition(), loan, null, null, completedEmergency);
        } else {
            vehicleRepository.save(vehicle.getId(), VehicleStatus.AVAILABLE, vehicle.getPosition(), vehicle.getBasePosition(), loan, null, null);
        }
        vehicle.setDestination(vehicle.getBasePosition());
        vehicle.setStatus(VehicleStatus.AVAILABLE);
    }
}