package com.bank.app.transfer;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

/**
 * Stored verbatim by the idempotency layer, so new fields must stay nullable: responses saved by older
 * versions deserialize with nulls.
 *
 * @param status     COMPLETED for IMPS; PENDING for a freshly queued NEFT
 * @param mode       IMPS or NEFT
 * @param expectedBy NEFT only: start of the batch window in which the receiver will be credited
 */
public record TransferResult(UUID transferId, String status, BigDecimal amount, String toAccountNumber,
                             BigDecimal balanceAfter, Instant createdAt, String mode, Instant expectedBy) {
}
