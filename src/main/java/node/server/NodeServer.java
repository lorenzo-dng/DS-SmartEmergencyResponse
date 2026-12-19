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

    @Override
    public Future<?> start() {
        recoverNode();
        lifecycleManager.start();
        lifecycleManager.startCheckpointing();
        return startHttpServer();
    }

    private void recoverNode() {
        recovery.recoverAfterCrash();
        emergencyDispatcher.resendUnconfirmedResolutions();
        emergencyDispatcher.redispatchUncoveredEmergencies();
    }

    private Future<?> startHttpServer() {
        Router router = Router.router(vertx);
        router.route().handler(BodyHandler.create());

        router.get(Routes.HEALTH).handler(this::handleHealth);
        router.get(Routes.SNAPSHOT).handler(this::handleSnapshot);
        router.post(Routes.EMERGENCIES).handler(this::handleNewEmergency);
        router.post(Routes.CALL_FOR_PROPOSAL).handler(this::handleCallForProposal);
        router.post(Routes.RESOLUTION).handler(this::handleContractResolution);
        router.post(Routes.ARRIVED_ON_SCENE).handler(this::handleArrivedOnScene);
        router.post(Routes.ON_SCENE_DEADLINE).handler(this::handleOnSceneDeadline);
        router.post(Routes.INTERVENTION_COMPLETED).handler(this::handleInterventionCompleted);

        return vertx.createHttpServer().requestHandler(router).listen(port);
    }

    private void handleHealth(RoutingContext ctx) {
        ctx.response().putHeader("content-type", "text/plain").end("OK");
    }

    private void handleSnapshot(RoutingContext ctx) {
        ctx.response().putHeader("content-type", "application/json").end(ZoneSnapshotFactory.create(zoneState).encode());
    }

    private void handleNewEmergency(RoutingContext ctx) {
        EmergencyRequest request;
        try {
            request = EmergencyRequest.fromJson(ctx.body().asJsonObject());
        } catch (IllegalArgumentException | DecodeException e) {
            ctx.response().setStatusCode(HttpStatus.BAD_REQUEST).putHeader("content-type", "text/plain").end("Invalid request: " + e.getMessage());
            return;
        }
        Optional<Emergency> existing = zoneState.findOpenEmergencyNear(request.type(), request.position());
        if (existing.isPresent()) {
            registerRequest(existing.get(), request);
            respondWithEmergencyId(ctx, HttpStatus.OK, existing.get());
        } else {
            respondWithEmergencyId(ctx, HttpStatus.CREATED, createEmergency(request));
        }
    }

    private void registerRequest(Emergency emergency, EmergencyRequest request) {
        emergency.updateRequest(request.triage().severity(), request.triage().vehiclesNeeded(), zoneState.categoriesOnScene(emergency));
        log.info("Report merged into emergency {}: severity now {}, requires {}", emergency.getId().value(), emergency.getSeverity(), emergency.getRequiredVehicles());
        zoneState.saveEmergency(emergency);
        localAssignment.handleUpdatedEmergency(emergency);
    }

    private Emergency createEmergency(EmergencyRequest request) {
        Emergency emergency = new Emergency(new EmergencyId(UUID.randomUUID().toString()), request.type(), request.position(), zoneState.getZoneId());
        emergency.setSeverity(request.triage().severity());
        emergency.setRequiredVehicles(request.triage().vehiclesNeeded());
        zoneState.addEmergency(emergency);
        log.info("New emergency {} ({}, {}) at {}: requires {}", emergency.getId().value(), emergency.getType(), emergency.getSeverity(), emergency.getPosition(), emergency.getRequiredVehicles());
        emergencyDispatcher.dispatch(emergency).onFailure(err -> log.error("Dispatch failed for emergency {}", emergency.getId().value(), err));
        return emergency;
    }

    private void respondWithEmergencyId(RoutingContext ctx, int statusCode, Emergency emergency) {
        ctx.response().setStatusCode(statusCode).putHeader("content-type", "application/json").end(new JsonObject().put("emergencyId", emergency.getId().value()).encode());
    }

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

    private void handleContractResolution(RoutingContext ctx) {
        ContractResolution resolution = ContractResolution.fromJson(ctx.body().asJsonObject());
        ResolutionOutcome outcome = contractor.resolve(resolution);
        log.info("Resolution received from zone {} for emergency {} ({}): {} vehicle(s) confirmed, outcome {}", resolution.requesterZoneId().value(), resolution.emergencyId().value(), resolution.category(), resolution.confirmedVehicleIds().size(), outcome);
        switch (outcome) {
            case ACTIVATED, ALREADY_ACTIVATED -> ctx.response().setStatusCode(HttpStatus.NO_CONTENT).end();
            case EXPIRED -> ctx.response().setStatusCode(HttpStatus.EXPIRED).end();
        }
    }

    private void handleArrivedOnScene(RoutingContext ctx) {
        ArrivedOnScene notification = ArrivedOnScene.fromJson(ctx.body().asJsonObject());
        log.info("Arrival received from zone {}: vehicle {} on emergency {}", notification.contractorZoneId().value(), notification.vehicleId().value(), notification.emergencyId().value());
        Optional<Emergency> emergency = zoneState.getEmergency(notification.emergencyId());
        if (emergency.isEmpty()) {
            log.warn("Arrival for unknown or closed emergency {}: rejected", notification.emergencyId().value());
            ctx.response().setStatusCode(HttpStatus.CONFLICT).end();
        } else {
            ArrivalOutcome outcome = zoneState.admitArrival(emergency.get(), notification.vehicleId(), notification.category(), notification.contractorZoneId());
            log.info("Arrival of vehicle {} on emergency {}: {}", notification.vehicleId().value(), notification.emergencyId().value(), outcome);
            switch (outcome) {
                case ADMITTED -> {
                    lifecycleManager.handleArrivalOnScene(emergency.get(), notification.category(), notification.vehicleId(), System.currentTimeMillis());
                    ctx.response().setStatusCode(HttpStatus.NO_CONTENT).end();
                }
                case ALREADY_REGISTERED -> ctx.response().setStatusCode(HttpStatus.NO_CONTENT).end();
                case REJECTED -> ctx.response().setStatusCode(HttpStatus.CONFLICT).end();
            }
        }
    }

    private void handleOnSceneDeadline(RoutingContext ctx) {
        OnSceneDeadline notification = OnSceneDeadline.fromJson(ctx.body().asJsonObject());
        log.info("Deadline received for vehicle {} (emergency {}): intervention ends in {} ms", notification.vehicleId().value(), notification.emergencyId().value(), notification.deadlineMillis() - System.currentTimeMillis());
        lifecycleManager.scheduleBorrowedCompletion(notification.vehicleId(), notification.deadlineMillis());
        ctx.response().setStatusCode(HttpStatus.NO_CONTENT).end();
    }

    private void handleInterventionCompleted(RoutingContext ctx) {
        InterventionCompleted notification = InterventionCompleted.fromJson(ctx.body().asJsonObject());
        log.info("Completion received: vehicle {} finished emergency {}", notification.vehicleId().value(), notification.emergencyId().value());
        Optional<Emergency> emergency = zoneState.getEmergency(notification.emergencyId());
        if (emergency.isPresent()) {
            emergency.get().markVehicleCompleted(notification.vehicleId());
            zoneState.removeBorrowedVehicle(notification.vehicleId(), notification.emergencyId());
            zoneState.saveEmergency(emergency.get());
        }
        ctx.response().setStatusCode(HttpStatus.NO_CONTENT).end();
    }
}