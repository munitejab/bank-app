-- ===== Admin role + append-only audit log =====

ALTER TABLE users
    ADD COLUMN role VARCHAR(10) NOT NULL DEFAULT 'USER',
    ADD CONSTRAINT users_role_valid CHECK (role IN ('USER', 'ADMIN'));

-- Supports the admin dashboard's "last 24h" queries and hourly series.
CREATE INDEX idx_transfers_created ON transfers (created_at DESC);

CREATE TABLE audit_log (
    id            UUID PRIMARY KEY,
    created_at    TIMESTAMPTZ  NOT NULL,
    actor_user_id UUID REFERENCES users (id),   -- NULL for unauthenticated attempts and system actors
    actor_label   VARCHAR(255),                 -- attempted email, or 'system:neft-worker' etc.
    action        VARCHAR(40)  NOT NULL,
    outcome       VARCHAR(10)  NOT NULL,
    target_type   VARCHAR(20),
    target_id     VARCHAR(64),
    detail        VARCHAR(500),                 -- customer-safe facts only: never passwords, tokens or full account numbers
    ip            VARCHAR(45),
    CONSTRAINT audit_outcome_valid CHECK (outcome IN ('SUCCESS', 'FAILURE'))
);
CREATE INDEX idx_audit_created ON audit_log (created_at DESC, id DESC);
CREATE INDEX idx_audit_actor   ON audit_log (actor_user_id, created_at DESC);
CREATE INDEX idx_audit_action  ON audit_log (action, created_at DESC);

-- Tamper resistance: rows can be added, never changed or removed (not even by the application's own DB user).
CREATE FUNCTION audit_log_is_append_only() RETURNS trigger AS $$
BEGIN
    RAISE EXCEPTION 'audit_log is append-only (% not allowed)', TG_OP;
END;
$$ LANGUAGE plpgsql;

CREATE TRIGGER audit_log_no_update_delete
    BEFORE UPDATE OR DELETE ON audit_log
    FOR EACH ROW EXECUTE FUNCTION audit_log_is_append_only();

CREATE TRIGGER audit_log_no_truncate
    BEFORE TRUNCATE ON audit_log
    FOR EACH STATEMENT EXECUTE FUNCTION audit_log_is_append_only();
