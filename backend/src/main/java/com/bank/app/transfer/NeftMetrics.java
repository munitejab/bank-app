package com.bank.app.transfer;

import com.bank.app.admin.AdminDtos.Queue;
import com.bank.app.admin.AdminOverviewService;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import java.lang.management.ManagementFactory;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.ToDoubleFunction;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Business gauges for the NEFT queue: the numbers the Grafana dashboard and alert rules are built on.
 *
 * Gauges read a cached snapshot refreshed every 30 s, so exporting metrics never runs a query per export.
 * Names carry no unit suffix from Micrometer, so PromQL can rely on them exactly:
 *   bank_neft_queue_pending, _pending_amount, _due, _retrying, _past_sla, _oldest_due_age_seconds,
 *   bank_neft_clearing_mismatch, bank_neft_worker_heartbeat_age_seconds.
 * Deliberately NO per-user or per-account labels: that would explode the series count (and leak identity).
 */
@Component
public class NeftMetrics {

    private static final Logger log = LoggerFactory.getLogger(NeftMetrics.class);

    private record Snapshot(double pending, double pendingAmount, double due, double retrying, double pastSla,
                            double oldestDueAgeSeconds, double clearingMismatch) {
        static final Snapshot EMPTY = new Snapshot(0, 0, 0, 0, 0, 0, 0);
    }

    private final AtomicReference<Snapshot> snapshot = new AtomicReference<>(Snapshot.EMPTY);
    private final AdminOverviewService overview;
    private final NeftSettlementWorker worker;
    private final Clock clock;

    public NeftMetrics(MeterRegistry registry, AdminOverviewService overview, NeftSettlementWorker worker, Clock clock) {
        this.overview = overview;
        this.worker = worker;
        this.clock = clock;

        gauge(registry, "bank.neft.queue.pending", "NEFT transfers waiting to settle", s -> s.pending);
        gauge(registry, "bank.neft.queue.pending_amount", "Total INR held in the NEFT clearing queue", s -> s.pendingAmount);
        gauge(registry, "bank.neft.queue.due", "NEFT transfers due now (window reached)", s -> s.due);
        gauge(registry, "bank.neft.queue.retrying", "NEFT transfers that failed at least once", s -> s.retrying);
        gauge(registry, "bank.neft.queue.past_sla", "NEFT transfers past the SLA deadline (must be 0)", s -> s.pastSla);
        gauge(registry, "bank.neft.queue.oldest_due_age_seconds", "Seconds the oldest due transfer has waited", s -> s.oldestDueAgeSeconds);
        gauge(registry, "bank.neft.clearing.mismatch", "INR difference between clearing balance and pending total (must be 0)", s -> s.clearingMismatch);

        // Live, not cached: this is the "is the worker alive" signal and must keep rising if the worker stops.
        Gauge.builder("bank.neft.worker.heartbeat_age_seconds", this, NeftMetrics::heartbeatAge)
                .description("Seconds since the settlement worker last completed a run (0 if disabled on this instance)")
                .register(registry);
    }

    private void gauge(MeterRegistry registry, String name, String description, ToDoubleFunction<Snapshot> value) {
        Gauge.builder(name, snapshot, ref -> value.applyAsDouble(ref.get())).description(description).register(registry);
    }

    private double heartbeatAge() {
        NeftSettlementWorker.Status s = worker.status();
        if (!s.enabled()) {
            return 0;
        }
        Instant since = s.lastRunAt() != null ? s.lastRunAt()
                : clock.instant().minusMillis(ManagementFactory.getRuntimeMXBean().getUptime());
        return Math.max(0, Duration.between(since, clock.instant()).toSeconds());
    }

    @Scheduled(initialDelay = 5_000, fixedDelay = 30_000)
    public void refresh() {
        try {
            Queue q = overview.queueSnapshot();
            double oldest = q.oldestDueSince() == null ? 0
                    : Math.max(0, Duration.between(q.oldestDueSince(), clock.instant()).toSeconds());
            double mismatch = q.clearingBalance() == null ? 0
                    : q.clearingBalance().subtract(q.pendingAmount()).abs().doubleValue();
            snapshot.set(new Snapshot(q.pending(), q.pendingAmount().doubleValue(), q.dueNow(), q.retrying(),
                    q.pastSla(), oldest, mismatch));
        } catch (Exception e) {
            // Keep the last good values: a database blip must not fake an "all clear" or kill the scheduler.
            log.warn("Could not refresh NEFT gauges: {}", e.toString());
        }
    }
}
