package com.bank.app;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.bank.app.admin.AdminBootstrapService;
import com.bank.app.admin.AdminBootstrapService.Result;
import com.bank.app.admin.AdminDtos.AdminTransfer;
import com.bank.app.admin.AdminDtos.Overview;
import com.bank.app.admin.AdminDtos.Reconciliation;
import com.bank.app.admin.AdminOverviewService;
import com.bank.app.admin.AdminReconciliationService;
import com.bank.app.admin.AdminTransferService;
import com.bank.app.admin.AuditQueryService;
import com.bank.app.auth.AuthDtos.AuthResult;
import com.bank.app.auth.AuthDtos.LoginRequest;
import com.bank.app.auth.AuthDtos.SignupRequest;
import com.bank.app.common.ApiException;
import com.bank.app.transfer.TransferMode;
import com.bank.app.transfer.TransferResult;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.dao.DataAccessException;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

/**
 * The admin console: who may use it, what it reports, and that the audit trail and reconciliation
 * really catch what they exist to catch (including deliberately tampered data).
 */
@AutoConfigureMockMvc
class AdminConsoleTest extends IntegrationTestBase {

    @Autowired MockMvc mvc;
    @Autowired AdminOverviewService overview;
    @Autowired AdminReconciliationService reconciliation;
    @Autowired AdminTransferService adminTransfers;
    @Autowired AuditQueryService auditQuery;
    @Autowired AdminBootstrapService bootstrap;

    private static final List<String> ADMIN_PATHS = List.of(
            "/api/admin/overview", "/api/admin/reconciliation", "/api/admin/transfers/attention",
            "/api/admin/transfers", "/api/admin/audit", "/actuator/metrics");

    // ------------------------------------------------------------ authorization

    @Test
    void adminEndpointsRequireAdminRole() throws Exception {
        String user = signupToken(false);
        String admin = signupToken(true);

        for (String path : ADMIN_PATHS) {
            mvc.perform(get(path)).andExpect(status().isUnauthorized());                      // anonymous
            mvc.perform(authed(path, user)).andExpect(status().isForbidden());                // ordinary customer
            mvc.perform(authed(path, admin)).andExpect(status().isOk());                      // admin
        }
        mvc.perform(get("/actuator/health")).andExpect(status().isOk());                      // health stays public
    }

    @Test
    void roleIsReadFromTheDatabaseSoDemotionIsImmediate() throws Exception {
        AuthResult r = auth.signup(new SignupRequest("adm-" + UUID.randomUUID() + "@test.com", "password123", "Admin"));
        jdbc.update("UPDATE users SET role = 'ADMIN' WHERE id = ?", r.body().user().id());
        String token = r.body().accessToken();

        mvc.perform(authed("/api/admin/overview", token)).andExpect(status().isOk());
        jdbc.update("UPDATE users SET role = 'USER' WHERE id = ?", r.body().user().id());
        mvc.perform(authed("/api/admin/overview", token)).andExpect(status().isForbidden()); // same token, no re-login
    }

    @Test
    void loginResponseTellsTheClientTheRole() {
        Person p = newPerson();
        String email = jdbc.queryForObject("SELECT email FROM users WHERE id = ?", String.class, p.userId());
        assertThat(auth.login(new LoginRequest(email, "password123"), "127.0.0.1").body().user().role()).isEqualTo("USER");
    }

    @Test
    void adminApiIsReadOnly() throws Exception {
        String admin = signupToken(true);
        for (String path : List.of("/api/admin/overview", "/api/admin/transfers", "/api/admin/audit")) {
            mvc.perform(post(path).header("Authorization", "Bearer " + admin)).andExpect(status().is4xxClientError());
        }
    }

    // ----------------------------------------------------------------- overview

    @Test
    void overviewTracksTheNeftQueue() {
        Overview before = overview.snapshot();
        Person a = newPersonWithBalance("500.00");
        Person b = newPerson();
        TransferResult r = money.transfer(a.userId(), a.accountId(), b.accountNumber(), inr("125.00"), null, key(), TransferMode.NEFT);

        Overview during = overview.snapshot();
        assertThat(during.queue().pending()).isEqualTo(before.queue().pending() + 1);
        assertThat(during.queue().pendingAmount()).isEqualByComparingTo(before.queue().pendingAmount().add(inr("125.00")));
        assertThat(during.queue().clearingBalance()).isEqualByComparingTo(during.queue().pendingAmount());
        assertThat(during.checks()).anySatisfy(c -> {
            assertThat(c.name()).isEqualTo("Clearing account");
            assertThat(c.level()).isEqualTo("OK");
        });
        assertThat(during.activity().neft24h()).isGreaterThan(before.activity().neft24h());
        assertThat(during.hourly()).hasSize(24);
        assertThat(during.hourly().get(23).neft()).isGreaterThanOrEqualTo(1);

        makeDue(r.transferId());
        worker.runOnce();
        Overview after = overview.snapshot();
        assertThat(after.queue().pending()).isEqualTo(before.queue().pending());
        assertThat(after.activity().neftSettled24h()).isGreaterThan(before.activity().neftSettled24h());
    }

    @Test
    void overviewShowsWorkerHeartbeatAndTechnicalMetrics() {
        worker.runOnce();

        Overview o = overview.snapshot();

        assertThat(o.worker().lastRunAt()).isNotNull();
        assertThat(o.worker().alive()).isTrue();
        assertThat(o.worker().lastRunMillis()).isNotNull();
        assertThat(o.technical().heapMaxMb()).isPositive();
        assertThat(o.technical().uptimeSeconds()).isNotNegative();
        assertThat(o.technical().dbConnectionsMax()).as("Hikari pool size reported").isEqualTo(20);
        assertThat(o.generatedAt()).isNotNull();
    }

    // -------------------------------------------------------- needs attention

    @Test
    void stuckTransfersAreListedWithTheirReasonAndDisappearOnceResolved() {
        Person a = newPersonWithBalance("500.00");
        Person b = newPerson();
        TransferResult pastSla = money.transfer(a.userId(), a.accountId(), b.accountNumber(), inr("10.00"), null, key(), TransferMode.NEFT);
        TransferResult overdue = money.transfer(a.userId(), a.accountId(), b.accountNumber(), inr("20.00"), null, key(), TransferMode.NEFT);
        TransferResult healthy = money.transfer(a.userId(), a.accountId(), b.accountNumber(), inr("30.00"), null, key(), TransferMode.NEFT);
        // as if the worker had been down for hours: the deadline has passed and the transfer is long overdue
        jdbc.update("UPDATE transfers SET sla_deadline = now() - interval '1 minute', "
                + "next_attempt_at = now() - interval '5 hours' WHERE id = ?", pastSla.transferId());
        jdbc.update("UPDATE transfers SET settle_after = now() - interval '30 minutes', "
                + "next_attempt_at = now() - interval '30 minutes' WHERE id = ?", overdue.transferId());

        List<AdminTransfer> attention = adminTransfers.needingAttention();

        assertThat(reasonOf(attention, pastSla.transferId())).isEqualTo("PAST_SLA");
        assertThat(reasonOf(attention, overdue.transferId())).isEqualTo("OVERDUE");
        assertThat(reasonOf(attention, healthy.transferId())).as("a normal queued transfer is not flagged").isNull();
        assertThat(attention.indexOf(find(attention, pastSla.transferId())))
                .as("worst first").isLessThan(attention.indexOf(find(attention, overdue.transferId())));
        assertThat(overview.snapshot().checks()).anySatisfy(c -> {
            assertThat(c.name()).isEqualTo("NEFT SLA");
            assertThat(c.level()).isEqualTo("CRIT");
        });

        worker.runOnce(); // refunds the past-SLA one, settles the overdue one
        List<AdminTransfer> after = adminTransfers.needingAttention();
        assertThat(find(after, pastSla.transferId())).isNull();
        assertThat(find(after, overdue.transferId())).isNull();

        makeDue(healthy.transferId()); // leave nothing pending for other tests
        worker.runOnce();
    }

    @Test
    void transferListFiltersAndRejectsUnknownValues() {
        Person a = newPersonWithBalance("100.00");
        Person b = newPerson();
        money.transfer(a.userId(), a.accountId(), b.accountNumber(), inr("5.00"), null, key());

        var imps = adminTransfers.list("completed", "imps", 0, 5);
        assertThat(imps.items()).isNotEmpty().allSatisfy(t -> {
            assertThat(t.mode()).isEqualTo("IMPS");
            assertThat(t.status()).isEqualTo("COMPLETED");
        });
        assertThatThrownBy(() -> adminTransfers.list("bogus' OR 1=1 --", null, 0, 5))
                .isInstanceOfSatisfying(ApiException.class, e -> assertThat(e.getCode()).isEqualTo("INVALID_FILTER"));
    }

    // ---------------------------------------------------------- reconciliation

    @Test
    void reconciliationIsCleanOnHealthyDataAndCatchesTampering() {
        Person a = newPersonWithBalance("100.00");
        Person b = newPerson();
        money.transfer(a.userId(), a.accountId(), b.accountNumber(), inr("25.00"), null, key());
        assertThat(reconciliation.run().allClear()).as("healthy baseline").isTrue();

        // 1) money appears out of nowhere on one account: balance no longer matches its ledger
        jdbc.update("UPDATE accounts SET balance = balance + 5 WHERE id = ?", b.accountId());
        try {
            Reconciliation r = reconciliation.run();
            assertThat(r.allClear()).isFalse();
            assertThat(r.accountMismatches()).anySatisfy(m -> {
                assertThat(m.accountId()).isEqualTo(b.accountId());
                assertThat(m.balance().subtract(m.ledgerNet())).isEqualByComparingTo("5");
            });
            assertThat(r.conservation().balanced()).as("money was created").isFalse();
        } finally {
            jdbc.update("UPDATE accounts SET balance = balance - 5 WHERE id = ?", b.accountId());
        }

        // 2) a transfer record with no ledger legs
        UUID bogus = UUID.randomUUID();
        jdbc.update("INSERT INTO transfers (id, from_account_id, to_account_id, amount, status, mode, created_at, settled_at) "
                + "VALUES (?, ?, ?, 1.00, 'COMPLETED', 'IMPS', now(), now())", bogus, a.accountId(), b.accountId());
        try {
            Reconciliation r = reconciliation.run();
            assertThat(r.allClear()).isFalse();
            assertThat(r.legMismatches()).anySatisfy(m -> {
                assertThat(m.transferId()).isEqualTo(bogus);
                assertThat(m.legs()).isZero();
                assertThat(m.expectedLegs()).isEqualTo(2);
            });
        } finally {
            jdbc.update("DELETE FROM transfers WHERE id = ?", bogus);
        }

        assertThat(reconciliation.run().allClear()).as("clean again once restored").isTrue();
    }

    @Test
    void reconciliationUnderstandsNeftLifecycleLegs() {
        Person a = newPersonWithBalance("300.00");
        Person b = newPerson();
        TransferResult settled = money.transfer(a.userId(), a.accountId(), b.accountNumber(), inr("10.00"), null, key(), TransferMode.NEFT);
        TransferResult refunded = money.transfer(a.userId(), a.accountId(), b.accountNumber(), inr("20.00"), null, key(), TransferMode.NEFT);
        TransferResult pending = money.transfer(a.userId(), a.accountId(), b.accountNumber(), inr("30.00"), null, key(), TransferMode.NEFT);
        makeDue(settled.transferId());
        jdbc.update("UPDATE transfers SET sla_deadline = now() - interval '1 minute', "
                + "next_attempt_at = now() - interval '2 minutes' WHERE id = ?", refunded.transferId());
        worker.runOnce(); // one settled, one refunded, one still pending

        Reconciliation r = reconciliation.run();

        assertThat(r.legMismatches()).as("2 legs while pending, 4 once settled or refunded").isEmpty();
        assertThat(r.clearing().balanced()).isTrue();
        assertThat(r.allClear()).isTrue();

        makeDue(pending.transferId());
        worker.runOnce();
    }

    // -------------------------------------------------------------------- audit

    @Test
    void moneyEventsAreAuditedOnceEvenWhenTheRequestIsReplayed() {
        Person a = newPersonWithBalance("100.00");
        Person b = newPerson();
        String k = key();

        TransferResult r = money.transfer(a.userId(), a.accountId(), b.accountNumber(), inr("40.00"), null, k);
        money.transfer(a.userId(), a.accountId(), b.accountNumber(), inr("40.00"), null, k); // replay

        List<String> rows = jdbc.queryForList("SELECT detail FROM audit_log WHERE action = 'TRANSFER_IMPS' AND target_id = ?",
                String.class, r.transferId().toString());
        assertThat(rows).hasSize(1);
        assertThat(rows.get(0)).contains("INR 40.00").doesNotContain(b.accountNumber()); // masked, never the full number
        assertThat(jdbc.queryForObject("SELECT actor_user_id FROM audit_log WHERE action = 'TRANSFER_IMPS' AND target_id = ?",
                UUID.class, r.transferId().toString())).isEqualTo(a.userId());
    }

    @Test
    void neftLifecycleIsAuditedEndToEnd() {
        Person a = newPersonWithBalance("100.00");
        Person b = newPerson();
        TransferResult r = money.transfer(a.userId(), a.accountId(), b.accountNumber(), inr("15.00"), null, key(), TransferMode.NEFT);
        makeDue(r.transferId());
        worker.runOnce();

        assertThat(auditActions(r.transferId())).containsExactlyInAnyOrder("NEFT_QUEUED", "NEFT_SETTLED");
        assertThat(jdbc.queryForObject("SELECT actor_label FROM audit_log WHERE action = 'NEFT_SETTLED' AND target_id = ?",
                String.class, r.transferId().toString())).isEqualTo("system:neft-worker");
    }

    @Test
    void refusedMoneyRequestsAreAuditedEvenThoughTheirTransactionRolledBack() throws Exception {
        AuthResult user = auth.signup(new SignupRequest("rej-" + UUID.randomUUID() + "@test.com", "password123", "Poor"));
        Person other = newPerson();
        String body = "{\"fromAccountId\":\"" + user.body().account().id() + "\",\"toAccountNumber\":\""
                + other.accountNumber() + "\",\"amount\":\"500.00\",\"mode\":\"NEFT\"}";

        mvc.perform(post("/api/transfers").header("Authorization", "Bearer " + user.body().accessToken())
                        .header("Idempotency-Key", key()).contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.code").value("INSUFFICIENT_FUNDS"));

        List<String> details = jdbc.queryForList("SELECT detail FROM audit_log WHERE action = 'MONEY_REJECTED' "
                + "AND outcome = 'FAILURE' AND actor_user_id = ?", String.class, user.body().user().id());
        assertThat(details).hasSize(1);
        assertThat(details.get(0)).contains("NEFT transfer").contains("INSUFFICIENT_FUNDS");
        assertThat(balance(new Person(user.body().user().id(), user.body().account().id(), user.body().account().accountNumber())))
                .isEqualByComparingTo("0");
    }

    @Test
    void failedLoginsAreAuditedWithAttemptedEmailAndIpButNeverThePassword() {
        String email = "ghost-" + UUID.randomUUID() + "@test.com";

        assertThatThrownBy(() -> auth.login(new LoginRequest(email, "super-secret-guess"), "10.9.8.7"))
                .isInstanceOfSatisfying(ApiException.class, e -> assertThat(e.getCode()).isEqualTo("INVALID_CREDENTIALS"));

        var rows = auditQuery.search("LOGIN", "FAILURE", email, null, 0, 10).items();
        assertThat(rows).hasSize(1);
        assertThat(rows.get(0).actor()).isEqualTo(email);
        assertThat(rows.get(0).ip()).isEqualTo("10.9.8.7");
        assertThat(rows.get(0).detail()).doesNotContain("super-secret-guess");
    }

    @Test
    void signupLoginAndLogoutAreAudited() {
        String email = "life-" + UUID.randomUUID() + "@test.com";
        AuthResult s = auth.signup(new SignupRequest(email, "password123", "Life Cycle"));
        auth.login(new LoginRequest(email, "password123"), "10.0.0.5");

        var rows = auditQuery.search(null, "SUCCESS", email, null, 0, 20).items();
        assertThat(rows).extracting("action").contains("SIGNUP", "LOGIN");
        assertThat(rows).filteredOn(r -> r.action().equals("LOGIN")).allSatisfy(r -> assertThat(r.ip()).isEqualTo("10.0.0.5"));
        assertThat(s.body().user().role()).isEqualTo("USER");
    }

    @Test
    void auditLogCannotBeAlteredOrErased() {
        Person p = newPerson(); // writes a SIGNUP audit row
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM audit_log WHERE actor_user_id = ?", Long.class, p.userId()))
                .isGreaterThanOrEqualTo(1);

        assertThatThrownBy(() -> jdbc.update("UPDATE audit_log SET detail = 'tampered' WHERE actor_user_id = ?", p.userId()))
                .isInstanceOf(DataAccessException.class).hasMessageContaining("append-only");
        assertThatThrownBy(() -> jdbc.update("DELETE FROM audit_log WHERE actor_user_id = ?", p.userId()))
                .isInstanceOf(DataAccessException.class).hasMessageContaining("append-only");
        assertThatThrownBy(() -> jdbc.execute("TRUNCATE audit_log"))
                .isInstanceOf(DataAccessException.class).hasMessageContaining("append-only");
    }

    @Test
    void auditSearchBindsFiltersSafely() {
        Person p = newPerson();
        String email = jdbc.queryForObject("SELECT email FROM users WHERE id = ?", String.class, p.userId());

        assertThat(auditQuery.search(null, null, email, null, 0, 10).items()).isNotEmpty()
                .allSatisfy(r -> assertThat(r.actor()).isEqualTo(email));
        assertThat(auditQuery.search(null, null, "%", null, 0, 10).items())
                .as("a literal percent sign, not a wildcard").isEmpty();
        assertThat(auditQuery.search(null, null, "x' OR '1'='1", null, 0, 10).items()).isEmpty();
        assertThat(auditQuery.search(null, null, null, Instant.now().plusSeconds(3600), 0, 10).items())
                .as("nothing in the future").isEmpty();
        assertThatThrownBy(() -> auditQuery.search("DROP TABLE users", null, null, null, 0, 10))
                .isInstanceOfSatisfying(ApiException.class, e -> assertThat(e.getCode()).isEqualTo("INVALID_FILTER"));
        assertThatThrownBy(() -> auditQuery.search(null, "MAYBE", null, null, 0, 10))
                .isInstanceOfSatisfying(ApiException.class, e -> assertThat(e.getCode()).isEqualTo("INVALID_FILTER"));
    }

    @Test
    void viewingTheAuditLogIsItselfAudited() throws Exception {
        AuthResult admin = auth.signup(new SignupRequest("watch-" + UUID.randomUUID() + "@test.com", "password123", "Watcher"));
        jdbc.update("UPDATE users SET role = 'ADMIN' WHERE id = ?", admin.body().user().id());

        mvc.perform(authed("/api/admin/audit", admin.body().accessToken())).andExpect(status().isOk());
        mvc.perform(authed("/api/admin/reconciliation", admin.body().accessToken())).andExpect(status().isOk());

        List<String> views = jdbc.queryForList("SELECT detail FROM audit_log WHERE action = 'ADMIN_VIEW' AND actor_user_id = ?",
                String.class, admin.body().user().id());
        assertThat(views).hasSize(2);
        assertThat(views).anyMatch(d -> d.startsWith("Audit log viewed"));
        assertThat(views).anyMatch(d -> d.startsWith("Reconciliation run"));
    }

    // ---------------------------------------------------------------- bootstrap

    @Test
    void bootstrapCreatesAnAdminWhoCanLogInAndIsAuditedWithoutThePassword() {
        String email = "root-" + UUID.randomUUID() + "@test.com";
        String password = "a-long-secret-pass-123";

        assertThat(bootstrap.ensureAdmin(email, password)).isEqualTo(Result.CREATED);
        assertThat(bootstrap.ensureAdmin(email, password)).as("idempotent").isEqualTo(Result.ALREADY_ADMIN);

        var login = auth.login(new LoginRequest(email, password), "127.0.0.1");
        assertThat(login.body().user().role()).isEqualTo("ADMIN");
        assertThat(login.body().account()).as("admin has an account like everyone").isNotNull();
        String detail = jdbc.queryForObject("SELECT detail FROM audit_log WHERE action = 'ADMIN_BOOTSTRAP' "
                + "AND actor_user_id = ?", String.class, login.body().user().id());
        assertThat(detail).doesNotContain(password);
    }

    @Test
    void bootstrapNeverPromotesAnExistingUserAndRejectsWeakPasswords() {
        Person squatter = newPerson();
        String email = jdbc.queryForObject("SELECT email FROM users WHERE id = ?", String.class, squatter.userId());

        assertThat(bootstrap.ensureAdmin(email, "a-long-secret-pass-123")).isEqualTo(Result.EXISTING_USER_NOT_PROMOTED);
        assertThat(jdbc.queryForObject("SELECT role FROM users WHERE id = ?", String.class, squatter.userId())).isEqualTo("USER");

        String fresh = "weak-" + UUID.randomUUID() + "@test.com";
        assertThat(bootstrap.ensureAdmin(fresh, "short")).isEqualTo(Result.REJECTED);
        assertThat(bootstrap.ensureAdmin("not-an-email", "a-long-secret-pass-123")).isEqualTo(Result.REJECTED);
        assertThat(bootstrap.ensureAdmin(fresh, null)).isEqualTo(Result.REJECTED);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM users WHERE email = ?", Long.class, fresh)).isZero();
    }

    @Test
    void theClearingSystemUserCanNeverBeAnAdminOrLogIn() {
        assertThat(jdbc.queryForObject("SELECT role FROM users WHERE email = 'neft-clearing@system.internal'", String.class))
                .isEqualTo("USER");
        assertThatThrownBy(() -> auth.login(new LoginRequest("neft-clearing@system.internal", "!locked!"), "127.0.0.1"))
                .isInstanceOfSatisfying(ApiException.class, e -> assertThat(e.getCode()).isEqualTo("INVALID_CREDENTIALS"));
    }

    // ------------------------------------------------------------------ helpers

    private String signupToken(boolean admin) {
        AuthResult r = auth.signup(new SignupRequest("tok-" + UUID.randomUUID() + "@test.com", "password123", "Token User"));
        if (admin) {
            jdbc.update("UPDATE users SET role = 'ADMIN' WHERE id = ?", r.body().user().id());
        }
        return r.body().accessToken();
    }

    private static MockHttpServletRequestBuilder authed(String path, String token) {
        return get(path).header("Authorization", "Bearer " + token);
    }

    private void makeDue(UUID transferId) {
        jdbc.update("UPDATE transfers SET settle_after = now() - interval '1 minute', "
                + "next_attempt_at = now() - interval '1 minute' WHERE id = ?", transferId);
    }

    private List<String> auditActions(UUID transferId) {
        return jdbc.queryForList("SELECT action FROM audit_log WHERE target_id = ? AND outcome = 'SUCCESS'",
                String.class, transferId.toString());
    }

    private static AdminTransfer find(List<AdminTransfer> list, UUID id) {
        return list.stream().filter(t -> t.id().equals(id)).findFirst().orElse(null);
    }

    private static String reasonOf(List<AdminTransfer> list, UUID id) {
        AdminTransfer t = find(list, id);
        return t == null ? null : t.reason();
    }

    @SuppressWarnings("unused")
    private static Timestamp ts(Instant i) {
        return Timestamp.from(i);
    }
}
