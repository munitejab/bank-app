package com.bank.app.auth;

import com.bank.app.auth.AuthDtos.AuthResponse;
import com.bank.app.auth.AuthDtos.AuthResult;
import com.bank.app.auth.AuthDtos.LoginRequest;
import com.bank.app.auth.AuthDtos.SignupRequest;
import com.bank.app.config.BankProperties;
import com.bank.app.security.JwtService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import java.time.Duration;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseCookie;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.CookieValue;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/auth")
public class AuthController {

    private static final String COOKIE = "refresh_token";

    private final AuthService auth;
    private final JwtService jwt;
    private final BankProperties props;

    public AuthController(AuthService auth, JwtService jwt, BankProperties props) {
        this.auth = auth;
        this.jwt = jwt;
        this.props = props;
    }

    @PostMapping("/signup")
    public ResponseEntity<AuthResponse> signup(@Valid @RequestBody SignupRequest req) {
        return respond(HttpStatus.CREATED, auth.signup(req));
    }

    @PostMapping("/login")
    public ResponseEntity<AuthResponse> login(@Valid @RequestBody LoginRequest req, HttpServletRequest http) {
        return respond(HttpStatus.OK, auth.login(req, http.getRemoteAddr()));
    }

    @PostMapping("/refresh")
    public ResponseEntity<AuthResponse> refresh(@CookieValue(name = COOKIE, required = false) String token) {
        return respond(HttpStatus.OK, auth.refresh(token));
    }

    @PostMapping("/logout")
    public ResponseEntity<Void> logout(@CookieValue(name = COOKIE, required = false) String token) {
        auth.logout(token);
        return ResponseEntity.noContent().header(HttpHeaders.SET_COOKIE, cookie("", Duration.ZERO).toString()).build();
    }

    private ResponseEntity<AuthResponse> respond(HttpStatus status, AuthResult r) {
        return ResponseEntity.status(status)
                .header(HttpHeaders.SET_COOKIE, cookie(r.refreshToken(), jwt.refreshTtl()).toString())
                .body(r.body());
    }

    private ResponseCookie cookie(String value, Duration maxAge) {
        return ResponseCookie.from(COOKIE, value)
                .httpOnly(true)
                .secure(props.cookieSecure())
                .sameSite("Strict")
                .path("/api/auth")
                .maxAge(maxAge)
                .build();
    }
}
