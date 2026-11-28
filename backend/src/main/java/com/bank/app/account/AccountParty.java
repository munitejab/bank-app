package com.bank.app.account;

import java.util.UUID;

/** Immutable identity of an account's owner. Safe to read without a row lock (it never changes). */
public record AccountParty(UUID userId, String accountNumber) {

    public static AccountParty of(Account a) {
        return new AccountParty(a.getUserId(), a.getAccountNumber());
    }

    /** "******0002": enough for the customer to recognise it, without printing the full number. */
    public String masked() {
        String n = accountNumber;
        return n.length() <= 4 ? n : "******" + n.substring(n.length() - 4);
    }
}
