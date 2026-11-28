package com.bank.app.auth;

import com.bank.app.account.Account;
import com.bank.app.account.AccountDto;
import com.bank.app.account.AccountService;
import com.bank.app.audit.AuditAction;
import com.bank.app.audit.AuditService;
import com.bank.app.audit.AuditService.Entry;
import com.bank.app.auth.AuthDtos.AuthResponse;
import com.bank.app.auth.AuthDtos.AuthResult;
import com.bank.app.auth.AuthDtos.LoginRequest;
import com.bank.app.auth.AuthDtos.SignupRequest;
import com.bank.app.auth.AuthDtos.UserDto;
import com.bank.app.common.ApiException;
import com.bank.app.security.JwtService;
import com.bank.app.user.User;
import com.bank.app.user.UserRepository;
import io.jsonwebtoken.Claims;
import io.micrometer.core.instrument.MeterRegistry;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Single active session per user: signing up or logging in starts a new session, which immediately
 * invalidates every token of any earlier session (see User.startSession and JwtAuthFilter).
 */
@Service
public class AuthService {

    private final UserRepository users;
    private final AccountService accountService;
    private final PasswordEncoder encoder;
    private final JwtService jwt;
    private final LoginAttemptService attempts;
    private final AuditService audit;
    private final MeterRegistry meters;

    public AuthService(UserRepository users, AccountService accountService, PasswordEncoder encoder,
                       JwtService jwt, LoginAttemptService attempts, AuditService audit,
                       MeterRegistry meters) {
        this.users = users;
        this.accountService = accountService;
        this.encoder = encoder;
        this.jwt = jwt;
        this.attempts = attempts;
        this.audit = audit;
        this.meters = meters;
    }

    /** Creates the user and their INR account atomically. */
    @Transactional
    public AuthResult signup(SignupRequest req) {
        String email = normalize(req.email());
        if (users.existsByEmail(email)) {
            throw emailTaken();
        }
        User user = new User(email, encoder.encode(req.password()), req.fullName().trim());
        user.startSession();
        try {
            // Flush now so a concurrent duplicate signup hits the unique constraint here.
            user = users.saveAndFlush(user);
        } catch (DataIntegrityViolationException e) {
            throw emailTaken();
        }
        Account account = accountService.createFor(user.getId());
        audit.record(Entry.ok(AuditAction.SIGNUP, user.getId(), user.getEmail(), "USER", user.getId(), "Account opened"));
        return result(user, AccountDto.from(account));
    }

    /** A successful login replaces the user's session, signing out any other device or tab. */
    @Transactional
    public AuthResult login(LoginRequest req, String clientIp) {
        String email = normalize(req.email());
        String throttleKey = email + "|" + clientIp;
        try {
            attempts.checkAllowed(throttleKey);
        } catch (ApiException e) {
            // The login transaction is about to roll back, so this entry is written independently.
            audit.recordIndependent(Entry.failed(AuditAction.LOGIN, null, email, "USER", null,
                    "Blocked: too many failed attempts").withIp(clientIp));
            meters.counter("bank.auth.login", "outcome", "blocked").increment();
            throw e;
        }

        User user = users.findByEmail(email).orElse(null);
        if (user == null || !encoder.matches(req.password(), user.getPasswordHash())) {
            attempts.recordFailure(throttleKey);
            audit.recordIndependent(Entry.failed(AuditAction.LOGIN, null, email, "USER", null,
                    "Invalid credentials").withIp(clientIp));
            meters.counter("bank.auth.login", "outcome", "failure").increment();
            throw new ApiException(HttpStatus.UNAUTHORIZED, "INVALID_CREDENTIALS", "Invalid email or password");
        }
        attempts.clear(throttleKey);
        user.startSession(); // persisted on commit; older tokens stop working from this moment
        audit.record(Entry.ok(AuditAction.LOGIN, user.getId(), user.getEmail(), "USER", user.getId(),
                "Signed in").withIp(clientIp));
        meters.counter("bank.auth.login", "outcome", "success").increment();
        return result(user, accountService.getByUser(user.getId()));
    }

    /** Issues fresh tokens for the SAME session, but only if that session is still the current one. */
    @Transactional(readOnly = true)
    public AuthResult refresh(String refreshToken) {
        Claims claims = refreshToken == null ? null : jwt.parse(refreshToken, JwtService.REFRESH).orElse(null);
        User user = claims == null ? null : users.findById(JwtService.userId(claims)).orElse(null);
        if (user == null || user.getSessionId() == null) {
            throw new ApiException(HttpStatus.UNAUTHORIZED, "INVALID_REFRESH_TOKEN", "Session expired");
        }
        if (!user.getSessionId().equals(JwtService.sessionId(claims))) {
            throw new ApiException(HttpStatus.UNAUTHORIZED, "SESSION_REPLACED",
                    "You were signed out because your account was signed in on another device or tab.");
        }
        return result(user, accountService.getByUser(user.getId()));
    }

    /** Ends the session identified by the refresh token, unless a newer login has already replaced it. */
    @Transactional
    public void logout(String refreshToken) {
        Optional<Claims> claims = refreshToken == null ? Optional.empty() : jwt.parse(refreshToken, JwtService.REFRESH);
        claims.ifPresent(c -> {
            if (users.endSession(JwtService.userId(c), JwtService.sessionId(c)) > 0) {
                audit.record(Entry.ok(AuditAction.LOGOUT, JwtService.userId(c), null, "USER", JwtService.userId(c), "Signed out"));
            }
        });
    }

    private AuthResult result(User user, AccountDto account) {
        UUID sid = user.getSessionId();
        AuthResponse body = new AuthResponse(
                jwt.accessToken(user.getId(), user.getEmail(), sid),
                new UserDto(user.getId(), user.getEmail(), user.getFullName(), user.getRole()),
                account);
        return new AuthResult(body, jwt.refreshToken(user.getId(), sid));
    }

    private static String normalize(String email) {
        return email.trim().toLowerCase(Locale.ROOT);
    }

    private static ApiException emailTaken() {
        return new ApiException(HttpStatus.CONFLICT, "EMAIL_TAKEN", "An account with this email already exists");
    }
}
