package com.bank.app.notification;

import com.bank.app.common.ApiException;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * In-app notifications. They are written in the SAME database transaction as the money movement they
 * describe, so a notification can never be lost (money moved, no message) or false (message, no money).
 * A unique index on (user, transfer, type) plus ON CONFLICT DO NOTHING makes every event idempotent:
 * retries, replays and double processing cannot produce duplicates.
 */
@Service
public class NotificationService {

    private static final Logger log = LoggerFactory.getLogger(NotificationService.class);

    private final JdbcTemplate jdbc;
    private final Clock clock;

    public NotificationService(JdbcTemplate jdbc, Clock clock) {
        this.jdbc = jdbc;
        this.clock = clock;
    }

    /** Joins the caller's transaction (MANDATORY), so it commits or rolls back with the money. */
    @Transactional(propagation = Propagation.MANDATORY)
    public void send(UUID userId, NotificationType type, String title, String message, UUID transferId) {
        // Truncate rather than fail: a long message must never roll back a money movement.
        int inserted = jdbc.update(
                "INSERT INTO notifications (id, user_id, type, title, message, transfer_id, created_at) "
                        + "VALUES (?, ?, ?, ?, ?, ?, ?) ON CONFLICT DO NOTHING",
                UUID.randomUUID(), userId, type.name(), cut(title, 120), cut(message, 500), transferId,
                java.sql.Timestamp.from(clock.instant()));
        if (inserted == 0) {
            log.debug("Notification {} for user {} / transfer {} already exists, skipped", type, userId, transferId);
        }
    }

    @Transactional(readOnly = true)
    public List<NotificationDto> list(UUID userId, boolean unreadOnly, int size) {
        int safe = Math.min(Math.max(size, 1), 100);
        return jdbc.query(
                "SELECT id, type, title, message, transfer_id, created_at, read_at FROM notifications "
                        + "WHERE user_id = ? " + (unreadOnly ? "AND read_at IS NULL " : "")
                        + "ORDER BY created_at DESC, id DESC LIMIT ?",
                (rs, i) -> new NotificationDto(
                        rs.getObject("id", UUID.class), rs.getString("type"), rs.getString("title"),
                        rs.getString("message"), rs.getObject("transfer_id", UUID.class),
                        rs.getTimestamp("created_at").toInstant(),
                        rs.getTimestamp("read_at") == null ? null : rs.getTimestamp("read_at").toInstant()),
                userId, safe);
    }

    @Transactional(readOnly = true)
    public long unreadCount(UUID userId) {
        Long n = jdbc.queryForObject(
                "SELECT COUNT(*) FROM notifications WHERE user_id = ? AND read_at IS NULL", Long.class, userId);
        return n == null ? 0 : n;
    }

    @Transactional
    public void markRead(UUID userId, UUID notificationId) {
        // Scoped to the user: you cannot touch (or probe for) somebody else's notification.
        int n = jdbc.update("UPDATE notifications SET read_at = ? WHERE id = ? AND user_id = ? AND read_at IS NULL",
                java.sql.Timestamp.from(Instant.now(clock)), notificationId, userId);
        if (n == 0) {
            Integer exists = jdbc.queryForObject(
                    "SELECT COUNT(*) FROM notifications WHERE id = ? AND user_id = ?", Integer.class,
                    notificationId, userId);
            if (exists == null || exists == 0) {
                throw new ApiException(HttpStatus.NOT_FOUND, "NOTIFICATION_NOT_FOUND", "Notification not found");
            }
        }
    }

    @Transactional
    public int markAllRead(UUID userId) {
        return jdbc.update("UPDATE notifications SET read_at = ? WHERE user_id = ? AND read_at IS NULL",
                java.sql.Timestamp.from(Instant.now(clock)), userId);
    }

    private static String cut(String s, int max) {
        return s.length() <= max ? s : s.substring(0, max - 3) + "...";
    }
}
