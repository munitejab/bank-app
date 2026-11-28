package com.bank.app.security;

import com.bank.app.config.BankProperties;
import io.jsonwebtoken.Claims;
import io.jsonwebtoken.JwtBuilder;
import io.jsonwebtoken.JwtException;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.Date;
import java.util.Optional;
import java.util.UUID;
import javax.crypto.SecretKey;
import org.springframework.stereotype.Service;

@Service
public class JwtService {

    public static final String ACCESS = "access";
    public static final String REFRESH = "refresh";

    private final SecretKey key;
    private final BankProperties props;

    public JwtService(BankProperties props) {
        byte[] secret = props.jwt().secret().getBytes(StandardCharsets.UTF_8);
        if (secret.length < 32) {
            throw new IllegalStateException("bank.jwt.secret must be at least 32 bytes");
        }
        this.key = Keys.hmacShaKeyFor(secret);
        this.props = props;
    }

    public String accessToken(UUID userId, String email, UUID sessionId) {
        return build(userId, sessionId, ACCESS, Duration.ofMinutes(props.jwt().accessTtlMinutes()), email);
    }

    public String refreshToken(UUID userId, UUID sessionId) {
        return build(userId, sessionId, REFRESH, Duration.ofDays(props.jwt().refreshTtlDays()), null);
    }

    public Duration refreshTtl() {
        return Duration.ofDays(props.jwt().refreshTtlDays());
    }

    /** Returns the claims only if the signature, expiry, token type and session id are all well-formed. */
    public Optional<Claims> parse(String token, String expectedType) {
        try {
            Claims c = Jwts.parser().verifyWith(key).build().parseSignedClaims(token).getPayload();
            if (!expectedType.equals(c.get("typ", String.class))) return Optional.empty();
            UUID.fromString(c.getSubject());
            UUID.fromString(c.get("sid", String.class));
            return Optional.of(c);
        } catch (JwtException | IllegalArgumentException | NullPointerException e) {
            return Optional.empty();
        }
    }

    public static UUID userId(Claims c) {
        return UUID.fromString(c.getSubject());
    }

    public static UUID sessionId(Claims c) {
        return UUID.fromString(c.get("sid", String.class));
    }

    private String build(UUID userId, UUID sessionId, String type, Duration ttl, String email) {
        Instant now = Instant.now();
        JwtBuilder b = Jwts.builder()
                .subject(userId.toString())
                .claim("sid", sessionId.toString())
                .claim("typ", type)
                .issuedAt(Date.from(now))
                .expiration(Date.from(now.plus(ttl)));
        if (email != null) {
            b.claim("email", email);
        }
        return b.signWith(key).compact();
    }
}
