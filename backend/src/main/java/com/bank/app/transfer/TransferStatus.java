package com.bank.app.transfer;

public enum TransferStatus {
    /** NEFT only: money is parked in the clearing account, waiting for its batch window. */
    PENDING,
    COMPLETED,
    /** NEFT only: could not be settled; the sender has been refunded. */
    FAILED
}
