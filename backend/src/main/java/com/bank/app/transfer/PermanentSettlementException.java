package com.bank.app.transfer;

/**
 * Settlement can never succeed no matter how often it is retried (e.g. the receiving account is gone).
 * The worker skips the remaining attempts and refunds the sender straight away.
 */
public class PermanentSettlementException extends RuntimeException {

    private final String userReason;

    public PermanentSettlementException(String userReason, Throwable cause) {
        super(userReason, cause);
        this.userReason = userReason;
    }

    /** Safe to show to the customer. */
    public String getUserReason() {
        return userReason;
    }
}
