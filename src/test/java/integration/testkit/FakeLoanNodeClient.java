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

public class FakeLoanNodeClient extends LoanNodeClient {

    private static final int UNUSED_TIMEOUT_MS = 1;
    private static final int UNUSED_RETRY_MS = 1;
    private final List<DeadlineNotification> deadlineNotifications = new CopyOnWriteArrayList<>();
    private final List<ArrivalNotification> arrivalNotifications = new CopyOnWriteArrayList<>();
    private volatile boolean rejectArrivals = false;

    public record DeadlineNotification(ZoneId contractorZoneId, OnSceneDeadline message) {
    }

    public record ArrivalNotification(ZoneId requesterZoneId, ArrivedOnScene message) {
    }

    public FakeLoanNodeClient(Vertx vertx) {
        super(vertx, zoneId -> "unused", UNUSED_TIMEOUT_MS, UNUSED_RETRY_MS);
    }

    public void rejectArrivals() {
        rejectArrivals = true;
    }

    public List<DeadlineNotification> deadlineNotifications() {
        return Collections.unmodifiableList(deadlineNotifications);
    }

    public List<ArrivalNotification> arrivalNotifications() {
        return Collections.unmodifiableList(arrivalNotifications);
    }

    @Override
    public void notifyDeadline(ZoneId contractorZoneId, OnSceneDeadline message, Runnable onAck) {
        deadlineNotifications.add(new DeadlineNotification(contractorZoneId, message));
    }

    @Override
    public void notifyArrival(ZoneId requesterZoneId, ArrivedOnScene message, Runnable onRejected) {
        arrivalNotifications.add(new ArrivalNotification(requesterZoneId, message));
        if (rejectArrivals) {
            onRejected.run();
        }
    }

    @Override
    public void notifyCompletion(ZoneId requesterZoneId, InterventionCompleted message, Runnable onAck) {
        onAck.run();
    }
}