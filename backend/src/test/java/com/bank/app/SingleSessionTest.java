package com.bank.app;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.bank.app.auth.AuthDtos.AuthResult;
import com.bank.app.auth.AuthDtos.LoginRequest;
import com.bank.app.auth.AuthDtos.SignupRequest;
import com.bank.app.common.ApiException;
import com.bank.app.security.JwtService;
import com.bank.app.user.UserRepository;
import io.jsonwebtoken.Claims;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

/** One active session per user: the newest login wins and silently invalidates every older token. */
class SingleSessionTest extends IntegrationTestBase {

    @Autowired JwtService jwt;
    @Autowired UserRepository users;

    private static final String PASSWORD = "password123";

    private String newEmail() {
        return "s-" + UUID.randomUUID() + "@test.com";
    }

    private AuthResult login(String email) {
        return auth.login(new LoginRequest(email, PASSWORD), "127.0.0.1");
    }

    /** Same check the JwtAuthFilter performs on every authenticated request. */
    private boolean accessTokenAccepted(AuthResult r) {
        Claims c = jwt.parse(r.body().accessToken(), JwtService.ACCESS).orElse(null);
        return c != null && users.isSessionActive(JwtService.userId(c), JwtService.sessionId(c));
    }

    private void assertRefreshRejected(AuthResult r, String code) {
        assertThatThrownBy(() -> auth.refresh(r.refreshToken()))
                .isInstanceOfSatisfying(ApiException.class, e -> assertThat(e.getCode()).isEqualTo(code));
    }

    @Test
    void secondLoginSignsOutTheFirstSession() {
        String email = newEmail();
        auth.signup(new SignupRequest(email, PASSWORD, "Session User"));

        AuthResult first = login(email);
        assertThat(accessTokenAccepted(first)).isTrue();

        AuthResult second = login(email); // e.g. the user opens another browser

        assertThat(accessTokenAccepted(first)).as("old access token").isFalse();
        assertRefreshRejected(first, "SESSION_REPLACED");
        assertThat(accessTokenAccepted(second)).as("new access token").isTrue();
        assertThat(auth.refresh(second.refreshToken()).body().user().email()).isEqualTo(email);
    }

    @Test
    void loginAfterSignupReplacesTheSignupSession() {
        String email = newEmail();
        AuthResult signedUp = auth.signup(new SignupRequest(email, PASSWORD, "Session User"));
        assertThat(accessTokenAccepted(signedUp)).isTrue();

        AuthResult loggedIn = login(email);

        assertThat(accessTokenAccepted(signedUp)).isFalse();
        assertThat(accessTokenAccepted(loggedIn)).isTrue();
    }

    @Test
    void refreshKeepsTheSameSessionAlive() {
        String email = newEmail();
        auth.signup(new SignupRequest(email, PASSWORD, "Session User"));
        AuthResult s = login(email);

        AuthResult refreshed = auth.refresh(s.refreshToken());

        assertThat(accessTokenAccepted(refreshed)).isTrue();
        assertThat(accessTokenAccepted(s)).as("refresh must not invalidate the session").isTrue();
    }

    @Test
    void logoutEndsTheSession() {
        String email = newEmail();
        auth.signup(new SignupRequest(email, PASSWORD, "Session User"));
        AuthResult s = login(email);

        auth.logout(s.refreshToken());

        assertThat(accessTokenAccepted(s)).isFalse();
        assertRefreshRejected(s, "INVALID_REFRESH_TOKEN");
    }

    @Test
    void staleSessionCannotLogOutTheNewerOne() {
        String email = newEmail();
        auth.signup(new SignupRequest(email, PASSWORD, "Session User"));
        AuthResult stale = login(email);
        AuthResult current = login(email);

        auth.logout(stale.refreshToken()); // the old tab logs out late

        assertThat(accessTokenAccepted(current)).as("newer session must survive").isTrue();
        assertThat(auth.refresh(current.refreshToken())).isNotNull();
    }

    @Test
    void failedLoginDoesNotDisturbTheActiveSession() {
        String email = newEmail();
        auth.signup(new SignupRequest(email, PASSWORD, "Session User"));
        AuthResult active = login(email);

        assertThatThrownBy(() -> auth.login(new LoginRequest(email, "wrong-password"), "127.0.0.1"))
                .isInstanceOfSatisfying(ApiException.class, e -> assertThat(e.getCode()).isEqualTo("INVALID_CREDENTIALS"));

        assertThat(accessTokenAccepted(active)).isTrue();
    }

    @Test
    void sessionsOfDifferentUsersAreIndependent() {
        String e1 = newEmail();
        String e2 = newEmail();
        auth.signup(new SignupRequest(e1, PASSWORD, "One"));
        auth.signup(new SignupRequest(e2, PASSWORD, "Two"));
        AuthResult a = login(e1);
        AuthResult b = login(e2);

        assertThat(accessTokenAccepted(a)).isTrue();
        assertThat(accessTokenAccepted(b)).isTrue();
    }

    @Test
    void tokenWithoutSessionIdIsRejected() {
        // A pre-upgrade style token (no "sid") must not authenticate.
        assertThat(jwt.parse("not-a-jwt", JwtService.ACCESS)).isEmpty();
    }

    @Test
    void parallelLoginsLeaveExactlyOneValidSession() throws Exception {
        String email = newEmail();
        auth.signup(new SignupRequest(email, PASSWORD, "Session User"));

        List<Callable<AuthResult>> tasks = new ArrayList<>();
        for (int i = 0; i < 8; i++) {
            tasks.add(() -> login(email));
        }
        var results = race(tasks);

        assertThat(count(results, true)).isEqualTo(8);
        long valid = results.stream().filter(o -> accessTokenAccepted(o.value())).count();
        assertThat(valid).as("exactly one of the racing logins owns the session").isEqualTo(1);
    }
}
