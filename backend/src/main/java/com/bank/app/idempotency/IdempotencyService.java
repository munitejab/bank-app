package com.bank.app.idempotency;

import com.bank.app.common.ApiException;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Supplier;
import java.util.regex.Pattern;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Exactly-once execution of a money-moving action per (user, Idempotency-Key).
 *
 * The key row is inserted in the SAME DB transaction as the business change:
 *  - INSERT ... ON CONFLICT DO NOTHING blocks while a concurrent transaction holding the same key is
 *    still open, so parallel duplicates serialize on the unique index.
 *  - If that other transaction commits, we see a conflict and replay its stored response.
 *  - If it rolls back (e.g. insufficient funds), our insert succeeds and the action runs fresh.
 *  - A crash can never leave "key stored but money not moved" (or vice versa), they commit atomically.
 */
@Service
public class IdempotencyService {

    private static final Pattern VALID_KEY = Pattern.compile("[A-Za-z0-9_-]{8,100}");

    private final JdbcTemplate jdbc;
    private final ObjectMapper mapper;

    public IdempotencyService(JdbcTemplate jdbc, ObjectMapper mapper) {
        this.jdbc = jdbc;
        this.mapper = mapper;
    }

    public static void requireValidKey(String key) {
        if (key == null || !VALID_KEY.matcher(key).matches()) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_IDEMPOTENCY_KEY",
                    "Idempotency-Key must be 8-100 characters of letters, digits, '-' or '_'");
        }
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public <T> T execute(UUID userId, String key, String endpoint, String fingerprint,
                         Class<T> resultType, Supplier<T> action) {
        requireValidKey(key);
        String hash = sha256(endpoint + "|" + fingerprint);

        int inserted = jdbc.update(
                "INSERT INTO idempotency_keys (user_id, idem_key, endpoint, request_hash, created_at) "
                        + "VALUES (?, ?, ?, ?, now()) ON CONFLICT (user_id, idem_key) DO NOTHING",
                userId, key, endpoint, hash);

        if (inserted == 0) {
            List<Map<String, Object>> rows = jdbc.queryForList(
                    "SELECT request_hash, response_body FROM idempotency_keys WHERE user_id = ? AND idem_key = ?",
                    userId, key);
            if (rows.isEmpty()) {
                // Conflicting row vanished (cleanup raced us). Ask the client to retry.
                throw new ApiException(HttpStatus.CONFLICT, "IDEMPOTENCY_RETRY", "Please retry the request");
            }
            Map<String, Object> row = rows.get(0);
            if (!hash.equals(String.valueOf(row.get("request_hash")).trim())) {
                throw new ApiException(HttpStatus.UNPROCESSABLE_ENTITY, "IDEMPOTENCY_KEY_REUSED",
                        "This Idempotency-Key was already used with a different request");
            }
            Object body = row.get("response_body");
            if (body == null) {
                throw new ApiException(HttpStatus.CONFLICT, "IDEMPOTENCY_RETRY", "Please retry the request");
            }
            return read((String) body, resultType);
        }

        T result = action.get();
        jdbc.update("UPDATE idempotency_keys SET response_body = ? WHERE user_id = ? AND idem_key = ?",
                write(result), userId, key);
        return result;
    }

    @Scheduled(cron = "0 0 3 * * *")
    public void purgeExpired() {
        jdbc.update("DELETE FROM idempotency_keys WHERE created_at < now() - interval '48 hours'");
    }

    private <T> T read(String json, Class<T> type) {
        try {
            return mapper.readValue(json, type);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Corrupt stored idempotent response", e);
        }
    }

    private String write(Object value) {
        try {
            return mapper.writeValueAsString(value);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException(e);
        }
    }

    private static String sha256(String s) {
        try {
            return HexFormat.of().formatHex(
                    MessageDigest.getInstance("SHA-256").digest(s.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
