package node.vehicle;

import communication.loan.InterventionCompleted;
import communication.loan.LoanNodeClient;
import communication.loan.OnSceneDeadline;
import domain.common.Position;
import domain.emergency.Emergency;
import domain.emergency.EmergencyId;
import domain.utils.GeoUtils;
import domain.vehicle.Vehicle;
import domain.vehicle.VehicleId;
import domain.vehicle.VehicleStatus;
import io.vertx.core.Vertx;
import node.persistence.ActiveLoan;
import node.persistence.BorrowedVehicleInfo;
import node.persistence.PendingLoan;
import node.persistence.VehicleCheckpoint;
import node.zone.ZoneState;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

public class VehicleRecovery {

    private final ZoneState zoneState;
    private final Vertx vertx;
    private final LoanNodeClient loanNodeClient;
    private final double timeScale;
    private final VehicleLifecycleManager lifecycleManager;
    private final OnSceneTimes onSceneTimes;
    private final Map<VehicleId, Long> recoveryStartTimeByVehicle;
    private static final Logger log = LoggerFactory.getLogger(VehicleRecovery.class);

    public VehicleRecovery(ZoneState zoneState, Vertx vertx, LoanNodeClient loanNodeClient, double timeScale, VehicleLifecycleManager lifecycleManager) {
        this.zoneState = zoneState;
        this.vertx = vertx;
        this.loanNodeClient = loanNodeClient;
        this.timeScale = timeScale;
        this.lifecycleManager = lifecycleManager;
        this.onSceneTimes = lifecycleManager.getOnSceneTimes();
        this.recoveryStartTimeByVehicle = new HashMap<>();
    }

    public void restoreVehicles(List<VehicleCheckpoint> checkpoints) {
        for (VehicleCheckpoint checkpoint : checkpoints) {
            Vehicle vehicle = zoneState.getVehicle(checkpoint.vehicleId());
            vehicle.setStatus(checkpoint.status());
            vehicle.setPosition(checkpoint.currentPosition());
            vehicle.setDestination(checkpoint.destination());
            if (checkpoint.emergencyId() != null) {
                zoneState.addActiveLoan(checkpoint.vehicleId(), checkpoint.emergencyId(), checkpoint.requesterZoneId(), vehicle.getCategory());
            }
            recoveryStartTimeByVehicle.put(checkpoint.vehicleId(), restoreOnSceneTimes(checkpoint));
        }
    }

    private long restoreOnSceneTimes(VehicleCheckpoint checkpoint) {
        if (checkpoint.status() != VehicleStatus.ON_SCENE || checkpoint.onSceneStartedAtMillis() == null) {
            return checkpoint.checkpointAtMillis();
        }
        onSceneTimes.setStartedAt(checkpoint.vehicleId(), checkpoint.onSceneStartedAtMillis());
        if (checkpoint.onSceneDeadlineMillis() != null) {
            onSceneTimes.setDeadline(checkpoint.vehicleId(), checkpoint.onSceneDeadlineMillis());
        }
        return checkpoint.onSceneStartedAtMillis();
    }

    public void recoverAfterCrash() {
        log.info("Recovering after crash: {} vehicle(s) to reconstruct", recoveryStartTimeByVehicle.size());
        resendUnacknowledgedDeadlines();
        resendPendingCompletions();
        long now = System.currentTimeMillis();
        for (Map.Entry<VehicleId, Long> entry : recoveryStartTimeByVehicle.entrySet()) {
            long elapsedMs = now - entry.getValue();
            recoverVehicle(zoneState.getVehicle(entry.getKey()), elapsedMs);
        }
    }

    private void resendUnacknowledgedDeadlines() {
        for (Map.Entry<EmergencyId, Map<VehicleId, BorrowedVehicleInfo>> emergencyEntry : zoneState.getBorrowedVehicles().entrySet()) {
            for (Map.Entry<VehicleId, BorrowedVehicleInfo> entry : emergencyEntry.getValue().entrySet()) {
                BorrowedVehicleInfo info = entry.getValue();
                if (info.deadlineMillis() != null && !info.deadlineAcked()) {
                    EmergencyId emergencyId = emergencyEntry.getKey();
                    VehicleId vehicleId = entry.getKey();
                    OnSceneDeadline deadlineMessage = new OnSceneDeadline(emergencyId, vehicleId, info.deadlineMillis());
                    loanNodeClient.notifyDeadline(info.contractorZoneId(), deadlineMessage, () -> zoneState.markDeadlineAcked(emergencyId, vehicleId));
                }
            }
        }
    }

    private void resendPendingCompletions() {
        for (PendingLoan loan : zoneState.loadPendingLoans()) {
            InterventionCompleted completionMessage = new InterventionCompleted(loan.emergencyId(), loan.vehicleId(), loan.category());
            loanNodeClient.notifyCompletion(loan.requesterZoneId(), completionMessage, () -> zoneState.deletePendingLoan(loan.vehicleId(), loan.emergencyId()));
        }
    }

    private void recoverVehicle(Vehicle vehicle, long elapsedMs) {
        long now = System.currentTimeMillis();
        long remainingMs = elapsedMs;
        while (remainingMs > 0 && !vehicle.isAtBase()) {
            if (vehicle.isTravelling()) {
                remainingMs = catchUpMovement(vehicle, remainingMs, now);
            } else if (vehicle.getStatus() == VehicleStatus.ON_SCENE) {
                remainingMs = catchUpOnScene(vehicle, remainingMs);
            }
        }
    }

    private long catchUpMovement(Vehicle vehicle, long elapsedMs, long now) {
        double remainingKm = GeoUtils.haversine(vehicle.getPosition(), vehicle.getDestination());
        double speedKmh = GeoUtils.averageSpeedKmh(vehicle.getCategory()) * timeScale;
        long neededMs = (long) ((remainingKm / speedKmh) * VehicleLifecycleManager.MILLIS_PER_HOUR);
        if (elapsedMs >= neededMs) {
            vehicle.setPosition(vehicle.getDestination());
            long remainingAfterArrival = elapsedMs - neededMs;
            long actualArrivalTime = now - remainingAfterArrival;
            lifecycleManager.onArrival(vehicle, actualArrivalTime);
            return remainingAfterArrival;
        }
        double fraction = neededMs == 0 ? 1.0 : elapsedMs / (double) neededMs;
        double newLat = vehicle.getPosition().latitude() + fraction * (vehicle.getDestination().latitude() - vehicle.getPosition().latitude());
        double newLon = vehicle.getPosition().longitude() + fraction * (vehicle.getDestination().longitude() - vehicle.getPosition().longitude());
        vehicle.setPosition(new Position(newLat, newLon));
        return 0;
    }

    private long catchUpOnScene(Vehicle vehicle, long elapsedMs) {
        Long deadline = onSceneTimes.deadline(vehicle.getId());
        if (deadline != null) {
            return catchUpToDeadline(vehicle, elapsedMs, deadline);
        }
        renotifyArrival(vehicle);
        return 0;
    }

    private long catchUpToDeadline(Vehicle vehicle, long elapsedMs, long deadline) {
        long durationNeeded = deadline - onSceneTimes.startedAt(vehicle.getId());
        if (elapsedMs >= durationNeeded) {
            lifecycleManager.onInterventionComplete(vehicle);
            return elapsedMs - durationNeeded;
        }
        vertx.setTimer(durationNeeded - elapsedMs, id -> lifecycleManager.onInterventionComplete(vehicle));
        return 0;
    }

    private void renotifyArrival(Vehicle vehicle) {
        Optional<ActiveLoan> loan = zoneState.getActiveLoan(vehicle.getId());
        if (loan.isPresent()) {
            lifecycleManager.notifyBorrowedArrival(vehicle, loan.get());
            return;
        }
        Emergency emergency = zoneState.findAssignedEmergency(vehicle.getId())
                .orElseThrow(() -> new IllegalStateException("No emergency found for local vehicle on scene: " + vehicle.getId().value()));
        lifecycleManager.handleArrivalOnScene(emergency, vehicle.getCategory(), vehicle.getId(), onSceneTimes.startedAt(vehicle.getId()));
    }
}