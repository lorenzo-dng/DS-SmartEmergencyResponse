package node.zone;

import domain.emergency.Emergency;
import domain.emergency.EmergencyId;
import domain.emergency.VehicleAssignment;
import domain.emergency.VehicleRequirement;
import domain.utils.BipartiteMatching;
import domain.utils.GeoUtils;
import domain.vehicle.Vehicle;
import domain.vehicle.VehicleCategory;
import domain.vehicle.VehicleId;
import domain.vehicle.VehicleStatus;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.*;

public class LocalAssignment {

    private static final double REASSIGNMENT_MARGIN_MINUTES = 3.0;
    private final ZoneState zoneState;
    private final Map<RequirementKey, List<VehicleId>> vehicleBackupReservations;
    private final Set<RequirementKey> vehicleBackupAwaitingPhase3;
    private static final Logger log = LoggerFactory.getLogger(LocalAssignment.class);

    public LocalAssignment(ZoneState zoneState) {
        this.zoneState = zoneState;
        this.vehicleBackupReservations = new HashMap<>();
        this.vehicleBackupAwaitingPhase3 = new HashSet<>();
    }

    public List<VehicleCategory> handleEmergency(Emergency emergency) {
        List<VehicleCategory> stillUncovered = new ArrayList<>();
        for (VehicleRequirement requirement : emergency.getRequiredVehicles()) {
            VehicleCategory category = requirement.category();
            assignAvailableVehicles(category);
            reassignEnRouteVehicles(category);
            releaseSurplusBackup(emergency, category);
            if (zoneState.missingCount(emergency, category) > 0) {
                vehicleBackupAwaitingPhase3.add(new RequirementKey(emergency.getId(), category));
                stillUncovered.add(category);
            }
            resolvePendingBackups(category);
        }
        return stillUncovered;
    }

    // Phase 1

    public void assignAvailableVehicles(VehicleCategory category) {
        List<Vehicle> availableVehicles = zoneState.getAvailableVehicles(category);
        List<Emergency> slots = getUncoveredSlots(category);
        if (!availableVehicles.isEmpty() && !slots.isEmpty()) {
            double[][] costMatrix = AssignmentCosts.buildAssignmentMatrix(availableVehicles, slots, category);
            int[] assignment = BipartiteMatching.solve(costMatrix);
            for (int i = 0; i < assignment.length; i++) {
                if (assignment[i] != -1) {
                    Vehicle vehicle = availableVehicles.get(i);
                    Emergency emergency = slots.get(assignment[i]);
                    double distanceKm = GeoUtils.haversine(vehicle.getPosition(), emergency.getPosition());
                    double arrivalMinutes = GeoUtils.estimatedArrivalMinutes(distanceKm, category);
                    if (AssignmentCosts.isTooFar(emergency, arrivalMinutes)) {
                        holdAsBackup(vehicle, emergency, category);
                    } else {
                        assignVehicle(vehicle, emergency);
                    }
                }
            }
        }
    }

    private List<Emergency> getUncoveredSlots(VehicleCategory category) {
        List<Emergency> slots = new ArrayList<>();
        for (Emergency emergency : zoneState.getOpenEmergencies()) {
            int missing = zoneState.missingCount(emergency, category);
            for (int i = 0; i < missing; i++) {
                slots.add(emergency);
            }
        }
        return slots;
    }

    private void holdAsBackup(Vehicle vehicle, Emergency emergency, VehicleCategory category) {
        RequirementKey key = new RequirementKey(emergency.getId(), category);
        if (vehicleBackupReservations.getOrDefault(key, List.of()).size() < zoneState.missingCount(emergency, category)) {
            vehicle.setStatus(VehicleStatus.RESERVED);
            log.info("Vehicle {} ({}) held as backup for emergency {}: too far to assign now", vehicle.getId().value(), category, emergency.getId().value());
            vehicleBackupReservations.computeIfAbsent(key, k -> new ArrayList<>()).add(vehicle.getId());
        }
    }

    private void assignVehicle(Vehicle vehicle, Emergency emergency) {
        vehicle.setStatus(VehicleStatus.EN_ROUTE);
        vehicle.setDestination(emergency.getPosition());
        emergency.addAssignedVehicle(VehicleAssignment.of(vehicle));
        log.info("Phase 1: vehicle {} ({}) assigned to emergency {}", vehicle.getId().value(), vehicle.getCategory(), emergency.getId().value());
        zoneState.saveVehicleAndEmergencies(vehicle.getId(), VehicleStatus.EN_ROUTE, vehicle.getPosition(), emergency.getPosition(), null, null, null, emergency);
    }

    // Phase 2

    public void reassignEnRouteVehicles(VehicleCategory category) {
        List<Emergency> slots = getUncoveredSlots(category);
        if (!slots.isEmpty()) {
            List<Vehicle> candidates = getReassignableVehicles(category);
            if (!candidates.isEmpty()) {
                List<Emergency> currentEmergencies = currentEmergenciesOf(candidates);
                double[][] costMatrix = AssignmentCosts.buildReassignmentMatrix(candidates, currentEmergencies, slots, category);
                int[] slotOfVehicle = BipartiteMatching.solve(costMatrix);
                for (int i = 0; i < slotOfVehicle.length; i++) {
                    if (slotOfVehicle[i] != -1 && AssignmentCosts.isFeasible(costMatrix[i][slotOfVehicle[i]])) {
                        divertVehicle(candidates.get(i), currentEmergencies.get(i), slots.get(slotOfVehicle[i]));
                    }
                }
            }
        }
    }

    private List<Emergency> currentEmergenciesOf(List<Vehicle> vehicles) {
        return vehicles.stream()
                .map(vehicle -> zoneState.findAssignedEmergency(vehicle.getId()).orElseThrow(() -> new IllegalStateException("No emergency found assigned to EN_ROUTE vehicle: " + vehicle.getId().value())))
                .toList();
    }

    private void divertVehicle(Vehicle vehicle, Emergency previousEmergency, Emergency newEmergency) {
        previousEmergency.removeAssignedVehicle(vehicle.getId());
        vehicle.setDestination(newEmergency.getPosition());
        newEmergency.addAssignedVehicle(VehicleAssignment.of(vehicle));
        log.info("Phase 2: vehicle {} diverted from emergency {} to emergency {}", vehicle.getId().value(), previousEmergency.getId().value(), newEmergency.getId().value());
        zoneState.saveVehicleAndEmergencies(vehicle.getId(), VehicleStatus.EN_ROUTE, vehicle.getPosition(), newEmergency.getPosition(), null, null, null, previousEmergency, newEmergency);
    }

    private List<Vehicle> getReassignableVehicles(VehicleCategory category) {
        List<Vehicle> candidates = new ArrayList<>();
        for (Vehicle vehicle : zoneState.getVehicles()) {
            if (vehicle.getCategory() == category && vehicle.getStatus() == VehicleStatus.EN_ROUTE && !zoneState.hasActiveLoan(vehicle.getId())) {
                double remainingKm = GeoUtils.haversine(vehicle.getPosition(), vehicle.getDestination());
                double remainingMinutes = GeoUtils.estimatedArrivalMinutes(remainingKm, category);
                if (remainingMinutes > REASSIGNMENT_MARGIN_MINUTES) {
                    candidates.add(vehicle);
                }
            }
        }
        return candidates;
    }

    private void releaseSurplusBackup(Emergency emergency, VehicleCategory category) {
        RequirementKey key = new RequirementKey(emergency.getId(), category);
        List<VehicleId> backup = vehicleBackupReservations.get(key);
        if (backup != null) {
            int missing = Math.max(0, zoneState.missingCount(emergency, category));
            if (backup.size() > missing) {
                backup.sort(Comparator.comparingDouble(vehicleId -> GeoUtils.haversine(zoneState.getVehicle(vehicleId).getPosition(), emergency.getPosition())));
                List<VehicleId> surplus = backup.subList(missing, backup.size());
                for (VehicleId vehicleId : surplus) {
                    zoneState.getVehicle(vehicleId).setStatus(VehicleStatus.AVAILABLE);
                    log.info("Backup vehicle {} released for emergency {}", vehicleId.value(), emergency.getId().value());
                }
                surplus.clear();
                if (backup.isEmpty()) {
                    vehicleBackupReservations.remove(key);
                }
            }
        }
    }

    private void resolvePendingBackups(VehicleCategory category) {
        List<RequirementKey> vehicleBackupsReservationsKeys = new ArrayList<>(vehicleBackupReservations.keySet());
        for (RequirementKey key : vehicleBackupsReservationsKeys) {
            if (key.category() != category || vehicleBackupAwaitingPhase3.contains(key)) {
                continue;
            }
            Optional<Emergency> emergency = zoneState.getEmergency(key.emergencyId());
            emergency.ifPresent(value -> activateBackup(value, key));
        }
    }

    private void activateBackup(Emergency emergency, RequirementKey key) {
        releaseSurplusBackup(emergency, key.category());
        List<VehicleId> backup = vehicleBackupReservations.remove(key);
        if (backup != null) {
            for (VehicleId vehicleId : backup) {
                Vehicle vehicle = zoneState.getVehicle(vehicleId);
                vehicle.setStatus(VehicleStatus.EN_ROUTE);
                vehicle.setDestination(emergency.getPosition());
                emergency.addAssignedVehicle(VehicleAssignment.of(vehicle));
                log.info("Backup vehicle {} activated for emergency {}", vehicleId.value(), emergency.getId().value());
                zoneState.saveVehicleAndEmergencies(vehicle.getId(), VehicleStatus.EN_ROUTE, vehicle.getPosition(), emergency.getPosition(), null, null, null, emergency);
            }
        }
    }

    public void handleUpdatedEmergency(Emergency emergency) {
        for (VehicleRequirement requirement : emergency.getRequiredVehicles()) {
            handleVehicleAvailable(requirement.category());
        }
    }

    public void handleVehicleAvailable(VehicleCategory category) {
        assignAvailableVehicles(category);
        reassignEnRouteVehicles(category);
        resolvePendingBackups(category);
    }

    public void resolveVehicleBackup(EmergencyId emergencyId, VehicleCategory category) {
        RequirementKey key = new RequirementKey(emergencyId, category);
        vehicleBackupAwaitingPhase3.remove(key);
        if (vehicleBackupReservations.containsKey(key)) {
            Emergency emergency = zoneState.getEmergency(emergencyId).orElseThrow(() -> new IllegalArgumentException("Emergency not found in this zone: " + emergencyId));
            activateBackup(emergency, key);
        }
    }

    public int backupCount(EmergencyId emergencyId, VehicleCategory category) {
        return vehicleBackupReservations.getOrDefault(new RequirementKey(emergencyId, category), List.of()).size();
    }
}