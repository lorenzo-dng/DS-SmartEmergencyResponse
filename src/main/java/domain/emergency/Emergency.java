package domain.emergency;

import domain.common.Position;
import domain.vehicle.VehicleCategory;
import domain.vehicle.VehicleId;
import domain.zone.ZoneId;

import java.util.*;

public class Emergency {

    private final EmergencyId id;
    private final EmergencyType type;
    private final Position position;
    private final ZoneId zone;
    private Severity severity;
    private List<VehicleRequirement> requiredVehicles;
    private final List<VehicleAssignment> assignedVehicles;
    private final List<VehicleAssignment> completedVehicles;
    private long agingTime;
    private Long agingSince;
    private EmergencyStatus status;

    public Emergency(EmergencyId id, EmergencyType type, Position position, ZoneId zone) {
        this.id = id;
        this.type = type;
        this.position = position;
        this.zone = zone;
        this.requiredVehicles = new ArrayList<>();
        this.assignedVehicles = new ArrayList<>();
        this.completedVehicles = new ArrayList<>();
        this.agingTime = 0;
        this.agingSince = System.currentTimeMillis();
        this.status = EmergencyStatus.QUEUED;
    }

    public EmergencyId getId() {
        return id;
    }

    public EmergencyType getType() {
        return type;
    }

    public Position getPosition() {
        return position;
    }

    public ZoneId getZone() {
        return zone;
    }

    public Severity getSeverity() {
        return severity;
    }

    public Severity getEffectiveSeverity() {
        return severity.effectiveSeverity(getAgingTime());
    }

    public void setSeverity(Severity severity) {
        if (this.status == EmergencyStatus.CLOSED) {
            throw new IllegalStateException("Cannot modify a closed emergency: " + id);
        }
        this.severity = severity;
    }

    public List<VehicleRequirement> getRequiredVehicles() {
        return Collections.unmodifiableList(requiredVehicles);
    }

    public void setRequiredVehicles(List<VehicleRequirement> requiredVehicles) {
        if (this.status == EmergencyStatus.CLOSED) {
            throw new IllegalStateException("Cannot modify a closed emergency: " + id);
        }
        this.requiredVehicles = new ArrayList<>(requiredVehicles);
    }

    public List<VehicleAssignment> getAssignedVehicles() {
        return Collections.unmodifiableList(assignedVehicles);
    }

    public List<VehicleAssignment> getCompletedVehicles() {
        return Collections.unmodifiableList(completedVehicles);
    }

    public int getAssignedCount(VehicleCategory category) {
        return (int) assignedVehicles.stream().filter(assignment -> assignment.category() == category).count();
    }

    public boolean hasAssignedVehicle(VehicleId vehicleId) {
        return assignedVehicles.stream().anyMatch(assignment -> assignment.vehicleId().equals(vehicleId));
    }

    public long getAgingTime() {
        if (agingSince == null) {
            return agingTime;
        }
        return agingTime + Math.max(0L, System.currentTimeMillis() - agingSince);
    }

    public EmergencyStatus getStatus() {
        return status;
    }

    public void addAssignedVehicle(VehicleAssignment assignment) {
        if (this.status == EmergencyStatus.CLOSED) {
            throw new IllegalStateException("Cannot assign vehicle to a closed emergency: " + id);
        }
        assignedVehicles.add(assignment);
        updateStatus();
    }

    private void updateStatus() {
        int totalRequired = requiredVehicles.stream().mapToInt(VehicleRequirement::quantity).sum();
        int covered = assignedVehicles.size() + totalCompleted();
        EmergencyStatus newStatus;
        if (isFullyServed()) {
            newStatus = EmergencyStatus.CLOSED;
        } else if (covered == totalRequired) {
            newStatus = EmergencyStatus.ASSIGNED;
        } else if (assignedVehicles.isEmpty()) {
            newStatus = EmergencyStatus.QUEUED;
        } else {
            newStatus = EmergencyStatus.PARTIALLY_ASSIGNED;
        }
        updateAging(newStatus);
        this.status = newStatus;
    }

    private int totalCompleted() {
        return completedVehicles.size();
    }

    private boolean isFullyServed() {
        return !requiredVehicles.isEmpty() && requiredVehicles.stream().allMatch(requirement -> getCompletedCount(requirement.category()) >= requirement.quantity());
    }

    public int getCompletedCount(VehicleCategory category) {
        return (int) completedVehicles.stream().filter(assignment -> assignment.category() == category).count();
    }

    private void updateAging(EmergencyStatus newStatus) {
        boolean wasWaiting = isWaiting(this.status);
        boolean nowWaiting = isWaiting(newStatus);
        long now = System.currentTimeMillis();
        if (wasWaiting && !nowWaiting) {
            if (agingSince != null) {
                agingTime = agingTime + (now - agingSince);
            }
            agingSince = null;
        } else if (!wasWaiting && nowWaiting) {
            agingSince = now;
        }
    }

    private static boolean isWaiting(EmergencyStatus status) {
        return status == EmergencyStatus.QUEUED || status == EmergencyStatus.PARTIALLY_ASSIGNED;
    }

    public void removeAssignedVehicle(VehicleId vehicleId) {
        if (this.status == EmergencyStatus.CLOSED) {
            throw new IllegalStateException("Cannot modify a closed emergency: " + id);
        }
        assignedVehicles.removeIf(assignment -> assignment.vehicleId().equals(vehicleId));
        updateStatus();
    }

    public void markVehicleCompleted(VehicleId vehicleId) {
        if (this.status == EmergencyStatus.CLOSED) {
            throw new IllegalStateException("Cannot complete vehicle for a closed emergency: " + id);
        }
        Optional<VehicleAssignment> assignment = assignedVehicles.stream().filter(a -> a.vehicleId().equals(vehicleId)).findFirst();
        if (assignment.isPresent()) {
            assignedVehicles.remove(assignment.get());
            completedVehicles.add(assignment.get());
        }
        updateStatus();
    }

    public void updateRequest(Severity newSeverity, List<VehicleRequirement> newRequirements, Set<VehicleCategory> categoriesOnScene) {
        if (status == EmergencyStatus.CLOSED) {
            throw new IllegalStateException("Cannot modify a closed emergency: " + id);
        }
        if (everyRequiredCategoryHasVehicleOnScene(categoriesOnScene)) {
            return;
        }
        severity = averageSeverity(severity, newSeverity);
        requiredVehicles = mergeRequirements(newRequirements, categoriesOnScene);
        updateStatus();
    }

    private boolean everyRequiredCategoryHasVehicleOnScene(Set<VehicleCategory> categoriesOnScene) {
        return requiredVehicles.stream().allMatch(requirement -> categoriesOnScene.contains(requirement.category()));
    }

    private List<VehicleRequirement> mergeRequirements(List<VehicleRequirement> newRequirements, Set<VehicleCategory> categoriesOnScene) {
        Map<VehicleCategory, Integer> quantityByCategory = new LinkedHashMap<>();
        for (VehicleRequirement requirement : requiredVehicles) {
            quantityByCategory.merge(requirement.category(), requirement.quantity(), Math::max);
        }
        for (VehicleRequirement requirement : newRequirements) {
            boolean alreadyRequired = quantityByCategory.containsKey(requirement.category());
            if (canBeChangedByReport(requirement.category(), alreadyRequired, categoriesOnScene)) {
                quantityByCategory.merge(requirement.category(), requirement.quantity(), Math::max);
            }
        }
        List<VehicleRequirement> merged = new ArrayList<>();
        quantityByCategory.forEach((category, quantity) -> merged.add(new VehicleRequirement(category, quantity)));
        return merged;
    }

    private static boolean canBeChangedByReport(VehicleCategory category, boolean alreadyRequired, Set<VehicleCategory> categoriesOnScene) {
        return alreadyRequired ? !categoriesOnScene.contains(category) : categoriesOnScene.isEmpty();
    }

    private static Severity averageSeverity(Severity first, Severity second) {
        int averageWeight = (first.getWeight() + second.getWeight()) / 2;
        for (Severity severity : Severity.values()) {
            if (severity.getWeight() == averageWeight) {
                return severity;
            }
        }
        throw new IllegalStateException("No severity with weight " + averageWeight);
    }

    public static Emergency restore(EmergencyId id, EmergencyType type, Position position, ZoneId zone, Severity
                                            severity, List<VehicleRequirement> requiredVehicles, List<VehicleAssignment> assignedVehicles,
                                    long agingAtSave, long savedAtMillis, EmergencyStatus status, List<VehicleAssignment> completedVehicles) {
        Emergency emergency = new Emergency(id, type, position, zone);
        emergency.severity = severity;
        emergency.requiredVehicles = new ArrayList<>(requiredVehicles);
        emergency.assignedVehicles.addAll(assignedVehicles);
        emergency.completedVehicles.addAll(completedVehicles);
        emergency.status = status;
        long now = System.currentTimeMillis();
        if (isWaiting(status)) {
            emergency.agingTime = agingAtSave + (now - savedAtMillis);
            emergency.agingSince = now;
        } else {
            emergency.agingTime = agingAtSave;
            emergency.agingSince = null;
        }
        return emergency;
    }
}