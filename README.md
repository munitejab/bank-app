# Imperial Bank

React + Spring Boot 3 (Java 21) + PostgreSQL. Single currency (INR), JWT auth.

## Run locally
Prerequisites: JDK 21, Maven 3.9+, Node 20+, Docker.

```bash
docker compose up -d db                  # Postgres on :5432 (db/user/pass: bank)
cd backend && mvn spring-boot:run        # API on :8080 (Flyway creates the schema)
cd frontend && npm install && npm run dev  # UI on :5173 (proxies /api to :8080)
```

## Tests
`cd backend && mvn test`. The concurrency and idempotency tests use Testcontainers, so Docker must be running.

## Config (env vars)
`DB_URL`, `DB_USER`, `DB_PASSWORD`, `JWT_SECRET` (>= 32 chars, **required outside dev**),
`CORS_ORIGINS`, `COOKIE_SECURE` (set `true` behind HTTPS), `PORT`.

## How money safety works
- Every balance change is one DB transaction: claim idempotency key -> `SELECT ... FOR UPDATE` on account row(s) -> validate -> update balance -> append ledger row.
- Transfers lock both accounts in id order, so opposing transfers cannot deadlock.
- `Idempotency-Key` header is required on deposit, withdraw and transfer. Same key + same payload replays the stored response; same key + different payload returns 422.
- DB `CHECK (balance >= 0)` is the last line of defense.

## IMPS and NEFT transfers
`POST /api/transfers` takes `mode`: `IMPS` (default, instant) or `NEFT` (queued).

- **NEFT submit:** in one transaction the sender is debited and the money is parked in the system account `NEFTCLEARING`;
  the transfer is stored as `PENDING` (the `transfers` table is the queue) and the API answers `202`. The sender cannot spend it again.
- **Settlement:** `NeftSettlementWorker` polls every minute and pays out everything whose batch window (:00/:30 IST) has arrived,
  oldest first, each transfer in its own short transaction (`FOR UPDATE SKIP LOCKED`, safe on several instances).
  Missed windows and downtime self-heal on the next poll.
- **Failure handling:** a failed attempt is rolled back whole, recorded, and retried with exponential backoff (sender gets one
  "delayed" notification). After `bank.neft.max-attempts` attempts, or at the `bank.neft.sla-hours` deadline (4h), the sender is
  refunded from clearing (`TRANSFER_REFUND`) and notified. Every transfer ends COMPLETED or FAILED+refunded.
- **Timeouts:** money transactions set `lock_timeout`/`statement_timeout`; a breach rolls back and the API returns `503` +
  `Retry-After` (retry with the same `Idempotency-Key` is safe).
- **Admission control:** new NEFT gets `503 NEFT_UNAVAILABLE` while the backlog is badly overdue (use IMPS).
- **Notifications:** written in the same transaction as the money movement (`GET /api/notifications`, `/unread-count`,
  `POST /{id}/read`, `/read-all`). One per (user, transfer, event), so retries never duplicate them.
- **Invariants:** clearing balance == sum of `PENDING` NEFT amounts (checked every worker run, logged at ERROR on mismatch);
  a unique ledger index makes a double credit or a settle-and-refund impossible.
- No cancel: once queued, a transfer ends by settling or being refunded. Status: `GET /api/transfers[/{id}]`.
- Known limit: every NEFT submit/settle touches the single clearing row, which caps throughput at a few hundred/second.
  If load tests show that is too low, split clearing into several accounts (lock order is already centralised in `AccountLocker`).

## Admin console (`/admin`, read-only)
Only users with role `ADMIN` see it; every `/api/admin/**` and non-health `/actuator/**` request is checked against the
user's **current** role in the database (demotion applies on the next request, not at token expiry).

- **Overview:** health verdict (worker heartbeat, NEFT SLA, backlog age, retries, clearing balance), queue and 24h activity
  tiles, an hourly IMPS/NEFT chart, JVM / DB-pool / HTTP metrics from Micrometer.
- **Transfers:** a "needs attention" list (past SLA, retrying, overdue, with the technical last error) and a filterable list.
- **Reconciliation** (on demand): clearing = pending NEFT, money conserved (balances = deposits − withdrawals), every balance
  = its ledger, every transfer has the ledger legs its state requires.
- **Audit log:** signups, logins (incl. failed, with IP), money events, NEFT settle/refund/retry, rejected requests, admin
  views. Success entries commit with the change they describe; refusals are written independently. A DB trigger makes the
  table append-only (no UPDATE / DELETE / TRUNCATE).
- **First admin:** set `ADMIN_EMAIL` and `ADMIN_PASSWORD` (>= 12 chars) when starting the backend. It only creates a new user;
  an existing ordinary user with that email is never promoted.
- Raw metrics for scrapers: `/actuator/metrics` (ADMIN only). NEFT counters: `bank.neft.settled|refunded|attempts.failed`.
