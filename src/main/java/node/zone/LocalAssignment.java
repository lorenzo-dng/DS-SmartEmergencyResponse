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

// assegnazione locale dei veicoli alle emergenze di una zona: fase 1, fase 2 e gestione dei veicoli di backup
public class LocalAssignment {

    private static final double REASSIGNMENT_MARGIN_MINUTES = 3.0;
    private final ZoneState zoneState;
    private final Map<RequirementKey, List<VehicleId>> vehicleBackupReservations;
    private final Set<RequirementKey> vehicleBackupAwaitingPhase3; // emergenze (e categorie) i cui veicoli di backup aspettano l'esito della fase 3
    private static final Logger log = LoggerFactory.getLogger(LocalAssignment.class);

    public LocalAssignment(ZoneState zoneState) {
        this.zoneState = zoneState;
        this.vehicleBackupReservations = new HashMap<>();
        this.vehicleBackupAwaitingPhase3 = new HashSet<>();
    }

    // (orchestrazione) gestisce le emergenze in arrivo
    public List<VehicleCategory> handleEmergency(Emergency emergency) {
        List<VehicleCategory> stillUncovered = new ArrayList<>(); // veicoli mancanti
        for (VehicleRequirement requirement : emergency.getRequiredVehicles()) { // per ogni veicolo richiesto dall'emergenza (categoria + quantita)
            VehicleCategory category = requirement.category();
            assignAvailableVehicles(category); // fase 1
            reassignEnRouteVehicles(category); // fase 2
            releaseSurplusBackup(emergency, category); // libera i veicoli di backup in eccesso rispetto agli slot ancora scoperti (non è possibile avere solo resolvePendingBackups, alla fine della fase 3, perchè altrimenti i veicoli di backup resterebbero non utilizzabili fino al completamento della fase 3)
            if (zoneState.missingCount(emergency, category) > 0) { // se mancano ancora veicoli di quella categoria, i suoi veicoli di backup aspettano l'esito della fase 3
                vehicleBackupAwaitingPhase3.add(new RequirementKey(emergency.getId(), category)); // aggiunge id emergenza + categoria veicolo alla mappa di veicoli di backup che aspettano la fase 3
                stillUncovered.add(category);
            }
            resolvePendingBackups(category); // attiva i veicoli di backup per le altre emergenze aperte
        }
        return stillUncovered;
    }

    // fase 1

    // assegna i veicoli liberi di una categoria alle emergenze ancora scoperte della zona
    public void assignAvailableVehicles(VehicleCategory category) {
        List<Vehicle> availableVehicles = zoneState.getAvailableVehicles(category); // recupera la lista dei veicoli disponibili della categoria indicata
        List<Emergency> slots = getUncoveredSlots(category); // recupera gli slot ancora da coprire della categoria indicata
        if (!availableVehicles.isEmpty() && !slots.isEmpty()) { // se c'è almeno un veicolo disponibile e se almeno un'emergenza aperta richiede veicoli di questa categoria (controllo utile nel caso la fase 1 venga triggerata da un veicolo tornato disponibile)
            double[][] costMatrix = AssignmentCosts.buildAssignmentMatrix(availableVehicles, slots, category); // costruisce una matrice dei costi associando ogni veicolo disponibile a ogni slot dell'emergenza
            int[] assignment = BipartiteMatching.solve(costMatrix); // applica l'algoritmo ungherese di minimizzazione pesata per gravita
            for (int i = 0; i < assignment.length; i++) { // scorre tutto l'array
                if (assignment[i] != -1) { // se il veicolo i è stato assegnato a uno slot
                    Vehicle vehicle = availableVehicles.get(i); // recupera il veicolo corrispondente alla riga i dalla matrice dei costi
                    Emergency emergency = slots.get(assignment[i]); // recupera lo slot (sarebbe il riferimento all'emergenza stessa) corrispondente al veicolo assegnato
                    double distanceKm = GeoUtils.haversine(vehicle.getPosition(), emergency.getPosition());
                    double arrivalMinutes = GeoUtils.estimatedArrivalMinutes(distanceKm, category);
                    if (AssignmentCosts.isTooFar(emergency, arrivalMinutes)) { // se il veicolo è troppo lontano per un'emergenza high, viene tenuto come piano B, e si tenta prima la fase 3
                        holdAsBackup(vehicle, emergency, category);
                    } else {
                        assignVehicle(vehicle, emergency);
                    }
                }
            }
        }
    }

    // recupera gli slot ancora da coprire di una categoria: un'emergenza compare tante volte quanti sono i veicoli di quella categoria che le mancano
    private List<Emergency> getUncoveredSlots(VehicleCategory category) {
        List<Emergency> slots = new ArrayList<>();
        for (Emergency emergency : zoneState.getOpenEmergencies()) { // per ogni emergenza aperta
            int missing = zoneState.missingCount(emergency, category); // recupera il numero di veicoli della categoria indicata che devono essere ancora assegnati
            for (int i = 0; i < missing; i++) { // per ogni veicolo ancora da assegnare
                slots.add(emergency); // aggiunge un nuovo slot
            }
        }
        return slots;
    }

    // tiene il veicolo di backup per l'emergenza, ma solo se esiste ancora uno slot scoperto senza backup (altrimenti il veicolo resta disponibile)
    private void holdAsBackup(Vehicle vehicle, Emergency emergency, VehicleCategory category) {
        RequirementKey key = new RequirementKey(emergency.getId(), category);
        if (vehicleBackupReservations.getOrDefault(key, List.of()).size() < zoneState.missingCount(emergency, category)) { // se esiste ancora uno slot scoperto senza backup
            vehicle.setStatus(VehicleStatus.RESERVED);
            log.info("Vehicle {} ({}) held as backup for emergency {}: too far to assign now", vehicle.getId().value(), category, emergency.getId().value());
            // ricordando che a una stessa emergenza possono essere associati piu veicoli di una stessa categoria: crea la coppia (chiave - lista) se non esiste gia, altrimenti se la chiave esiste gia, restituisce la lista. Successivamente aggiunge il veicolo
            vehicleBackupReservations.computeIfAbsent(key, k -> new ArrayList<>()).add(vehicle.getId());
        }
    }

    // assegna il veicolo all'emergenza: il veicolo parte verso l'emergenza e il checkpoint del veicolo e l'emergenza vengono salvati nel db, così da ripristinarli in caso di crash
    private void assignVehicle(Vehicle vehicle, Emergency emergency) {
        vehicle.setStatus(VehicleStatus.EN_ROUTE);
        vehicle.setDestination(emergency.getPosition());
        emergency.addAssignedVehicle(VehicleAssignment.of(vehicle));
        log.info("Phase 1: vehicle {} ({}) assigned to emergency {}", vehicle.getId().value(), vehicle.getCategory(), emergency.getId().value());
        zoneState.saveVehicleAndEmergencies(vehicle.getId(), VehicleStatus.EN_ROUTE, vehicle.getPosition(), emergency.getPosition(), null, null, null, emergency);
    }

    // fase 2

    // riassegna i veicoli in transito
    public void reassignEnRouteVehicles(VehicleCategory category) {
        List<Emergency> slots = getUncoveredSlots(category); // recupera gli slot ancora da coprire della categoria indicata
        if (!slots.isEmpty()) { // se esiste almeno un'emergenza che richiede veicoli di questa categoria (controllo utile nel caso la fase 1 venga triggerata da un veicolo tornato disponibile)
            List<Vehicle> candidates = getReassignableVehicles(category); // recupera i veicoli EN_ROUTE candidati alla riassegnazione
            if (!candidates.isEmpty()) { // se esiste almeno un veicolo candidato alla riassegnazione
                List<Emergency> currentEmergencies = currentEmergenciesOf(candidates); // lista di emergenze a cui i veicoli candidati appartengono
                double[][] costMatrix = AssignmentCosts.buildReassignmentMatrix(candidates, currentEmergencies, slots, category); // costruisce la matrice dei costi di riassegnazione
                int[] slotOfVehicle = BipartiteMatching.solve(costMatrix); // applica l'algoritmo ungherese
                for (int i = 0; i < slotOfVehicle.length; i++) { // per ogni slot della matrice
                    if (slotOfVehicle[i] != -1 && AssignmentCosts.isFeasible(costMatrix[i][slotOfVehicle[i]])) {// se il veicolo i è stato assegnato a uno slot, e quello slot ha un costo accettabile
                        divertVehicle(candidates.get(i), currentEmergencies.get(i), slots.get(slotOfVehicle[i])); // dirotta il veicolo
                    }
                }
            }
        }
    }

    // restituisce la lista di emergenze a cui i veicoli candidati appartengono
    private List<Emergency> currentEmergenciesOf(List<Vehicle> vehicles) {
        return vehicles.stream()
                .map(vehicle -> zoneState.findAssignedEmergency(vehicle.getId()).orElseThrow(() -> new IllegalStateException("No emergency found assigned to EN_ROUTE vehicle: " + vehicle.getId().value())))
                .toList();
    }

    // dirotta il veicolo dall'emergenza precedente (che torna nel pool) verso quella nuova
    private void divertVehicle(Vehicle vehicle, Emergency previousEmergency, Emergency newEmergency) {
        previousEmergency.removeAssignedVehicle(vehicle.getId()); // rimuove il veicolo dalla precedente emergenza (che torna nel pool)
        vehicle.setDestination(newEmergency.getPosition()); // imposta la posizione della nuova emergenza come nuova destinazione
        newEmergency.addAssignedVehicle(VehicleAssignment.of(vehicle)); // assegna il veicolo alla nuova emergenza
        log.info("Phase 2: vehicle {} diverted from emergency {} to emergency {}", vehicle.getId().value(), previousEmergency.getId().value(), newEmergency.getId().value());
        zoneState.saveVehicleAndEmergencies(vehicle.getId(), VehicleStatus.EN_ROUTE, vehicle.getPosition(), newEmergency.getPosition(), null, null, null, previousEmergency, newEmergency); // salva il checkpoint del veicolo e l'emergenza, così da ripristinarli in caso di crash
    }

    // recupera i veicoli EN_ROUTE della categoria che possono essere dirottati verso un'altra emergenza
    private List<Vehicle> getReassignableVehicles(VehicleCategory category) {
        List<Vehicle> candidates = new ArrayList<>();
        for (Vehicle vehicle : zoneState.getVehicles()) { // scorre tutti i veicoli della zona
            if (vehicle.getCategory() == category && vehicle.getStatus() == VehicleStatus.EN_ROUTE && !zoneState.hasActiveLoan(vehicle.getId())) { // filtra per categoria, stato e per prestito (se il veicolo non è stato prestato)
                double remainingKm = GeoUtils.haversine(vehicle.getPosition(), vehicle.getDestination());
                double remainingMinutes = GeoUtils.estimatedArrivalMinutes(remainingKm, category); // recupera il tempo rimanente verso la destinazione attuale
                if (remainingMinutes > REASSIGNMENT_MARGIN_MINUTES) { // troppo vicino per essere dirottato
                    candidates.add(vehicle); // lo aggiunge ai candidati
                }
            }
        }
        return candidates;
    }

    // veicoli di backup

    // rilascia i veicoli di backup in eccesso: ne restano al massimo quanti sono gli slot ancora scoperti, e vengono tenuti i più vicini all'emergenza
    private void releaseSurplusBackup(Emergency emergency, VehicleCategory category) {
        RequirementKey key = new RequirementKey(emergency.getId(), category);
        List<VehicleId> backup = vehicleBackupReservations.get(key);
        if (backup != null) { // se ci sono veicoli di backup
            int missing = Math.max(0, zoneState.missingCount(emergency, category)); // slot ancora scoperti
            if (backup.size() > missing) { // se ci sono veicoli di backup in eccesso
                backup.sort(Comparator.comparingDouble(vehicleId -> GeoUtils.haversine(zoneState.getVehicle(vehicleId).getPosition(), emergency.getPosition()))); // ordina i veicoli dal più vicino al più lontano dall'emergenza
                List<VehicleId> surplus = backup.subList(missing, backup.size()); // lista di veicoli in eccesso più lontani
                for (VehicleId vehicleId : surplus) { // libera tutti i veicoli in eccesso più lontani
                    zoneState.getVehicle(vehicleId).setStatus(VehicleStatus.AVAILABLE);
                    log.info("Backup vehicle {} released for emergency {}", vehicleId.value(), emergency.getId().value());
                }
                surplus.clear(); // rimuove i veicoli in eccesso più lontani dalla lista backup
                if (backup.isEmpty()) { // se sono stati rimossi tutti i veicoli di backup (perchè la fase 2, in precedenza, ha trovato i veicoli rimanenti)
                    vehicleBackupReservations.remove(key); // li rimuove dalla lista originale
                }
            }
        }
    }

    // per le emergenze la cui fase 3 non è in corso la scelta si ferma alla fase 2, quindi i veicoli di backup di quella categoria vengono attivati
    private void resolvePendingBackups(VehicleCategory category) {
        List<RequirementKey> vehicleBackupsReservationsKeys = new ArrayList<>(vehicleBackupReservations.keySet()); // recupera la chiave (coppia: id emergenza - categoria veicolo) dalla mappa dei veicoli di backup
        for (RequirementKey key : vehicleBackupsReservationsKeys) { // per ogni chiave
            if (key.category() != category || vehicleBackupAwaitingPhase3.contains(key)) { // se la categoria del veicolo è diversa da quella richiesta oppure si tratta di un'emergenza per cui è prevista la fase 3
                continue; // passa al prossimo elemento
            }
            Optional<Emergency> emergency = zoneState.getEmergency(key.emergencyId());
            emergency.ifPresent(value -> activateBackup(value, key)); // attiva i veicoli di backup per l'emergenza (viene fatto per ogni emergenza per cui esistono veicoli di backup)
        }
    }

    // attiva i veicoli di backup di un'emergenza e categoria
    private void activateBackup(Emergency emergency, RequirementKey key) {
        releaseSurplusBackup(emergency, key.category()); // rilascia i veicoli di backup in eccesso per l'emergenza
        List<VehicleId> backup = vehicleBackupReservations.remove(key); // prende tutti i veicoli di backup rimasti
        if (backup != null) { // se ce ne sono
            for (VehicleId vehicleId : backup) { // assegna ogni veicoli di backup all'emergenza
                Vehicle vehicle = zoneState.getVehicle(vehicleId);
                vehicle.setStatus(VehicleStatus.EN_ROUTE);
                vehicle.setDestination(emergency.getPosition());
                emergency.addAssignedVehicle(VehicleAssignment.of(vehicle));
                log.info("Backup vehicle {} activated for emergency {}", vehicleId.value(), emergency.getId().value());
                zoneState.saveVehicleAndEmergencies(vehicle.getId(), VehicleStatus.EN_ROUTE, vehicle.getPosition(), emergency.getPosition(), null, null, null, emergency); // salva il checkpoint del veicolo e l'emergenza, così da ripristinarli in caso di crash
            }
        }
    }

    // dopo l'aggiornamento di un'emergenza rivaluta l'assegnazione dei veicoli
    public void handleUpdatedEmergency(Emergency emergency) {
        for (VehicleRequirement requirement : emergency.getRequiredVehicles()) {
            handleVehicleAvailable(requirement.category());
        }
    }

    // rivaluta le emergenze quando si libera un veicolo: fase 1 e fase 2 (la fase 3 non viene ripetuta), poi attiva i backup rimasti
    public void handleVehicleAvailable(VehicleCategory category) {
        assignAvailableVehicles(category); // fase 1
        reassignEnRouteVehicles(category); // fase 2
        resolvePendingBackups(category);
    }

    // gestisce i veicoli di backup al termine della fase 3: rilascia quelli in eccesso e attiva quelli che servono ancora
    public void resolveVehicleBackup(EmergencyId emergencyId, VehicleCategory category) {
        RequirementKey key = new RequirementKey(emergencyId, category);
        vehicleBackupAwaitingPhase3.remove(key); // la fase 3 è conclusa
        if (vehicleBackupReservations.containsKey(key)) { // se esiste almeno un veicolo di backup di quella categoria
            Emergency emergency = zoneState.getEmergency(emergencyId).orElseThrow(() -> new IllegalArgumentException("Emergency not found in this zone: " + emergencyId));
            activateBackup(emergency, key);
        }
    }

    // numero di veicoli di backup trattenuti per l'emergenza e la categoria
    public int backupCount(EmergencyId emergencyId, VehicleCategory category) {
        return vehicleBackupReservations.getOrDefault(new RequirementKey(emergencyId, category), List.of()).size();
    }
}