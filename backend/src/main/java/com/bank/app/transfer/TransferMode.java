package com.bank.app.transfer;

public enum TransferMode {
    /** Instant: both accounts are updated in the request's own transaction. */
    IMPS,
    /** Queued: sender is debited now, receiver is credited by the settlement worker in a batch window. */
    NEFT
}
