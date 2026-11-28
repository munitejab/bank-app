package com.bank.app.common;

import static org.assertj.core.api.Assertions.assertThat;

import jakarta.persistence.PersistenceException;
import java.sql.SQLException;
import org.junit.jupiter.api.Test;
import org.springframework.dao.CannotAcquireLockException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.QueryTimeoutException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.orm.jpa.JpaSystemException;
import org.springframework.transaction.CannotCreateTransactionException;
import org.springframework.transaction.TransactionTimedOutException;

/** Timeouts and lock failures become retryable 503s, real bugs stay 500s, and no internal details leak to clients. */
class ErrorHandlingTest {

    private final GlobalExceptionHandler handler = new GlobalExceptionHandler();

    @Test
    void timeoutsAndLockFailuresAreTransient() {
        assertThat(Failures.isTransient(new CannotAcquireLockException("lock timeout"))).isTrue();
        assertThat(Failures.isTransient(new QueryTimeoutException("statement timeout"))).isTrue();
        assertThat(Failures.isTransient(new TransactionTimedOutException("tx timeout"))).isTrue();
        assertThat(Failures.isTransient(new CannotCreateTransactionException("pool exhausted"))).isTrue();
    }

    @Test
    void transientnessIsFoundThroughWrappers() {
        // Hibernate/JPA often wrap the driver error several levels deep
        assertThat(Failures.isTransient(new JpaSystemException(new PersistenceException(
                new SQLException("canceling statement due to lock timeout", "55P03"))))).isTrue();
        assertThat(Failures.isTransient(new JpaSystemException(new PersistenceException(
                new SQLException("canceling statement due to statement timeout", "57014"))))).isTrue();
        assertThat(Failures.isTransient(new RuntimeException(new SQLException("deadlock detected", "40P01")))).isTrue();
    }

    @Test
    void realBugsAndConstraintViolationsAreNotTransient() {
        assertThat(Failures.isTransient(new IllegalStateException("bug"))).isFalse();
        assertThat(Failures.isTransient(new DataIntegrityViolationException("unique violation"))).isFalse();
        assertThat(Failures.isTransient(new RuntimeException(new SQLException("check violated", "23514")))).isFalse();
    }

    @Test
    void transientFailureBecomes503WithRetryAfterNotAnOpaque500() {
        var res = handler.handleUnexpected(new CannotAcquireLockException("lock timeout"));

        assertThat(res.getStatusCode()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
        assertThat(res.getHeaders().getFirst(HttpHeaders.RETRY_AFTER)).isEqualTo("2");
        ProblemDetail body = res.getBody();
        assertThat(body.getProperties()).containsEntry("code", "SERVICE_BUSY");
        assertThat(body.getDetail()).doesNotContain("lock timeout");   // no internals leaked
    }

    @Test
    void unexpectedErrorsStay500WithoutLeakingDetails() {
        var res = handler.handleUnexpected(new IllegalStateException("secret internals"));

        assertThat(res.getStatusCode()).isEqualTo(HttpStatus.INTERNAL_SERVER_ERROR);
        assertThat(res.getBody().getProperties()).containsEntry("code", "INTERNAL_ERROR");
        assertThat(res.getBody().getDetail()).doesNotContain("secret");
    }

    @Test
    void businessErrors503CarryRetryAfterToo() {
        var res = handler.handleApi(new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "NEFT_UNAVAILABLE", "later"));

        assertThat(res.getStatusCode()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
        assertThat(res.getHeaders().getFirst(HttpHeaders.RETRY_AFTER)).isEqualTo("30");
    }
}
