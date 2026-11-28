package com.bank.app;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowable;

import com.bank.app.account.SystemAccounts;
import com.bank.app.common.ApiException;
import com.bank.app.common.Failures;
import com.bank.app.config.BankProperties;
import com.bank.app.transfer.NeftPolicy;
import com.bank.app.transfer.NeftSettlementWorker.RunStats;
import com.bank.app.transfer.TransferMode;
import com.bank.app.transfer.TransferResult;
import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * NEFT end to end against a real PostgreSQL: queueing, settlement, retries, refunds, timeouts,
 * concurrency and notifications. The worker is driven by hand (runOnce) so every step is deterministic.
 */
class NeftTransferTest extends IntegrationTestBase {

    @Autowired TransactionTemplate tx;

    // ---------------------------------------------------------------- submit

    @Test
    void submitDebitsSenderImmediatelyAndParksMoneyInClearing() {
        Person a = newPersonWithBalance("500.00");
        Person b = newPerson();
        BigDecimal clearingBefore = clearing();

        TransferResult r = neft(a, b, "200.00");

        assertThat(r.status()).isEqualTo("PENDING");
        assertThat(r.mode()).isEqualTo("NEFT");
        assertThat(r.expectedBy()).isNotNull().isAfter(r.createdAt().minusSeconds(1));
        assertThat(balance(a)).isEqualByComparingTo("300.00");   // gone from the sender right away
        assertThat(balance(b)).isEqualByComparingTo("0");        // receiver untouched until settlement
        assertThat(clearing()).isEqualByComparingTo(clearingBefore.add(inr("200.00")));
        assertThat(status(r.transferId())).isEqualTo("PENDING");
        assertThat(notifCount(a, "NEFT_QUEUED")).isEqualTo(1);
        assertThat(notifCount(b, "NEFT_RECEIVED")).isZero();
        assertLedgerMatchesBalance(a);
    }

    @Test
    void queuedMoneyCannotBeSpentAgain() {
        Person a = newPersonWithBalance("100.00");
        Person b = newPerson();
        neft(a, b, "100.00");

        assertThatThrownBy(() -> money.withdraw(a.userId(), a.accountId(), inr("1.00"), null, key()))
                .isInstanceOfSatisfying(ApiException.class, e -> assertThat(e.getCode()).isEqualTo("INSUFFICIENT_FUNDS"));
        assertThatThrownBy(() -> money.transfer(a.userId(), a.accountId(), b.accountNumber(), inr("1.00"), null, key()))
                .isInstanceOfSatisfying(ApiException.class, e -> assertThat(e.getCode()).isEqualTo("INSUFFICIENT_FUNDS"));
    }

    @Test
    void submitIsIdempotent() {
        Person a = newPersonWithBalance("500.00");
        Person b = newPerson();
        String k = key();

        TransferResult first = money.transfer(a.userId(), a.accountId(), b.accountNumber(), inr("100.00"), null, k, TransferMode.NEFT);
        TransferResult replay = money.transfer(a.userId(), a.accountId(), b.accountNumber(), inr("100.00"), null, k, TransferMode.NEFT);

        assertThat(replay.transferId()).isEqualTo(first.transferId());
        assertThat(replay.status()).isEqualTo("PENDING");
        assertThat(balance(a)).isEqualByComparingTo("400.00");   // debited once
        assertThat(ledgerRows(a, "TRANSFER_OUT")).isEqualTo(1);
        assertThat(notifCount(a, "NEFT_QUEUED")).isEqualTo(1);
    }

    @Test
    void sameKeyForImpsAndNeftIsRejectedAsDifferentRequest() {
        Person a = newPersonWithBalance("500.00");
        Person b = newPerson();
        String k = key();
        money.transfer(a.userId(), a.accountId(), b.accountNumber(), inr("10.00"), null, k);

        assertThatThrownBy(() -> money.transfer(a.userId(), a.accountId(), b.accountNumber(), inr("10.00"), null, k, TransferMode.NEFT))
                .isInstanceOfSatisfying(ApiException.class, e -> assertThat(e.getCode()).isEqualTo("IDEMPOTENCY_KEY_REUSED"));
    }

    @Test
    void unknownReceiverFailsFastWithoutMovingMoney() {
        Person a = newPersonWithBalance("100.00");

        assertThatThrownBy(() -> money.transfer(a.userId(), a.accountId(), "999999999999", inr("10.00"), null, key(), TransferMode.NEFT))
                .isInstanceOfSatisfying(ApiException.class, e -> assertThat(e.getCode()).isEqualTo("ACCOUNT_NOT_FOUND"));
        assertThat(balance(a)).isEqualByComparingTo("100.00");
    }

    @Test
    void clearingAccountIsNotAValidDestination() {
        Person a = newPersonWithBalance("100.00");

        for (TransferMode mode : TransferMode.values()) {
            assertThatThrownBy(() -> money.transfer(a.userId(), a.accountId(), "NEFTCLEARING", inr("10.00"), null, key(), mode))
                    .isInstanceOfSatisfying(ApiException.class, e -> assertThat(e.getCode()).isEqualTo("ACCOUNT_NOT_FOUND"));
        }
        assertThat(balance(a)).isEqualByComparingTo("100.00");
    }

    @Test
    void neftHasItsOwnHigherLimit() {
        Person a = newPerson();
        for (int i = 0; i < 3; i++) {
            money.deposit(a.userId(), a.accountId(), inr("100000.00"), null, key());
        }
        Person b = newPerson();

        assertThatThrownBy(() -> money.transfer(a.userId(), a.accountId(), b.accountNumber(), inr("150000.00"), null, key()))
                .isInstanceOfSatisfying(ApiException.class, e -> assertThat(e.getCode()).isEqualTo("LIMIT_EXCEEDED"));
        TransferResult ok = neft(a, b, "150000.00");
        assertThat(ok.status()).isEqualTo("PENDING");
        assertThatThrownBy(() -> neft(a, b, "1000000.01"))
                .isInstanceOfSatisfying(ApiException.class, e -> assertThat(e.getCode()).isEqualTo("LIMIT_EXCEEDED"));
    }

    // ------------------------------------------------------------- settlement

    @Test
    void settlementCreditsReceiverAndNotifiesBoth() {
        Person a = newPersonWithBalance("500.00");
        Person b = newPerson();
        BigDecimal clearingBefore = clearing();
        TransferResult r = neft(a, b, "200.00");

        worker.runOnce();
        assertThat(status(r.transferId())).as("window not reached yet").isEqualTo("PENDING");
        assertThat(balance(b)).isEqualByComparingTo("0");

        makeDue(r.transferId());
        worker.runOnce();

        assertThat(status(r.transferId())).isEqualTo("COMPLETED");
        assertThat(balance(a)).isEqualByComparingTo("300.00");
        assertThat(balance(b)).isEqualByComparingTo("200.00");
        assertThat(clearing()).isEqualByComparingTo(clearingBefore);
        assertThat(ledgerRows(b, "TRANSFER_IN")).isEqualTo(1);
        assertThat(notifCount(a, "NEFT_SENT")).isEqualTo(1);
        assertThat(notifCount(b, "NEFT_RECEIVED")).isEqualTo(1);
        assertLedgerMatchesBalance(a);
        assertLedgerMatchesBalance(b);
        assertThat(settlement.reconcile().balanced()).isTrue();

        // running again changes nothing: exactly-once
        makeDue(r.transferId());
        worker.runOnce();
        assertThat(balance(b)).isEqualByComparingTo("200.00");
        assertThat(ledgerRows(b, "TRANSFER_IN")).isEqualTo(1);
    }

    @Test
    void transfersSettleOldestFirst() {
        Person a = newPersonWithBalance("100.00");
        Person b = newPerson();
        TransferResult first = neft(a, b, "10.00");
        TransferResult second = neft(a, b, "20.00");
        jdbc.update("UPDATE transfers SET next_attempt_at = now() - interval '10 minutes' WHERE id = ?", first.transferId());
        jdbc.update("UPDATE transfers SET next_attempt_at = now() - interval '5 minutes' WHERE id = ?", second.transferId());

        List<UUID> due = settlement.findDueIds(clock.instant(), 100);

        assertThat(due.indexOf(first.transferId())).isGreaterThanOrEqualTo(0)
                .isLessThan(due.indexOf(second.transferId()));

        // and the worker really processes them in that order; leave nothing due for other tests
        worker.runOnce();
        Boolean inOrder = jdbc.queryForObject(
                "SELECT (SELECT settled_at FROM transfers WHERE id = ?) <= (SELECT settled_at FROM transfers WHERE id = ?)",
                Boolean.class, first.transferId(), second.transferId());
        assertThat(inOrder).isTrue();
        assertThat(status(first.transferId())).isEqualTo("COMPLETED");
        assertThat(status(second.transferId())).isEqualTo("COMPLETED");
    }

    @Test
    void concurrentWorkersSettleEachTransferExactlyOnce() throws Exception {
        Person a = newPersonWithBalance("1000.00");
        Person b = newPerson();
        List<UUID> ids = IntStream.range(0, 20).mapToObj(i -> neft(a, b, "10.00").transferId()).toList();
        ids.forEach(this::makeDue);

        List<Callable<RunStats>> tasks = IntStream.range(0, 4).<Callable<RunStats>>mapToObj(i -> worker::runOnce).toList();
        race(tasks);

        assertThat(ids).allMatch(id -> status(id).equals("COMPLETED"));
        assertThat(balance(b)).isEqualByComparingTo("200.00");          // 20 x 10, not a cent more
        assertThat(ledgerRows(b, "TRANSFER_IN")).isEqualTo(20);
        assertThat(balance(a)).isEqualByComparingTo("800.00");
        assertThat(settlement.reconcile().balanced()).isTrue();
        assertLedgerMatchesBalance(a);
        assertLedgerMatchesBalance(b);
    }

    @Test
    void rowHeldByAnotherWorkerIsSkippedNotWaitedFor() throws Exception {
        Person a = newPersonWithBalance("100.00");
        Person b = newPerson();
        TransferResult r = neft(a, b, "50.00");
        makeDue(r.transferId());

        try (AutoCloseable held = holdRowLock("SELECT id FROM transfers WHERE id = ? FOR UPDATE", r.transferId())) {
            long start = System.nanoTime();
            worker.runOnce();
            assertThat(TimeUnit.NANOSECONDS.toSeconds(System.nanoTime() - start)).as("must not block").isLessThan(3);
            assertThat(status(r.transferId())).isEqualTo("PENDING");
            assertThat(balance(b)).isEqualByComparingTo("0");
        }

        worker.runOnce(); // lock released (as after a crashed worker): picked up and completed
        assertThat(status(r.transferId())).isEqualTo("COMPLETED");
        assertThat(balance(b)).isEqualByComparingTo("50.00");
    }

    // ------------------------------------------------- failures, retries, revert

    @Test
    void failedSettlementIsRetriedThenRefundedAndTheSenderIsNotified() {
        Person a = newPersonWithBalance("500.00");
        Person b = newPerson();
        BigDecimal clearingBefore = clearing();
        TransferResult r = neft(a, b, "200.00");
        String fn = injectCreditFailureFor(b);
        try {
            int max = props.neft().maxAttempts();
            for (int i = 1; i <= max; i++) {
                makeDue(r.transferId());
                RunStats stats = worker.runOnce();
                assertThat(stats.failed()).isGreaterThanOrEqualTo(1);
                assertThat(status(r.transferId())).isEqualTo("PENDING");
                assertThat(attempts(r.transferId())).isEqualTo(i);
                assertThat(balance(b)).isEqualByComparingTo("0");               // nothing half-moved
                assertThat(balance(a)).isEqualByComparingTo("300.00");
                assertThat(clearing()).isEqualByComparingTo(clearingBefore.add(inr("200.00")));
            }
            assertThat(notifCount(a, "NEFT_DELAYED")).as("one heads-up, no spam").isEqualTo(1);
            assertThat(lastError(r.transferId())).isNotBlank();

            makeDue(r.transferId());
            worker.runOnce(); // attempts exhausted => refund
        } finally {
            removeInjectedFailure(fn);
        }

        assertThat(status(r.transferId())).isEqualTo("FAILED");
        assertThat(balance(a)).isEqualByComparingTo("500.00");                  // fully reverted
        assertThat(balance(b)).isEqualByComparingTo("0");
        assertThat(clearing()).isEqualByComparingTo(clearingBefore);
        assertThat(ledgerRows(a, "TRANSFER_REFUND")).isEqualTo(1);
        assertThat(notifCount(a, "NEFT_FAILED")).isEqualTo(1);
        assertThat(notifCount(b, "NEFT_RECEIVED")).isZero();
        assertThat(message(a, "NEFT_FAILED")).contains("refunded");
        assertThat(message(a, "NEFT_FAILED")).doesNotContain("injected");       // never leak technical errors
        assertThat(transferQueries.get(a.userId(), r.transferId()).failureReason()).isNotBlank();
        assertLedgerMatchesBalance(a);
        assertLedgerMatchesBalance(b);
        assertThat(settlement.reconcile().balanced()).isTrue();
    }

    @Test
    void retriesBackOffAndNeverBlockOtherTransfers() {
        Person a = newPersonWithBalance("500.00");
        Person bad = newPerson();
        Person good = newPerson();
        TransferResult stuck = neft(a, bad, "100.00");
        TransferResult fine = neft(a, good, "100.00");
        makeDue(stuck.transferId());
        makeDue(fine.transferId());
        String fn = injectCreditFailureFor(bad);
        try {
            worker.runOnce();

            assertThat(status(fine.transferId())).as("healthy transfer unaffected").isEqualTo("COMPLETED");
            assertThat(balance(good)).isEqualByComparingTo("100.00");
            assertThat(status(stuck.transferId())).isEqualTo("PENDING");
            Boolean rescheduled = jdbc.queryForObject(
                    "SELECT next_attempt_at > now() FROM transfers WHERE id = ?", Boolean.class, stuck.transferId());
            assertThat(rescheduled).as("backoff pushed the retry into the future").isTrue();

            RunStats again = worker.runOnce(); // immediately: stuck one is not due, so it is not hammered
            assertThat(again.failed()).isZero();
            assertThat(attempts(stuck.transferId())).isEqualTo(1);
        } finally {
            removeInjectedFailure(fn);
        }
        // let it finish so it does not linger for other tests
        makeDue(stuck.transferId());
        worker.runOnce();
        assertThat(status(stuck.transferId())).isEqualTo("COMPLETED");
    }

    @Test
    void passingTheSlaDeadlineRefundsTheSenderEvenWithAttemptsLeft() {
        Person a = newPersonWithBalance("500.00");
        Person b = newPerson();
        TransferResult r = neft(a, b, "200.00");
        jdbc.update("UPDATE transfers SET sla_deadline = now() - interval '1 second', "
                + "next_attempt_at = now() - interval '1 minute' WHERE id = ?", r.transferId());

        worker.runOnce();

        assertThat(status(r.transferId())).isEqualTo("FAILED");
        assertThat(balance(a)).isEqualByComparingTo("500.00");
        assertThat(balance(b)).isEqualByComparingTo("0");
        assertThat(message(a, "NEFT_FAILED")).contains("allowed time");
        assertThat(settlement.reconcile().balanced()).isTrue();
        assertLedgerMatchesBalance(a);
    }

    @Test
    void aTransferCanNeverBothSettleAndRefund() {
        Person a = newPersonWithBalance("500.00");
        Person b = newPerson();
        TransferResult r = neft(a, b, "100.00");
        makeDue(r.transferId());
        worker.runOnce(); // settled

        // Even a forced, buggy "refund" of a finished transfer is stopped by the unique ledger leg index.
        jdbc.update("UPDATE transfers SET status = 'PENDING', attempts = 99, settled_at = NULL WHERE id = ?", r.transferId());
        makeDue(r.transferId());
        worker.runOnce();

        assertThat(balance(a)).isEqualByComparingTo("400.00");
        assertThat(balance(b)).isEqualByComparingTo("100.00");
        assertThat(ledgerRows(a, "TRANSFER_REFUND")).isZero();

        // clean up the doctored row so the shared database stays consistent
        jdbc.update("UPDATE transfers SET status = 'COMPLETED', settled_at = now(), next_attempt_at = settle_after WHERE id = ?",
                r.transferId());
    }

    // --------------------------------------------------------------- timeouts

    @Test
    void lockTimeoutRollsBackCleanlyIsTransientAndRetryingTheSameKeyWorks() throws Exception {
        Person p = newPersonWithBalance("100.00");
        String k = key();

        try (AutoCloseable held = holdRowLock("SELECT id FROM accounts WHERE id = ? FOR UPDATE", p.accountId())) {
            Throwable t = catchThrowable(() -> money.deposit(p.userId(), p.accountId(), inr("10.00"), null, k));
            assertThat(t).as("must give up after the lock timeout, not hang").isNotNull();
            assertThat(Failures.isTransient(t)).as("classified as safe to retry").isTrue();
        }

        assertThat(balance(p)).isEqualByComparingTo("100.00");                  // nothing changed
        money.deposit(p.userId(), p.accountId(), inr("10.00"), null, k);        // same key: not poisoned
        assertThat(balance(p)).isEqualByComparingTo("110.00");
    }

    @Test
    void settlementLockTimeoutIsRecordedAndRetriedNotLost() throws Exception {
        Person a = newPersonWithBalance("100.00");
        Person b = newPerson();
        TransferResult r = neft(a, b, "40.00");
        makeDue(r.transferId());

        try (AutoCloseable held = holdRowLock("SELECT id FROM accounts WHERE id = ? FOR UPDATE", b.accountId())) {
            RunStats stats = worker.runOnce();   // receiver row is locked: waits lock_timeout, then gives up
            assertThat(stats.failed()).isEqualTo(1);
            assertThat(status(r.transferId())).isEqualTo("PENDING");
            assertThat(attempts(r.transferId())).isEqualTo(1);
        }

        makeDue(r.transferId());
        worker.runOnce();
        assertThat(status(r.transferId())).isEqualTo("COMPLETED");
        assertThat(balance(b)).isEqualByComparingTo("40.00");
        assertThat(settlement.reconcile().balanced()).isTrue();
    }

    // -------------------------------------------------------- admission control

    @Test
    void admissionControlRejectsNewNeftWhileTheBacklogIsOverdue() {
        BankProperties.Neft n = props.neft();
        BankProperties tight = new BankProperties(props.jwt(), props.corsOrigins(), props.cookieSecure(), props.limits(),
                new BankProperties.Neft(n.windowMinutes(), n.zone(), n.slaHours(), n.maxAttempts(), n.batchSize(),
                        n.pollIntervalMs(), false, n.lockTimeoutMs(), n.statementTimeoutMs(), n.txTimeoutSeconds(),
                        n.maxBackoffSeconds(), 1, 1));
        NeftPolicy policy = new NeftPolicy(tight, clock, jdbc);

        Person a = newPersonWithBalance("100.00");
        Person b = newPerson();
        TransferResult r = neft(a, b, "10.00");
        jdbc.update("UPDATE transfers SET settle_after = now() - interval '2 hours', "
                + "next_attempt_at = now() - interval '2 hours' WHERE id = ?", r.transferId());

        assertThatThrownBy(policy::requireCapacity).isInstanceOfSatisfying(ApiException.class, e -> {
            assertThat(e.getCode()).isEqualTo("NEFT_UNAVAILABLE");
            assertThat(e.getStatus().value()).isEqualTo(503);
        });

        worker.runOnce(); // backlog cleared
        assertThatCode(policy::requireCapacity).doesNotThrowAnyException();
        assertThat(status(r.transferId())).isEqualTo("COMPLETED");
    }

    // ---------------------------------------------------------------- helpers

    private TransferResult neft(Person from, Person to, String amount) {
        return money.transfer(from.userId(), from.accountId(), to.accountNumber(), inr(amount), null, key(), TransferMode.NEFT);
    }

    private void makeDue(UUID transferId) {
        jdbc.update("UPDATE transfers SET settle_after = now() - interval '1 minute', "
                + "next_attempt_at = now() - interval '1 minute' WHERE id = ?", transferId);
    }

    private BigDecimal clearing() {
        return jdbc.queryForObject("SELECT balance FROM accounts WHERE id = ?", BigDecimal.class,
                SystemAccounts.NEFT_CLEARING_ACCOUNT_ID);
    }

    private String status(UUID transferId) {
        return jdbc.queryForObject("SELECT status FROM transfers WHERE id = ?", String.class, transferId);
    }

    private int attempts(UUID transferId) {
        return jdbc.queryForObject("SELECT attempts FROM transfers WHERE id = ?", Integer.class, transferId);
    }

    private String lastError(UUID transferId) {
        return jdbc.queryForObject("SELECT last_error FROM transfers WHERE id = ?", String.class, transferId);
    }

    private long notifCount(Person p, String type) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM notifications WHERE user_id = ? AND type = ?",
                Long.class, p.userId(), type);
    }

    private String message(Person p, String type) {
        return jdbc.queryForObject("SELECT message FROM notifications WHERE user_id = ? AND type = ?",
                String.class, p.userId(), type);
    }

    /** Makes every UPDATE of this person's account row fail, i.e. crediting them is impossible. */
    private String injectCreditFailureFor(Person p) {
        String fn = "fail_credit_" + p.accountId().toString().replace("-", "");
        jdbc.execute("CREATE FUNCTION " + fn + "() RETURNS trigger AS $$ BEGIN "
                + "RAISE EXCEPTION 'injected failure'; END $$ LANGUAGE plpgsql");
        jdbc.execute("CREATE TRIGGER " + fn + " BEFORE UPDATE ON accounts FOR EACH ROW "
                + "WHEN (OLD.id = '" + p.accountId() + "') EXECUTE FUNCTION " + fn + "()");
        return fn;
    }

    private void removeInjectedFailure(String fn) {
        jdbc.execute("DROP TRIGGER IF EXISTS " + fn + " ON accounts");
        jdbc.execute("DROP FUNCTION IF EXISTS " + fn + "()");
    }

    /** Holds a row lock in another transaction/thread until closed. */
    private AutoCloseable holdRowLock(String selectForUpdate, UUID id) throws Exception {
        CountDownLatch locked = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        ExecutorService pool = Executors.newSingleThreadExecutor();
        Future<?> holder = pool.submit(() -> tx.executeWithoutResult(s -> {
            jdbc.queryForList(selectForUpdate, id);
            locked.countDown();
            try {
                release.await(60, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }));
        assertThat(locked.await(10, TimeUnit.SECONDS)).as("lock acquired").isTrue();
        return () -> {
            release.countDown();
            holder.get(10, TimeUnit.SECONDS);
            pool.shutdown();
        };
    }
}
