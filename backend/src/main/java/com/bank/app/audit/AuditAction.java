package com.bank.app.audit;

public enum AuditAction {
    SIGNUP, LOGIN, LOGOUT,
    DEPOSIT, WITHDRAW, TRANSFER_IMPS,
    NEFT_QUEUED, NEFT_SETTLED, NEFT_REFUNDED, NEFT_RETRY,
    /** A money request that was refused or failed (insufficient funds, limit, timeout...). */
    MONEY_REJECTED,
    ADMIN_VIEW, ADMIN_BOOTSTRAP
}
