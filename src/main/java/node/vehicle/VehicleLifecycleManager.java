package node.vehicle;

import communication.loan.ArrivedOnScene;
import communication.loan.InterventionCompleted;
import communication.loan.LoanNodeClient;
import communication.loan.OnSceneDeadline;
import domain.common.Position;
import domain.emergency.Emergency;
import domain.utils.GeoUtils;
import domain.vehicle.Vehicle;
import domain.vehicle.VehicleCategory;
import domain.vehicle.VehicleId;
import domain.vehicle.VehicleStatus;
import domain.zone.ZoneId;
import io.vertx.core.Vertx;
import node.persistence.ActiveLoan;
import node.persistence.VehicleRepository;
import node.zone.LocalAssignment;
import node.zone.ZoneState;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.List;
import java.util.Optional;

public class VehicleLifecycleManager {

    private static final long POSITION_UPDATE_INTERVAL_MS = 250; // frequenza di aggiornamento della posizione
    static final double MILLIS_PER_HOUR = 3_600_000.0;
    private static final long CHECKPOINT_INTERVAL_MS = 2000; // aggiornamento periodico durante il movimento
    private static final long ON_SCENE_DURATION_MS = 2000; // durata dell'intervento
    private final OnSceneTimes onSceneTimes = new OnSceneTimes();
    private final ZoneState zoneState;
    private final LocalAssignment localAssignment;
    private final Vertx vertx;
    private final VehicleRepository vehicleRepository;
    private final LoanNodeClient loanNodeClient;
    private final double timeScale; // fattore di accelerazione del movimento dei veicoli
    private static final Logger log = LoggerFactory.getLogger(VehicleLifecycleManager.class);

    public VehicleLifecycleManager(ZoneState zoneState, LocalAssignment localAssignment, Vertx vertx, VehicleRepository vehicleRepository, LoanNodeClient loanNodeClient, double timeScale) {
        this.zoneState = zoneState;
        this.localAssignment = localAssignment;
        this.vertx = vertx;
        this.vehicleRepository = vehicleRepository;
        this.loanNodeClient = loanNodeClient;
        this.timeScale = timeScale;
    }

    OnSceneTimes getOnSceneTimes() {
        return onSceneTimes;
    }

    // comune

    // avvia il timer periodico che avanza la posizione di tutti i veicoli in movimento
    public void start() {
        vertx.setPeriodic(POSITION_UPDATE_INTERVAL_MS, id -> advanceAllVehicles());
    }

    // avanza la posizione dei veicoli verso la destinazione (emergenza o base)
    private void advanceAllVehicles() {
        for (Vehicle vehicle : zoneState.getVehicles()) { // per ogni veicolo
            if (vehicle.isTravelling()) {
                double remainingKm = GeoUtils.haversine(vehicle.getPosition(), vehicle.getDestination());
                double stepKm = GeoUtils.averageSpeedKmh(vehicle.getCategory()) * timeScale * (POSITION_UPDATE_INTERVAL_MS / MILLIS_PER_HOUR); // distanza percorsa a ogni aggiornamento (accelerata dal fattore di scala)
                if (remainingKm <= stepKm) { // il prossimo step supererebbe la destinazione: arrivato
                    vehicle.setPosition(vehicle.getDestination());
                    onArrival(vehicle, System.currentTimeMillis()); // il veicolo è arrivato all'emergenza
                } else {
                    double fraction = stepKm / remainingKm; // converta i km nella copertura del segmento che separa il veicolo alla destinazione ("quanto segmento deve coprire con x stepKm?")
                    double newLat = vehicle.getPosition().latitude() + fraction * (vehicle.getDestination().latitude() - vehicle.getPosition().latitude());
                    double newLon = vehicle.getPosition().longitude() + fraction * (vehicle.getDestination().longitude() - vehicle.getPosition().longitude());
                    vehicle.setPosition(new Position(newLat, newLon));
                }
            }
        }
    }

    // gestisce l'arrivo del veicolo all'emergenza o alla base
    void onArrival(Vehicle vehicle, long arrivalTime) {
        if (vehicle.getStatus() == VehicleStatus.EN_ROUTE) { // è in viaggio, ma il prossimo step è quello dell'arrivo all'emergenza
            Optional<ActiveLoan> loan = zoneState.getActiveLoan(vehicle.getId());
            vehicleRepository.save(vehicle.getId(), VehicleStatus.ON_SCENE, vehicle.getPosition(), null, loan.orElse(null), arrivalTime, null); // salva il checkpoint del veicolo con il tempo di arrivo sull'emergenza nel db, così da ripristinarlo in caso di crash
            onSceneTimes.setStartedAt(vehicle.getId(), arrivalTime); // registra il tempo di arrivo del veicolo sull'emergenza
            vehicle.setStatus(VehicleStatus.ON_SCENE);
            log.info("Vehicle {} ({}) arrived on scene", vehicle.getId().value(), vehicle.getCategory());
            if (loan.isPresent()) { // se il veicolo è stato prestato
                notifyBorrowedArrival(vehicle, loan.get());
            } else { // se il veicolo è locale
                Emergency emergency = zoneState.findAssignedEmergency(vehicle.getId()).orElseThrow(() -> new IllegalStateException("No emergency found for local vehicle on scene: " + vehicle.getId().value()));
                handleArrivalOnScene(emergency, vehicle.getCategory(), vehicle.getId(), arrivalTime);
            }
        } else { // è arrivato alla base
            log.info("Vehicle {} back at base", vehicle.getId().value());
            vehicle.setDestination(null);
            vehicleRepository.delete(vehicle.getId());
        }
    }

    // notifica l'initiator che il veicolo prestato è arrivato sull'emergenza; se l'initiator rifiuta l'arrivo (il veicolo non serve), l'intervento termina subito e il veicolo torna alla base
    void notifyBorrowedArrival(Vehicle vehicle, ActiveLoan loan) {
        ArrivedOnScene arrivalMessage = new ArrivedOnScene(loan.emergencyId(), vehicle.getId(), loan.category(), zoneState.getZoneId());
        loanNodeClient.notifyArrival(loan.requesterZoneId(), arrivalMessage, () -> scheduleBorrowedCompletion(vehicle.getId(), System.currentTimeMillis()));
    }

    // salva periodicamente le informazioni dei veicoli nel db, così da ricostruirli in caso di crash
    public void startCheckpointing() {
        vertx.setPeriodic(CHECKPOINT_INTERVAL_MS, id -> checkpointAllVehicles());
    }

    private void checkpointAllVehicles() {
        for (Vehicle vehicle : zoneState.getVehicles()) {
            if (vehicle.getStatus() == VehicleStatus.RESERVED || vehicle.isAtBase()) { // se i veicoli sono RESERVED o in base, allora non c'è necessità di salvarne le informazioni, perchè sono fermi
                vehicleRepository.delete(vehicle.getId());
            } else { // se il veicolo è AVAILABLE non in base
                Optional<ActiveLoan> loan = zoneState.getActiveLoan(vehicle.getId());
                vehicleRepository.save(vehicle.getId(), vehicle.getStatus(), vehicle.getPosition(), vehicle.getDestination(), loan.orElse(null), onSceneTimes.startedAt(vehicle.getId()), onSceneTimes.deadline(vehicle.getId())); // salva il checkpoint del veicolo nel db, così da ripristinarlo in caso di crash
            }
        }
    }

    // initiator

    // gestisce il completamento dell'intervento dei veicoli
    public void handleArrivalOnScene(Emergency emergency, VehicleCategory category, VehicleId vehicleId, long arrivalTimeForDeadline) {
        List<VehicleId> arrived = zoneState.registerArrivalOnScene(emergency.getId(), category, vehicleId);
        if (zoneState.isOnSceneGroupComplete(emergency, category, arrived)) { // se sono arrivati tutti i veicoli sull'emergenza
            completeOnSceneGroup(emergency, category, arrived, arrivalTimeForDeadline);
        }
    }

    // il gruppo è completo: fissa la scadenza condivisa, avvia il timer per i locali, notifica la deadline ai contractor dei veicoli presi in prestito
    private void completeOnSceneGroup(Emergency emergency, VehicleCategory category, List<VehicleId> arrived, long completingArrivalTime) {
        long deadlineMillis = completingArrivalTime + ON_SCENE_DURATION_MS; // orario di completamento dell'intervento
        log.info("All {} vehicle(s) ({}) on scene for emergency {}: intervention ends in {} ms", arrived.size(), category, emergency.getId().value(), deadlineMillis - System.currentTimeMillis());
        zoneState.saveOnSceneGroupCompletion(emergency, category, arrived, deadlineMillis, onSceneTimes::startedAt); // salva nel db, in un'unica transazione, la scadenza dei veicoli locali e dei veicoli prestati e la fine del gruppo di arrivi sull'emergenza
        for (VehicleId vehicleId : arrived) { // per ogni veicolo arrivato sull'emergenza
            if (zoneState.hasVehicle(vehicleId)) { // se il veicolo è locale
                onSceneTimes.setDeadline(vehicleId, deadlineMillis); // registra il tempo di fine intervento del veicolo
                Vehicle groupVehicle = zoneState.getVehicle(vehicleId);
                long delay = Math.max(1, deadlineMillis - System.currentTimeMillis()); // converte l'orario di completamento dell'intervento in una durata (in ms - la funzione è necessaria perchè deadlineMillis è un orario precedente, quindi la sottrazione può dare risultato negativo)
                vertx.setTimer(delay, id -> onInterventionComplete(groupVehicle)); // imposta il timer dopo il quale il veicolo completa l'emergenza
            } else { // se il veicolo è stato prestato
                ZoneId contractorZoneId = zoneState.getBorrowedVehicleContractorZone(vehicleId, emergency.getId()).orElseThrow(() -> new IllegalStateException("No contractor zone found for borrowed vehicle: " + vehicleId.value()));
                OnSceneDeadline deadlineMessage = new OnSceneDeadline(emergency.getId(), vehicleId, deadlineMillis);
                loanNodeClient.notifyDeadline(contractorZoneId, deadlineMessage, () -> zoneState.markDeadlineAcked(emergency.getId(), vehicleId)); // notifica al contractor il tempo di completamento dell'intervento del veicolo prestato; quando il contractor lo riceve salva l'ack nel db
            }
        }
    }

    // contractor

    // riceve dall'initiator il tempo di completamento dell'intervento del veicolo
    public void scheduleBorrowedCompletion(VehicleId vehicleId, long deadlineMillis) {
        Vehicle vehicle = zoneState.getVehicle(vehicleId);
        if (vehicle.getStatus() == VehicleStatus.ON_SCENE && !onSceneTimes.hasDeadline(vehicleId)) { // se il veicolo è sulla scena e la scadenza non è stata già fissata
            onSceneTimes.setDeadline(vehicleId, deadlineMillis); // registra il tempo di fine intervento del veicolo
            vehicleRepository.save(vehicleId, VehicleStatus.ON_SCENE, vehicle.getPosition(), null, zoneState.getActiveLoan(vehicleId).orElse(null), onSceneTimes.startedAt(vehicleId), deadlineMillis); // salva le info del veicolo
            long delay = Math.max(1, deadlineMillis - System.currentTimeMillis()); // converte l'orario di completamento dell'intervento in una durata (in ms - la funzione è necessaria perchè deadlineMillis è un orario precedente, quindi la sottrazione può dare risultato negativo)
            vertx.setTimer(delay, id -> onInterventionComplete(vehicle)); // imposta il timer dopo il quale il veicolo completa l'emergenza
        }
    }

    // gestisce la fine dell'intervento sull'emergenza
    void onInterventionComplete(Vehicle vehicle) {
        if (vehicle.getStatus() == VehicleStatus.ON_SCENE) {
            log.info("Vehicle {} ({}) completed its intervention", vehicle.getId().value(), vehicle.getCategory());
            onSceneTimes.clear(vehicle.getId()); // l'intervento è concluso, non serve più tracciare il tempo di fine intervento
            if (zoneState.hasActiveLoan(vehicle.getId())) { // se il veicolo è stato prestato
                ActiveLoan loan = zoneState.getActiveLoan(vehicle.getId()).orElseThrow(() -> new IllegalStateException("No active loan found for borrowed vehicle completing intervention: " + vehicle.getId().value()));
                zoneState.savePendingLoan(vehicle.getId()); // salva il prestito nel db (per notificare l'initiator in caso di crash)
                zoneState.closeActiveLoan(vehicle.getId()); // termina il prestito in corso: il veicolo può essere riassegnato dalla propria zona
                prepareForReturn(vehicle, null); // il veicolo torna alla base
                InterventionCompleted completionMessage = new InterventionCompleted(loan.emergencyId(), vehicle.getId(), loan.category());
                loanNodeClient.notifyCompletion(loan.requesterZoneId(), completionMessage, () -> zoneState.deletePendingLoan(vehicle.getId(), loan.emergencyId())); // notifica all'initiator il completamento dell'intervento del veicolo prestato
            } else { // se il veicolo non era stato prestato
                Emergency emergency = zoneState.findAssignedEmergency(vehicle.getId()).orElseThrow(() -> new IllegalStateException("No emergency found for local vehicle completing intervention: " + vehicle.getId().value()));
                emergency.markVehicleCompleted(vehicle.getId());
                prepareForReturn(vehicle, emergency);
            }
            localAssignment.handleVehicleAvailable(vehicle.getCategory()); // esegue le fasi 1, 2 quando si libera un veicolo + attiva i backup rilasciando quelli in eccesso
        }
    }

    // prepara il ritorno del veicolo alla base
    private void prepareForReturn(Vehicle vehicle, Emergency completedEmergency) {
        ActiveLoan loan = zoneState.getActiveLoan(vehicle.getId()).orElse(null);
        if (completedEmergency != null) { // veicolo locale: viene salvato nel db sia il veicolo liberato che l'emergenza completata
            zoneState.saveVehicleAndEmergencies(vehicle.getId(), VehicleStatus.AVAILABLE, vehicle.getPosition(), vehicle.getBasePosition(), loan, null, null, completedEmergency);
        } else { // veicolo prestato: viene salvato nel db solo il veicolo liberato
            vehicleRepository.save(vehicle.getId(), VehicleStatus.AVAILABLE, vehicle.getPosition(), vehicle.getBasePosition(), loan, null, null);
        }
        vehicle.setDestination(vehicle.getBasePosition());
        vehicle.setStatus(VehicleStatus.AVAILABLE);
    }
}