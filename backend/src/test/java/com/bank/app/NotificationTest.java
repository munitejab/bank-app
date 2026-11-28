package com.bank.app;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.bank.app.common.ApiException;
import com.bank.app.notification.NotificationDto;
import com.bank.app.transfer.TransferMode;
import com.bank.app.transfer.TransferResult;
import java.util.List;
import org.junit.jupiter.api.Test;

/** Sender and receiver notifications are exactly-once, per-user, and written only when money really moved. */
class NotificationTest extends IntegrationTestBase {

    @Test
    void impsNotifiesSenderAndReceiverAndRetriesDoNotDuplicate() {
        Person a = newPersonWithBalance("100.00");
        Person b = newPerson();
        String k = key();

        money.transfer(a.userId(), a.accountId(), b.accountNumber(), inr("25.00"), null, k);
        money.transfer(a.userId(), a.accountId(), b.accountNumber(), inr("25.00"), null, k); // replay

        List<NotificationDto> sender = notifications.list(a.userId(), false, 20);
        List<NotificationDto> receiver = notifications.list(b.userId(), false, 20);
        assertThat(sender).hasSize(1);
        assertThat(sender.get(0).type()).isEqualTo("IMPS_SENT");
        assertThat(sender.get(0).message()).contains("INR 25.00").contains("via IMPS");
        assertThat(receiver).hasSize(1);
        assertThat(receiver.get(0).type()).isEqualTo("IMPS_RECEIVED");
        assertThat(receiver.get(0).message()).doesNotContain(a.accountNumber()); // masked, never the full number
    }

    @Test
    void failedMoneyMovementLeavesNoNotification() {
        Person a = newPersonWithBalance("10.00");
        Person b = newPerson();

        assertThatThrownBy(() -> money.transfer(a.userId(), a.accountId(), b.accountNumber(), inr("99.00"), null, key()))
                .isInstanceOf(ApiException.class);

        assertThat(notifications.list(a.userId(), false, 20)).isEmpty();
        assertThat(notifications.list(b.userId(), false, 20)).isEmpty();
    }

    @Test
    void readStateIsPerUser() {
        Person a = newPersonWithBalance("100.00");
        Person b = newPerson();
        money.transfer(a.userId(), a.accountId(), b.accountNumber(), inr("10.00"), null, key());
        money.transfer(a.userId(), a.accountId(), b.accountNumber(), inr("20.00"), null, key());

        assertThat(notifications.unreadCount(b.userId())).isEqualTo(2);
        NotificationDto first = notifications.list(b.userId(), true, 20).get(0);

        // somebody else cannot read-mark it, and cannot tell it exists
        assertThatThrownBy(() -> notifications.markRead(a.userId(), first.id()))
                .isInstanceOfSatisfying(ApiException.class, e -> assertThat(e.getCode()).isEqualTo("NOTIFICATION_NOT_FOUND"));
        assertThat(notifications.unreadCount(b.userId())).isEqualTo(2);

        notifications.markRead(b.userId(), first.id());
        notifications.markRead(b.userId(), first.id()); // idempotent
        assertThat(notifications.unreadCount(b.userId())).isEqualTo(1);
        assertThat(notifications.list(b.userId(), true, 20)).hasSize(1);

        assertThat(notifications.markAllRead(b.userId())).isEqualTo(1);
        assertThat(notifications.unreadCount(b.userId())).isZero();
        assertThat(notifications.unreadCount(a.userId())).as("sender's own unread count untouched").isEqualTo(2);
    }

    @Test
    void senderSeesOnlyOwnTransfersWithStatus() {
        Person a = newPersonWithBalance("100.00");
        Person b = newPerson();
        TransferResult r = money.transfer(a.userId(), a.accountId(), b.accountNumber(), inr("30.00"), null, key(), TransferMode.NEFT);

        var mine = transferQueries.list(a.userId(), true, 0, 20);
        assertThat(mine.items()).extracting("id").contains(r.transferId());
        assertThat(mine.items().get(0).status()).isEqualTo("PENDING");
        assertThat(mine.items().get(0).expectedBy()).isNotNull();
        assertThat(transferQueries.list(b.userId(), true, 0, 20).items()).isEmpty();
        assertThatThrownBy(() -> transferQueries.get(b.userId(), r.transferId()))
                .isInstanceOfSatisfying(ApiException.class, e -> assertThat(e.getCode()).isEqualTo("TRANSFER_NOT_FOUND"));
    }
}
