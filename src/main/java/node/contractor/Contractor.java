package node.contractor;

import communication.contractnet.CallForProposal;
import communication.contractnet.ContractResolution;
import communication.contractnet.ProposalSubmission;
import communication.contractnet.VehicleOffer;
import domain.common.Position;
import domain.emergency.EmergencyId;
import domain.utils.GeoUtils;
import domain.vehicle.Vehicle;
import domain.vehicle.VehicleCategory;
import domain.vehicle.VehicleId;
import domain.vehicle.VehicleStatus;
import io.vertx.core.Vertx;
import node.persistence.ActiveLoan;
import node.persistence.VehicleRepository;
import node.zone.AssignmentCosts;
import node.zone.ZoneState;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.*;

// contractor: offre e prenota i veicoli della zona su richiesta di un initiator, poi li attiva o li rilascia in base all'esito della negoziazione
public class Contractor {

    private final ZoneState zoneState;
    private final VehicleRepository vehicleRepository;
    private final Vertx vertx;
    private final int reservationTimeoutMs; // dopo questo tempo senza esito dall'initiator, i veicoli prenotati tornano liberi
    private final Map<NegotiationKey, PendingReservation> pendingReservations; // veicoli prenotati per una negoziazione, in attesa dell'esito

    private record PendingReservation(List<VehicleId> vehicleIds, Position emergencyPosition) {
    } // chiave che unisce i veicoli prenotati e la posizione dell'emergenza di una zona vicina

    private static final Logger log = LoggerFactory.getLogger(Contractor.class);

    /*
    chiave per distinguere le richieste di veicoli su una stessa emergenza (un'emergenza può richiedere diverse categorie di veicoli)
    id emergenza + categoria perche solo uno dei due non basta: ogni richiesta di una categoria è una richiesta diversa, dopo la quale il contractor mette in pending alcuni veicoli.
        - senza id emergenza, una seconda richiesta della stessa categoria ma per un'emergenza separata sovrascriverebbe i veicoli pending dell'emergenza precedente
        - senza categoria, una seconda richiesta di una categoria diversa della stessa emergenza sovrascriverebbe i veicoli pending della categoria precedente
    */
    private record NegotiationKey(EmergencyId emergencyId, VehicleCategory category) {
    }

    public Contractor(ZoneState zoneState, VehicleRepository vehicleRepository, Vertx vertx, int reservationTimeoutMs) {
        this.zoneState = zoneState;
        this.vehicleRepository = vehicleRepository;
        this.vertx = vertx;
        this.reservationTimeoutMs = reservationTimeoutMs;
        this.pendingReservations = new HashMap<>();
    }

    // call for proposal -> propose: cerca i veicoli disponibili più vicini della categoria richiesta, li prenota temporaneamente e risponde con una ProposalSubmission
    public Optional<ProposalSubmission> propose(CallForProposal cfp) {
        List<Vehicle> available = zoneState.getAvailableVehicles(cfp.requiredVehicleCategory()); // recupera dalla propria zona tutti i veicoli AVAILABLE della categoria richiesta
        List<Vehicle> selected = selectVehiclesToOffer(cfp, available); // sceglie i veicoli da offrire all'initiator
        if (selected.isEmpty()) { // se non è stato trovato nessun veicolo
            return Optional.empty();
        }
        List<VehicleOffer> offers = reserveVehicles(cfp, selected); // prenota i veicoli scelti
        return Optional.of(new ProposalSubmission(cfp.emergencyId(), cfp.requiredVehicleCategory(), zoneState.getZoneId(), offers, available.size())); // available.size() è la flotta disponibile totale per questa categoria
    }

    // contract resolution -> accept/reject: i veicoli confermati vengono attivati, tutti gli altri riservati per questa emergenza vengono rilasciati
    public ResolutionOutcome resolve(ContractResolution resolution) {
        NegotiationKey key = new NegotiationKey(resolution.emergencyId(), resolution.category());
        PendingReservation reservation = pendingReservations.remove(key); // null se la prenotazione è scaduta o già gestita
        if (reservation != null) { // se la prenotazione esiste ancora (se l'initiator comunica entro il timer)
            applyResolution(resolution, reservation); // attiva i veicoli confermati verso la posizione dell'emergenza
            return ResolutionOutcome.ACTIVATED;
        }
        if (isAlreadyActivated(resolution)) { // se la conferma era già stata elaborata, oppure non è stato confermato nessun veicolo
            return ResolutionOutcome.ALREADY_ACTIVATED;
        }
        // prenotazione scaduta
        log.warn("ContractResolution arrived too late for emergency {} ({}): reservation already timed out", resolution.emergencyId().value(), resolution.category());
        return ResolutionOutcome.EXPIRED;
    }

    // prenota i veicoli scelti (RESERVED), registra la prenotazione e la posizione dell'emergenza (utili per resolve) e avvia il timer di sicurezza; restituisce le offerte da inviare all'initiator
    private List<VehicleOffer> reserveVehicles(CallForProposal cfp, List<Vehicle> selected) {
        List<VehicleOffer> offers = new ArrayList<>();
        List<VehicleId> reservedIds = new ArrayList<>();
        for (Vehicle vehicle : selected) { // per ogni veicolo della lista ottenuta
            vehicle.setStatus(VehicleStatus.RESERVED);
            log.info("Vehicle {} reserved for emergency {}", vehicle.getId().value(), cfp.emergencyId().value());
            double distance = GeoUtils.haversine(vehicle.getPosition(), cfp.emergencyPosition()); // calcola la distanza rispetto all'emergenza
            offers.add(new VehicleOffer(vehicle.getId(), distance)); // aggiunge informazioni (id veicolo + distanza) a una lista
            reservedIds.add(vehicle.getId()); // aggiunge l'id del veicolo alla lista dedicata
        }
        NegotiationKey key = new NegotiationKey(cfp.emergencyId(), cfp.requiredVehicleCategory());
        pendingReservations.put(key, new PendingReservation(reservedIds, cfp.emergencyPosition())); // aggiunge il veicolo alla lista dei veicoli riservati
        scheduleReservationTimeout(key); // avvia il timer di sicurezza
        return offers;
    }

    // gestione del timeout: l'initiator è crashato/irraggiungibile, quindi i veicoli prenotati tornano liberi
    private void scheduleReservationTimeout(NegotiationKey key) {
        vertx.setTimer(reservationTimeoutMs, timerId -> { // se il timer è trascorso
            PendingReservation expired = pendingReservations.remove(key); // rimuove i veicoli prenotati (se non gia rimossi da un ContractResolution precedente)
            if (expired != null) { // se esistevano veicoli riservati
                for (VehicleId vehicleId : expired.vehicleIds()) { // scorre tutti i veicoli (di una specifica categoria) che erano riservati per questa emergenza
                    zoneState.getVehicle(vehicleId).setStatus(VehicleStatus.AVAILABLE); // li libera
                }
                log.warn("Reservation timed out for emergency {} ({}): released {} vehicle(s), initiator presumed unreachable", key.emergencyId().value(), key.category(), expired.vehicleIds().size());
            }
        });
    }

    // sceglie i veicoli da offrire: tra quelli disponibili tiene solo i veicoli idonei, poi li ordina e prende il numero richiesto
    private List<Vehicle> selectVehiclesToOffer(CallForProposal cfp, List<Vehicle> available) {
        return available.stream()
                .filter(vehicle -> isEligible(vehicle, cfp))
                .sorted(Comparator.comparingDouble((Vehicle vehicle) -> GeoUtils.haversine(vehicle.getPosition(), cfp.emergencyPosition())) // ordina per distanza crescente (in km) dall'emergenza
                        .thenComparingInt(vehicle -> vehicle.getId().value().hashCode())) // tie-breaker finale in caso di parità totale
                .limit(cfp.requiredCount()) // prende i veicoli nel numero richiesto
                .toList();
    }

    // attiva i veicoli confermati e rilascia gli altri veicoli riservati
    private void applyResolution(ContractResolution resolution, PendingReservation reservation) {
        for (VehicleId vehicleId : reservation.vehicleIds()) { // per ogni veicolo
            Vehicle vehicle = zoneState.getVehicle(vehicleId);
            if (resolution.confirmedVehicleIds().contains(vehicleId)) { // se il veicolo è stato confermato
                Position destination = reservation.emergencyPosition();
                ActiveLoan loan = new ActiveLoan(resolution.emergencyId(), resolution.requesterZoneId(), resolution.category());
                vehicleRepository.save(vehicleId, VehicleStatus.EN_ROUTE, vehicle.getPosition(), destination, loan, null, null); // salva il checkpoint del veicolo con l'informazione del prestito nel db, così da ripristinarlo in caso di crash
                vehicle.setStatus(VehicleStatus.EN_ROUTE);
                vehicle.setDestination(destination);
                log.info("Vehicle {} activated as loan to zone {} for emergency {}", vehicleId.value(), resolution.requesterZoneId().value(), resolution.emergencyId().value());
                zoneState.addActiveLoan(vehicleId, resolution.emergencyId(), resolution.requesterZoneId(), resolution.category()); // salva l'attivazione del prestito
            } else { // se il veicolo non è stato confermato
                vehicle.setStatus(VehicleStatus.AVAILABLE);
                log.info("Vehicle {} released: not selected for emergency {}", vehicleId.value(), resolution.emergencyId().value());
            }
        }
    }

    // restituisce vero se tutti i veicoli confermati sono già stati attivati per l'emergenza oppure se non è stato confermato nessun veicolo
    private boolean isAlreadyActivated(ContractResolution resolution) {
        // scorre la collezione degli id dei veicoli confermati, per ogni veicolo cerca il prestito attivo, se il prestito attivo è presente controlla se l'id dell'emergenza coincide con quello di resolution (emergenza per cui si è svolta la negoziazione). Se anche sola una di queste verifiche (un veicolo) dovesse restituire false, restituisce false
        return resolution.confirmedVehicleIds().stream().allMatch(vehicleId -> zoneState.getActiveLoan(vehicleId).map(loan -> loan.emergencyId().equals(resolution.emergencyId())).orElse(false));
    }

    // verifica se un veicolo è idoneo a essere selezionato per l'emergenza: se richiesto (cfp.strictDistanceLimit()), la raggiunge entro la soglia di distanza
    private boolean isEligible(Vehicle vehicle, CallForProposal cfp) {
        double distance = GeoUtils.haversine(vehicle.getPosition(), cfp.emergencyPosition());
        return !cfp.strictDistanceLimit() || GeoUtils.estimatedArrivalMinutes(distance, cfp.requiredVehicleCategory()) <= AssignmentCosts.TOO_FAR_THRESHOLD_MIN;
    }
}