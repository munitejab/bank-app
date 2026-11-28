package com.bank.app;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.bank.app.auth.AuthDtos.AuthResult;
import com.bank.app.auth.AuthDtos.SignupRequest;
import com.bank.app.common.ApiException;
import com.bank.app.ledger.TxnDto;
import com.bank.app.transfer.TransferResult;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import org.junit.jupiter.api.Test;

/** Duplicate-request protection: exactly-once effects per (user, Idempotency-Key). */
class IdempotencyConcurrencyTest extends IntegrationTestBase {

    @Test
    void sameKeyInParallelDepositsOnce() throws Exception {
        Person p = newPerson();
        String k = key();

        List<Callable<TxnDto>> tasks = new ArrayList<>();
        for (int i = 0; i < 20; i++) {
            tasks.add(() -> money.deposit(p.userId(), p.accountId(), inr("50.00"), "once", k));
        }
        var results = race(tasks);

        assertThat(count(results, true)).isEqualTo(20); // every duplicate gets a success response...
        List<UUID> ids = results.stream().map(o -> o.value().id()).distinct().toList();
        assertThat(ids).hasSize(1);                     // ...and they are all the SAME transaction
        assertThat(balance(p)).isEqualByComparingTo("50");
        assertThat(ledgerRows(p, "DEPOSIT")).isEqualTo(1);
        assertLedgerMatchesBalance(p);
    }

    @Test
    void sameKeyInParallelWithdrawsOnce() throws Exception {
        Person p = newPersonWithBalance("100.00");
        String k = key();

        List<Callable<TxnDto>> tasks = new ArrayList<>();
        for (int i = 0; i < 20; i++) {
            tasks.add(() -> money.withdraw(p.userId(), p.accountId(), inr("30.00"), null, k));
        }
        var results = race(tasks);

        assertThat(count(results, true)).isEqualTo(20);
        assertThat(balance(p)).isEqualByComparingTo("70"); // debited once, not 20 times
        assertThat(ledgerRows(p, "WITHDRAWAL")).isEqualTo(1);
    }

    @Test
    void sameKeyInParallelTransfersOnce() throws Exception {
        Person a = newPersonWithBalance("500.00");
        Person b = newPerson();
        String k = key();

        List<Callable<TransferResult>> tasks = new ArrayList<>();
        for (int i = 0; i < 20; i++) {
            tasks.add(() -> money.transfer(a.userId(), a.accountId(), b.accountNumber(), inr("100.00"), null, k));
        }
        var results = race(tasks);

        assertThat(count(results, true)).isEqualTo(20);
        assertThat(results.stream().map(o -> o.value().transferId()).distinct().toList()).hasSize(1);
        assertThat(balance(a)).isEqualByComparingTo("400");
        assertThat(balance(b)).isEqualByComparingTo("100");
        assertLedgerMatchesBalance(a);
        assertLedgerMatchesBalance(b);
    }

    @Test
    void sameKeyWithDifferentPayloadsInParallelAppliesExactlyOne() throws Exception {
        Person p = newPerson();
        String k = key();

        List<Callable<TxnDto>> tasks = new ArrayList<>();
        for (int i = 0; i < 10; i++) {
            tasks.add(() -> money.deposit(p.userId(), p.accountId(), inr("50.00"), null, k));
            tasks.add(() -> money.deposit(p.userId(), p.accountId(), inr("75.00"), null, k));
        }
        var results = race(tasks);

        // one payload wins; callers that sent the other payload are told the key was reused
        assertThat(results).filteredOn(o -> !o.ok()).allMatch(o -> o.code().equals("IDEMPOTENCY_KEY_REUSED"));
        assertThat(ledgerRows(p, "DEPOSIT")).isEqualTo(1);
        assertThat(balance(p).intValue()).isIn(50, 75);
        assertThat(count(results, true)).isEqualTo(10); // exactly the callers whose payload matched the winner
    }

    @Test
    void manyDifferentKeysEachApplyOnce() throws Exception {
        Person p = newPerson();

        List<Callable<TxnDto>> tasks = new ArrayList<>();
        for (int i = 0; i < 25; i++) {
            String k = key();
            tasks.add(() -> money.deposit(p.userId(), p.accountId(), inr("4.00"), null, k));
            tasks.add(() -> money.deposit(p.userId(), p.accountId(), inr("4.00"), null, k)); // duplicate of the line above
        }
        var results = race(tasks);

        assertThat(count(results, true)).isEqualTo(50);
        assertThat(balance(p)).isEqualByComparingTo("100"); // 25 distinct intents x 4
        assertThat(ledgerRows(p, "DEPOSIT")).isEqualTo(25);
    }

    @Test
    void sequentialReplayReturnsStoredResponse() {
        Person p = newPerson();
        String k = key();
        TxnDto first = money.deposit(p.userId(), p.accountId(), inr("50.00"), "x", k);
        TxnDto again = money.deposit(p.userId(), p.accountId(), inr("50.00"), "x", k);
        assertThat(again).isEqualTo(first);
        assertThat(balance(p)).isEqualByComparingTo("50");
    }

    @Test
    void sameKeyWithDifferentPayloadIsRejected() {
        Person p = newPerson();
        String k = key();
        money.deposit(p.userId(), p.accountId(), inr("50.00"), null, k);
        assertThatThrownBy(() -> money.deposit(p.userId(), p.accountId(), inr("75.00"), null, k))
                .isInstanceOfSatisfying(ApiException.class, e -> assertThat(e.getCode()).isEqualTo("IDEMPOTENCY_KEY_REUSED"));
        assertThat(balance(p)).isEqualByComparingTo("50");
    }

    @Test
    void sameKeyDifferentOperationIsRejected() {
        Person p = newPersonWithBalance("100.00");
        String k = key();
        money.deposit(p.userId(), p.accountId(), inr("10.00"), null, k);
        assertThatThrownBy(() -> money.withdraw(p.userId(), p.accountId(), inr("10.00"), null, k))
                .isInstanceOfSatisfying(ApiException.class, e -> assertThat(e.getCode()).isEqualTo("IDEMPOTENCY_KEY_REUSED"));
        assertThat(balance(p)).isEqualByComparingTo("110");
    }

    @Test
    void failedRequestCanBeRetriedWithSameKey() {
        Person p = newPerson();
        String k = key();
        assertThatThrownBy(() -> money.withdraw(p.userId(), p.accountId(), inr("10.00"), null, k))
                .isInstanceOfSatisfying(ApiException.class, e -> assertThat(e.getCode()).isEqualTo("INSUFFICIENT_FUNDS"));
        money.deposit(p.userId(), p.accountId(), inr("10.00"), null, key());
        money.withdraw(p.userId(), p.accountId(), inr("10.00"), null, k); // same key now succeeds: the failure left no trace
        assertThat(balance(p)).isEqualByComparingTo("0");
    }

    @Test
    void parallelSignupsWithSameEmailCreateExactlyOneUser() throws Exception {
        String email = "dup-" + UUID.randomUUID() + "@test.com";

        List<Callable<AuthResult>> tasks = new ArrayList<>();
        for (int i = 0; i < 10; i++) {
            tasks.add(() -> auth.signup(new SignupRequest(email, "password123", "Dup User")));
        }
        var results = race(tasks);

        assertThat(count(results, true)).isEqualTo(1);
        assertThat(results).filteredOn(o -> !o.ok()).allMatch(o -> o.code().equals("EMAIL_TAKEN"));
        Long users = jdbc.queryForObject("SELECT COUNT(*) FROM users WHERE email = ?", Long.class, email);
        assertThat(users).isEqualTo(1);
    }

    @Test
    void signupEmailIsCaseInsensitive() {
        String email = "Case-" + UUID.randomUUID() + "@Test.com";
        auth.signup(new SignupRequest(email, "password123", "A"));
        assertThatThrownBy(() -> auth.signup(new SignupRequest(email.toLowerCase(), "password123", "B")))
                .isInstanceOfSatisfying(ApiException.class, e -> assertThat(e.getCode()).isEqualTo("EMAIL_TAKEN"));
    }
}
