package com.bank.app.admin;

import com.bank.app.admin.AdminDtos.AuditRow;
import com.bank.app.audit.AuditAction;
import com.bank.app.common.ApiException;
import com.bank.app.money.PageDto;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Read side of the audit log. Every filter is a bound parameter; the SQL text never contains user input. */
@Service
public class AuditQueryService {

    private final JdbcTemplate jdbc;

    public AuditQueryService(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Transactional(readOnly = true)
    public PageDto<AuditRow> search(String action, String outcome, String actor, Instant since, int page, int size) {
        List<String> where = new ArrayList<>();
        List<Object> args = new ArrayList<>();
        if (action != null && !action.isBlank()) {
            where.add("a.action = ?");
            args.add(AdminTransferService.parse(AuditAction.class, action, "action").name());
        }
        if (outcome != null && !outcome.isBlank()) {
            String o = outcome.trim().toUpperCase();
            if (!o.equals("SUCCESS") && !o.equals("FAILURE")) {
                throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_FILTER", "Unknown outcome: " + outcome);
            }
            where.add("a.outcome = ?");
            args.add(o);
        }
        if (actor != null && !actor.isBlank()) {
            where.add("(u.email ILIKE ? ESCAPE '\\' OR a.actor_label ILIKE ? ESCAPE '\\')");
            String like = "%" + escapeLike(actor.trim()) + "%";
            args.add(like);
            args.add(like);
        }
        if (since != null) {
            where.add("a.created_at >= ?");
            args.add(Timestamp.from(since));
        }
        String filter = where.isEmpty() ? "" : "WHERE " + String.join(" AND ", where) + " ";
        String from = "FROM audit_log a LEFT JOIN users u ON u.id = a.actor_user_id ";

        int safeSize = Math.min(Math.max(size, 1), 200);
        int safePage = Math.max(page, 0);
        Long total = jdbc.queryForObject("SELECT COUNT(*) " + from + filter, Long.class, args.toArray());
        List<Object> pageArgs = new ArrayList<>(args);
        pageArgs.add(safeSize);
        pageArgs.add((long) safePage * safeSize);
        List<AuditRow> rows = jdbc.query(
                "SELECT a.id, a.created_at, a.action, a.outcome, COALESCE(u.email, a.actor_label) AS actor, "
                        + "a.target_type, a.target_id, a.detail, a.ip " + from + filter
                        + "ORDER BY a.created_at DESC, a.id DESC LIMIT ? OFFSET ?",
                (rs, i) -> new AuditRow(rs.getObject("id", UUID.class), rs.getTimestamp("created_at").toInstant(),
                        rs.getString("action"), rs.getString("outcome"), rs.getString("actor"),
                        rs.getString("target_type"), rs.getString("target_id"), rs.getString("detail"), rs.getString("ip")),
                pageArgs.toArray());
        long totalElements = total == null ? 0 : total;
        return new PageDto<>(rows, safePage, safeSize, (int) ((totalElements + safeSize - 1) / safeSize), totalElements);
    }

    /** A user typing "%" or "_" must search for those characters, not turn into wildcards. */
    static String escapeLike(String s) {
        return s.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_");
    }
}
