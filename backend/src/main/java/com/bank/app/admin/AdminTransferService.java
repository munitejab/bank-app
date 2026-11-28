package com.bank.app.admin;

import com.bank.app.admin.AdminDtos.AdminTransfer;
import com.bank.app.common.ApiException;
import com.bank.app.money.PageDto;
import com.bank.app.transfer.TransferMode;
import com.bank.app.transfer.TransferStatus;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class AdminTransferService {

    /** A pending transfer this far past its retry time counts as stuck even if it never failed. */
    static final Duration OVERDUE_AFTER = Duration.ofMinutes(10);

    private static final String COLUMNS = "t.id, t.mode, t.status, t.amount, src.account_number AS from_number, "
            + "dest.account_number AS to_number, t.created_at, t.settle_after, t.sla_deadline, t.next_attempt_at, "
            + "t.attempts, t.last_error, t.failure_reason";
    private static final String JOINS = "FROM transfers t JOIN accounts src ON src.id = t.from_account_id "
            + "JOIN accounts dest ON dest.id = t.to_account_id ";

    private static Instant instant(java.sql.ResultSet rs, String col) throws java.sql.SQLException {
        Timestamp t = rs.getTimestamp(col);
        return t == null ? null : t.toInstant();
    }

    private static RowMapper<AdminTransfer> mapper(boolean withReason) {
        return (rs, i) -> new AdminTransfer(rs.getObject("id", UUID.class), rs.getString("mode"), rs.getString("status"),
                rs.getBigDecimal("amount"), rs.getString("from_number"), rs.getString("to_number"),
                instant(rs, "created_at"), instant(rs, "settle_after"), instant(rs, "sla_deadline"),
                instant(rs, "next_attempt_at"), rs.getInt("attempts"), rs.getString("last_error"),
                rs.getString("failure_reason"), withReason ? rs.getString("reason") : null);
    }

    private final JdbcTemplate jdbc;
    private final Clock clock;

    public AdminTransferService(JdbcTemplate jdbc, Clock clock) {
        this.jdbc = jdbc;
        this.clock = clock;
    }

    /** Pending NEFT transfers that need a human's eyes, worst first: past SLA, then retrying, then overdue. */
    @Transactional(readOnly = true)
    public List<AdminTransfer> needingAttention() {
        Instant now = clock.instant();
        Timestamp nowTs = Timestamp.from(now);
        Timestamp overdueBefore = Timestamp.from(now.minus(OVERDUE_AFTER));
        return jdbc.query(
                "SELECT " + COLUMNS + ", CASE WHEN t.sla_deadline <= ? THEN 'PAST_SLA' "
                        + "WHEN t.attempts > 0 THEN 'RETRYING' ELSE 'OVERDUE' END AS reason " + JOINS
                        + "WHERE t.mode = 'NEFT' AND t.status = 'PENDING' "
                        + "AND (t.sla_deadline <= ? OR t.attempts > 0 OR t.next_attempt_at <= ?) "
                        + "ORDER BY CASE WHEN t.sla_deadline <= ? THEN 0 WHEN t.attempts > 0 THEN 1 ELSE 2 END, t.created_at "
                        + "LIMIT 50",
                mapper(true), nowTs, nowTs, overdueBefore, nowTs);
    }

    @Transactional(readOnly = true)
    public PageDto<AdminTransfer> list(String status, String mode, int page, int size) {
        List<String> where = new ArrayList<>();
        List<Object> args = new ArrayList<>();
        if (status != null && !status.isBlank()) {
            where.add("t.status = ?");
            args.add(parse(TransferStatus.class, status, "status").name());
        }
        if (mode != null && !mode.isBlank()) {
            where.add("t.mode = ?");
            args.add(parse(TransferMode.class, mode, "mode").name());
        }
        String filter = where.isEmpty() ? "" : "WHERE " + String.join(" AND ", where) + " ";
        int safeSize = Math.min(Math.max(size, 1), 100);
        int safePage = Math.max(page, 0);

        Long total = jdbc.queryForObject("SELECT COUNT(*) FROM transfers t " + filter, Long.class, args.toArray());
        List<Object> pageArgs = new ArrayList<>(args);
        pageArgs.add(safeSize);
        pageArgs.add((long) safePage * safeSize);
        List<AdminTransfer> rows = jdbc.query(
                "SELECT " + COLUMNS + " " + JOINS + filter + "ORDER BY t.created_at DESC, t.id DESC LIMIT ? OFFSET ?",
                mapper(false), pageArgs.toArray());
        long totalElements = total == null ? 0 : total;
        return new PageDto<>(rows, safePage, safeSize, (int) ((totalElements + safeSize - 1) / safeSize), totalElements);
    }

    static <E extends Enum<E>> E parse(Class<E> type, String value, String field) {
        try {
            return Enum.valueOf(type, value.trim().toUpperCase());
        } catch (IllegalArgumentException e) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_FILTER", "Unknown " + field + ": " + value);
        }
    }
}
