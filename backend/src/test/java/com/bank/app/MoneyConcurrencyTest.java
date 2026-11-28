package com.bank.app;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.bank.app.common.ApiException;
import com.bank.app.ledger.TxnDto;
import com.bank.app.transfer.TransferResult;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import org.junit.jupiter.api.Test;

/** Row locking: no lost updates, no overdrafts, no deadlocks, money is conserved. */
class MoneyConcurrencyTest extends IntegrationTestBase {

    @Test
    void concurrentWithdrawalsNeverOverdraw() throws Exception {
        Person p = newPersonWithBalance("100.00");

        List<Callable<TxnDto>> tasks = new ArrayList<>();
        for (int i = 0; i < 30; i++) {
            String k = key();
            tasks.add(() -> money.withdraw(p.userId(), p.accountId(), inr("10.00"), null, k));
        }
        var results = race(tasks);

        assertThat(count(results, true)).isEqualTo(10);
        assertThat(count(results, false)).isEqualTo(20);
        assertThat(results).filteredOn(o -> !o.ok()).allMatch(o -> o.code().equals("INSUFFICIENT_FUNDS"));
        assertThat(balance(p)).isEqualByComparingTo("0");
        assertThat(ledgerRows(p, "WITHDRAWAL")).isEqualTo(10);
        assertLedgerMatchesBalance(p);
    }

    @Test
    void concurrentDepositsAreNotLost() throws Exception {
        Person p = newPerson();

        List<Callable<TxnDto>> tasks = new ArrayList<>();
        for (int i = 0; i < 40; i++) {
            String k = key();
            tasks.add(() -> money.deposit(p.userId(), p.accountId(), inr("25.00"), null, k));
        }
        var results = race(tasks);

        assertThat(count(results, true)).isEqualTo(40);
        assertThat(balance(p)).isEqualByComparingTo("1000"); // 40 x 25, no lost update
        assertLedgerMatchesBalance(p);
    }

    @Test
    void mixedDepositsAndWithdrawalsStayConsistent() throws Exception {
        Person p = newPersonWithBalance("1000.00");

        List<Callable<TxnDto>> tasks = new ArrayList<>();
        for (int i = 0; i < 30; i++) {
            String k = key();
            tasks.add(() -> money.deposit(p.userId(), p.accountId(), inr("10.00"), null, k));
        }
        for (int i = 0; i < 20; i++) {
            String k = key();
            tasks.add(() -> money.withdraw(p.userId(), p.accountId(), inr("10.00"), null, k));
        }
        var results = race(tasks);

        assertThat(count(results, true)).isEqualTo(50); // balance is always sufficient
        assertThat(balance(p)).isEqualByComparingTo("1100"); // 1000 + 300 - 200
        assertLedgerMatchesBalance(p);
    }

    @Test
    void opposingTransfersDoNotDeadlockAndConserveMoney() throws Exception {
        Person a = newPersonWithBalance("1000.00");
        Person b = newPersonWithBalance("1000.00");

        List<Callable<TransferResult>> tasks = new ArrayList<>();
        for (int i = 0; i < 40; i++) {
            String k = key();
            if (i % 2 == 0) {
                tasks.add(() -> money.transfer(a.userId(), a.accountId(), b.accountNumber(), inr("10.00"), null, k));
            } else {
                tasks.add(() -> money.transfer(b.userId(), b.accountId(), a.accountNumber(), inr("10.00"), null, k));
            }
        }
        var results = race(tasks);

        assertThat(count(results, true)).isEqualTo(40);
        assertThat(balance(a)).isEqualByComparingTo("1000"); // 20 out, 20 in
        assertThat(balance(b)).isEqualByComparingTo("1000");
        assertLedgerMatchesBalance(a);
        assertLedgerMatchesBalance(b);
    }

    @Test
    void circularTransfersDoNotDeadlock() throws Exception {
        Person a = newPersonWithBalance("500.00");
        Person b = newPersonWithBalance("500.00");
        Person c = newPersonWithBalance("500.00");

        List<Callable<TransferResult>> tasks = new ArrayList<>();
        for (int i = 0; i < 20; i++) {
            String k1 = key();
            String k2 = key();
            String k3 = key();
            tasks.add(() -> money.transfer(a.userId(), a.accountId(), b.accountNumber(), inr("5.00"), null, k1));
            tasks.add(() -> money.transfer(b.userId(), b.accountId(), c.accountNumber(), inr("5.00"), null, k2));
            tasks.add(() -> money.transfer(c.userId(), c.accountId(), a.accountNumber(), inr("5.00"), null, k3));
        }
        var results = race(tasks);

        assertThat(count(results, true)).isEqualTo(60);
        assertThat(balance(a).add(balance(b)).add(balance(c))).isEqualByComparingTo("1500");
        assertLedgerMatchesBalance(a);
        assertLedgerMatchesBalance(b);
        assertLedgerMatchesBalance(c);
    }

    @Test
    void manySendersToOneReceiverAllArrive() throws Exception {
        Person receiver = newPerson();
        List<Person> senders = new ArrayList<>();
        for (int i = 0; i < 15; i++) {
            senders.add(newPersonWithBalance("100.00"));
        }

        List<Callable<TransferResult>> tasks = new ArrayList<>();
        for (Person s : senders) {
            String k = key();
            tasks.add(() -> money.transfer(s.userId(), s.accountId(), receiver.accountNumber(), inr("40.00"), null, k));
        }
        var results = race(tasks);

        assertThat(count(results, true)).isEqualTo(15);
        assertThat(balance(receiver)).isEqualByComparingTo("600"); // 15 x 40
        assertLedgerMatchesBalance(receiver);
        senders.forEach(s -> {
            assertThat(balance(s)).isEqualByComparingTo("60");
            assertLedgerMatchesBalance(s);
        });
    }

    @Test
    void withdrawalsRacingTransfersNeverOverdrawAndConserveMoney() throws Exception {
        Person a = newPersonWithBalance("100.00");
        Person b = newPerson();

        List<Callable<Object>> tasks = new ArrayList<>();
        for (int i = 0; i < 10; i++) {
            String kw = key();
            String kt = key();
            tasks.add(() -> money.withdraw(a.userId(), a.accountId(), inr("20.00"), null, kw));
            tasks.add(() -> money.transfer(a.userId(), a.accountId(), b.accountNumber(), inr("20.00"), null, kt));
        }
        var results = race(tasks);

        assertThat(count(results, true)).isEqualTo(5); // 100 / 20
        assertThat(results).filteredOn(o -> !o.ok()).allMatch(o -> o.code().equals("INSUFFICIENT_FUNDS"));
        assertThat(balance(a)).isEqualByComparingTo("0");
        long withdrawn = ledgerRows(a, "WITHDRAWAL");
        // every rupee is either still in A, withdrawn out of the bank, or now in B
        assertThat(balance(b).add(inr("20.00").multiply(BigDecimal.valueOf(withdrawn))))
                .isEqualByComparingTo("100");
        assertLedgerMatchesBalance(a);
        assertLedgerMatchesBalance(b);
    }

    @Test
    void cannotMoveMoneyFromSomeoneElsesAccount() {
        Person a = newPerson();
        Person b = newPersonWithBalance("100.00");

        assertThatThrownBy(() -> money.withdraw(a.userId(), b.accountId(), inr("10.00"), null, key()))
                .isInstanceOfSatisfying(ApiException.class, e -> assertThat(e.getCode()).isEqualTo("ACCOUNT_NOT_FOUND"));
        assertThatThrownBy(() -> money.transfer(a.userId(), b.accountId(), a.accountNumber(), inr("10.00"), null, key()))
                .isInstanceOfSatisfying(ApiException.class, e -> assertThat(e.getCode()).isEqualTo("ACCOUNT_NOT_FOUND"));
        assertThat(balance(b)).isEqualByComparingTo("100");
    }

    @Test
    void selfTransferAndBadAmountsAreRejected() {
        Person a = newPersonWithBalance("100.00");
        assertThatThrownBy(() -> money.transfer(a.userId(), a.accountId(), a.accountNumber(), inr("10.00"), null, key()))
                .isInstanceOfSatisfying(ApiException.class, e -> assertThat(e.getCode()).isEqualTo("SELF_TRANSFER"));
        assertThatThrownBy(() -> money.deposit(a.userId(), a.accountId(), inr("-5.00"), null, key()))
                .isInstanceOfSatisfying(ApiException.class, e -> assertThat(e.getCode()).isEqualTo("INVALID_AMOUNT"));
        assertThatThrownBy(() -> money.deposit(a.userId(), a.accountId(), inr("1.005"), null, key()))
                .isInstanceOfSatisfying(ApiException.class, e -> assertThat(e.getCode()).isEqualTo("INVALID_AMOUNT"));
        assertThatThrownBy(() -> money.deposit(a.userId(), a.accountId(), inr("100000.01"), null, key()))
                .isInstanceOfSatisfying(ApiException.class, e -> assertThat(e.getCode()).isEqualTo("LIMIT_EXCEEDED"));
        assertThat(balance(a)).isEqualByComparingTo("100");
    }

    @Test
    void sameKeyUsedByDifferentUsersDoesNotCollide() {
        Person a = newPerson();
        Person b = newPerson();
        String shared = key();
        money.deposit(a.userId(), a.accountId(), inr("10.00"), null, shared);
        money.deposit(b.userId(), b.accountId(), inr("10.00"), null, shared);
        assertThat(balance(a)).isEqualByComparingTo("10");
        assertThat(balance(b)).isEqualByComparingTo("10");
    }

    @Test
    void invalidIdempotencyKeyIsRejected() {
        Person a = newPerson();
        assertThatThrownBy(() -> money.deposit(a.userId(), a.accountId(), inr("10.00"), null, "short"))
                .isInstanceOfSatisfying(ApiException.class, e -> assertThat(e.getCode()).isEqualTo("INVALID_IDEMPOTENCY_KEY"));
        assertThatThrownBy(() -> money.deposit(a.userId(), a.accountId(), inr("10.00"), null, "has spaces in it!"))
                .isInstanceOfSatisfying(ApiException.class, e -> assertThat(e.getCode()).isEqualTo("INVALID_IDEMPOTENCY_KEY"));
    }

    @Test
    void historyIsOwnedAndPaginated() {
        Person a = newPerson();
        Person b = newPerson();
        for (int i = 0; i < 5; i++) {
            money.deposit(a.userId(), a.accountId(), inr("1.00"), "n" + i, key());
        }
        var page = money.history(a.userId(), a.accountId(), 0, 2);
        assertThat(page.items()).hasSize(2);
        assertThat(page.totalElements()).isEqualTo(5);
        assertThat(page.items().get(0).description()).isEqualTo("n4"); // newest first
        assertThatThrownBy(() -> money.history(b.userId(), a.accountId(), 0, 10)).isInstanceOf(ApiException.class);
    }
}
