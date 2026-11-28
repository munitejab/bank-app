package com.bank.app.ledger;

public enum TransactionType {
    DEPOSIT, WITHDRAWAL, TRANSFER_IN, TRANSFER_OUT,
    /** A failed NEFT transfer's amount returned to the sender. */
    TRANSFER_REFUND;

    /** True when this entry increases the account balance. */
    public boolean isCredit() {
        return this == DEPOSIT || this == TRANSFER_IN || this == TRANSFER_REFUND;
    }
}
