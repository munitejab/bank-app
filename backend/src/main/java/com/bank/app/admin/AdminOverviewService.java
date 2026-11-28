package com.bank.app.admin;

import com.bank.app.account.SystemAccounts;
import com.bank.app.admin.AdminDtos.Activity;
import com.bank.app.admin.AdminDtos.Check;
import com.bank.app.admin.AdminDtos.HourBucket;
import com.bank.app.admin.AdminDtos.Overview;
import com.bank.app.admin.AdminDtos.Queue;
import com.bank.app.admin.AdminDtos.Technical;
import com.bank.app.admin.AdminDtos.WorkerInfo;
import com.bank.app.config.BankProperties;
import com.bank.app.transfer.NeftSettlementWorker;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import java.lang.management.ManagementFactory;
import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.concurrent.TimeUnit;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * One snapshot for the dashboard: business numbers from the database, technical numbers from Micrometer
 * and the JVM, the settlement worker's heartbeat, and a list of health checks that turn them into a verdict.
 */
@Service
public class AdminOverviewService {

    // Waiting-time thresholds for the oldest due NEFT transfer (the SLA is 4h, we want to know long before).
    static final Duration WARN_WAIT = Duration.ofMinutes(15);
    static final Duration CRIT_WAIT = Duration.ofMinutes(60);

    private final JdbcTemplate jdbc;
    private final MeterRegistry meters;
    private final NeftSettlementWorker worker;
    private final BankProperties.Neft cfg;
    private final Clock clock;

    public AdminOverviewService(JdbcTemplate jdbc, MeterRegistry meters, NeftSettlementWorker worker,
                                BankProperties props, Clock clock) {
        this.jdbc = jdbc;
        this.meters = meters;
        this.worker = worker;
        this.cfg = props.neft();
        this.clock = clock;
    }

    @Transactional(readOnly = true)
    public Overview snapshot() {
        Instant now = clock.instant();
        Queue queue = queue(now);
        Activity activity = activity(now);
        WorkerInfo workerInfo = workerInfo(now);
        Technical technical = technical();
        List<Check> checks = checks(now, queue, workerInfo);
        return new Overview(now, worst(checks), checks, queue, activity, workerInfo, technical, hourly());
    }

    /** Queue numbers only (one cheap statement). Also feeds the Grafana gauges, see NeftMetrics. */
    @Transactional(readOnly = true)
    public Queue queueSnapshot() {
        return queue(clock.instant());
    }

    private Queue queue(Instant now) {
        Timestamp t = Timestamp.from(now);
        return jdbc.queryForObject(
                "SELECT COUNT(*) AS pending, COALESCE(SUM(amount), 0) AS pending_amount, "
                        + "COUNT(*) FILTER (WHERE next_attempt_at <= ?) AS due_now, "
                        + "COUNT(*) FILTER (WHERE attempts > 0) AS retrying, "
                        + "COUNT(*) FILTER (WHERE sla_deadline <= ?) AS past_sla, "
                        + "MIN(settle_after) FILTER (WHERE settle_after <= ?) AS oldest_due, "
                        + "(SELECT balance FROM accounts WHERE id = ?) AS clearing "
                        + "FROM transfers WHERE mode = 'NEFT' AND status = 'PENDING'",
                (rs, i) -> new Queue(rs.getLong("pending"), rs.getBigDecimal("pending_amount"), rs.getLong("due_now"),
                        rs.getLong("retrying"), rs.getLong("past_sla"),
                        rs.getTimestamp("oldest_due") == null ? null : rs.getTimestamp("oldest_due").toInstant(),
                        rs.getBigDecimal("clearing")),
                t, t, t, SystemAccounts.NEFT_CLEARING_ACCOUNT_ID);
    }

    private Activity activity(Instant now) {
        Timestamp since = Timestamp.from(now.minus(Duration.ofHours(24)));
        long users = count("SELECT COUNT(*) FROM users WHERE email <> 'neft-clearing@system.internal'");
        long[] tr = jdbc.queryForObject(
                "SELECT COUNT(*), COUNT(*) FILTER (WHERE mode = 'IMPS'), COUNT(*) FILTER (WHERE mode = 'NEFT') "
                        + "FROM transfers WHERE created_at >= ?",
                (rs, i) -> new long[] {rs.getLong(1), rs.getLong(2), rs.getLong(3)}, since);
        BigDecimal volume = jdbc.queryForObject(
                "SELECT COALESCE(SUM(amount), 0) FROM transfers WHERE created_at >= ?", BigDecimal.class, since);
        long settled = count("SELECT COUNT(*) FROM transfers WHERE mode = 'NEFT' AND status = 'COMPLETED' "
                + "AND settled_at >= ?", since);
        long refunded = count("SELECT COUNT(*) FROM transfers WHERE mode = 'NEFT' AND status = 'FAILED' "
                + "AND settled_at >= ?", since);
        long failedLogins = count("SELECT COUNT(*) FROM audit_log WHERE action = 'LOGIN' AND outcome = 'FAILURE' "
                + "AND created_at >= ?", since);
        long rejected = count("SELECT COUNT(*) FROM audit_log WHERE action = 'MONEY_REJECTED' AND created_at >= ?", since);
        return new Activity(users, tr[0], tr[1], tr[2], volume, settled, refunded, failedLogins, rejected);
    }

    private long count(String sql, Object... args) {
        Long n = jdbc.queryForObject(sql, Long.class, args);
        return n == null ? 0 : n;
    }

    private WorkerInfo workerInfo(Instant now) {
        NeftSettlementWorker.Status s = worker.status();
        long uptimeMs = ManagementFactory.getRuntimeMXBean().getUptime();
        long staleAfterMs = cfg.pollIntervalMs() * 3;
        boolean alive = s.lastRunAt() == null
                ? uptimeMs < staleAfterMs                                   // just started, no run yet
                : Duration.between(s.lastRunAt(), now).toMillis() <= staleAfterMs;
        var st = s.lastStats();
        return new WorkerInfo(s.enabled(), alive, s.lastRunAt(), s.lastRunMillis(),
                st == null ? null : st.settled(), st == null ? null : st.refunded(), st == null ? null : st.failed());
    }

    private Technical technical() {
        var heap = ManagementFactory.getMemoryMXBean().getHeapMemoryUsage();
        long requests = 0, c4 = 0, c5 = 0;
        double totalMs = 0, maxMs = 0;
        Collection<Timer> timers = meters.find("http.server.requests").timers();
        for (Timer t : timers) {
            String status = t.getId().getTag("status");
            long n = t.count();
            requests += n;
            totalMs += t.totalTime(TimeUnit.MILLISECONDS);
            maxMs = Math.max(maxMs, t.max(TimeUnit.MILLISECONDS));
            if (status != null && status.startsWith("4")) c4 += n;
            if (status != null && status.startsWith("5")) c5 += n;
        }
        return new Technical(ManagementFactory.getRuntimeMXBean().getUptime() / 1000,
                heap.getUsed() >> 20, heap.getMax() >> 20,
                gauge("hikaricp.connections.active"), gauge("hikaricp.connections.max"),
                gauge("hikaricp.connections.pending"), requests, c4, c5,
                requests == 0 ? null : totalMs / requests, requests == 0 ? null : maxMs);
    }

    private Integer gauge(String name) {
        Gauge g = meters.find(name).gauge();
        return g == null ? null : (int) g.value();
    }

    /** Last 24 hours, one bucket per hour including empty ones, so gaps show as gaps. */
    private List<HourBucket> hourly() {
        return jdbc.query(
                "SELECT h AS hour, COUNT(t.id) FILTER (WHERE t.mode = 'IMPS') AS imps, "
                        + "COUNT(t.id) FILTER (WHERE t.mode = 'NEFT') AS neft "
                        + "FROM generate_series(date_trunc('hour', now()) - interval '23 hours', "
                        + "date_trunc('hour', now()), interval '1 hour') AS h "
                        + "LEFT JOIN transfers t ON t.created_at >= h AND t.created_at < h + interval '1 hour' "
                        + "GROUP BY h ORDER BY h",
                (rs, i) -> new HourBucket(rs.getTimestamp("hour").toInstant(), rs.getLong("imps"), rs.getLong("neft")));
    }

    List<Check> checks(Instant now, Queue q, WorkerInfo w) {
        List<Check> out = new ArrayList<>();

        if (!w.enabled()) {
            out.add(new Check("Settlement worker", "WARN", "Disabled on this instance (bank.neft.worker-enabled=false)"));
        } else if (!w.alive()) {
            out.add(new Check("Settlement worker", "CRIT", w.lastRunAt() == null
                    ? "Has not completed a run since start"
                    : "No run for " + minutes(Duration.between(w.lastRunAt(), now)) + " (expected every "
                            + cfg.pollIntervalMs() / 1000 + "s)"));
        } else {
            out.add(new Check("Settlement worker", "OK", w.lastRunAt() == null ? "Starting" : "Last run "
                    + Duration.between(w.lastRunAt(), now).toSeconds() + "s ago"));
        }

        if (q.pastSla() > 0) {
            out.add(new Check("NEFT SLA", "CRIT", q.pastSla() + " transfer(s) past the " + cfg.slaHours()
                    + "h deadline and still not refunded"));
        } else {
            out.add(new Check("NEFT SLA", "OK", "No transfer past its deadline"));
        }

        if (q.oldestDueSince() == null) {
            out.add(new Check("NEFT backlog", "OK", "Nothing waiting beyond its window"));
        } else {
            Duration wait = Duration.between(q.oldestDueSince(), now);
            String level = wait.compareTo(CRIT_WAIT) >= 0 ? "CRIT" : wait.compareTo(WARN_WAIT) >= 0 ? "WARN" : "OK";
            out.add(new Check("NEFT backlog", level, q.dueNow() + " due, oldest waiting " + minutes(wait)));
        }

        out.add(q.retrying() > 0
                ? new Check("NEFT retries", "WARN", q.retrying() + " transfer(s) have failed at least once and are retrying")
                : new Check("NEFT retries", "OK", "No transfer is retrying"));

        boolean balanced = q.clearingBalance() != null && q.clearingBalance().compareTo(q.pendingAmount()) == 0;
        out.add(balanced
                ? new Check("Clearing account", "OK", "Balance equals pending NEFT total (" + q.pendingAmount() + ")")
                : new Check("Clearing account", "CRIT", "Balance " + q.clearingBalance() + " but pending NEFT total is "
                        + q.pendingAmount()));
        return out;
    }

    static String worst(List<Check> checks) {
        boolean warn = false;
        for (Check c : checks) {
            if (c.level().equals("CRIT")) return "CRIT";
            if (c.level().equals("WARN")) warn = true;
        }
        return warn ? "WARN" : "OK";
    }

    private static String minutes(Duration d) {
        return d.toMinutes() < 1 ? d.toSeconds() + "s" : d.toMinutes() + " min";
    }
}
