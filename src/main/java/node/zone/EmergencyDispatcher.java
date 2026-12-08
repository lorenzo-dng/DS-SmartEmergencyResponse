package node.zone;

import domain.emergency.Emergency;
import domain.emergency.EmergencyId;
import domain.vehicle.VehicleCategory;
import domain.vehicle.VehicleId;
import domain.zone.ZoneId;
import io.vertx.core.Future;
import node.persistence.BorrowedVehicleInfo;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

public class EmergencyDispatcher {

    private final ZoneState zoneState;
    private final LocalAssignment localAssignment;
    private final CrossZoneAssignment crossZoneAssignment;

    private record ContractorCategory(ZoneId contractorZoneId, VehicleCategory category) {
    } // contractor e categoria dei veicoli presi in prestito

    private static final Logger log = LoggerFactory.getLogger(EmergencyDispatcher.class);

    public EmergencyDispatcher(ZoneState zoneState, LocalAssignment localAssignment, CrossZoneAssignment crossZoneAssignment) {
        this.zoneState = zoneState;
        this.localAssignment = localAssignment;
        this.crossZoneAssignment = crossZoneAssignment;
    }

    // gestisce una nuova emergenza, prima localmente (fasi 1 e 2), poi cross-zona (fase 3)
    public Future<Void> dispatch(Emergency emergency) {
        List<VehicleCategory> stillUncovered = localAssignment.handleEmergency(emergency); // recupera le categorie di veicoli ancora da assegnare (dopo aver eseguito fase 1 e 2)
        List<Future<Void>> categoryFutures = new ArrayList<>();
        for (VehicleCategory category : stillUncovered) { // per ogni categoria di veicolo ancora scoperta
            categoryFutures.add(crossZoneAssignment.requestProposalsForCategory(emergency, category)); // esegue la fase 3
        }
        return Future.join(categoryFutures).mapEmpty(); // attende tutte e restituisce Future<Void>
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
                crossZoneAssignment.deliverResolution(emergencyEntry.getKey(), group.getKey().category(), group.getKey().contractorZoneId(), group.getValue()); // invia al contractor l'esito conclusivo della negoziazione
            }
        }
    }

    // al riavvio dopo un crash: rilancia l'assegnazione delle emergenze ripristinate dal db che hanno ancora slot scoperti (fasi 1, 2, 3)
    public void redispatchUncoveredEmergencies() {
        for (Emergency emergency : zoneState.getOpenEmergencies()) {
            boolean uncovered = emergency.getRequiredVehicles().stream()
                    .anyMatch(requirement -> zoneState.missingCount(emergency, requirement.category()) > 0);
            if (uncovered) {
                try {
                    dispatch(emergency).onFailure(err -> log.error("Re-dispatch failed for emergency {}", emergency.getId().value(), err));
                } catch (RuntimeException e) { // un errore qui non deve impedire l'avvio del nodo
                    log.error("Re-dispatch failed for emergency {}", emergency.getId().value(), e);
                }
            }
        }
    }
}