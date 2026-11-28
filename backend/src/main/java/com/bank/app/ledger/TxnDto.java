package com.bank.app.ledger;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

public record TxnDto(UUID id, TransactionType type, BigDecimal amount, BigDecimal balanceAfter,
                     String description, Instant createdAt) {
    public static TxnDto from(LedgerEntry e) {
        return new TxnDto(e.getId(), e.getType(), e.getAmount(), e.getBalanceAfter(),
                e.getDescription(), e.getCreatedAt());
    }
}
