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

// notifiche tra contractor e initiator durante il prestito del veicolo (arrivo, scadenza, completamento): ogni messaggio viene ritentato a intervalli finché non arriva una risposta definitiva
public class LoanNodeClient {

    private final Vertx vertx;
    private final WebClient webClient; // contiene il client http
    private final Function<ZoneId, String> addressResolver; // riferimento al metodo addressFor in NodeConfig (zoneId -> stringa)
    private final int timeoutMs; // timeout che stabilisce quanto tempo aspettare una risposta
    private final int retryIntervalMs; // intervallo tra un tentativo e il successivo
    private static final Logger log = LoggerFactory.getLogger(LoanNodeClient.class);

    public LoanNodeClient(Vertx vertx, Function<ZoneId, String> addressResolver, int timeoutMs, int retryIntervalMs) {
        this.vertx = vertx;
        this.webClient = WebClient.create(vertx, new WebClientOptions().setConnectTimeout(timeoutMs));
        this.addressResolver = addressResolver;
        this.timeoutMs = timeoutMs;
        this.retryIntervalMs = retryIntervalMs;
    }

    // contractor -> initiator: notifica l'arrivo di un veicolo prestato sull'emergenza (onRejected: l'initiator non accetta l'arrivo, quindi il veicolo non serve)
    public void notifyArrival(ZoneId requesterZoneId, ArrivedOnScene message, Runnable onRejected) {
        log.info("Arrival sent to zone {}: vehicle {} on emergency {}", requesterZoneId.value(), message.vehicleId().value(), message.emergencyId().value());
        sendUntilAnswer(requesterZoneId, Routes.ARRIVED_ON_SCENE, message.toJson(), status -> {
            if (!HttpStatus.isSuccess(status)) { // se la risposta è negativa (ad esempio 409)
                onRejected.run(); // viene eseguito il codice passato come argomento
            }
        });
    }

    // invia il messaggio e lo ritenta a intervalli finché non arriva una risposta definitiva: errore di rete, timeout e codici 5xx vengono ritentati, qualunque altro codice (2xx e 4xx) no
    private void sendUntilAnswer(ZoneId zoneId, String path, JsonObject body, IntConsumer onAnswer) {
        String address = addressResolver.apply(zoneId);
        webClient.postAbs("http://" + address + path).timeout(timeoutMs).sendJsonObject(body)
                .onSuccess(response -> {
                    if (HttpStatus.isServerError(response.statusCode())) { // errore del server: riprova dopo il timer
                        scheduleRetry(zoneId, path, body, onAnswer);
                    } else {
                        onAnswer.accept(response.statusCode());
                    }
                })
                .onFailure(err -> scheduleRetry(zoneId, path, body, onAnswer)); // riprova dopo il timer
    }

    // timer per un nuovo tentativo di invio del messaggio
    private void scheduleRetry(ZoneId zoneId, String path, JsonObject body, IntConsumer onAnswer) {
        log.warn("No definitive answer from zone {} for {}: retrying in {} ms", zoneId.value(), path, retryIntervalMs);
        vertx.setTimer(retryIntervalMs, id -> sendUntilAnswer(zoneId, path, body, onAnswer));
    }

    // initiator -> contractor: comunica la scadenza dell'intervento di un veicolo prestato
    public void notifyDeadline(ZoneId contractorZoneId, OnSceneDeadline message, Runnable onAck) {
        log.info("Deadline sent to zone {}: vehicle {} on emergency {}", contractorZoneId.value(), message.vehicleId().value(), message.emergencyId().value());
        sendUntilAnswer(contractorZoneId, Routes.ON_SCENE_DEADLINE, message.toJson(), status -> ackOrLog(status, Routes.ON_SCENE_DEADLINE, onAck));
    }

    // contractor -> initiator: notifica il completamento dell'intervento di un veicolo prestato
    public void notifyCompletion(ZoneId requesterZoneId, InterventionCompleted message, Runnable onAck) {
        log.info("Completion sent to zone {}: vehicle {} on emergency {}", requesterZoneId.value(), message.vehicleId().value(), message.emergencyId().value());
        sendUntilAnswer(requesterZoneId, Routes.INTERVENTION_COMPLETED, message.toJson(), status -> ackOrLog(status, Routes.INTERVENTION_COMPLETED, onAck));
    }

    // esegue la callback solo se la risposta è un ack (2xx), altrimenti scrive un log (la risposta è definitiva, quindi non viene più ritentato)
    private void ackOrLog(int status, String route, Runnable onAck) {
        if (HttpStatus.isSuccess(status)) { // se la risposta è positiva
            onAck.run(); // viene eseguito il codice passato come argomento
        } else { // altrimenti
            log.warn("Unexpected status {} for {}: message not acknowledged", status, route);
        }
    }
}