package node.server;

import communication.common.HttpStatus;
import communication.common.Routes;
import communication.contractnet.CallForProposal;
import communication.contractnet.ContractResolution;
import communication.contractnet.ProposalSubmission;
import communication.emergency.EmergencyRequest;
import communication.loan.ArrivedOnScene;
import communication.loan.InterventionCompleted;
import communication.loan.OnSceneDeadline;
import domain.emergency.Emergency;
import domain.emergency.EmergencyId;
import io.vertx.core.Future;
import io.vertx.core.VerticleBase;
import io.vertx.core.json.DecodeException;
import io.vertx.core.json.JsonObject;
import io.vertx.ext.web.Router;
import io.vertx.ext.web.RoutingContext;
import io.vertx.ext.web.handler.BodyHandler;
import node.contractor.Contractor;
import node.contractor.ResolutionOutcome;
import node.vehicle.VehicleLifecycleManager;
import node.vehicle.VehicleRecovery;
import node.zone.ArrivalOutcome;
import node.zone.EmergencyDispatcher;
import node.zone.LocalAssignment;
import node.zone.ZoneState;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.Optional;
import java.util.UUID;

// server http del nodo
public class NodeServer extends VerticleBase {

    private final int port;
    private final ZoneState zoneState;
    private final LocalAssignment localAssignment;
    private final Contractor contractor;
    private final VehicleLifecycleManager lifecycleManager;
    private final EmergencyDispatcher emergencyDispatcher;
    private final VehicleRecovery recovery;
    private static final Logger log = LoggerFactory.getLogger(NodeServer.class);

    public NodeServer(int port, ZoneState zoneState, LocalAssignment localAssignment, Contractor contractor, VehicleLifecycleManager lifecycleManager, EmergencyDispatcher emergencyDispatcher, VehicleRecovery recovery) {
        this.port = port;
        this.zoneState = zoneState;
        this.localAssignment = localAssignment;
        this.contractor = contractor;
        this.lifecycleManager = lifecycleManager;
        this.emergencyDispatcher = emergencyDispatcher;
        this.recovery = recovery;
    }

    // avvia il nodo
    @Override
    public Future<?> start() {
        recoverNode();
        lifecycleManager.start(); // avvia la navigazione dei veicoli in movimento
        lifecycleManager.startCheckpointing(); // avvia il salvataggio periodico dei checkpoint dei veicoli
        return startHttpServer(); // avvia il server
    }

    // ripristina il nodo dopo un crash
    private void recoverNode() {
        recovery.recoverAfterCrash(); // ricostruisce il comportamento dei veicoli durante il crash e rinvia ai vicini completamenti e scadenze non confermati
        emergencyDispatcher.resendUnconfirmedResolutions(); // l'initiator rinvia ai contractor le conferme non ancora ricevute (fase 3)
        emergencyDispatcher.redispatchUncoveredEmergencies(); // riprende la gestione delle emergenze rimaste scoperte
    }

    // avvia il server http del nodo
    private Future<?> startHttpServer() {
        Router router = Router.router(vertx); // router che definisce quali richieste il server deve gestire
        router.route().handler(BodyHandler.create()); // necessario per poter leggere il body delle richieste POST

        // rotte
        router.get(Routes.HEALTH).handler(this::handleHealth);
        router.get(Routes.SNAPSHOT).handler(this::handleSnapshot);
        router.post(Routes.EMERGENCIES).handler(this::handleNewEmergency);
        router.post(Routes.CALL_FOR_PROPOSAL).handler(this::handleCallForProposal);
        router.post(Routes.RESOLUTION).handler(this::handleContractResolution);
        router.post(Routes.ARRIVED_ON_SCENE).handler(this::handleArrivedOnScene);
        router.post(Routes.ON_SCENE_DEADLINE).handler(this::handleOnSceneDeadline);
        router.post(Routes.INTERVENTION_COMPLETED).handler(this::handleInterventionCompleted);

        // crea e avvia il server http vertx in ascolto sulla porta indicata
        return vertx.createHttpServer().requestHandler(router).listen(port);
    }

    // risponde OK se il nodo è in esecuzione
    private void handleHealth(RoutingContext ctx) {
        ctx.response().putHeader("content-type", "text/plain").end("OK");
    }

    // restituisce lo stato corrente della zona (per la gui)
    private void handleSnapshot(RoutingContext ctx) {
        ctx.response().putHeader("content-type", "application/json").end(ZoneSnapshotFactory.create(zoneState).encode());
    }

    // initiator

    // gestisce la segnalazione di una nuova emergenza: legge e valida la richiesta (con il triage); se esiste già un'emergenza aperta della stessa categoria nelle vicinanze la segnalazione è una seconda osservazione di quella emergenza, altrimenti registra una nuova emergenza
    private void handleNewEmergency(RoutingContext ctx) {
        EmergencyRequest request;
        try {
            request = EmergencyRequest.fromJson(ctx.body().asJsonObject());
        } catch (IllegalArgumentException | DecodeException e) { // se la richiesta non è valida (campo mancante, valore non valido, json malformato)
            ctx.response().setStatusCode(HttpStatus.BAD_REQUEST).putHeader("content-type", "text/plain").end("Invalid request: " + e.getMessage());
            return;
        }
        Optional<Emergency> existing = zoneState.findOpenEmergencyNear(request.type(), request.position()); // cerca un'emergenza già aperta della stessa categoria nelle vicinanze
        if (existing.isPresent()) { // se esiste
            registerRequest(existing.get(), request);
            respondWithEmergencyId(ctx, HttpStatus.OK, existing.get()); // risponde con l'id dell'emergenza già esistente
        } else { // altrimenti è una nuova emergenza
            respondWithEmergencyId(ctx, HttpStatus.CREATED, createEmergency(request)); // risponde con l'id della nuova emergenza
        }
    }

    // registra la segnalazione come seconda osservazione di un'emergenza già aperta: aggiorna gravità (media) e veicoli richiesti, e tenta di assegnare gli eventuali veicoli aggiuntivi (fasi 1 e 2)
    private void registerRequest(Emergency emergency, EmergencyRequest request) {
        emergency.updateRequest(request.triage().severity(), request.triage().vehiclesNeeded(), zoneState.categoriesOnScene(emergency));
        log.info("Report merged into emergency {}: severity now {}, requires {}", emergency.getId().value(), emergency.getSeverity(), emergency.getRequiredVehicles());
        zoneState.saveEmergency(emergency); // salva l'emergenza aggiornata nel db
        localAssignment.handleUpdatedEmergency(emergency); // aggiorna l'emergenza
    }

    // crea la nuova emergenza e avvia le fasi 1, 2, 3
    private Emergency createEmergency(EmergencyRequest request) {
        Emergency emergency = new Emergency(new EmergencyId(UUID.randomUUID().toString()), request.type(), request.position(), zoneState.getZoneId());
        emergency.setSeverity(request.triage().severity()); // gravità determinata dal triage
        emergency.setRequiredVehicles(request.triage().vehiclesNeeded()); // veicoli richiesti determinati dal triage
        zoneState.addEmergency(emergency); // registra l'emergenza e la salva nel db
        log.info("New emergency {} ({}, {}) at {}: requires {}", emergency.getId().value(), emergency.getType(), emergency.getSeverity(), emergency.getPosition(), emergency.getRequiredVehicles());
        emergencyDispatcher.dispatch(emergency).onFailure(err -> log.error("Dispatch failed for emergency {}", emergency.getId().value(), err)); // avvia le fasi 1, 2, 3
        return emergency;
    }

    // risponde con l'id dell'emergenza
    private void respondWithEmergencyId(RoutingContext ctx, int statusCode, Emergency emergency) {
        ctx.response().setStatusCode(statusCode).putHeader("content-type", "application/json").end(new JsonObject().put("emergencyId", emergency.getId().value()).encode());
    }

    // contractor

    // gestisce una CallForProposal ricevuta da un initiator: risponde con una ProposalSubmission, o con 204 se non ha veicoli da offrire
    private void handleCallForProposal(RoutingContext ctx) {
        CallForProposal cfp = CallForProposal.fromJson(ctx.body().asJsonObject());
        log.info("CFP received from zone {} for emergency {} ({} x {})", cfp.requesterZoneId().value(), cfp.emergencyId().value(), cfp.requiredCount(), cfp.requiredVehicleCategory());
        Optional<ProposalSubmission> proposal = contractor.propose(cfp);
        if (proposal.isPresent()) {
            log.info("Proposal sent for emergency {}: {} vehicle(s) reserved", cfp.emergencyId().value(), proposal.get().vehicleOffers().size());
            ctx.response().putHeader("content-type", "application/json").end(proposal.get().toJson().encode());
        } else {
            log.info("No vehicle to offer for emergency {}", cfp.emergencyId().value());
            ctx.response().setStatusCode(HttpStatus.NO_CONTENT).end();
        }
    }

    // riceve l'esito conclusivo di una negoziazione
    private void handleContractResolution(RoutingContext ctx) {
        ContractResolution resolution = ContractResolution.fromJson(ctx.body().asJsonObject());
        ResolutionOutcome outcome = contractor.resolve(resolution);
        log.info("Resolution received from zone {} for emergency {} ({}): {} vehicle(s) confirmed, outcome {}", resolution.requesterZoneId().value(), resolution.emergencyId().value(), resolution.category(), resolution.confirmedVehicleIds().size(), outcome);
        switch (outcome) {
            case ACTIVATED, ALREADY_ACTIVATED -> ctx.response().setStatusCode(HttpStatus.NO_CONTENT).end(); // ack
            case EXPIRED -> ctx.response().setStatusCode(HttpStatus.EXPIRED).end(); // la prenotazione non esiste più
        }
    }

    // initiator

    // gestisce la ricezione della notifica di arrivo di un veicolo sull'emergenza
    private void handleArrivedOnScene(RoutingContext ctx) {
        ArrivedOnScene notification = ArrivedOnScene.fromJson(ctx.body().asJsonObject());
        log.info("Arrival received from zone {}: vehicle {} on emergency {}", notification.contractorZoneId().value(), notification.vehicleId().value(), notification.emergencyId().value());
        Optional<Emergency> emergency = zoneState.getEmergency(notification.emergencyId());
        if (emergency.isEmpty()) { // se l'emergenza non è più aperta (il veicolo che è arrivato non era previsto, e nel frattempo l'emergenza è stata coperta dalla fase 1,2)
            log.warn("Arrival for unknown or closed emergency {}: rejected", notification.emergencyId().value());
            ctx.response().setStatusCode(HttpStatus.CONFLICT).end(); // invia una risposta negativa
        } else { // altrimenti
            ArrivalOutcome outcome = zoneState.admitArrival(emergency.get(), notification.vehicleId(), notification.category(), notification.contractorZoneId()); // verifica se accettare o meno l'arrivo del veicolo
            log.info("Arrival of vehicle {} on emergency {}: {}", notification.vehicleId().value(), notification.emergencyId().value(), outcome);
            switch (outcome) {
                case ADMITTED -> {
                    lifecycleManager.handleArrivalOnScene(emergency.get(), notification.category(), notification.vehicleId(), System.currentTimeMillis());
                    ctx.response().setStatusCode(HttpStatus.NO_CONTENT).end(); // invia una risposta positiva (ack)
                }
                case ALREADY_REGISTERED ->
                        ctx.response().setStatusCode(HttpStatus.NO_CONTENT).end(); // notifica duplicata (il contractor non ha ricevuto ancora l'ack)
                case REJECTED ->
                        ctx.response().setStatusCode(HttpStatus.CONFLICT).end(); // invia una risposta negativa (il contractor libera il veicolo)
            }
        }
    }

    // contractor

    // gestisce la ricezione della notifica del tempo di completamento previsto per il veicolo prestato
    private void handleOnSceneDeadline(RoutingContext ctx) {
        OnSceneDeadline notification = OnSceneDeadline.fromJson(ctx.body().asJsonObject());
        log.info("Deadline received for vehicle {} (emergency {}): intervention ends in {} ms", notification.vehicleId().value(), notification.emergencyId().value(), notification.deadlineMillis() - System.currentTimeMillis());
        lifecycleManager.scheduleBorrowedCompletion(notification.vehicleId(), notification.deadlineMillis());
        ctx.response().setStatusCode(HttpStatus.NO_CONTENT).end(); // invia una risposta positiva (ack)
    }

    // initiator

    // gestisce la ricezione della notifica di completamento dell'intervento del veicolo prestato
    private void handleInterventionCompleted(RoutingContext ctx) {
        InterventionCompleted notification = InterventionCompleted.fromJson(ctx.body().asJsonObject());
        log.info("Completion received: vehicle {} finished emergency {}", notification.vehicleId().value(), notification.emergencyId().value());
        Optional<Emergency> emergency = zoneState.getEmergency(notification.emergencyId()); // recupera l'id dell'emergenza
        if (emergency.isPresent()) { // se l'emergenza è ancora aperta
            emergency.get().markVehicleCompleted(notification.vehicleId()); // segna che il veicolo ha completato l'intervento sull'emergenza
            zoneState.removeBorrowedVehicle(notification.vehicleId(), notification.emergencyId());
            zoneState.saveEmergency(emergency.get()); // salva lo stato aggiornato dell'emergenza nel db
        }
        ctx.response().setStatusCode(HttpStatus.NO_CONTENT).end(); // invia una risposta positiva (ack)
    }
}