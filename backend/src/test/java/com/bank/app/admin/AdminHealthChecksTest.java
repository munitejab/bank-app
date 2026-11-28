package com.bank.app.admin;

import static org.assertj.core.api.Assertions.assertThat;

import com.bank.app.admin.AdminDtos.Check;
import com.bank.app.admin.AdminDtos.Queue;
import com.bank.app.admin.AdminDtos.WorkerInfo;
import com.bank.app.config.BankProperties;
import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;

/** The dashboard's health verdict: what turns a number into OK, WARN or CRIT. Pure logic, no database. */
class AdminHealthChecksTest {

    private static final Instant NOW = Instant.parse("2026-11-28T12:00:00Z");
    private static final BigDecimal ZERO = new BigDecimal("0.00");

    private final AdminOverviewService service = new AdminOverviewService(null, null, null,
            new BankProperties(null, "", false, null,
                    new BankProperties.Neft(30, "Asia/Kolkata", 4, 8, 100, 60000, true, 5000, 10000, 30, 900, 60, 1000)),
            null);

    private static Queue queue(long pending, String amount, long due, long retrying, long pastSla, Instant oldest, String clearing) {
        return new Queue(pending, new BigDecimal(amount), due, retrying, pastSla, oldest, new BigDecimal(clearing));
    }

    private static WorkerInfo aliveWorker() {
        return new WorkerInfo(true, true, NOW.minusSeconds(20), 12L, 0, 0, 0);
    }

    private Check check(List<Check> checks, String name) {
        return checks.stream().filter(c -> c.name().equals(name)).findFirst().orElseThrow();
    }

    @Test
    void healthySystemIsOk() {
        List<Check> checks = service.checks(NOW, queue(2, "50.00", 0, 0, 0, null, "50.00"), aliveWorker());

        assertThat(checks).extracting(Check::level).containsOnly("OK");
        assertThat(AdminOverviewService.worst(checks)).isEqualTo("OK");
    }

    @Test
    void aWorkerThatStoppedRunningIsCritical() {
        WorkerInfo dead = new WorkerInfo(true, false, NOW.minus(Duration.ofMinutes(10)), 12L, 0, 0, 0);

        List<Check> checks = service.checks(NOW, queue(0, "0.00", 0, 0, 0, null, "0.00"), dead);

        assertThat(check(checks, "Settlement worker").level()).isEqualTo("CRIT");
        assertThat(check(checks, "Settlement worker").message()).contains("10 min");
        assertThat(AdminOverviewService.worst(checks)).isEqualTo("CRIT");
    }

    @Test
    void aWorkerThatNeverRanIsCriticalButOneThatIsDisabledOnlyWarns() {
        assertThat(check(service.checks(NOW, queue(0, "0.00", 0, 0, 0, null, "0.00"),
                new WorkerInfo(true, false, null, null, null, null, null)), "Settlement worker").level()).isEqualTo("CRIT");
        assertThat(check(service.checks(NOW, queue(0, "0.00", 0, 0, 0, null, "0.00"),
                new WorkerInfo(false, false, null, null, null, null, null)), "Settlement worker").level()).isEqualTo("WARN");
    }

    @Test
    void backlogEscalatesWithTheAgeOfTheOldestDueTransfer() {
        assertThat(backlogLevel(Duration.ofMinutes(14))).isEqualTo("OK");
        assertThat(backlogLevel(Duration.ofMinutes(16))).isEqualTo("WARN");
        assertThat(backlogLevel(Duration.ofMinutes(61))).isEqualTo("CRIT");
    }

    private String backlogLevel(Duration waiting) {
        List<Check> checks = service.checks(NOW, queue(3, "30.00", 3, 0, 0, NOW.minus(waiting), "30.00"), aliveWorker());
        return check(checks, "NEFT backlog").level();
    }

    @Test
    void anyTransferPastItsDeadlineIsCritical() {
        List<Check> checks = service.checks(NOW, queue(1, "10.00", 1, 1, 1, NOW.minusSeconds(5), "10.00"), aliveWorker());

        assertThat(check(checks, "NEFT SLA").level()).isEqualTo("CRIT");
        assertThat(check(checks, "NEFT SLA").message()).contains("1 transfer").contains("4h");
    }

    @Test
    void retryingTransfersWarn() {
        List<Check> checks = service.checks(NOW, queue(1, "10.00", 0, 1, 0, null, "10.00"), aliveWorker());

        assertThat(check(checks, "NEFT retries").level()).isEqualTo("WARN");
        assertThat(AdminOverviewService.worst(checks)).isEqualTo("WARN");
    }

    @Test
    void aClearingMismatchIsCriticalAndNamesBothNumbers() {
        List<Check> checks = service.checks(NOW, queue(1, "100.00", 0, 0, 0, null, "90.00"), aliveWorker());

        Check c = check(checks, "Clearing account");
        assertThat(c.level()).isEqualTo("CRIT");
        assertThat(c.message()).contains("90.00").contains("100.00");
        assertThat(ZERO).isNotNull();
    }
}
