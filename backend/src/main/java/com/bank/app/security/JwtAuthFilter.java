package com.bank.app.security;

import com.bank.app.user.UserRepository;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.UUID;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.AuthorityUtils;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Authenticates a request only if its access token is valid AND belongs to the user's current session.
 * The session check is one indexed primary-key lookup per request; it is what makes "newer login signs out
 * the older session" take effect immediately instead of when the access token expires.
 * Not a @Component on purpose: it is registered only inside the security filter chain.
 */
public class JwtAuthFilter extends OncePerRequestFilter {

    private final JwtService jwt;
    private final UserRepository users;

    public JwtAuthFilter(JwtService jwt, UserRepository users) {
        this.jwt = jwt;
        this.users = users;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest req, HttpServletResponse res, FilterChain chain)
            throws ServletException, IOException {
        String header = req.getHeader("Authorization");
        if (header != null && header.startsWith("Bearer ")) {
            jwt.parse(header.substring(7), JwtService.ACCESS).ifPresent(claims -> {
                UUID userId = JwtService.userId(claims);
                // One lookup gives both: is this the current session, and what role does the user hold NOW.
                // Demoting an admin therefore takes effect on their very next request.
                users.findRoleIfSessionActive(userId, JwtService.sessionId(claims)).ifPresent(role ->
                        SecurityContextHolder.getContext().setAuthentication(
                                new UsernamePasswordAuthenticationToken(userId, null,
                                        AuthorityUtils.createAuthorityList("ROLE_" + role))));
            });
        }
        chain.doFilter(req, res);
    }
}
