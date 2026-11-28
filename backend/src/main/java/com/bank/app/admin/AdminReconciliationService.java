package com.bank.app.admin;

import com.bank.app.account.SystemAccounts;
import com.bank.app.admin.AdminDtos.AccountMismatch;
import com.bank.app.admin.AdminDtos.ClearingCheck;
import com.bank.app.admin.AdminDtos.ConservationCheck;
import com.bank.app.admin.AdminDtos.LegMismatch;
import com.bank.app.admin.AdminDtos.Reconciliation;
import com.bank.app.common.DbTimeouts;
import java.math.BigDecimal;
import java.time.Clock;
import java.util.List;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Proves the books balance, from the ledger up. These are the same invariants the tests assert, run
 * against live data on demand:
 *  1. clearing account == sum of pending NEFT transfers;
 *  2. every account's balance == the net of its own ledger rows;
 *  3. total of all balances == deposits - withdrawals (transfers never create or destroy money);
 *  4. every transfer has exactly the ledger legs its state requires (2 for IMPS / pending NEFT, 4 once a
 *     NEFT transfer is settled or refunded).
 * Read-only, bounded by the statement timeout, and each check is a single statement (one snapshot), so
 * transfers committing while it runs cannot cause a false alarm.
 */
@Service
public class AdminReconciliationService {

    private static final String CREDIT_TYPES = "('DEPOSIT','TRANSFER_IN','TRANSFER_REFUND')";
    private static final int SAMPLE = 20;

    private final JdbcTemplate jdbc;
    private final DbTimeouts timeouts;
    private final Clock clock;

    public AdminReconciliationService(JdbcTemplate jdbc, DbTimeouts timeouts, Clock clock) {
        this.jdbc = jdbc;
        this.timeouts = timeouts;
        this.clock = clock;
    }

    @Transactional(readOnly = true)
    public Reconciliation run() {
        timeouts.apply();

        ClearingCheck clearing = jdbc.queryForObject(
                "SELECT (SELECT balance FROM accounts WHERE id = ?) AS clearing, "
                        + "(SELECT COALESCE(SUM(amount), 0) FROM transfers WHERE mode = 'NEFT' AND status = 'PENDING') AS pending",
                (rs, i) -> {
                    BigDecimal c = rs.getBigDecimal("clearing");
                    BigDecimal p = rs.getBigDecimal("pending");
                    return new ClearingCheck(c, p, c.compareTo(p) == 0);
                }, SystemAccounts.NEFT_CLEARING_ACCOUNT_ID);

        ConservationCheck conservation = jdbc.queryForObject(
                "SELECT (SELECT COALESCE(SUM(balance), 0) FROM accounts) AS balances, "
                        + "(SELECT COALESCE(SUM(CASE type WHEN 'DEPOSIT' THEN amount WHEN 'WITHDRAWAL' THEN -amount ELSE 0 END), 0) "
                        + "FROM transactions) AS net",
                (rs, i) -> {
                    BigDecimal b = rs.getBigDecimal("balances");
                    BigDecimal n = rs.getBigDecimal("net");
                    return new ConservationCheck(b, n, b.compareTo(n) == 0);
                });

        String mismatchFrom = "FROM accounts a LEFT JOIN (SELECT account_id, SUM(CASE WHEN type IN " + CREDIT_TYPES
                + " THEN amount ELSE -amount END) AS net FROM transactions GROUP BY account_id) l "
                + "ON l.account_id = a.id WHERE a.balance <> COALESCE(l.net, 0) ";
        long accountCount = count("SELECT COUNT(*) " + mismatchFrom);
        List<AccountMismatch> accounts = jdbc.query(
                "SELECT a.id, a.account_number, a.balance, COALESCE(l.net, 0) AS ledger_net " + mismatchFrom
                        + "ORDER BY a.account_number LIMIT " + SAMPLE,
                (rs, i) -> new AccountMismatch(rs.getObject("id", java.util.UUID.class), rs.getString("account_number"),
                        rs.getBigDecimal("balance"), rs.getBigDecimal("ledger_net")));

        String legFrom = "FROM transfers t LEFT JOIN (SELECT related_transfer_id, COUNT(*) AS c FROM transactions "
                + "WHERE related_transfer_id IS NOT NULL GROUP BY related_transfer_id) l ON l.related_transfer_id = t.id "
                + "WHERE COALESCE(l.c, 0) <> CASE WHEN t.mode = 'NEFT' AND t.status <> 'PENDING' THEN 4 ELSE 2 END ";
        long legCount = count("SELECT COUNT(*) " + legFrom);
        List<LegMismatch> legs = jdbc.query(
                "SELECT t.id, t.mode, t.status, COALESCE(l.c, 0) AS legs, "
                        + "CASE WHEN t.mode = 'NEFT' AND t.status <> 'PENDING' THEN 4 ELSE 2 END AS expected "
                        + legFrom + "ORDER BY t.created_at DESC LIMIT " + SAMPLE,
                (rs, i) -> new LegMismatch(rs.getObject("id", java.util.UUID.class), rs.getString("mode"),
                        rs.getString("status"), rs.getInt("legs"), rs.getInt("expected")));

        boolean allClear = clearing.balanced() && conservation.balanced() && accountCount == 0 && legCount == 0;
        return new Reconciliation(clock.instant(), allClear, clearing, conservation, accountCount, accounts,
                legCount, legs);
    }

    private long count(String sql) {
        Long n = jdbc.queryForObject(sql, Long.class);
        return n == null ? 0 : n;
    }
}
