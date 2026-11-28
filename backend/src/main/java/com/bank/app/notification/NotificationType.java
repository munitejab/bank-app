package com.bank.app.notification;

public enum NotificationType {
    IMPS_SENT, IMPS_RECEIVED,
    /** NEFT accepted and queued; money is on hold in clearing. */
    NEFT_QUEUED,
    /** A settlement attempt failed; the worker will retry. Sent once per transfer. */
    NEFT_DELAYED,
    NEFT_SENT, NEFT_RECEIVED,
    /** NEFT could not be completed; the amount has been returned to the sender. */
    NEFT_FAILED
}
