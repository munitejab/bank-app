package com.bank.app.transfer;

import com.bank.app.common.Failures;
import com.bank.app.config.BankProperties;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.observation.Observation;
import io.micrometer.observation.ObservationRegistry;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Drains the NEFT queue. It polls every minute; the half-hour batch windows only decide WHEN a transfer
 * becomes eligible (its next_attempt_at), not when the worker runs. That is what makes it self-healing:
 * after downtime, a restart or a slow run, the next poll simply processes everything that is overdue,
 * oldest first, with no per-run cap. It is safe to run on several instances at once (SKIP LOCKED).
 *
 * Nothing in here can throw out of a run: every failure is contained to one transfer, recorded, retried
 * with backoff and, at the latest at the SLA deadline, resolved by refunding the sender.
 */
@Component
public class NeftSettlementWorker {

    private static final Logger log = LoggerFactory.getLogger(NeftSettlementWorker.class);

    private static final Duration WARN_AFTER = Duration.ofHours(1);
    private static final Duration ERROR_AFTER = Duration.ofHours(2);

    /** What one run did, for logs and tests. */
    public record RunStats(int settled, int refunded, int skipped, int failed) {
        int handled() { return settled + refunded; }
    }

    private final NeftSettlementService service;
    private final BankProperties.Neft cfg;
    /** Heartbeat for the admin console: proves the worker is alive and shows what its last run did. */
    public record Status(boolean enabled, Instant lastRunAt, Long lastRunMillis, RunStats lastStats) {}

    private final Clock clock;
    private final MeterRegistry meters;
    private final ObservationRegistry observations;
    private volatile boolean stopping;
    private volatile Instant lastRunAt;
    private volatile long lastRunMillis;
    private volatile RunStats lastStats;

    public NeftSettlementWorker(NeftSettlementService service, BankProperties props, Clock clock, MeterRegistry meters,
                                ObservationRegistry observations) {
        this.service = service;
        this.cfg = props.neft();
        this.clock = clock;
        this.meters = meters;
        this.observations = observations;
    }

    public Status status() {
        return new Status(cfg.workerEnabled(), lastRunAt, lastRunAt == null ? null : lastRunMillis, lastStats);
    }

    @jakarta.annotation.PreDestroy
    void stop() {
        stopping = true; // finish the transfer in flight, take no new ones
    }

    @Scheduled(initialDelayString = "${bank.neft.poll-interval-ms:60000}",
            fixedDelayString = "${bank.neft.poll-interval-ms:60000}")
    void scheduledRun() {
        if (!cfg.workerEnabled()) {
            return;
        }
        try {
            runOnce();
        } catch (Throwable t) { // a scheduled task that throws is silently cancelled by some schedulers: never let it
            log.error("NEFT settlement run crashed; will retry on the next poll", t);
        }
    }

    public RunStats runOnce() {
        long startedNanos = System.nanoTime();
        int settled = 0, refunded = 0, skipped = 0, failed = 0;
        Set<UUID> seen = new HashSet<>();

        while (!stopping) {
            List<UUID> ids;
            try {
                ids = service.findDueIds(clock.instant(), cfg.batchSize());
            } catch (Exception e) {
                log.error("NEFT worker cannot list due transfers (database unavailable?): {}", Failures.describe(e));
                break;
            }
            // Rows we already tried in this run (locked elsewhere, or just rescheduled) are not retried now.
            List<UUID> fresh = ids.stream().filter(seen::add).toList();
            if (fresh.isEmpty()) {
                break;
            }
            for (UUID id : fresh) {
                if (stopping) break;
                NeftSettlementService.Outcome outcome = attempt(id, true);
                if (outcome == null) failed++;
                else switch (outcome) {
                    case SETTLED -> settled++;
                    case REFUNDED -> refunded++;
                    case SKIPPED -> skipped++;
                }
            }
            if (ids.size() < cfg.batchSize()) {
                break;
            }
        }

        RunStats stats = new RunStats(settled, refunded, skipped, failed);
        if (stats.handled() > 0 || failed > 0) {
            log.info("NEFT run: settled={} refunded={} skipped={} failed={}", settled, refunded, skipped, failed);
        }
        meters.counter("bank.neft.settled").increment(settled);
        meters.counter("bank.neft.refunded").increment(refunded);
        meters.counter("bank.neft.attempts.failed").increment(failed);
        monitor();
        this.lastStats = stats;
        this.lastRunMillis = (System.nanoTime() - startedNanos) / 1_000_000;
        this.lastRunAt = clock.instant();
        return stats;
    }

    /**
     * @return the outcome, or null if the attempt failed (the failure has been recorded for a later retry)
     */
    private NeftSettlementService.Outcome attempt(UUID id, boolean allowImmediateRefund) {
        try {
            return observed(id);
        } catch (PermanentSettlementException e) {
            log.error("NEFT transfer {} can never settle ({}); refunding the sender", id, e.getUserReason(), e);
            if (!record(id, e, true, e.getUserReason())) return null;
            // Go straight to the refund instead of waiting for the next poll.
            return allowImmediateRefund ? attempt(id, false) : null;
        } catch (Exception e) {
            if (Failures.isTransient(e)) {
                log.warn("NEFT transfer {} hit a transient failure, will retry: {}", id, Failures.describe(e));
            } else {
                log.error("NEFT transfer {} failed unexpectedly, will retry: {}", id, Failures.describe(e), e);
            }
            record(id, e, false, null);
            return null;
        }
    }

    /**
     * One span + one timer (bank.neft.process, tagged with the outcome) per transfer. The span nests the
     * database calls and carries the error if settlement fails, so a failed settlement is one click from its logs.
     * Tags are low-cardinality on purpose: the transfer id is NOT a tag.
     */
    private NeftSettlementService.Outcome observed(UUID id) {
        Observation obs = Observation.createNotStarted("bank.neft.process", observations).start();
        try (Observation.Scope ignored = obs.openScope()) {
            NeftSettlementService.Outcome outcome = service.process(id);
            obs.lowCardinalityKeyValue("outcome", outcome.name().toLowerCase());
            return outcome;
        } catch (RuntimeException e) {
            obs.lowCardinalityKeyValue("outcome", e instanceof PermanentSettlementException ? "permanent_failure" : "error");
            obs.error(e);
            throw e;
        } finally {
            obs.stop();
        }
    }

    private boolean record(UUID id, Throwable error, boolean permanent, String userReason) {
        try {
            service.recordFailure(id, error, permanent, userReason);
            return true;
        } catch (Exception e) {
            // Not fatal: the row is still PENDING and still due, so the next poll picks it up again.
            log.error("NEFT transfer {}: could not record failure, it stays due and will be retried: {}",
                    id, Failures.describe(e));
            return false;
        }
    }

    /** Early warning long before the 4h SLA, plus a continuous check of the money invariant. */
    private void monitor() {
        try {
            Instant now = clock.instant();
            NeftSettlementService.Backlog backlog = service.backlog(now);
            if (backlog.oldestDueSince() != null) {
                Duration waiting = Duration.between(backlog.oldestDueSince(), now);
                if (waiting.compareTo(ERROR_AFTER) >= 0) {
                    log.error("NEFT SLA RISK: {} transfers due, oldest waiting {} (SLA {}h)",
                            backlog.due(), waiting, cfg.slaHours());
                } else if (waiting.compareTo(WARN_AFTER) >= 0) {
                    log.warn("NEFT backlog: {} transfers due, oldest waiting {}", backlog.due(), waiting);
                }
            }
            NeftSettlementService.Reconciliation r = service.reconcile();
            if (!r.balanced()) {
                log.error("NEFT RECONCILIATION MISMATCH: clearing account holds {} but pending transfers total {}",
                        r.clearingBalance(), r.pendingTotal());
            }
        } catch (Exception e) {
            log.warn("NEFT monitoring check failed: {}", Failures.describe(e));
        }
    }
}
