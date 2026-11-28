package com.bank.app.user;

import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface UserRepository extends JpaRepository<User, UUID> {
    Optional<User> findByEmail(String email);

    boolean existsByEmail(String email);

    /** True only if this is still the user's current session (checked on every authenticated request). */
    @Query("select count(u) > 0 from User u where u.id = :id and u.sessionId = :sid")
    boolean isSessionActive(@Param("id") UUID id, @Param("sid") UUID sessionId);

    /** The user's role if (and only if) this is still their current session; empty = not authenticated. */
    @Query("select u.role from User u where u.id = :id and u.sessionId = :sid")
    Optional<String> findRoleIfSessionActive(@Param("id") UUID id, @Param("sid") UUID sessionId);

    /** Ends the session only if it is still the current one, so a stale client cannot sign out a newer login. */
    @Modifying
    @Query("update User u set u.sessionId = null where u.id = :id and u.sessionId = :sid")
    int endSession(@Param("id") UUID id, @Param("sid") UUID sessionId);
}
