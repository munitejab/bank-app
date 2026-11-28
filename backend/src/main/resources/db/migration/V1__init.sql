CREATE TABLE users (
    id            UUID PRIMARY KEY,
    email         VARCHAR(255) NOT NULL UNIQUE,   -- stored lower-cased
    password_hash VARCHAR(100) NOT NULL,
    full_name     VARCHAR(100) NOT NULL,
    created_at    TIMESTAMPTZ  NOT NULL
);

CREATE SEQUENCE account_number_seq START WITH 100000000001;

CREATE TABLE accounts (
    id             UUID PRIMARY KEY,
    user_id        UUID          NOT NULL UNIQUE REFERENCES users (id),  -- one account per user in v1
    account_number VARCHAR(20)   NOT NULL UNIQUE,
    balance        NUMERIC(19,2) NOT NULL DEFAULT 0,
    currency       VARCHAR(3)    NOT NULL DEFAULT 'INR',
    version        BIGINT        NOT NULL DEFAULT 0,
    created_at     TIMESTAMPTZ   NOT NULL,
    CONSTRAINT accounts_balance_non_negative CHECK (balance >= 0)
);

CREATE TABLE transfers (
    id              UUID PRIMARY KEY,
    from_account_id UUID          NOT NULL REFERENCES accounts (id),
    to_account_id   UUID          NOT NULL REFERENCES accounts (id),
    amount          NUMERIC(19,2) NOT NULL,
    status          VARCHAR(20)   NOT NULL,
    description     VARCHAR(200),
    created_at      TIMESTAMPTZ   NOT NULL,
    CONSTRAINT transfers_amount_positive CHECK (amount > 0),
    CONSTRAINT transfers_distinct_accounts CHECK (from_account_id <> to_account_id)
);

-- Append-only ledger. Every balance change writes exactly one row in the same DB transaction.
CREATE TABLE transactions (
    id                   UUID PRIMARY KEY,
    account_id           UUID          NOT NULL REFERENCES accounts (id),
    type                 VARCHAR(20)   NOT NULL,
    amount               NUMERIC(19,2) NOT NULL,
    balance_after        NUMERIC(19,2) NOT NULL,
    description          VARCHAR(200),
    related_transfer_id  UUID REFERENCES transfers (id),
    created_at           TIMESTAMPTZ   NOT NULL,
    CONSTRAINT transactions_amount_positive CHECK (amount > 0),
    CONSTRAINT transactions_type_valid CHECK (type IN ('DEPOSIT', 'WITHDRAWAL', 'TRANSFER_IN', 'TRANSFER_OUT'))
);
CREATE INDEX idx_transactions_account_created ON transactions (account_id, created_at DESC, id DESC);

CREATE TABLE idempotency_keys (
    user_id       UUID         NOT NULL REFERENCES users (id),
    idem_key      VARCHAR(100) NOT NULL,
    endpoint      VARCHAR(50)  NOT NULL,
    request_hash  CHAR(64)     NOT NULL,
    response_body TEXT,
    created_at    TIMESTAMPTZ  NOT NULL,
    PRIMARY KEY (user_id, idem_key)
);
CREATE INDEX idx_idempotency_created ON idempotency_keys (created_at);
