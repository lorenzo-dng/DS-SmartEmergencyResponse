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
import node.persistence.BorrowedVehicleInfo;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.*;
import java.util.stream.Collectors;

// orchestratore della logica di comunicazione Contract Net
public class EmergencyDispatcher {

    private final ZoneState zoneState;
    private final ContractNetNodeClient contractNetClient;
    private final Set<ZoneId> neighbors;
    private record FlatOffer(ZoneId contractorZoneId, VehicleId vehicleId, double distanceKm,
                             int availableFleetCount) {
    } // utilizzato dall'initiator: rappresenta una singola offerta di veicolo proposta dal contractor
    private record ContractorCategory(ZoneId contractorZoneId, VehicleCategory category) {
    }// contractor e categoria dei veicoli presi in prestito
    private static final Logger log = LoggerFactory.getLogger(EmergencyDispatcher.class);

    public EmergencyDispatcher(ZoneState zoneState, ContractNetNodeClient contractNetClient, Set<ZoneId> neighbors) {
        this.zoneState = zoneState;
        this.contractNetClient = contractNetClient;
        this.neighbors = neighbors;
    }

    // gestisce una nuova emergenza, prima localmente (fasi 1 e 2), poi cross-zona (fase 3)
    public Future<Void> dispatch(Emergency emergency) {
        List<VehicleCategory> stillUncovered = zoneState.handleEmergency(emergency); // recupera le categorie di veicoli ancora da assegnare (dopo aver eseguito fase 1 e 2)
        List<Future<Void>> categoryFutures = new ArrayList<>();
        for (VehicleCategory category : stillUncovered) { // per ogni categoria di veicolo ancora scoperta
            categoryFutures.add(requestProposalsForCategory(emergency, category)); // esegue la fase 3
        }
        return Future.join(categoryFutures).mapEmpty(); // attende tutte e restituisce Future<Void>
    }

    // fase 3

    private Future<Void> requestProposalsForCategory(Emergency emergency, VehicleCategory category) {
        int missing = zoneState.missingCount(emergency, category); // recupera il numero di veicoli di una categoria ancora da assegnare
        if (missing == 0) { // se non ce ne sono, allora termina
            return Future.succeededFuture();
        }
        // altrimenti, esegue una richiesta cross-zona ai vicini
        boolean strictDistanceLimit = emergency.getEffectiveSeverity() == Severity.HIGH && zoneState.backupCount(emergency.getId(), category) >= missing; // il limite dei 10 minuti vale solo se i veicoli di backup coprono tutti gli slot mancanti
        CallForProposal cfp = new CallForProposal(emergency.getId(), zoneState.getZoneId(), emergency.getPosition(), category, missing, strictDistanceLimit);
        log.info("Phase 3 for emergency {}: {} x {} still uncovered, asking neighbors", emergency.getId().value(), missing, category);
        return contractNetClient.callForProposals(cfp, neighbors).compose(submissions -> resolveAndConfirm(emergency, category, submissions)); // recupera tutte le risposte e le risolve
    }

    // fonde tutte le offerte ricevute dai contractor, sceglie i più vicini rispetto all'emergenza, e notifica l'esito a ogni contractor
    private Future<Void> resolveAndConfirm(Emergency emergency, VehicleCategory category, List<ProposalSubmission> submissions) {
        Set<VehicleId> selectedIds = borrowClosestVehicles(emergency, category, submissions);
        zoneState.resolveVehicleBackup(emergency.getId(), category); // attiva o rilascia gli eventuali veicoli di backup
        return deliverResolutionToAll(emergency, category, submissions, selectedIds);
    }

    // prende in prestito i veicoli più vicini tra quelli offerti, nel numero ancora mancante
    private Set<VehicleId> borrowClosestVehicles(Emergency emergency, VehicleCategory category, List<ProposalSubmission> submissions) {
        int stillMissing = zoneState.missingCount(emergency, category); // ricontrolla il numero di veicoli di una categoria ancora da assegnare (potrebbe essere cambiato nel frattempo)
        if (stillMissing > 0 && !submissions.isEmpty()) {
            Set<VehicleId> selectedIds = new HashSet<>();
            for (FlatOffer offer : selectClosestOffers(submissions, stillMissing)) { // per ogni offerta di veicolo
                zoneState.addBorrowedVehicle(offer.vehicleId(), emergency.getId(), category, offer.contractorZoneId());
                log.info("Vehicle {} borrowed from zone {} for emergency {} ({} km from the emergency)", offer.vehicleId().value(), offer.contractorZoneId().value(), emergency.getId().value(), String.format(Locale.ROOT, "%.1f", offer.distanceKm()));
                emergency.addAssignedVehicle(new VehicleAssignment(offer.vehicleId(), category)); // aggiunge il veicolo tra quelli assegnati all'emergenza
                selectedIds.add(offer.vehicleId()); // aggiunge l'id del veicolo nella lista dedicata
            }
            zoneState.saveEmergency(emergency); // salva prima di inviare la conferma ai contractor, così nulla va perso in caso di crash
            return selectedIds;
        }
        return Set.of();
    }

    // ordina le offerte in base ai criteri
    private static List<FlatOffer> selectClosestOffers(List<ProposalSubmission> submissions, int count) {
        return getFlatOffers(submissions).stream() // recupera le proposte di veicoli ricevute dai vicini
                .sorted(Comparator.comparingDouble(FlatOffer::distanceKm) // criterio primario: ordina i veicoli in base alla distanza dall'emergenza
                        .thenComparing(Comparator.comparingInt(FlatOffer::availableFleetCount).reversed()) // a parità: ordina i veicoli in base alla maggiore disponibilita di flotta del contractor per quella categoria
                        .thenComparingInt(offer -> offer.vehicleId().value().hashCode())) // tie-breaker finale
                .limit(count) // prende solo i primi veicoli nel numero mancante
                .toList();
    }

    // recupera le proposte di veicoli dalle risposte inviate dalle zone vicine
    private static List<FlatOffer> getFlatOffers(List<ProposalSubmission> submissions) {
        List<FlatOffer> flatOffers = new ArrayList<>();
        for (ProposalSubmission submission : submissions) { // per ogni risposta
            for (VehicleOffer offer : submission.vehicleOffers()) { // per ogni veicolo indicato nella risposta
                flatOffers.add(new FlatOffer(submission.contractorZoneId(), offer.vehicleId(), offer.distanceKm(), submission.availableFleetCount())); // aggiunge il veicolo richiesto salvando le info: contractor, id veicolo, distanza dall'emergenza, flotta disponibile del contractor
            }
        }
        return flatOffers;
    }

    // gestisce l'invio dell'esito conclusivo della negoziazione
    private Future<Void> deliverResolutionToAll(Emergency emergency, VehicleCategory category, List<ProposalSubmission> submissions, Set<VehicleId> selectedIds) {
        List<Future<Void>> sendFutures = new ArrayList<>();
        for (ProposalSubmission submission : submissions) { // per ogni risposta ricevuta dai contractor
            List<VehicleId> confirmed = submission.vehicleOffers().stream()// accede alla lista dei veicoli offerti
                    .map(VehicleOffer::vehicleId) // estrae solo l'id del veicolo
                    .filter(selectedIds::contains) // filtra la lista di id mantenendo solo quelli presenti nella lista
                    .collect(Collectors.toList()); // mette tutto in una nuova lista
            sendFutures.add(deliverResolution(emergency.getId(), category, submission.contractorZoneId(), confirmed)); // invia l'esito conclusivo ai contractor
        }
        return Future.join(sendFutures).mapEmpty(); // attende che tutte le risoluzioni siano state inviate, per poi restituire il risultato
    }

    // invia a un contractor l'esito conclusivo della negoziazione: se il contractor lo conferma salva l'ack nel db, altrimenti l'initiator ritira i veicoli di quel contractor
    private Future<Void> deliverResolution(EmergencyId emergencyId, VehicleCategory category, ZoneId contractorZoneId, List<VehicleId> confirmed) {
        ContractResolution resolution = new ContractResolution(emergencyId, category, zoneState.getZoneId(), confirmed);
        return contractNetClient.sendResolution(resolution, contractorZoneId)
                .onSuccess(v -> zoneState.markConfirmationAcked(emergencyId, confirmed)) // il contractor ha attivato i veicoli: salva l'ack nel db
                .onFailure(err -> { // il contractor non ha confermato (irraggiungibile, timeout o prenotazione non più valida): l'initiator ritira i veicoli di quel contractor
                    int withdrawn = zoneState.withdrawUnconfirmedVehicles(emergencyId, contractorZoneId, category);
                    if (withdrawn > 0) { // se ci sono veicoli ritirati
                        log.warn("Resolution not confirmed by zone {} for emergency {} ({}): withdrawn {} vehicle(s)", contractorZoneId.value(), emergencyId.value(), category, withdrawn);
                    }
                })
                .recover(err -> Future.succeededFuture()); // trasforma una future fallita (caso .onFailure) in una riuscita, cosi che Future.join possa essere eseguito con successo
    }

    // initiator: al riavvio dopo un crash rinvia la conferma ai contractor per i veicoli presi in prestito di cui non è stata ricevuta la conferma (se la prenotazione è ancora valida il contractor attiva i veicoli, se li ha già attivati conferma senza riattivarli, altrimenti risponde 410 e l'initiator li ritira)
    public void resendUnconfirmedResolutions() {
        for (Map.Entry<EmergencyId, Map<VehicleId, BorrowedVehicleInfo>> emergencyEntry : zoneState.getBorrowedVehicles().entrySet()) { // per ogni emergenza con veicoli presi in prestito
            Map<ContractorCategory, List<VehicleId>> unconfirmed = new HashMap<>(); // veicoli senza conferma (raggruppati per contractor e categoria)
            for (Map.Entry<VehicleId, BorrowedVehicleInfo> entry : emergencyEntry.getValue().entrySet()) { // per ogni veicolo preso in prestito
                BorrowedVehicleInfo info = entry.getValue();
                if (!info.confirmationAcked()) { // se il contractor non ha confermato di aver attivato il veicolo
                    unconfirmed.computeIfAbsent(new ContractorCategory(info.contractorZoneId(), info.category()), k -> new ArrayList<>()).add(entry.getKey()); // aggiunge il evicolo alla mappa
                }
            }
            for (Map.Entry<ContractorCategory, List<VehicleId>> group : unconfirmed.entrySet()) { // per ogni gruppo di veicoli senza conferma
                deliverResolution(emergencyEntry.getKey(), group.getKey().category(), group.getKey().contractorZoneId(), group.getValue()); // invia al contractor l'esito conclusivo della negoziazione
            }
        }
    }
}