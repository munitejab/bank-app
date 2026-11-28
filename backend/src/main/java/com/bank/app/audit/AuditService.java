package com.bank.app.audit;

import java.sql.Timestamp;
import java.time.Clock;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Append-only record of security- and money-relevant events.
 *
 * Two ways in, chosen by what the event describes:
 *  - {@link #record}: for things that HAPPENED. Joins the caller's transaction (MANDATORY), so the entry
 *    commits or rolls back together with the change it describes: no entry for money that never moved,
 *    and none missing for money that did. Replays of an idempotent request do not re-run the action, so
 *    they add no duplicate entry.
 *  - {@link #recordIndependent}: for things that were REFUSED or FAILED. The business transaction rolled
 *    back, so the entry is written in its own transaction. It never throws: an audit failure must not
 *    mask the original error.
 */
@Service
public class AuditService {

    private static final Logger log = LoggerFactory.getLogger(AuditService.class);

    public record Entry(AuditAction action, String outcome, UUID actorUserId, String actorLabel,
                        String targetType, String targetId, String detail, String ip) {

        public static Entry ok(AuditAction action, UUID actor, String label, String targetType,
                               Object targetId, String detail) {
            return new Entry(action, "SUCCESS", actor, label, targetType,
                    targetId == null ? null : targetId.toString(), detail, null);
        }

        public static Entry failed(AuditAction action, UUID actor, String label, String targetType,
                                   Object targetId, String detail) {
            return new Entry(action, "FAILURE", actor, label, targetType,
                    targetId == null ? null : targetId.toString(), detail, null);
        }

        public Entry withIp(String ip) {
            return new Entry(action, outcome, actorUserId, actorLabel, targetType, targetId, detail, ip);
        }
    }

    private final JdbcTemplate jdbc;
    private final Clock clock;
    private final PlatformTransactionManager txManager;

    public AuditService(JdbcTemplate jdbc, Clock clock, PlatformTransactionManager txManager) {
        this.jdbc = jdbc;
        this.clock = clock;
        this.txManager = txManager;
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void record(Entry e) {
        insert(e);
    }

    public void recordIndependent(Entry e) {
        try {
            TransactionTemplate tx = new TransactionTemplate(txManager);
            tx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
            tx.executeWithoutResult(s -> insert(e));
        } catch (Exception ex) {
            log.warn("Could not write audit entry {} {}: {}", e.action(), e.outcome(), ex.toString());
        }
    }

    private void insert(Entry e) {
        jdbc.update("INSERT INTO audit_log (id, created_at, actor_user_id, actor_label, action, outcome, "
                        + "target_type, target_id, detail, ip) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                UUID.randomUUID(), Timestamp.from(clock.instant()), e.actorUserId(), cut(e.actorLabel(), 255),
                e.action().name(), e.outcome(), cut(e.targetType(), 20), cut(e.targetId(), 64),
                cut(e.detail(), 500), cut(e.ip(), 45));
    }

    private static String cut(String s, int max) {
        return s == null ? null : s.length() <= max ? s : s.substring(0, max);
    }
}
