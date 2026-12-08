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
    private final List<VehicleAssignment> completedVehicles; // veicoli che hanno completato l'intervento sull'emergenza, per categoria
    private long agingTime; // aging accumulato fino all'ultimo cambio di stato
    private Long agingSince; // istante (in ms) in cui è iniziato l'accumulo dell'aging (può essere null)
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
        this.agingSince = System.currentTimeMillis(); // appena creata l'emergenza è in attesa di veicoli, quindi l'aging parte subito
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

    // gravità effettiva dell'emergenza: quella dichiarata dal triage, aumentata in base all'aging accumulato
    public Severity getEffectiveSeverity() {
        return severity.effectiveSeverity(getAgingTime());
    }

    public void setSeverity(Severity severity) {
        if (this.status == EmergencyStatus.CLOSED) {
            throw new IllegalStateException("Cannot modify a closed emergency: " + id);
        }
        this.severity = severity;
    }

    // restituisce una lista di sola lettura dei veicoli richiesti
    // questo perche ogni modifica richiede "updateStatus", e potrebbe essere dimenticato quando la lista viene direttamente utilizzata per scrittura
    public List<VehicleRequirement> getRequiredVehicles() {
        return Collections.unmodifiableList(requiredVehicles);
    }

    public void setRequiredVehicles(List<VehicleRequirement> requiredVehicles) {
        if (this.status == EmergencyStatus.CLOSED) {
            throw new IllegalStateException("Cannot modify a closed emergency: " + id);
        }
        this.requiredVehicles = new ArrayList<>(requiredVehicles);
    }

    // restituisce una lista di sola lettura dei veicoli assegnati
    public List<VehicleAssignment> getAssignedVehicles() {
        return Collections.unmodifiableList(assignedVehicles);
    }

    // restituisce una lista di sola lettura dei veicoli che hanno completato l'intervento
    public List<VehicleAssignment> getCompletedVehicles() {
        return Collections.unmodifiableList(completedVehicles);
    }

    // restituisce il numero di veicoli di una categoria attualmente assegnati all'emergenza
    public int getAssignedCount(VehicleCategory category) {
        return (int) assignedVehicles.stream().filter(assignment -> assignment.category() == category).count();
    }

    // restituisce vero se il veicolo è attualmente assegnato all'emergenza
    public boolean hasAssignedVehicle(VehicleId vehicleId) {
        return assignedVehicles.stream().anyMatch(assignment -> assignment.vehicleId().equals(vehicleId));
    }

    // restituisce il tempo totale di aging accumulato (calcolato sulle fasi in cui non era coperta dai veicoli)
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

    // aggiorna lo stato dell'emergenza
    private void updateStatus() {
        int totalRequired = requiredVehicles.stream().mapToInt(VehicleRequirement::quantity).sum();
        int covered = assignedVehicles.size() + totalCompleted(); // slot coperti: veicoli ancora assegnati più quelli che hanno già completato l'intervento
        EmergencyStatus newStatus;
        if (isFullyServed()) { // se tutti i veicoli richiesti hanno completato l'intervento
            newStatus = EmergencyStatus.CLOSED;
        } else if (covered == totalRequired) { // se tutti gli slot sono stati coperti
            newStatus = EmergencyStatus.ASSIGNED;
        } else if (assignedVehicles.isEmpty()) { // se non sono stati assegnati veicoli all'emergenza
            newStatus = EmergencyStatus.QUEUED;
        } else {
            newStatus = EmergencyStatus.PARTIALLY_ASSIGNED;
        }
        updateAging(newStatus); // va chiamato prima di assegnare il nuovo stato: confronta il vecchio stato con il nuovo
        this.status = newStatus;
    }

    // conta i veicoli che hanno completato l'intervento, di tutte le categorie
    private int totalCompleted() {
        return completedVehicles.size();
    }

    // verifica se i veicoli di tutte le categorie richieste hanno completato l'intervento sull'emergenza
    private boolean isFullyServed() {
        return !requiredVehicles.isEmpty() && requiredVehicles.stream().allMatch(requirement -> getCompletedCount(requirement.category()) >= requirement.quantity());
    }

    // restituisce il numero di veicoli di una categoria che hanno già completato l'intervento sull'emergenza
    public int getCompletedCount(VehicleCategory category) {
        return (int) completedVehicles.stream().filter(assignment -> assignment.category() == category).count();
    }

    // aggiorna l'aging
    private void updateAging(EmergencyStatus newStatus) {
        boolean wasWaiting = isWaiting(this.status);
        boolean nowWaiting = isWaiting(newStatus);
        long now = System.currentTimeMillis();
        if (wasWaiting && !nowWaiting) { // l'emergenza smette di aspettare: salva l'aging accumulato fin qui
            if (agingSince != null) {
                agingTime = agingTime + (now - agingSince);
            }
            agingSince = null;
        } else if (!wasWaiting && nowWaiting) { // veicolo dirottato: l'emergenza torna ad aspettare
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

    // sposta il veicolo tra i completati e aggiorna l'emergenza
    public void markVehicleCompleted(VehicleId vehicleId) {
        if (this.status == EmergencyStatus.CLOSED) {
            throw new IllegalStateException("Cannot complete vehicle for a closed emergency: " + id);
        }
        Optional<VehicleAssignment> assignment = assignedVehicles.stream().filter(a -> a.vehicleId().equals(vehicleId)).findFirst();
        if (assignment.isPresent()) { // se il veicolo non è assegnato (ad esempio è già stato completato) la richiesta viene ignorata
            assignedVehicles.remove(assignment.get());
            completedVehicles.add(assignment.get());
        }
        updateStatus();
    }

    // gestisce una successiva richiesta della stessa emergenza: le categorie con un veicolo già sul posto non cambiano più (la valutazione passa a chi è sul posto)
    public void updateRequest(Severity newSeverity, List<VehicleRequirement> newRequirements, Set<VehicleCategory> categoriesOnScene) {
        if (status == EmergencyStatus.CLOSED) {
            throw new IllegalStateException("Cannot modify a closed emergency: " + id);
        }
        if (everyRequiredCategoryHasVehicleOnScene(categoriesOnScene)) {
            return; // la segnalazione non ha effetto
        }
        severity = averageSeverity(severity, newSeverity);
        requiredVehicles = mergeRequirements(newRequirements, categoriesOnScene);
        updateStatus(); // la nuova richiesta può rendere l'emergenza di nuovo "in attesa"
    }

    private boolean everyRequiredCategoryHasVehicleOnScene(Set<VehicleCategory> categoriesOnScene) {
        return requiredVehicles.stream().allMatch(requirement -> categoriesOnScene.contains(requirement.category()));
    }

    // unisce i veicoli già richiesti con quelli della nuova segnalazione (massimo per categoria), rispettando le categorie già sul posto
    private List<VehicleRequirement> mergeRequirements(List<VehicleRequirement> newRequirements, Set<VehicleCategory> categoriesOnScene) {
        Map<VehicleCategory, Integer> quantityByCategory = new LinkedHashMap<>();
        for (VehicleRequirement requirement : requiredVehicles) {
            quantityByCategory.merge(requirement.category(), requirement.quantity(), Math::max);
        }
        for (VehicleRequirement requirement : newRequirements) {
            boolean alreadyRequired = quantityByCategory.containsKey(requirement.category());
            if (canBeChangedByReport(requirement.category(), alreadyRequired, categoriesOnScene)) {
                quantityByCategory.merge(requirement.category(), requirement.quantity(), Math::max); // aggiunge la categoria se manca, altrimenti tiene il massimo (il numero non si abbassa mai)
            }
        }
        List<VehicleRequirement> merged = new ArrayList<>();
        quantityByCategory.forEach((category, quantity) -> merged.add(new VehicleRequirement(category, quantity)));
        return merged;
    }

    // una categoria già richiesta si alza solo se nessun suo veicolo è sul posto; una categoria nuova si aggiunge solo se non c'è ancora nessun veicolo sul posto
    private static boolean canBeChangedByReport(VehicleCategory category, boolean alreadyRequired, Set<VehicleCategory> categoriesOnScene) {
        return alreadyRequired ? !categoriesOnScene.contains(category) : categoriesOnScene.isEmpty();
    }

    // calcola la media, arrotondata per difetto, tra le due gravità dell'emergenza
    private static Severity averageSeverity(Severity first, Severity second) {
        int averageWeight = (first.getWeight() + second.getWeight()) / 2;
        for (Severity severity : Severity.values()) {
            if (severity.getWeight() == averageWeight) {
                return severity;
            }
        }
        throw new IllegalStateException("No severity with weight " + averageWeight);
    }

    // ricostruisce un'emergenza salvata nel db prima del crash, con lo stato e l'aging che aveva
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
        if (isWaiting(status)) { // l'emergenza stava aspettando: il tempo trascorso dal salvataggio (anche durante il crash) conta come aging
            emergency.agingTime = agingAtSave + (now - savedAtMillis); // aggiorna l'aging: aging = aging gia accumulato preso dal db + tempo trascorso dal salvataggio dell'aging precedente
            emergency.agingSince = now;
        } else { // l'emergenza non stava aspettando: l'aging resta fermo
            emergency.agingTime = agingAtSave;
            emergency.agingSince = null;
        }
        return emergency;
    }
}