package com.bank.app.common;

import java.sql.SQLException;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.dao.PessimisticLockingFailureException;
import org.springframework.dao.TransientDataAccessException;
import org.springframework.transaction.CannotCreateTransactionException;
import org.springframework.transaction.TransactionTimedOutException;

/**
 * Classifies infrastructure failures. A TRANSIENT failure (lock timeout, statement timeout, deadlock,
 * connection loss, pool exhausted) rolled the transaction back, moved no money, and is worth retrying.
 * Anything else is unexpected and should be treated as a bug until proven otherwise.
 */
public final class Failures {

    private Failures() {}

    public static boolean isTransient(Throwable error) {
        for (Throwable t = error; t != null; t = t.getCause() == t ? null : t.getCause()) {
            if (t instanceof TransientDataAccessException
                    || t instanceof PessimisticLockingFailureException
                    || t instanceof DataAccessResourceFailureException
                    || t instanceof CannotCreateTransactionException
                    || t instanceof TransactionTimedOutException
                    || t instanceof java.sql.SQLTransientException
                    || t instanceof jakarta.persistence.LockTimeoutException
                    || t instanceof jakarta.persistence.PessimisticLockException
                    || t instanceof jakarta.persistence.QueryTimeoutException) {
                return true;
            }
            if (t instanceof SQLException sql && transientSqlState(sql.getSQLState())) {
                return true;
            }
        }
        return false;
    }

    private static boolean transientSqlState(String state) {
        if (state == null) return false;
        return state.startsWith("40")        // serialization failure / deadlock detected
                || state.startsWith("08")    // connection exception
                || state.equals("55P03")     // lock_not_available (lock_timeout)
                || state.equals("57014")     // query_canceled (statement_timeout)
                || state.equals("57P01")     // admin_shutdown
                || state.startsWith("53");   // insufficient resources
    }

    /** Short technical description for logs and the last_error column. Never shown to customers. */
    public static String describe(Throwable error) {
        Throwable root = error;
        while (root.getCause() != null && root.getCause() != root) {
            root = root.getCause();
        }
        String msg = root.getMessage() == null ? "" : root.getMessage().replaceAll("\\s+", " ");
        String text = error.getClass().getSimpleName() + (root == error ? "" : " <- " + root.getClass().getSimpleName())
                + (msg.isEmpty() ? "" : ": " + msg);
        return text.length() <= 500 ? text : text.substring(0, 500);
    }
}
