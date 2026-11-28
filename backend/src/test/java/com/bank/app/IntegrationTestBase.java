package com.bank.app;

import static org.assertj.core.api.Assertions.assertThat;

import com.bank.app.account.AccountService;
import com.bank.app.auth.AuthDtos.AuthResult;
import com.bank.app.auth.AuthDtos.SignupRequest;
import com.bank.app.auth.AuthService;
import com.bank.app.common.ApiException;
import com.bank.app.config.BankProperties;
import com.bank.app.money.MoneyService;
import com.bank.app.notification.NotificationService;
import com.bank.app.transfer.NeftSettlementService;
import com.bank.app.transfer.NeftSettlementWorker;
import com.bank.app.transfer.TransferQueryService;
import io.zonky.test.db.postgres.embedded.EmbeddedPostgres;
import java.io.IOException;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * Boots the full app against a real, throw-away PostgreSQL (started in-process, no Docker).
 * All subclasses share one Spring context and one database; tests isolate themselves by creating
 * fresh users/accounts, so they never see each other's data.
 */
@SpringBootTest(properties = {
        "spring.datasource.hikari.schema=public",
        "spring.flyway.schemas=public",
        "spring.flyway.default-schema=public",
        "spring.jpa.properties.hibernate.default_schema=public",
        "spring.datasource.hikari.maximum-pool-size=20",
        // Tests drive the NEFT worker by hand (runOnce) so they are deterministic.
        "bank.neft.worker-enabled=false"
})
abstract class IntegrationTestBase {

    static final EmbeddedPostgres PG;

    static {
        try {
            PG = EmbeddedPostgres.builder().start();
        } catch (IOException e) {
            throw new ExceptionInInitializerError(e);
        }
    }

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry r) {
        r.add("spring.datasource.url", () -> PG.getJdbcUrl("postgres", "postgres"));
        r.add("spring.datasource.username", () -> "postgres");
        r.add("spring.datasource.password", () -> "postgres");
    }

    @Autowired protected AuthService auth;
    @Autowired protected MoneyService money;
    @Autowired protected AccountService accounts;
    @Autowired protected JdbcTemplate jdbc;
    @Autowired protected BankProperties props;
    @Autowired protected NeftSettlementWorker worker;
    @Autowired protected NeftSettlementService settlement;
    @Autowired protected NotificationService notifications;
    @Autowired protected TransferQueryService transferQueries;
    @Autowired protected java.time.Clock clock;

    protected record Person(UUID userId, UUID accountId, String accountNumber) {}

    /** Result of one concurrent task: either a value, or the business error (ApiException) it hit. */
    protected record Outcome<T>(T value, ApiException error) {
        boolean ok() { return error == null; }
        String code() { return error == null ? null : error.getCode(); }
    }

    protected Person newPerson() {
        AuthResult r = auth.signup(new SignupRequest(
                "u-" + UUID.randomUUID() + "@test.com", "password123", "Test User"));
        return new Person(r.body().user().id(), r.body().account().id(), r.body().account().accountNumber());
    }

    protected Person newPersonWithBalance(String amount) {
        Person p = newPerson();
        money.deposit(p.userId(), p.accountId(), inr(amount), "seed", key());
        return p;
    }

    protected BigDecimal balance(Person p) {
        return accounts.getByUser(p.userId()).balance();
    }

    protected static String key() {
        return UUID.randomUUID().toString();
    }

    protected static BigDecimal inr(String v) {
        return new BigDecimal(v);
    }

    /** Ledger invariant: an account's balance always equals the sum of its ledger entries. */
    protected void assertLedgerMatchesBalance(Person p) {
        BigDecimal ledger = jdbc.queryForObject(
                "SELECT COALESCE(SUM(CASE WHEN type IN ('DEPOSIT','TRANSFER_IN','TRANSFER_REFUND') THEN amount ELSE -amount END), 0) "
                        + "FROM transactions WHERE account_id = ?", BigDecimal.class, p.accountId());
        assertThat(balance(p)).as("balance vs ledger sum").isEqualByComparingTo(ledger);
    }

    protected long ledgerRows(Person p, String type) {
        Long n = jdbc.queryForObject(
                "SELECT COUNT(*) FROM transactions WHERE account_id = ? AND type = ?", Long.class, p.accountId(), type);
        return n == null ? 0 : n;
    }

    /**
     * Starts every task at the same instant (all threads are parked on a latch first) and collects the
     * outcomes. Business errors become Outcomes; any other exception (deadlock, SQL error, ...) fails the test.
     */
    protected <T> List<Outcome<T>> race(List<Callable<T>> tasks) throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(tasks.size());
        CountDownLatch ready = new CountDownLatch(tasks.size());
        CountDownLatch go = new CountDownLatch(1);
        List<Future<Outcome<T>>> futures = new ArrayList<>();
        for (Callable<T> t : tasks) {
            futures.add(pool.submit(() -> {
                ready.countDown();
                go.await();
                try {
                    return new Outcome<>(t.call(), null);
                } catch (ApiException e) {
                    return new Outcome<>(null, e);
                }
            }));
        }
        ready.await();
        go.countDown();
        List<Outcome<T>> results = new ArrayList<>();
        try {
            for (Future<Outcome<T>> f : futures) {
                results.add(f.get(60, TimeUnit.SECONDS));
            }
        } finally {
            pool.shutdownNow();
        }
        return results;
    }

    protected static <T> long count(List<Outcome<T>> outcomes, boolean ok) {
        return outcomes.stream().filter(o -> o.ok() == ok).count();
    }
}
