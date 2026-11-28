package com.bank.app.transfer;

import com.bank.app.account.AccountParty;
import com.bank.app.config.BankProperties;
import com.bank.app.notification.NotificationService;
import com.bank.app.notification.NotificationType;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.Locale;
import org.springframework.stereotype.Component;

/**
 * Turns transfer events into customer-facing notifications. Every method must run inside the transaction
 * that performed the event (see NotificationService). Messages never contain raw exception text.
 */
@Component
public class TransferNotifier {

    private static final DateTimeFormatter WHEN = DateTimeFormatter.ofPattern("d MMM, h:mm a", Locale.ENGLISH);

    private final NotificationService notifications;
    private final ZoneId zone;

    public TransferNotifier(NotificationService notifications, BankProperties props) {
        this.notifications = notifications;
        this.zone = props.neft().zoneId();
    }

    public void impsCompleted(Transfer t, AccountParty from, AccountParty to) {
        notifications.send(from.userId(), NotificationType.IMPS_SENT, "Transfer sent",
                inr(t) + " sent to A/C " + to.masked() + " via IMPS.", t.getId());
        notifications.send(to.userId(), NotificationType.IMPS_RECEIVED, "Money received",
                inr(t) + " received from A/C " + from.masked() + " via IMPS.", t.getId());
    }

    public void neftQueued(Transfer t, AccountParty from, AccountParty to) {
        notifications.send(from.userId(), NotificationType.NEFT_QUEUED, "NEFT transfer queued",
                inr(t) + " has been taken from your account for a NEFT transfer to A/C " + to.masked()
                        + ". It will be credited in the batch at " + when(t.getSettleAfter())
                        + ". If it cannot be completed, the amount is returned to you.", t.getId());
    }

    public void neftDelayed(Transfer t, AccountParty from) {
        notifications.send(from.userId(), NotificationType.NEFT_DELAYED, "NEFT transfer delayed",
                "Your NEFT transfer of " + inr(t) + " hit a temporary problem and is being retried automatically."
                        + " It will either complete or be refunded to you by " + when(t.getSlaDeadline()) + ".",
                t.getId());
    }

    public void neftSettled(Transfer t, AccountParty from, AccountParty to) {
        notifications.send(from.userId(), NotificationType.NEFT_SENT, "NEFT transfer completed",
                "Your NEFT transfer of " + inr(t) + " to A/C " + to.masked() + " has been completed.", t.getId());
        notifications.send(to.userId(), NotificationType.NEFT_RECEIVED, "Money received",
                inr(t) + " received from A/C " + from.masked() + " via NEFT.", t.getId());
    }

    public void neftFailed(Transfer t, AccountParty from, AccountParty to, String userSafeReason) {
        notifications.send(from.userId(), NotificationType.NEFT_FAILED, "NEFT transfer failed - amount refunded",
                "Your NEFT transfer of " + inr(t) + " to A/C " + to.masked() + " could not be completed ("
                        + userSafeReason + "). " + inr(t) + " has been refunded to your account.", t.getId());
    }

    private String when(Instant i) {
        return WHEN.format(i.atZone(zone)) + " " + zone.getId();
    }

    private static String inr(Transfer t) {
        return "INR " + t.getAmount().toPlainString();
    }
}
