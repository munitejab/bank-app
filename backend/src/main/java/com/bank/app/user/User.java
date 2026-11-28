package com.bank.app.user;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "users")
public class User {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @Column(nullable = false, unique = true)
    private String email;

    @Column(name = "password_hash", nullable = false)
    private String passwordHash;

    @Column(name = "full_name", nullable = false)
    private String fullName;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt = Instant.now();

    /** Id of the one currently valid session; null when signed out. */
    @Column(name = "session_id")
    private UUID sessionId;

    /** USER or ADMIN. Checked against the database on every request, never read from the token. */
    @Column(nullable = false, length = 10)
    private String role = "USER";

    protected User() {}

    /** Begins a new session, which invalidates every token issued for any earlier session. */
    public UUID startSession() {
        this.sessionId = UUID.randomUUID();
        return this.sessionId;
    }

    public UUID getSessionId() { return sessionId; }
    public String getRole() { return role; }
    public boolean isAdmin() { return "ADMIN".equals(role); }
    public void makeAdmin() { this.role = "ADMIN"; }

    public User(String email, String passwordHash, String fullName) {
        this.email = email;
        this.passwordHash = passwordHash;
        this.fullName = fullName;
    }

    public UUID getId() { return id; }
    public String getEmail() { return email; }
    public String getPasswordHash() { return passwordHash; }
    public String getFullName() { return fullName; }
    public Instant getCreatedAt() { return createdAt; }
}
