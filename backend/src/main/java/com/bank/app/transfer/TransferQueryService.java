package com.bank.app.transfer;

import com.bank.app.common.ApiException;
import com.bank.app.money.PageDto;
import java.sql.Timestamp;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Read side for transfers. Only the SENDER can see a transfer; anyone else gets a plain 404. */
@Service
public class TransferQueryService {

    private static final String SELECT = "SELECT t.id, t.mode, t.status, t.amount, t.description, t.created_at, "
            + "t.settle_after, t.settled_at, t.failure_reason, dest.account_number AS to_number "
            + "FROM transfers t JOIN accounts src ON src.id = t.from_account_id "
            + "JOIN accounts dest ON dest.id = t.to_account_id WHERE src.user_id = ? ";

    private static final RowMapper<TransferDto> MAPPER = (rs, i) -> {
        TransferMode mode = TransferMode.valueOf(rs.getString("mode"));
        Timestamp settleAfter = rs.getTimestamp("settle_after");
        Timestamp settledAt = rs.getTimestamp("settled_at");
        return new TransferDto(rs.getObject("id", UUID.class), mode.name(), rs.getString("status"),
                rs.getBigDecimal("amount"), rs.getString("to_number"), rs.getString("description"),
                rs.getTimestamp("created_at").toInstant(),
                mode == TransferMode.NEFT && settleAfter != null ? settleAfter.toInstant() : null,
                settledAt == null ? null : settledAt.toInstant(), rs.getString("failure_reason"));
    };

    private final JdbcTemplate jdbc;

    public TransferQueryService(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Transactional(readOnly = true)
    public TransferDto get(UUID userId, UUID transferId) {
        List<TransferDto> rows = jdbc.query(SELECT + "AND t.id = ?", MAPPER, userId, transferId);
        if (rows.isEmpty()) {
            throw new ApiException(HttpStatus.NOT_FOUND, "TRANSFER_NOT_FOUND", "Transfer not found");
        }
        return rows.get(0);
    }

    /** The user's outgoing transfers, newest first; optionally only the ones still in flight. */
    @Transactional(readOnly = true)
    public PageDto<TransferDto> list(UUID userId, boolean pendingOnly, int page, int size) {
        int safeSize = Math.min(Math.max(size, 1), 100);
        int safePage = Math.max(page, 0);
        String filter = pendingOnly ? "AND t.status = 'PENDING' " : "";
        List<TransferDto> items = jdbc.query(
                SELECT + filter + "ORDER BY t.created_at DESC, t.id DESC LIMIT ? OFFSET ?", MAPPER,
                userId, safeSize, (long) safePage * safeSize);
        Long total = jdbc.queryForObject(
                "SELECT COUNT(*) FROM transfers t JOIN accounts src ON src.id = t.from_account_id "
                        + "WHERE src.user_id = ? " + filter, Long.class, userId);
        long totalElements = total == null ? 0 : total;
        int totalPages = (int) ((totalElements + safeSize - 1) / safeSize);
        return new PageDto<>(items, safePage, safeSize, totalPages, totalElements);
    }
}
