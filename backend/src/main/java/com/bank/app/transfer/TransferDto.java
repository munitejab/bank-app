package com.bank.app.transfer;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

/**
 * A transfer as its sender sees it.
 *
 * @param expectedBy     NEFT: start of the batch window the receiver will be credited in
 * @param failureReason  FAILED only: customer-safe explanation (the amount has been refunded)
 */
public record TransferDto(UUID id, String mode, String status, BigDecimal amount, String toAccountNumber,
                          String description, Instant createdAt, Instant expectedBy, Instant settledAt,
                          String failureReason) {
}
