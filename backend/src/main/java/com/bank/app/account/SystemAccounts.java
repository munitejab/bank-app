package com.bank.app.account;

import java.util.UUID;

/** Ids seeded by migration V3. They are not customer accounts and can never be a transfer destination. */
public final class SystemAccounts {

    private SystemAccounts() {}

    /** Holds NEFT money in flight. Its balance always equals the sum of PENDING NEFT transfers. */
    public static final UUID NEFT_CLEARING_ACCOUNT_ID = UUID.fromString("00000000-0000-0000-0000-00000000c1eb");
}
