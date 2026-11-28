-- ===== NEFT queue + notifications =====
-- The transfers table doubles as the NEFT queue: a NEFT transfer is a row with status = 'PENDING'.

-- ---- transfers: mode, queue and retry bookkeeping -----------------------------------------------
ALTER TABLE transfers
    ADD COLUMN mode            VARCHAR(10) NOT NULL DEFAULT 'IMPS',
    ADD COLUMN settle_after    TIMESTAMPTZ,            -- NEFT: first batch window this transfer may settle in
    ADD COLUMN sla_deadline    TIMESTAMPTZ,            -- NEFT: hard deadline; unsettled after this => refunded
    ADD COLUMN next_attempt_at TIMESTAMPTZ,            -- NEFT: worker picks the row up once this has passed
    ADD COLUMN attempts        INT         NOT NULL DEFAULT 0,
    ADD COLUMN last_error      VARCHAR(500),
    ADD COLUMN settled_at      TIMESTAMPTZ,            -- when the transfer reached COMPLETED or FAILED
    ADD COLUMN failure_reason  VARCHAR(500);

UPDATE transfers SET settled_at = created_at WHERE settled_at IS NULL;   -- existing rows are all instant IMPS

ALTER TABLE transfers
    ADD CONSTRAINT transfers_mode_valid   CHECK (mode IN ('IMPS', 'NEFT')),
    ADD CONSTRAINT transfers_status_valid CHECK (status IN ('PENDING', 'COMPLETED', 'FAILED')),
    ADD CONSTRAINT transfers_neft_queue_fields
        CHECK (mode <> 'NEFT' OR (settle_after IS NOT NULL AND sla_deadline IS NOT NULL AND next_attempt_at IS NOT NULL)),
    ADD CONSTRAINT transfers_imps_is_instant CHECK (mode <> 'IMPS' OR status = 'COMPLETED');

-- The worker's "what is due?" query only ever looks at pending NEFT rows.
CREATE INDEX idx_transfers_neft_due ON transfers (next_attempt_at, created_at)
    WHERE mode = 'NEFT' AND status = 'PENDING';
CREATE INDEX idx_transfers_from_account ON transfers (from_account_id, created_at DESC);

-- ---- ledger: refund type + exactly-once guard ----------------------------------------------------
ALTER TABLE transactions DROP CONSTRAINT transactions_type_valid;
ALTER TABLE transactions ADD CONSTRAINT transactions_type_valid
    CHECK (type IN ('DEPOSIT', 'WITHDRAWAL', 'TRANSFER_IN', 'TRANSFER_OUT', 'TRANSFER_REFUND'));

-- Last line of defence against double-processing: an account can have at most one ledger leg of a given
-- type per transfer. A NEFT transfer can therefore be settled OR refunded, never both, and never twice,
-- even if the worker has a bug or two workers race.
CREATE UNIQUE INDEX uq_ledger_transfer_leg ON transactions (related_transfer_id, account_id, type)
    WHERE related_transfer_id IS NOT NULL;

-- ---- NEFT clearing account (system) ---------------------------------------------------------------
-- Holds money in flight: debited from the sender at submit, paid out to the receiver on settlement
-- (or back to the sender on failure). Invariant: its balance = sum of PENDING NEFT transfers.
-- The password hash is not a valid bcrypt hash and session_id stays NULL, so nobody can log in as it.
INSERT INTO users (id, email, password_hash, full_name, created_at)
VALUES ('00000000-0000-0000-0000-00000000c1ea', 'neft-clearing@system.internal', '!locked!',
        'NEFT Clearing (system)', now());

INSERT INTO accounts (id, user_id, account_number, balance, currency, version, created_at)
VALUES ('00000000-0000-0000-0000-00000000c1eb', '00000000-0000-0000-0000-00000000c1ea',
        'NEFTCLEARING', 0, 'INR', 0, now());

-- ---- notifications ---------------------------------------------------------------------------------
CREATE TABLE notifications (
    id          UUID PRIMARY KEY,
    user_id     UUID         NOT NULL REFERENCES users (id),
    type        VARCHAR(40)  NOT NULL,
    title       VARCHAR(120) NOT NULL,
    message     VARCHAR(500) NOT NULL,
    transfer_id UUID REFERENCES transfers (id),
    created_at  TIMESTAMPTZ  NOT NULL,
    read_at     TIMESTAMPTZ
);
CREATE INDEX idx_notifications_user_created ON notifications (user_id, created_at DESC, id DESC);
CREATE INDEX idx_notifications_user_unread  ON notifications (user_id) WHERE read_at IS NULL;
-- One notification per (user, transfer, event): retries and replays can never spam the user.
CREATE UNIQUE INDEX uq_notification_event ON notifications (user_id, transfer_id, type)
    WHERE transfer_id IS NOT NULL;
