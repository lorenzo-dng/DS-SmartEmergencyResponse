package integration.testkit;

import communication.loan.ArrivedOnScene;
import communication.loan.InterventionCompleted;
import communication.loan.LoanNodeClient;
import communication.loan.OnSceneDeadline;
import domain.zone.ZoneId;
import io.vertx.core.Vertx;

import java.util.Collections;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

// simula un NodeClient che non usa la rete
public class FakeLoanNodeClient extends LoanNodeClient {

    private static final int UNUSED_TIMEOUT_MS = 1; // serve solo per il costruttore
    private static final int UNUSED_RETRY_MS = 1; // serve solo per il costruttore
    private final List<DeadlineNotification> deadlineNotifications = new CopyOnWriteArrayList<>();
    private final List<ArrivalNotification> arrivalNotifications = new CopyOnWriteArrayList<>();
    private final List<CompletionNotification> completionNotifications = new CopyOnWriteArrayList<>();
    private volatile boolean rejectArrivals = false;

    public record DeadlineNotification(ZoneId contractorZoneId, OnSceneDeadline message) {
    } // scadenza dell'intervento comunicata a un contractor

    public record ArrivalNotification(ZoneId requesterZoneId, ArrivedOnScene message) {
    } // arrivo di un veicolo prestato comunicato a un initiator

    public record CompletionNotification(ZoneId requesterZoneId, InterventionCompleted message) {
    } // completamento dell'intervento comunicato a un initiator

    public FakeLoanNodeClient(Vertx vertx) {
        super(vertx, zoneId -> "unused", UNUSED_TIMEOUT_MS, UNUSED_RETRY_MS);
    }

    // da ora in poi l'initiator risponde a ogni arrivo con un rifiuto definitivo (409)
    public void rejectArrivals() {
        rejectArrivals = true;
    }

    // scadenze comunicate finora, nell'ordine di invio
    public List<DeadlineNotification> deadlineNotifications() {
        return Collections.unmodifiableList(deadlineNotifications);
    }

    // arrivi comunicati finora, nell'ordine di invio
    public List<ArrivalNotification> arrivalNotifications() {
        return Collections.unmodifiableList(arrivalNotifications);
    }

    // completamenti comunicati finora, nell'ordine di invio
    public List<CompletionNotification> completionNotifications() {
        return Collections.unmodifiableList(completionNotifications);
    }

    @Override
    public void notifyDeadline(ZoneId contractorZoneId, OnSceneDeadline message, Runnable onAck) {
        deadlineNotifications.add(new DeadlineNotification(contractorZoneId, message));
    }

    @Override
    public void notifyArrival(ZoneId requesterZoneId, ArrivedOnScene message, Runnable onRejected) {
        arrivalNotifications.add(new ArrivalNotification(requesterZoneId, message));
        if (rejectArrivals) {
            onRejected.run(); // come se l'initiator avesse risposto 409
        }
    }

    @Override
    public void notifyCompletion(ZoneId requesterZoneId, InterventionCompleted message, Runnable onAck) {
        completionNotifications.add(new CompletionNotification(requesterZoneId, message));
        onAck.run(); // come se l'initiator avesse risposto 204
    }
}