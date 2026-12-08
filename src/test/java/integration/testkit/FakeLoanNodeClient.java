package integration.testkit;

import communication.loan.LoanNodeClient;
import communication.loan.OnSceneDeadline;
import domain.zone.ZoneId;
import io.vertx.core.Vertx;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

// simula un NodeClient che non usa la rete
public class FakeLoanNodeClient extends LoanNodeClient {

    private static final int UNUSED_TIMEOUT_MS = 1; // serve solo per il costruttore
    private static final int UNUSED_RETRY_MS = 1; // serve solo per il costruttore
    private final List<DeadlineNotification> deadlineNotifications = new ArrayList<>();
    public record DeadlineNotification(ZoneId contractorZoneId, OnSceneDeadline message) {} // scadenza dell'intervento comunicata a un contractor

    public FakeLoanNodeClient(Vertx vertx) {
        super(vertx, zoneId -> "unused", UNUSED_TIMEOUT_MS, UNUSED_RETRY_MS);
    }

    // scadenze comunicate finora, nell'ordine di invio
    public List<DeadlineNotification> deadlineNotifications() {
        return Collections.unmodifiableList(deadlineNotifications);
    }

    @Override
    public void notifyDeadline(ZoneId contractorZoneId, OnSceneDeadline message, Runnable onAck) {
        deadlineNotifications.add(new DeadlineNotification(contractorZoneId, message));
    }
}