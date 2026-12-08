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

// stato della zona
public class ZoneState {

    private final Map<VehicleId, Vehicle> vehicles;
    private final Map<EmergencyId, Emergency> emergencies;
    private final Map<EmergencyId, Map<VehicleId, BorrowedVehicleInfo>> borrowedVehicles; // veicoli ricevuti in prestito, raggruppati per emergenza
    private final Map<VehicleId, ActiveLoan> activeLoans;
    private final Map<RequirementKey, List<VehicleId>> vehiclesOnScene; // veicoli della categoria già arrivati sull'emergenza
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

    // vista di sola lettura, per evitare che i veicoli possano essere rimossi o aggiunti dalla zona dall'esterno
    public Collection<Vehicle> getVehicles() {
        return Collections.unmodifiableCollection(vehicles.values());
    }

    // vero se il veicolo è fisicamente posseduto da questa zona (locale, anche se magari prestato ad altri)
    public boolean hasVehicle(VehicleId id) {
        return vehicles.containsKey(id);
    }

    // registra un veicolo preso in prestito da un'altra zona
    public void addBorrowedVehicle(VehicleId vehicleId, EmergencyId emergencyId, VehicleCategory category, ZoneId contractorZoneId) {
        borrowedVehicles.computeIfAbsent(emergencyId, k -> new HashMap<>()).put(vehicleId, BorrowedVehicleInfo.requested(category, contractorZoneId));
    }

    // rimuove un veicolo preso in prestito da un'altra zona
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

    // restituisce una copia dei veicoli presi in prestito (è necessaria una copia e non una vista immutabile perchè potrebbero sollevarsi eccezioni nel ciclo for di resendUnconfirmedResolutions se l'emergenze viene rimossa)
    public Map<EmergencyId, Map<VehicleId, BorrowedVehicleInfo>> getBorrowedVehicles() {
        Map<EmergencyId, Map<VehicleId, BorrowedVehicleInfo>> vehiclesCopy = new HashMap<>();
        for (Map.Entry<EmergencyId, Map<VehicleId, BorrowedVehicleInfo>> entry : borrowedVehicles.entrySet()) {
            vehiclesCopy.put(entry.getKey(), new HashMap<>(entry.getValue()));
        }
        return vehiclesCopy;
    }

    // restituisce la zona del contractor che ha prestato il veicolo
    public Optional<ZoneId> getBorrowedVehicleContractorZone(VehicleId vehicleId, EmergencyId emergencyId) {
        return Optional.ofNullable(borrowedInfo(vehicleId, emergencyId)).map(BorrowedVehicleInfo::contractorZoneId);
    }

    // recupera le informazioni di un veicolo preso in prestito, oppure null se il veicolo non è un prestito per quell'emergenza
    private BorrowedVehicleInfo borrowedInfo(VehicleId vehicleId, EmergencyId emergencyId) {
        Map<VehicleId, BorrowedVehicleInfo> borrowed = borrowedVehicles.get(emergencyId);
        return borrowed == null ? null : borrowed.get(vehicleId);
    }

    // il contractor ha confermato di aver attivato i veicoli: l'initiator salva l'ack nel db in modo da non rinviare la conferma in caso di crash
    public void markConfirmationAcked(EmergencyId emergencyId, Collection<VehicleId> vehicleIds) {
        boolean isVehicleChanged = false;
        for (VehicleId vehicleId : vehicleIds) { // per ogni veicolo confermato
            if (updateBorrowed(emergencyId, vehicleId, BorrowedVehicleInfo::withConfirmationAcked)) { // aggiorna l'informazione del veicolo con l'ack della conferma del veicolo
                isVehicleChanged = true;
            }
        }
        if (isVehicleChanged) {
            saveEmergency(emergencies.get(emergencyId));
        }
    }

    // aggiorna (in memoria) il record di un veicolo preso in prestito
    private boolean updateBorrowed(EmergencyId emergencyId, VehicleId vehicleId, Function<BorrowedVehicleInfo, BorrowedVehicleInfo> update) { // Function è usato per ricevere un metodo come parametro
        Map<VehicleId, BorrowedVehicleInfo> borrowed = borrowedVehicles.get(emergencyId); // lista di veicoli presi in prestito per un'emergenza
        if (borrowed == null || !borrowed.containsKey(vehicleId)) { // se non ci sono veicoli presi in prestito per quell'emergenza oppure non esiste uno specifico veicoli tra quelli presi in prestito
            return false;
        }
        // altrimenti
        borrowed.put(vehicleId, update.apply(borrowed.get(vehicleId))); // aggiorna l'informazione BorrowedVehicleInfo per il veicolo
        return true;
    }

    // il contractor ha confermato di aver ricevuto la scadenza dell'intervento del veicolo: l'initiator salva l'ack nel db in modo da non rinviare la scadenza in caso di crash
    public void markDeadlineAcked(EmergencyId emergencyId, VehicleId vehicleId) {
        if (updateBorrowed(emergencyId, vehicleId, BorrowedVehicleInfo::withDeadlineAcked)) {  // aggiorna l'informazione del veicolo con l'ack della deadline dell'intervento sull'emergenza
            saveEmergency(emergencies.get(emergencyId));
        }
    }

    // il contractor non ha confermato di aver attivato i veicoli: l'initiator li ritira (li toglie dai veicoli presi in prestito e dai veicoli assegnati all'emergenza) e gli slot dell'emergenza tornano scoperti
    public int withdrawUnconfirmedVehicles(EmergencyId emergencyId, ZoneId contractorZoneId, VehicleCategory category) {
        Map<VehicleId, BorrowedVehicleInfo> borrowed = borrowedVehicles.get(emergencyId); // lista di veicoli presi in prestito per un'emergenza
        if (borrowed == null) { // se l'emergenza non ha veicoli presi in prestito
            return 0;
        }
        List<VehicleId> toWithdraw = borrowed.entrySet().stream() // lista di veicoli da ritirare
                .filter(entry -> entry.getValue().contractorZoneId().equals(contractorZoneId) && entry.getValue().category() == category && !entry.getValue().confirmationAcked())
                .map(Map.Entry::getKey)
                .toList(); // copia: sotto si modifica la mappa originale
        if (toWithdraw.isEmpty()) { // se la lista è vuota
            return 0;
        }
        Emergency emergency = emergencies.get(emergencyId);
        for (VehicleId vehicleId : toWithdraw) {
            removeBorrowedVehicle(vehicleId, emergencyId); // rimuove il veicolo da quelli presi in prestito
            emergency.removeAssignedVehicle(vehicleId); // rimuove il veicolo da quelli assegnati all'emergenza
        }
        saveEmergency(emergency); // salva il nuovo stato dell'emergenza
        return toWithdraw.size(); // restituisce il numero di veicoli ritirati
    }

    // registra un'emergenza aperta
    public void addEmergency(Emergency emergency) {
        emergencies.put(emergency.getId(), emergency);
        saveEmergency(emergency); // salva l'emergenza nel db, così da ripristinarla in caso di crash
    }

    // salva lo stato di un'emergenza nel db
    public void saveEmergency(Emergency emergency) {
        if (emergency != null) {
            database.inTransaction(conn -> writeEmergency(conn, emergency));
            removeIfClosed(emergency); // solo dopo il commit: se la transazione fallisce, la memoria non viene toccata
        }
    }

    // aggiorna l'emergenza nel db
    private void writeEmergency(Connection conn, Emergency emergency) throws SQLException {
        if (emergency.getStatus() == EmergencyStatus.CLOSED) {
            emergencyRepository.delete(conn, emergency.getId());
        } else {
            emergencyRepository.save(conn, emergency, borrowedOf(emergency.getId()), arrivalsOf(emergency.getId()));
        }
    }

    // recupera i veicoli presi in prestito
    private Map<VehicleId, BorrowedVehicleInfo> borrowedOf(EmergencyId emergencyId) {
        Map<VehicleId, BorrowedVehicleInfo> borrowed = borrowedVehicles.get(emergencyId); // genera un riferimento ai valori della mappa originale (modificando borrowed si modificano i valori originali)
        return borrowed == null ? new HashMap<>() : new HashMap<>(borrowed); // restituisce una copia dei valori di borrowedVehicles
    }

    // recupera i veicoli già arrivati sull'emergenza, per categoria
    private Map<VehicleCategory, List<VehicleId>> arrivalsOf(EmergencyId emergencyId) {
        Map<VehicleCategory, List<VehicleId>> arrivals = new HashMap<>();
        for (Map.Entry<RequirementKey, List<VehicleId>> entry : vehiclesOnScene.entrySet()) {
            if (entry.getKey().emergencyId().equals(emergencyId)) {
                arrivals.put(entry.getKey().category(), new ArrayList<>(entry.getValue()));
            }
        }
        return arrivals;
    }

    // elimina (dalla ram) un'emergenza chiusa, con i suoi veicoli presi in prestito e veicoli arrivati
    private void removeIfClosed(Emergency emergency) {
        if (emergency.getStatus() == EmergencyStatus.CLOSED) {
            EmergencyId emergencyId = emergency.getId();
            log.info("Emergency {} closed", emergencyId.value());
            emergencies.remove(emergencyId);
            borrowedVehicles.remove(emergencyId);
            vehiclesOnScene.keySet().removeIf(key -> key.emergencyId().equals(emergencyId));
        }
    }

    // al riavvio del nodo, ricarica dal db le info delle emergenze aperte
    public void restoreEmergencies() {
        for (EmergencySnapshot snapshot : emergencyRepository.loadAll()) {
            Emergency emergency = snapshot.emergency();
            emergencies.put(emergency.getId(), emergency); // registra l'emergenza
            if (!snapshot.borrowedVehicles().isEmpty()) { // se esistono veicoli presi in prestito per l'emergenza
                borrowedVehicles.put(emergency.getId(), new HashMap<>(snapshot.borrowedVehicles()));
            }
            for (Map.Entry<VehicleCategory, List<VehicleId>> arrival : snapshot.arrivals().entrySet()) {
                vehiclesOnScene.put(new RequirementKey(emergency.getId(), arrival.getKey()), new ArrayList<>(arrival.getValue())); // registra i veicoli arrivati sull'emergenza
            }
        }
    }

    // recupera i veicoli liberi di una specifica categoria
    public List<Vehicle> getAvailableVehicles(VehicleCategory category) {
        List<Vehicle> available = new ArrayList<>();
        for (Vehicle vehicle : vehicles.values()) {
            if (vehicle.getCategory() == category && vehicle.getStatus() == VehicleStatus.AVAILABLE) {
                available.add(vehicle);
            }
        }
        return available;
    }

    // recupera le emergenze ancora aperte
    public Collection<Emergency> getOpenEmergencies() {
        List<Emergency> open = new ArrayList<>();
        for (Emergency emergency : emergencies.values()) {
            if (emergency.getStatus() != EmergencyStatus.CLOSED) {
                open.add(emergency);
            }
        }
        return Collections.unmodifiableList(open);
    }

    // calcola quanti veicoli di una categoria mancano ancora all'emergenza
    public int missingCount(Emergency emergency, VehicleCategory category) {
        return requiredQuantityFor(emergency, category) - emergency.getAssignedCount(category) - emergency.getCompletedCount(category);
    }

    // calcola quanti veicoli della categoria sono ancora necessari per l'emergenza
    private int requiredQuantityFor(Emergency emergency, VehicleCategory category) {
        for (VehicleRequirement requirement : emergency.getRequiredVehicles()) { // scorre i veicoli richiesti
            if (requirement.category() == category) { // se la categoria coincide con quella richiesta
                return requirement.quantity(); // restituisce la quantità
            }
        }
        return 0; // altrimenti ritorna 0
    }

    public Vehicle getVehicle(VehicleId id) {
        Vehicle vehicle = vehicles.get(id);
        if (vehicle == null) {
            throw new IllegalArgumentException("Vehicle not found in this zone: " + id);
        }
        return vehicle;
    }

    // salva il checkpoint di un veicolo e lo stato delle emergenze coinvolte quando un veicolo locale cambia assegnazione (necessario per evitare info incoerenti tra veicoli ed emergenze in caso di crash)
    public void saveVehicleAndEmergencies(VehicleId vehicleId, VehicleStatus status, Position position, Position destination, ActiveLoan loan, Long onSceneStartedAtMillis, Long onSceneDeadlineMillis, Emergency... changedEmergencies) {
        database.inTransaction(conn -> {
            vehicleRepository.save(conn, vehicleId, status, position, destination, loan, onSceneStartedAtMillis, onSceneDeadlineMillis);
            for (Emergency emergency : changedEmergencies) {
                writeEmergency(conn, emergency);
            }
        });
        for (Emergency emergency : changedEmergencies) { // elimina le emergenze chiuse
            removeIfClosed(emergency);
        }
    }

    // trova l'emergenza attuale del veicolo
    public Optional<Emergency> findAssignedEmergency(VehicleId vehicleId) {
        for (Emergency emergency : emergencies.values()) { // scorre tutte le emergenze
            if (emergency.hasAssignedVehicle(vehicleId)) { // se il veicolo è assegnato all'emergenza, restituisce l'emergenza
                return Optional.of(emergency);
            }
        }
        return Optional.empty();
    }

    // recupera un'emergenza
    public Optional<Emergency> getEmergency(EmergencyId id) {
        return Optional.ofNullable(emergencies.get(id));
    }

    // cerca un'emergenza già aperta della stessa categoria entro la distanza indicata dalla posizione
    public Optional<Emergency> findOpenEmergencyNear(EmergencyType type, Position position) {
        return getOpenEmergencies().stream()
                .filter(emergency -> emergency.getType() == type && GeoUtils.haversine(emergency.getPosition(), position) <= duplicateDistanceKm(type))
                .min(Comparator.comparingDouble(emergency -> GeoUtils.haversine(emergency.getPosition(), position))); // restituisce l'emergenza piu vicina (se ne esiste più di una)
    }

    // distanza massima (in km) entro cui due segnalazioni dello stesso tipo sono considerate la stessa emergenza
    private static double duplicateDistanceKm(EmergencyType type) {
        return switch (type) {
            case FIRE, POWER_GRID_FAILURE -> 0.5;
            case ROAD_ACCIDENT, ROAD_OBSTRUCTION -> 0.2;
            case CARDIAC_ARREST, INJURY, ASSAULT -> 0.1;
        };
    }

    // prestiti attivi

    // salva un prestito quando il veicolo parte verso l'emergenza, così da escludere il veicolo del prestito dalla fase 2
    public void addActiveLoan(VehicleId vehicleId, EmergencyId emergencyId, ZoneId requesterZoneId, VehicleCategory category) {
        activeLoans.put(vehicleId, new ActiveLoan(emergencyId, requesterZoneId, category));
    }

    // chiude il prestito in corso per consentire al veicolo di essere riassegnato dalla propria zona una volta che ha concluso l'intervento
    public void closeActiveLoan(VehicleId vehicleId) {
        activeLoans.remove(vehicleId);
    }

    // salva nel db un prestito quando il veicolo ritorna dall'emergenza, così da poter notificare l'initiator che l'emergenza è stata completata
    public void savePendingLoan(VehicleId vehicleId) {
        ActiveLoan loan = activeLoans.get(vehicleId);
        if (loan == null) {
            throw new IllegalStateException("No active loan found to persist for vehicle: " + vehicleId.value());
        }
        loanRepository.save(vehicleId, loan.emergencyId(), loan.requesterZoneId(), loan.category()); // salva nel db (non può essere fatto insieme ad addActiveLoan perchè viene utilizzato per inviare le notifiche di completamento all'initiator. Se venisse fatto in addActiveLoan, allora le notifiche arriverebbero anche quando il veicolo è ancora EN_ROUTE)
    }

    // rimuove dal db un prestito lasciato in sospeso dopo l'intervento del veicolo sull'emergenza, una volta ricevuto l'ack dell'initiator
    public void deletePendingLoan(VehicleId vehicleId, EmergencyId emergencyId) {
        loanRepository.delete(vehicleId, emergencyId);
    }

    // recupera i prestiti ancora in sospeso
    public List<PendingLoan> loadPendingLoans() {
        return loanRepository.loadAll();
    }

    public Optional<ActiveLoan> getActiveLoan(VehicleId vehicleId) {
        return Optional.ofNullable(activeLoans.get(vehicleId));
    }

    public boolean hasActiveLoan(VehicleId vehicleId) {
        return activeLoans.containsKey(vehicleId);
    }

    // barriera per l'intervento dei veicoli sull'emergenza

    // decide se l'initiator accetta l'arrivo sulla scena di un veicolo prestato
    public ArrivalOutcome admitArrival(Emergency emergency, VehicleId vehicleId, VehicleCategory category, ZoneId contractorZoneId) {
        BorrowedVehicleInfo info = borrowedInfo(vehicleId, emergency.getId());
        if (info != null) { // se il veicolo è tra i prestati dell'emergenza
            if (info.deadlineMillis() != null) { // se la scadenza era già stata fissata (possibile quando l'invio della deadline verso il contractor si perde, e il contractor notifica di nuovo l'arrivo)
                return ArrivalOutcome.ALREADY_REGISTERED;
            }
            // altrimenti
            updateBorrowed(emergency.getId(), vehicleId, BorrowedVehicleInfo::withConfirmationAcked); // aggiorna l'informazione del veicolo con l'ack della conferma del veicolo (magari prima si era persa ed è arrivata solo in questo momento)
            return ArrivalOutcome.ADMITTED;
        }
        if (missingCount(emergency, category) > 0) { // se il veicolo non è tra i prestati (non atteso) ma mancano ancora veicoli di quella categoria
            addBorrowedVehicle(vehicleId, emergency.getId(), category, contractorZoneId); // aggiunge il veicolo tra quelli presi in prestito
            updateBorrowed(emergency.getId(), vehicleId, BorrowedVehicleInfo::withConfirmationAcked); // aggiorna l'informazione del veicolo con l'ack della conferma del veicolo da parte del contractor
            emergency.addAssignedVehicle(new VehicleAssignment(vehicleId, category)); // aggiunge il veicolo tra quelli assegnati all'emergenza
            return ArrivalOutcome.ADMITTED;
        }
        // altrimenti
        return ArrivalOutcome.REJECTED;
    }

    // registra l'arrivo di un veicolo su un'emergenza
    public List<VehicleId> registerArrivalOnScene(EmergencyId emergencyId, VehicleCategory category, VehicleId vehicleId) {
        List<VehicleId> arrived = vehiclesOnScene.computeIfAbsent(new RequirementKey(emergencyId, category), k -> new ArrayList<>()); // inserisce in arrived tutti i veicoli, arrivati sull'emergenza, associati a quella chiave
        if (!arrived.contains(vehicleId)) { // se questo veicolo (arrivato sull'emergenza) non è già nella lista
            arrived.add(vehicleId); // aggiunge anche il suo id
            saveEmergency(emergencies.get(emergencyId)); // salva l'emergenza aggiornata
        }
        return arrived;
    }

    // verifica se tutti i veicoli richiesti di una categoria sono arrivati sull'emergenza
    public boolean isOnSceneGroupComplete(Emergency emergency, VehicleCategory category, List<VehicleId> arrived) {
        return arrived.size() == requiredQuantityFor(emergency, category);
    }

    // tutti i veicoli della categoria sono arrivati: salva in un'unica transazione la scadenza dei veicoli locali, la scadenza dei veicoli prestati e la fine del gruppo di arrivi (se si salvassero separatamente, un crash nel mezzo lascerebbe il gruppo a metà)
    public void saveOnSceneGroupCompletion(Emergency emergency, VehicleCategory category, List<VehicleId> arrived, long deadlineMillis, Function<VehicleId, Long> onSceneStartedAtOf) {
        for (VehicleId vehicleId : arrived) { // per ogni veicolo arrivato sull'emergenza
            if (!vehicles.containsKey(vehicleId)) { // se è un veicolo prestato
                updateBorrowed(emergency.getId(), vehicleId, info -> info.withDeadline(deadlineMillis)); // aggiorna l'informazione del veicolo con la deadline
            }
        }
        vehiclesOnScene.remove(new RequirementKey(emergency.getId(), category)); // elimina il gruppo di veicoli di quella categoria dalla lista dei veicoli sulla scena
        database.inTransaction(conn -> { // salva tutto in un'unica transizione
            for (VehicleId vehicleId : arrived) { // per ogni veicolo arrivato sull'emergenza
                Vehicle vehicle = vehicles.get(vehicleId);
                if (vehicle != null) {
                    vehicleRepository.save(conn, vehicleId, VehicleStatus.ON_SCENE, vehicle.getPosition(), null, null, onSceneStartedAtOf.apply(vehicleId), deadlineMillis);
                }
            }
            writeEmergency(conn, emergency); // aggiorna le informazioni dell'emergenza nel db
        });
    }

    // emergenza duplicata

    // restituisce le categorie di veicoli già presenti sull'emergenza
    public Set<VehicleCategory> categoriesOnScene(Emergency emergency) {
        Set<VehicleCategory> categories = new HashSet<>();
        for (VehicleRequirement requirement : emergency.getRequiredVehicles()) {
            if (hasVehicleOnScene(emergency, requirement.category())) {
                categories.add(requirement.category());
            }
        }
        return categories;
    }

    // verifica se almeno un veicolo di una categoria è arrivato sull'emergenza
    private boolean hasVehicleOnScene(Emergency emergency, VehicleCategory category) {
        if (emergency.getCompletedCount(category) > 0) { // se i veicoli di quella categoria hanno già completato l'intervento sull'emergenza
            return true;
        }
        List<VehicleId> arrivedInOpenGroup = vehiclesOnScene.getOrDefault(new RequirementKey(emergency.getId(), category), List.of());
        return emergency.getAssignedVehicles().stream()
                .filter(assignment -> assignment.category() == category)
                .anyMatch(assignment -> hasArrived(emergency, assignment.vehicleId(), arrivedInOpenGroup));
    }

    // verifica se un veicolo è già arrivato sull'emergenza
    private boolean hasArrived(Emergency emergency, VehicleId vehicleId, List<VehicleId> arrivedInOpenGroup) {
        if (arrivedInOpenGroup.contains(vehicleId)) { // se il veicolo è locale o prestato: verifica se il veicolo è sull'emergenza e sta aspettando gli altri della stessa categoria
            return true;
        }
        if (hasVehicle(vehicleId)) { // se il veicolo è locale
            return vehicles.get(vehicleId).getStatus() == VehicleStatus.ON_SCENE;
        } else { // se il veicolo è prestato e non sta aspettando gli altri della stessa categoria
            BorrowedVehicleInfo info = borrowedInfo(vehicleId, emergency.getId());
            return info != null && info.deadlineMillis() != null;
        }
    }
}