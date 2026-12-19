package node.zone;

import domain.common.Position;
import domain.emergency.*;
import domain.utils.GeoUtils;
import domain.vehicle.Vehicle;
import domain.vehicle.VehicleCategory;
import domain.vehicle.VehicleId;
import domain.vehicle.VehicleStatus;
import domain.zone.Zone;
import domain.zone.ZoneId;
import node.persistence.*;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.*;
import java.util.function.Function;

public class ZoneState {

    private final Map<VehicleId, Vehicle> vehicles;
    private final Map<EmergencyId, Emergency> emergencies;
    private final Map<EmergencyId, Map<VehicleId, BorrowedVehicleInfo>> borrowedVehicles;
    private final Map<VehicleId, ActiveLoan> activeLoans;
    private final Map<RequirementKey, List<VehicleId>> vehiclesOnScene;
    private final Zone zone;
    private final SqliteDatabase database;
    private final LoanRepository loanRepository;
    private final VehicleRepository vehicleRepository;
    private final EmergencyRepository emergencyRepository;
    private static final Logger log = LoggerFactory.getLogger(ZoneState.class);

    public ZoneState(Zone zone, SqliteDatabase database, LoanRepository loanRepository, VehicleRepository vehicleRepository, EmergencyRepository emergencyRepository) {
        this.vehicles = new HashMap<>();
        this.emergencies = new HashMap<>();
        this.borrowedVehicles = new HashMap<>();
        this.activeLoans = new HashMap<>();
        this.vehiclesOnScene = new HashMap<>();
        this.zone = zone;
        this.database = database;
        this.loanRepository = loanRepository;
        this.vehicleRepository = vehicleRepository;
        this.emergencyRepository = emergencyRepository;
    }

    public ZoneId getZoneId() {
        return zone.getId();
    }

    public void addVehicle(Vehicle vehicle) {
        vehicles.put(vehicle.getId(), vehicle);
    }

    public Collection<Vehicle> getVehicles() {
        return Collections.unmodifiableCollection(vehicles.values());
    }

    public boolean hasVehicle(VehicleId id) {
        return vehicles.containsKey(id);
    }

    public void addBorrowedVehicle(VehicleId vehicleId, EmergencyId emergencyId, VehicleCategory category, ZoneId contractorZoneId) {
        borrowedVehicles.computeIfAbsent(emergencyId, k -> new HashMap<>()).put(vehicleId, BorrowedVehicleInfo.requested(category, contractorZoneId));
    }

    public void removeBorrowedVehicle(VehicleId vehicleId, EmergencyId emergencyId) {
        Map<VehicleId, BorrowedVehicleInfo> borrowed = borrowedVehicles.get(emergencyId);
        if (borrowed == null) {
            return;
        }
        borrowed.remove(vehicleId);
        if (borrowed.isEmpty()) {
            borrowedVehicles.remove(emergencyId);
        }
    }

    public Map<EmergencyId, Map<VehicleId, BorrowedVehicleInfo>> getBorrowedVehicles() {
        Map<EmergencyId, Map<VehicleId, BorrowedVehicleInfo>> vehiclesCopy = new HashMap<>();
        for (Map.Entry<EmergencyId, Map<VehicleId, BorrowedVehicleInfo>> entry : borrowedVehicles.entrySet()) {
            vehiclesCopy.put(entry.getKey(), new HashMap<>(entry.getValue()));
        }
        return vehiclesCopy;
    }

    public Optional<ZoneId> getBorrowedVehicleContractorZone(VehicleId vehicleId, EmergencyId emergencyId) {
        return Optional.ofNullable(borrowedInfo(vehicleId, emergencyId)).map(BorrowedVehicleInfo::contractorZoneId);
    }

    private BorrowedVehicleInfo borrowedInfo(VehicleId vehicleId, EmergencyId emergencyId) {
        Map<VehicleId, BorrowedVehicleInfo> borrowed = borrowedVehicles.get(emergencyId);
        return borrowed == null ? null : borrowed.get(vehicleId);
    }

    public void markConfirmationAcked(EmergencyId emergencyId, Collection<VehicleId> vehicleIds) {
        boolean isVehicleChanged = false;
        for (VehicleId vehicleId : vehicleIds) {
            if (updateBorrowed(emergencyId, vehicleId, BorrowedVehicleInfo::withConfirmationAcked)) {
                isVehicleChanged = true;
            }
        }
        if (isVehicleChanged) {
            saveEmergency(emergencies.get(emergencyId));
        }
    }

    private boolean updateBorrowed(EmergencyId emergencyId, VehicleId vehicleId, Function<BorrowedVehicleInfo, BorrowedVehicleInfo> update) {
        Map<VehicleId, BorrowedVehicleInfo> borrowed = borrowedVehicles.get(emergencyId);
        if (borrowed == null || !borrowed.containsKey(vehicleId)) {
            return false;
        }
        borrowed.put(vehicleId, update.apply(borrowed.get(vehicleId)));
        return true;
    }

    public void markDeadlineAcked(EmergencyId emergencyId, VehicleId vehicleId) {
        if (updateBorrowed(emergencyId, vehicleId, BorrowedVehicleInfo::withDeadlineAcked)) {
            saveEmergency(emergencies.get(emergencyId));
        }
    }

    public int withdrawUnconfirmedVehicles(EmergencyId emergencyId, ZoneId contractorZoneId, VehicleCategory category) {
        Map<VehicleId, BorrowedVehicleInfo> borrowed = borrowedVehicles.get(emergencyId);
        if (borrowed == null) {
            return 0;
        }
        List<VehicleId> toWithdraw = borrowed.entrySet().stream()
                .filter(entry -> entry.getValue().isUnconfirmedFrom(contractorZoneId, category))
                .map(Map.Entry::getKey)
                .toList();
        if (toWithdraw.isEmpty()) {
            return 0;
        }
        Emergency emergency = emergencies.get(emergencyId);
        for (VehicleId vehicleId : toWithdraw) {
            removeBorrowedVehicle(vehicleId, emergencyId);
            emergency.removeAssignedVehicle(vehicleId);
        }
        saveEmergency(emergency);
        return toWithdraw.size();
    }

    public void addEmergency(Emergency emergency) {
        emergencies.put(emergency.getId(), emergency);
        saveEmergency(emergency);
    }

    public void saveEmergency(Emergency emergency) {
        if (emergency != null) {
            database.inTransaction(conn -> writeEmergency(conn, emergency));
            removeIfClosed(emergency);
        }
    }

    private void writeEmergency(Connection conn, Emergency emergency) throws SQLException {
        if (emergency.getStatus() == EmergencyStatus.CLOSED) {
            emergencyRepository.delete(conn, emergency.getId());
        } else {
            emergencyRepository.save(conn, emergency, borrowedOf(emergency.getId()), arrivalsOf(emergency.getId()));
        }
    }

    private Map<VehicleId, BorrowedVehicleInfo> borrowedOf(EmergencyId emergencyId) {
        Map<VehicleId, BorrowedVehicleInfo> borrowed = borrowedVehicles.get(emergencyId);
        return borrowed == null ? new HashMap<>() : new HashMap<>(borrowed);
    }

    private Map<VehicleCategory, List<VehicleId>> arrivalsOf(EmergencyId emergencyId) {
        Map<VehicleCategory, List<VehicleId>> arrivals = new HashMap<>();
        for (Map.Entry<RequirementKey, List<VehicleId>> entry : vehiclesOnScene.entrySet()) {
            if (entry.getKey().emergencyId().equals(emergencyId)) {
                arrivals.put(entry.getKey().category(), new ArrayList<>(entry.getValue()));
            }
        }
        return arrivals;
    }

    private void removeIfClosed(Emergency emergency) {
        if (emergency.getStatus() == EmergencyStatus.CLOSED) {
            EmergencyId emergencyId = emergency.getId();
            log.info("Emergency {} closed", emergencyId.value());
            emergencies.remove(emergencyId);
            borrowedVehicles.remove(emergencyId);
            vehiclesOnScene.keySet().removeIf(key -> key.emergencyId().equals(emergencyId));
        }
    }

    public void restoreEmergencies() {
        for (EmergencySnapshot snapshot : emergencyRepository.loadAll()) {
            Emergency emergency = snapshot.emergency();
            emergencies.put(emergency.getId(), emergency);
            if (!snapshot.borrowedVehicles().isEmpty()) {
                borrowedVehicles.put(emergency.getId(), new HashMap<>(snapshot.borrowedVehicles()));
            }
            for (Map.Entry<VehicleCategory, List<VehicleId>> arrival : snapshot.arrivals().entrySet()) {
                vehiclesOnScene.put(new RequirementKey(emergency.getId(), arrival.getKey()), new ArrayList<>(arrival.getValue()));
            }
        }
    }

    public List<Vehicle> getAvailableVehicles(VehicleCategory category) {
        List<Vehicle> available = new ArrayList<>();
        for (Vehicle vehicle : vehicles.values()) {
            if (vehicle.getCategory() == category && vehicle.getStatus() == VehicleStatus.AVAILABLE) {
                available.add(vehicle);
            }
        }
        return available;
    }

    public Collection<Emergency> getOpenEmergencies() {
        List<Emergency> open = new ArrayList<>();
        for (Emergency emergency : emergencies.values()) {
            if (emergency.getStatus() != EmergencyStatus.CLOSED) {
                open.add(emergency);
            }
        }
        return Collections.unmodifiableList(open);
    }

    public int missingCount(Emergency emergency, VehicleCategory category) {
        return requiredQuantityFor(emergency, category) - emergency.getAssignedCount(category) - emergency.getCompletedCount(category);
    }

    private int requiredQuantityFor(Emergency emergency, VehicleCategory category) {
        for (VehicleRequirement requirement : emergency.getRequiredVehicles()) {
            if (requirement.category() == category) {
                return requirement.quantity();
            }
        }
        return 0;
    }

    public Vehicle getVehicle(VehicleId id) {
        Vehicle vehicle = vehicles.get(id);
        if (vehicle == null) {
            throw new IllegalArgumentException("Vehicle not found in this zone: " + id);
        }
        return vehicle;
    }

    public void saveVehicleAndEmergencies(VehicleId vehicleId, VehicleStatus status, Position position, Position destination, ActiveLoan loan, Long onSceneStartedAtMillis, Long onSceneDeadlineMillis, Emergency... changedEmergencies) {
        database.inTransaction(conn -> {
            vehicleRepository.save(conn, vehicleId, status, position, destination, loan, onSceneStartedAtMillis, onSceneDeadlineMillis);
            for (Emergency emergency : changedEmergencies) {
                writeEmergency(conn, emergency);
            }
        });
        for (Emergency emergency : changedEmergencies) {
            removeIfClosed(emergency);
        }
    }

    public Optional<Emergency> findAssignedEmergency(VehicleId vehicleId) {
        for (Emergency emergency : emergencies.values()) {
            if (emergency.hasAssignedVehicle(vehicleId)) {
                return Optional.of(emergency);
            }
        }
        return Optional.empty();
    }

    public Optional<Emergency> getEmergency(EmergencyId id) {
        return Optional.ofNullable(emergencies.get(id));
    }

    public Optional<Emergency> findOpenEmergencyNear(EmergencyType type, Position position) {
        return getOpenEmergencies().stream()
                .filter(emergency -> emergency.getType() == type && GeoUtils.haversine(emergency.getPosition(), position) <= duplicateDistanceKm(type))
                .min(Comparator.comparingDouble(emergency -> GeoUtils.haversine(emergency.getPosition(), position)));
    }

    private static double duplicateDistanceKm(EmergencyType type) {
        return switch (type) {
            case FIRE, POWER_GRID_FAILURE -> 0.5;
            case ROAD_ACCIDENT, ROAD_OBSTRUCTION -> 0.2;
            case CARDIAC_ARREST, INJURY, ASSAULT -> 0.1;
        };
    }

    public void addActiveLoan(VehicleId vehicleId, EmergencyId emergencyId, ZoneId requesterZoneId, VehicleCategory category) {
        activeLoans.put(vehicleId, new ActiveLoan(emergencyId, requesterZoneId, category));
    }

    public void closeActiveLoan(VehicleId vehicleId) {
        activeLoans.remove(vehicleId);
    }

    public void savePendingLoan(VehicleId vehicleId) {
        ActiveLoan loan = activeLoans.get(vehicleId);
        if (loan == null) {
            throw new IllegalStateException("No active loan found to persist for vehicle: " + vehicleId.value());
        }
        loanRepository.save(vehicleId, loan.emergencyId(), loan.requesterZoneId(), loan.category());
    }

    public void deletePendingLoan(VehicleId vehicleId, EmergencyId emergencyId) {
        loanRepository.delete(vehicleId, emergencyId);
    }

    public List<PendingLoan> loadPendingLoans() {
        return loanRepository.loadAll();
    }

    public Optional<ActiveLoan> getActiveLoan(VehicleId vehicleId) {
        return Optional.ofNullable(activeLoans.get(vehicleId));
    }

    public boolean hasActiveLoan(VehicleId vehicleId) {
        return activeLoans.containsKey(vehicleId);
    }

    public ArrivalOutcome admitArrival(Emergency emergency, VehicleId vehicleId, VehicleCategory category, ZoneId contractorZoneId) {
        BorrowedVehicleInfo info = borrowedInfo(vehicleId, emergency.getId());
        if (info != null) {
            if (info.deadlineMillis() != null) {
                return ArrivalOutcome.ALREADY_REGISTERED;
            }
            updateBorrowed(emergency.getId(), vehicleId, BorrowedVehicleInfo::withConfirmationAcked);
            return ArrivalOutcome.ADMITTED;
        }
        if (missingCount(emergency, category) > 0) {
            addBorrowedVehicle(vehicleId, emergency.getId(), category, contractorZoneId);
            updateBorrowed(emergency.getId(), vehicleId, BorrowedVehicleInfo::withConfirmationAcked);
            emergency.addAssignedVehicle(new VehicleAssignment(vehicleId, category));
            return ArrivalOutcome.ADMITTED;
        }
        return ArrivalOutcome.REJECTED;
    }

    public List<VehicleId> registerArrivalOnScene(EmergencyId emergencyId, VehicleCategory category, VehicleId vehicleId) {
        List<VehicleId> arrived = vehiclesOnScene.computeIfAbsent(new RequirementKey(emergencyId, category), k -> new ArrayList<>());
        if (!arrived.contains(vehicleId)) {
            arrived.add(vehicleId);
            saveEmergency(emergencies.get(emergencyId));
        }
        return arrived;
    }

    public boolean isOnSceneGroupComplete(Emergency emergency, VehicleCategory category, List<VehicleId> arrived) {
        return arrived.size() == requiredQuantityFor(emergency, category);
    }

    public void saveOnSceneGroupCompletion(Emergency emergency, VehicleCategory category, List<VehicleId> arrived, long deadlineMillis, Function<VehicleId, Long> onSceneStartedAtOf) {
        for (VehicleId vehicleId : arrived) {
            if (!vehicles.containsKey(vehicleId)) {
                updateBorrowed(emergency.getId(), vehicleId, info -> info.withDeadline(deadlineMillis));
            }
        }
        vehiclesOnScene.remove(new RequirementKey(emergency.getId(), category));
        database.inTransaction(conn -> {
            for (VehicleId vehicleId : arrived) {
                Vehicle vehicle = vehicles.get(vehicleId);
                if (vehicle != null) {
                    vehicleRepository.save(conn, vehicleId, VehicleStatus.ON_SCENE, vehicle.getPosition(), null, null, onSceneStartedAtOf.apply(vehicleId), deadlineMillis);
                }
            }
            writeEmergency(conn, emergency);
        });
    }

    public Set<VehicleCategory> categoriesOnScene(Emergency emergency) {
        Set<VehicleCategory> categories = new HashSet<>();
        for (VehicleRequirement requirement : emergency.getRequiredVehicles()) {
            if (hasVehicleOnScene(emergency, requirement.category())) {
                categories.add(requirement.category());
            }
        }
        return categories;
    }

    private boolean hasVehicleOnScene(Emergency emergency, VehicleCategory category) {
        if (emergency.getCompletedCount(category) > 0) {
            return true;
        }
        List<VehicleId> arrivedInOpenGroup = vehiclesOnScene.getOrDefault(new RequirementKey(emergency.getId(), category), List.of());
        return emergency.getAssignedVehicles().stream()
                .filter(assignment -> assignment.category() == category)
                .anyMatch(assignment -> hasArrived(emergency, assignment.vehicleId(), arrivedInOpenGroup));
    }

    private boolean hasArrived(Emergency emergency, VehicleId vehicleId, List<VehicleId> arrivedInOpenGroup) {
        if (arrivedInOpenGroup.contains(vehicleId)) {
            return true;
        }
        if (hasVehicle(vehicleId)) {
            return vehicles.get(vehicleId).getStatus() == VehicleStatus.ON_SCENE;
        } else {
            BorrowedVehicleInfo info = borrowedInfo(vehicleId, emergency.getId());
            return info != null && info.deadlineMillis() != null;
        }
    }
}