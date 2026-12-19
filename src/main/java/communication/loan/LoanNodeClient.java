package communication.loan;

import communication.common.HttpStatus;
import communication.common.Routes;
import domain.zone.ZoneId;
import io.vertx.core.Vertx;
import io.vertx.core.json.JsonObject;
import io.vertx.ext.web.client.WebClient;
import io.vertx.ext.web.client.WebClientOptions;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.function.Function;
import java.util.function.IntConsumer;

public class LoanNodeClient {

    private final Vertx vertx;
    private final WebClient webClient;
    private final Function<ZoneId, String> addressResolver;
    private final int timeoutMs;
    private final int retryIntervalMs;
    private static final Logger log = LoggerFactory.getLogger(LoanNodeClient.class);

    public LoanNodeClient(Vertx vertx, Function<ZoneId, String> addressResolver, int timeoutMs, int retryIntervalMs) {
        this.vertx = vertx;
        this.webClient = WebClient.create(vertx, new WebClientOptions().setConnectTimeout(timeoutMs));
        this.addressResolver = addressResolver;
        this.timeoutMs = timeoutMs;
        this.retryIntervalMs = retryIntervalMs;
    }

    public void notifyArrival(ZoneId requesterZoneId, ArrivedOnScene message, Runnable onRejected) {
        log.info("Arrival sent to zone {}: vehicle {} on emergency {}", requesterZoneId.value(), message.vehicleId().value(), message.emergencyId().value());
        sendUntilAnswer(requesterZoneId, Routes.ARRIVED_ON_SCENE, message.toJson(), status -> {
            if (!HttpStatus.isSuccess(status)) {
                onRejected.run();
            }
        });
    }

    private void sendUntilAnswer(ZoneId zoneId, String path, JsonObject body, IntConsumer onAnswer) {
        String address = addressResolver.apply(zoneId);
        webClient.postAbs("http://" + address + path).timeout(timeoutMs).sendJsonObject(body)
                .onSuccess(response -> {
                    if (HttpStatus.isServerError(response.statusCode())) {
                        scheduleRetry(zoneId, path, body, onAnswer);
                    } else {
                        onAnswer.accept(response.statusCode());
                    }
                })
                .onFailure(err -> scheduleRetry(zoneId, path, body, onAnswer));
    }

    private void scheduleRetry(ZoneId zoneId, String path, JsonObject body, IntConsumer onAnswer) {
        log.warn("No definitive answer from zone {} for {}: retrying in {} ms", zoneId.value(), path, retryIntervalMs);
        vertx.setTimer(retryIntervalMs, id -> sendUntilAnswer(zoneId, path, body, onAnswer));
    }

    public void notifyDeadline(ZoneId contractorZoneId, OnSceneDeadline message, Runnable onAck) {
        log.info("Deadline sent to zone {}: vehicle {} on emergency {}", contractorZoneId.value(), message.vehicleId().value(), message.emergencyId().value());
        sendUntilAnswer(contractorZoneId, Routes.ON_SCENE_DEADLINE, message.toJson(), status -> ackOrLog(status, Routes.ON_SCENE_DEADLINE, onAck));
    }

    public void notifyCompletion(ZoneId requesterZoneId, InterventionCompleted message, Runnable onAck) {
        log.info("Completion sent to zone {}: vehicle {} on emergency {}", requesterZoneId.value(), message.vehicleId().value(), message.emergencyId().value());
        sendUntilAnswer(requesterZoneId, Routes.INTERVENTION_COMPLETED, message.toJson(), status -> ackOrLog(status, Routes.INTERVENTION_COMPLETED, onAck));
    }

    private void ackOrLog(int status, String route, Runnable onAck) {
        if (HttpStatus.isSuccess(status)) {
            onAck.run();
        } else {
            log.warn("Unexpected status {} for {}: message not acknowledged", status, route);
        }
    }
}