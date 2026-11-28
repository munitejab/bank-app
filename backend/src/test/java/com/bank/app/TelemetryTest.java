package com.bank.app;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.bank.app.account.SystemAccounts;
import com.bank.app.auth.AuthDtos.LoginRequest;
import com.bank.app.common.ApiException;
import com.bank.app.config.TelemetryLogsConfig;
import com.bank.app.transfer.NeftMetrics;
import com.bank.app.transfer.TransferMode;
import com.bank.app.transfer.TransferResult;
import io.micrometer.core.instrument.Meter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Tag;
import io.micrometer.registry.otlp.OtlpMeterRegistry;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationContext;

/**
 * Observability contract: the exact metric names Grafana dashboards and alerts depend on exist and track real
 * queue state, outcomes are timed and counted, labels stay low-cardinality, and export is off unless enabled.
 */
class TelemetryTest extends IntegrationTestBase {

    /** Every name here is referenced by a dashboard panel or an alert rule: renaming one breaks monitoring. */
    static final List<String> GAUGES = List.of(
            "bank.neft.queue.pending", "bank.neft.queue.pending_amount", "bank.neft.queue.due",
            "bank.neft.queue.retrying", "bank.neft.queue.past_sla", "bank.neft.queue.oldest_due_age_seconds",
            "bank.neft.clearing.mismatch", "bank.neft.worker.heartbeat_age_seconds");

    @Autowired MeterRegistry registry;
    @Autowired NeftMetrics neftMetrics;
    @Autowired ApplicationContext context;

    private double gauge(String name) {
        return registry.get(name).gauge().value();
    }

    private void makeDue(UUID id) {
        jdbc.update("UPDATE transfers SET settle_after = now() - interval '1 minute', "
                + "next_attempt_at = now() - interval '1 minute' WHERE id = ?", id);
    }

    @Test
    void everyGaugeTheDashboardsRelyOnIsRegistered() {
        for (String name : GAUGES) {
            assertThat(registry.find(name).gauge()).as(name).isNotNull();
        }
    }

    @Test
    void queueGaugesTrackThePendingQueue() {
        neftMetrics.refresh();
        double pendingBefore = gauge("bank.neft.queue.pending");
        double amountBefore = gauge("bank.neft.queue.pending_amount");
        Person a = newPersonWithBalance("500.00");
        Person b = newPerson();
        TransferResult r = money.transfer(a.userId(), a.accountId(), b.accountNumber(), inr("125.00"), null, key(), TransferMode.NEFT);

        neftMetrics.refresh();
        assertThat(gauge("bank.neft.queue.pending")).isEqualTo(pendingBefore + 1);
        assertThat(gauge("bank.neft.queue.pending_amount")).isEqualTo(amountBefore + 125.00);
        assertThat(gauge("bank.neft.clearing.mismatch")).as("books balance").isZero();

        makeDue(r.transferId());
        worker.runOnce();
        neftMetrics.refresh();
        assertThat(gauge("bank.neft.queue.pending")).isEqualTo(pendingBefore);
    }

    @Test
    void pastSlaGaugeRisesForAStuckTransferAndClearsOnceRefunded() {
        neftMetrics.refresh();
        double before = gauge("bank.neft.queue.past_sla");
        Person a = newPersonWithBalance("100.00");
        Person b = newPerson();
        TransferResult r = money.transfer(a.userId(), a.accountId(), b.accountNumber(), inr("10.00"), null, key(), TransferMode.NEFT);
        // as if the worker had been down for hours
        jdbc.update("UPDATE transfers SET sla_deadline = now() - interval '1 minute', "
                + "settle_after = now() - interval '5 hours', next_attempt_at = now() - interval '5 hours' WHERE id = ?", r.transferId());

        neftMetrics.refresh();
        assertThat(gauge("bank.neft.queue.past_sla")).isEqualTo(before + 1);
        assertThat(gauge("bank.neft.queue.oldest_due_age_seconds")).as("waiting about 5h").isGreaterThan(4 * 3600);

        worker.runOnce(); // refunds it
        neftMetrics.refresh();
        assertThat(gauge("bank.neft.queue.past_sla")).isEqualTo(before);
    }

    @Test
    void clearingMismatchGaugeCatchesCorruption() {
        jdbc.update("UPDATE accounts SET balance = balance + 7 WHERE id = ?", SystemAccounts.NEFT_CLEARING_ACCOUNT_ID);
        try {
            neftMetrics.refresh();
            assertThat(gauge("bank.neft.clearing.mismatch")).isEqualTo(7.0);
        } finally {
            jdbc.update("UPDATE accounts SET balance = balance - 7 WHERE id = ?", SystemAccounts.NEFT_CLEARING_ACCOUNT_ID);
        }
        neftMetrics.refresh();
        assertThat(gauge("bank.neft.clearing.mismatch")).isZero();
    }

    @Test
    void heartbeatResetsWhenTheWorkerRuns() {
        worker.runOnce();
        assertThat(gauge("bank.neft.worker.heartbeat_age_seconds")).isBetween(0.0, 5.0);
    }

    @Test
    void settlementIsTimedAndTaggedByOutcome() {
        Person a = newPersonWithBalance("100.00");
        Person b = newPerson();
        TransferResult r = money.transfer(a.userId(), a.accountId(), b.accountNumber(), inr("10.00"), null, key(), TransferMode.NEFT);
        long before = registry.find("bank.neft.process").tag("outcome", "settled").timers().stream().mapToLong(t -> t.count()).sum();
        makeDue(r.transferId());

        worker.runOnce();

        long after = registry.find("bank.neft.process").tag("outcome", "settled").timers().stream().mapToLong(t -> t.count()).sum();
        assertThat(after).isEqualTo(before + 1);
    }

    @Test
    void loginOutcomesAreCountedWithoutIdentifyingLabels() {
        double failuresBefore = registry.counter("bank.auth.login", "outcome", "failure").count();

        assertThatThrownBy(() -> auth.login(new LoginRequest("nobody-" + UUID.randomUUID() + "@test.com", "wrong-password"), "10.0.0.9"))
                .isInstanceOf(ApiException.class);

        assertThat(registry.counter("bank.auth.login", "outcome", "failure").count()).isEqualTo(failuresBefore + 1);
    }

    @Test
    void businessMetricsNeverCarryHighCardinalityLabels() {
        // user ids, emails, account numbers or transfer ids as labels would explode the series count (and leak identity)
        // "error" is Micrometer's own tag on observations: the exception class name or "none", so it is bounded
        Set<String> allowed = Set.of("outcome", "error");
        List<Meter> business = registry.getMeters().stream().filter(m -> m.getId().getName().startsWith("bank.")).toList();
        assertThat(business).isNotEmpty();
        for (Meter m : business) {
            assertThat(m.getId().getTags().stream().map(Tag::getKey)).as(m.getId().getName()).allMatch(allowed::contains);
        }
    }

    @Test
    void exportToGrafanaIsOffUnlessEnabled() {
        assertThat(context.getEnvironment().getProperty("management.otlp.metrics.export.enabled")).isEqualTo("false");
        assertThat(context.getEnvironment().getProperty("management.tracing.enabled")).isEqualTo("false");
        assertThat(context.getBeanNamesForType(OtlpMeterRegistry.class)).as("metrics push").isEmpty();
        assertThat(context.getBeanNamesForType(TelemetryLogsConfig.class)).as("log shipping").isEmpty();
    }
}
