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

// ripristina i veicoli dopo il crash di un nodo e ricostruisce quanto è accaduto mentre il nodo era fermo
public class VehicleRecovery {

    private static final Logger log = LoggerFactory.getLogger(VehicleRecovery.class);
    private final ZoneState zoneState;
    private final Vertx vertx;
    private final LoanNodeClient loanNodeClient;
    private final double timeScale; // fattore di accelerazione del movimento dei veicoli (lo stesso del manager)
    private final VehicleLifecycleManager lifecycleManager;
    private final OnSceneTimes onSceneTimes; // orari di inizio e fine intervento, condivisi con il manager
    private final Map<VehicleId, Long> recoveryStartTimeByVehicle; // per ogni veicolo ripristinato, l'orario da cui ricostruire quanto è accaduto

    public VehicleRecovery(ZoneState zoneState, Vertx vertx, LoanNodeClient loanNodeClient, double timeScale, VehicleLifecycleManager lifecycleManager) {
        this.zoneState = zoneState;
        this.vertx = vertx;
        this.loanNodeClient = loanNodeClient;
        this.timeScale = timeScale;
        this.lifecycleManager = lifecycleManager;
        this.onSceneTimes = lifecycleManager.getOnSceneTimes();
        this.recoveryStartTimeByVehicle = new HashMap<>();
    }

    // ripristina lo stato dei veicoli (ma non quanto accaduto durante il crash)
    public void restoreVehicles(List<VehicleCheckpoint> checkpoints) {
        for (VehicleCheckpoint checkpoint : checkpoints) { // per ogni veicolo non AVAILABLE al momento del crash
            Vehicle vehicle = zoneState.getVehicle(checkpoint.vehicleId());
            vehicle.setStatus(checkpoint.status());
            vehicle.setPosition(checkpoint.currentPosition());
            vehicle.setDestination(checkpoint.destination());
            if (checkpoint.emergencyId() != null) { // se era un prestito attivo, lo riaggiunge ai prestiti attivi
                zoneState.addActiveLoan(checkpoint.vehicleId(), checkpoint.emergencyId(), checkpoint.requesterZoneId(), vehicle.getCategory());
            }
            long referenceTime = checkpoint.checkpointAtMillis(); // prende l'orario dell'ultimo salvataggio del checkpoint
            if (checkpoint.status() == VehicleStatus.ON_SCENE && checkpoint.onSceneStartedAtMillis() != null) { // se il veicolo era sull'emergenza e quindi stava iniziando l'intervento
                /*
                ripopola le mappe con l'orario di inizio e di fine intervento letti dal checkpoint:
                1. il funzionamento del nodo legge i valori dalle mappe
                2. il checkpoint periodico riscrive la riga del veicolo prendendo i valori dalle mappe: se fossero vuote, verrebbero sostituiti con null
                */
                onSceneTimes.setStartedAt(checkpoint.vehicleId(), checkpoint.onSceneStartedAtMillis());
                if (checkpoint.onSceneDeadlineMillis() != null) {
                    onSceneTimes.setDeadline(checkpoint.vehicleId(), checkpoint.onSceneDeadlineMillis());
                }
                referenceTime = checkpoint.onSceneStartedAtMillis(); // prende il tempo dall'inizio reale dell'intervento sull'emergenza
            }
            recoveryStartTimeByVehicle.put(checkpoint.vehicleId(), referenceTime); // da questo orario verrà ricostruito quanto è accaduto durante il crash
        }
    }

    // ricostruisce il comportamento dei veicoli durante il crash
    public void recoverAfterCrash() {
        log.info("Recovering after crash: {} vehicle(s) to reconstruct", recoveryStartTimeByVehicle.size());
        resendUnacknowledgedDeadlines(); // notifica al contractor la deadline dell'intervento dei veicoli per cui non è stato ricevuto l'ack
        resendPendingCompletions(); // notifica all'initiator il completamento dei veicoli durante il crash per cui non è stato ricevuto l'ack
        long now = System.currentTimeMillis(); // orario attuale
        for (Map.Entry<VehicleId, Long> entry : recoveryStartTimeByVehicle.entrySet()) { // per ogni veicolo ripristinato
            long elapsedMs = now - entry.getValue(); // tempo trascorso durante il crash
            recoverVehicle(zoneState.getVehicle(entry.getKey()), elapsedMs); // ricostruisce il comportamento del veicolo durante il crash
        }
    }

    // initiator -> contractor: rinvia la deadline dell'intervento dei veicoli presi in prestito per cui non è stato ricevuto l'ack
    private void resendUnacknowledgedDeadlines() {
        for (Map.Entry<EmergencyId, Map<VehicleId, BorrowedVehicleInfo>> emergencyEntry : zoneState.getBorrowedVehicles().entrySet()) { // per ogni emergenza con veicoli presi in prestito
            for (Map.Entry<VehicleId, BorrowedVehicleInfo> entry : emergencyEntry.getValue().entrySet()) { // per ogni veicolo preso in prestito
                BorrowedVehicleInfo info = entry.getValue();
                if (info.deadlineMillis() != null && !info.deadlineAcked()) { // se la scadenza era stata fissata ma non è stato ricevuto l'ack
                    EmergencyId emergencyId = emergencyEntry.getKey();
                    VehicleId vehicleId = entry.getKey();
                    OnSceneDeadline deadlineMessage = new OnSceneDeadline(emergencyId, vehicleId, info.deadlineMillis());
                    loanNodeClient.notifyDeadline(info.contractorZoneId(), deadlineMessage, () -> zoneState.markDeadlineAcked(emergencyId, vehicleId)); // invia la notifica e registra l'ack se l'ack viene ricevuto
                }
            }
        }
    }

    // contractor -> initiator: rinvia il completamento dei veicoli prestati per cui non è stato ricevuto l'ack
    private void resendPendingCompletions() {
        for (PendingLoan loan : zoneState.loadPendingLoans()) {
            InterventionCompleted completionMessage = new InterventionCompleted(loan.emergencyId(), loan.vehicleId(), loan.category());
            loanNodeClient.notifyCompletion(loan.requesterZoneId(), completionMessage, () -> zoneState.deletePendingLoan(loan.vehicleId(), loan.emergencyId()));
        }
    }

    // ricostruisce il percorso del veicolo per il tempo trascorso durante il crash
    private void recoverVehicle(Vehicle vehicle, long elapsedMs) {
        long now = System.currentTimeMillis();
        long remainingMs = elapsedMs; // tempo trascorso durante il crash dall'inizio dell'intervento
        while (remainingMs > 0 && !vehicle.isAtBase()) { // finché ci sono ms da recuperare a causa del crash e il veicolo non è tornato alla base
            if (vehicle.isTravelling()) { // se il veicolo sta viaggiando
                remainingMs = catchUpMovement(vehicle, remainingMs, now); // segmento di viaggio (andata o ritorno)
            } else if (vehicle.getStatus() == VehicleStatus.ON_SCENE) { // se il veicolo è sulla scena
                remainingMs = catchUpOnScene(vehicle, remainingMs); // segmento di intervento
            }
        }
    }

    // ricostruisce il viaggio del veicolo
    private long catchUpMovement(Vehicle vehicle, long elapsedMs, long now) {
        double remainingKm = GeoUtils.haversine(vehicle.getPosition(), vehicle.getDestination()); // distanza ancora da percorrere dalla posizione del checkpoint
        double speedKmh = GeoUtils.averageSpeedKmh(vehicle.getCategory()) * timeScale;
        long neededMs = (long) ((remainingKm / speedKmh) * VehicleLifecycleManager.MILLIS_PER_HOUR); // tempo necessario per coprire quella distanza
        if (elapsedMs >= neededMs) { // se il tempo trascorso durante il crash supera i ms necessari per arrivare a destinazione
            vehicle.setPosition(vehicle.getDestination()); // imposta la posizione del veicolo direttamente sulla destinazione
            long remainingAfterArrival = elapsedMs - neededMs; // tempo trascorso dopo l'arrivo a destinazione (in eccesso - da usare nel segmento successivo)
            long actualArrivalTime = now - remainingAfterArrival; // orario in cui il veicolo è effettivamente arrivato a destinazione e ha iniziato l'intervento (orario attuale - tempo in eccesso)
            lifecycleManager.onArrival(vehicle, actualArrivalTime);
            return remainingAfterArrival; // restituisce il tempo in eccesso (il ciclo while continua)
        }
        // il tempo trascorso non basta ad arrivare, quindi il veicolo è ancora in viaggio e si calcola la posizione che ha raggiunto durante il crash
        double fraction = neededMs == 0 ? 1.0 : elapsedMs / (double) neededMs; // quantita di percorso coperta durante il crash
        double newLat = vehicle.getPosition().latitude() + fraction * (vehicle.getDestination().latitude() - vehicle.getPosition().latitude());
        double newLon = vehicle.getPosition().longitude() + fraction * (vehicle.getDestination().longitude() - vehicle.getPosition().longitude());
        vehicle.setPosition(new Position(newLat, newLon)); // determina la nuova posizione
        return 0; // restituisce 0 per far terminare il ciclo while (tutto il tempo è stato recuperato)
    }

    // ricostruisce l'intervento del veicolo sull'emergenza
    private long catchUpOnScene(Vehicle vehicle, long elapsedMs) {
        Long deadline = onSceneTimes.deadline(vehicle.getId()); // recupera il tempo di fine intervento del veicolo
        if (deadline != null) { // se il tempo di fine intervento era già conosciuto al momento del crash (erano arrivati tutti i veicoli della categoria sull'emergenza)
            long start = onSceneTimes.startedAt(vehicle.getId()); // recupera il tempo di inizio intervento
            long durationNeeded = deadline - start; // recupera i ms necessari al completamento dell'intervento
            if (elapsedMs >= durationNeeded) { // l'intervento si è concluso durante il crash
                lifecycleManager.onInterventionComplete(vehicle);
                return elapsedMs - durationNeeded; // tempo trascorso dopo la fine dell'intervento (utile per il ritorno del veicolo dopo l'intervento)
            }
            long remainingOnSceneMs = durationNeeded - elapsedMs; // ms mancanti al termine dell'intervento ancora in corso
            vertx.setTimer(remainingOnSceneMs, id -> lifecycleManager.onInterventionComplete(vehicle)); // attende questi ms e poi gestisce il completamento (n.b.: qui il comportamento non è bloccante, quindi si prosegue con l'esecuzione)
            return 0; // restituisce 0 per far terminare il ciclo while
        }
        // altrimenti, se il tempo di fine intervento non era conosciuto al momento del crash (non erano arrivati tutti i veicoli della categoria sull'emergenza)
        Optional<ActiveLoan> loan = zoneState.getActiveLoan(vehicle.getId());
        if (loan.isPresent()) { // se il veicolo è stato dato in prestito
            lifecycleManager.notifyBorrowedArrival(vehicle, loan.get()); // notifica l'initiator dell'arrivo (potrebbe essere già stato inviato, ma l'initiator ignora i duplicati)
            return 0;
        }
        // se il veicolo è locale
        Emergency emergency = zoneState.findAssignedEmergency(vehicle.getId()).orElseThrow(() -> new IllegalStateException("No emergency found for local vehicle on scene: " + vehicle.getId().value()));
        lifecycleManager.handleArrivalOnScene(emergency, vehicle.getCategory(), vehicle.getId(), onSceneTimes.startedAt(vehicle.getId()));
        return 0;
    }
}