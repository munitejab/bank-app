# Test report

Generated 2026-11-28 06:17:52 UTC from `backend/target/surefire-reports`.

**ALL TESTS PASSING**: 95 tests, 95 passed, 0 failed, 0 skipped, 99.90s total.

## By suite

| Suite | Tests | Passed | Failed | Time | What it proves |
|---|---:|---:|---:|---:|---|
| AdminHealthChecksTest | 7 | 7 | 0 | 0.34s | The dashboard's health verdict: what turns a number into OK, WARN or CRIT. |
| AdminConsoleTest | 21 | 21 | 0 | 36.37s |  |
| ErrorHandlingTest | 6 | 6 | 0 | 0.07s | Timeouts and lock failures become retryable 503s, real bugs stay 500s, and no internal details leak to clients. |
| IdempotencyConcurrencyTest | 11 | 11 | 0 | 9.87s | Duplicate-request protection: exactly-once effects per (user, Idempotency-Key). |
| MoneyConcurrencyTest | 12 | 12 | 0 | 16.14s | Row locking: no lost updates, no overdrafts, no deadlocks, money is conserved. |
| NeftTransferTest | 18 | 18 | 0 | 24.69s | NEFT end to end against a real PostgreSQL: queueing, settlement, retries, refunds, timeouts, concurrency and notifications. |
| NotificationTest | 4 | 4 | 0 | 3.36s | Sender and receiver notifications are exactly-once, per-user, and written only when money really moved. |
| SingleSessionTest | 9 | 9 | 0 | 9.01s | One active session per user: the newest login wins and silently invalidates every older token. |
| NeftWindowTest | 7 | 7 | 0 | 0.05s | NEFT batch windows (:00/:30 IST) round correctly, including day rollover, and bad config fails at startup. |

## Every test

### AdminHealthChecksTest

- ✅ retrying transfers warn _(0.17s)_
- ✅ backlog escalates with the age of the oldest due transfer _(0.01s)_
- ✅ any transfer past its deadline is critical _(0.01s)_
- ✅ a worker that stopped running is critical _(0.01s)_
- ✅ a clearing mismatch is critical and names both numbers _(0.03s)_
- ✅ healthy system is ok _(0.02s)_
- ✅ a worker that never ran is critical but one that is disabled only warns _(0.00s)_

### AdminConsoleTest

- ✅ stuck transfers are listed with their reason and disappear once resolved _(2.53s)_
- ✅ reconciliation is clean on healthy data and catches tampering _(0.87s)_
- ✅ transfer list filters and rejects unknown values _(0.85s)_
- ✅ audit log cannot be altered or erased _(0.43s)_
- ✅ audit search binds filters safely _(0.43s)_
- ✅ neft lifecycle is audited end to end _(0.84s)_
- ✅ role is read from the database so demotion is immediate _(0.78s)_
- ✅ bootstrap creates an admin who can log in and is audited without the password _(0.80s)_
- ✅ the clearing system user can never be an admin or log in _(0.02s)_
- ✅ admin endpoints require admin role _(1.09s)_
- ✅ bootstrap never promotes an existing user and rejects weak passwords _(0.42s)_
- ✅ login response tells the client the role _(0.78s)_
- ✅ signup login and logout are audited _(0.79s)_
- ✅ failed logins are audited with attempted email and ip but never the password _(0.02s)_
- ✅ overview tracks the neft queue _(0.86s)_
- ✅ admin api is read only _(0.47s)_
- ✅ reconciliation understands neft lifecycle legs _(0.92s)_
- ✅ money events are audited once even when the request is replayed _(0.83s)_
- ✅ viewing the audit log is itself audited _(0.43s)_
- ✅ overview shows worker heartbeat and technical metrics _(0.02s)_
- ✅ refused money requests are audited even though their transaction rolled back _(1.02s)_

### ErrorHandlingTest

- ✅ business errors503 carry retry after too _(0.00s)_
- ✅ unexpected errors stay500 without leaking details _(0.04s)_
- ✅ transient failure becomes503 with retry after not an opaque500 _(0.00s)_
- ✅ transientness is found through wrappers _(0.00s)_
- ✅ timeouts and lock failures are transient _(0.01s)_
- ✅ real bugs and constraint violations are not transient _(0.00s)_

### IdempotencyConcurrencyTest

- ✅ same key in parallel withdraws once _(0.51s)_
- ✅ signup email is case insensitive _(0.40s)_
- ✅ same key different operation is rejected _(0.42s)_
- ✅ same key with different payloads in parallel applies exactly one _(0.44s)_
- ✅ sequential replay returns stored response _(0.42s)_
- ✅ failed request can be retried with same key _(0.42s)_
- ✅ same key with different payload is rejected _(0.40s)_
- ✅ same key in parallel deposits once _(0.44s)_
- ✅ many different keys each apply once _(0.65s)_
- ✅ same key in parallel transfers once _(0.86s)_
- ✅ parallel signups with same email create exactly one user _(1.25s)_

### MoneyConcurrencyTest

- ✅ same key used by different users does not collide _(0.93s)_
- ✅ opposing transfers do not deadlock and conserve money _(1.56s)_
- ✅ mixed deposits and withdrawals stay consistent _(0.73s)_
- ✅ self transfer and bad amounts are rejected _(0.46s)_
- ✅ many senders to one receiver all arrive _(6.78s)_
- ✅ circular transfers do not deadlock _(1.79s)_
- ✅ history is owned and paginated _(0.85s)_
- ✅ concurrent withdrawals never overdraw _(0.47s)_
- ✅ concurrent deposits are not lost _(0.54s)_
- ✅ withdrawals racing transfers never overdraw and conserve money _(0.82s)_
- ✅ invalid idempotency key is rejected _(0.39s)_
- ✅ cannot move money from someone elses account _(0.78s)_

### NeftTransferTest

- ✅ settlement lock timeout is recorded and retried not lost _(5.86s)_
- ✅ concurrent workers settle each transfer exactly once _(1.28s)_
- ✅ clearing account is not avalid destination _(0.40s)_
- ✅ queued money cannot be spent again _(0.80s)_
- ✅ passing the sla deadline refunds the sender even with attempts left _(0.87s)_
- ✅ unknown receiver fails fast without moving money _(0.40s)_
- ✅ retries back off and never block other transfers _(1.24s)_
- ✅ submit debits sender immediately and parks money in clearing _(0.80s)_
- ✅ a transfer can never both settle and refund _(0.88s)_
- ✅ row held by another worker is skipped not waited for _(0.82s)_
- ✅ failed settlement is retried then refunded and the sender is notified _(1.04s)_
- ✅ transfers settle oldest first _(0.83s)_
- ✅ settlement credits receiver and notifies both _(0.83s)_
- ✅ admission control rejects new neft while the backlog is overdue _(0.82s)_
- ✅ neft has its own higher limit _(0.80s)_
- ✅ lock timeout rolls back cleanly is transient and retrying the same key works _(5.41s)_
- ✅ same key for imps and neft is rejected as different request _(0.78s)_
- ✅ submit is idempotent _(0.78s)_

### NotificationTest

- ✅ failed money movement leaves no notification _(0.82s)_
- ✅ read state is per user _(0.96s)_
- ✅ sender sees only own transfers with status _(0.78s)_
- ✅ imps notifies sender and receiver and retries do not duplicate _(0.78s)_

### SingleSessionTest

- ✅ second login signs out the first session _(1.21s)_
- ✅ refresh keeps the same session alive _(0.78s)_
- ✅ stale session cannot log out the newer one _(1.19s)_
- ✅ sessions of different users are independent _(1.60s)_
- ✅ failed login does not disturb the active session _(1.15s)_
- ✅ logout ends the session _(0.85s)_
- ✅ login after signup replaces the signup session _(0.85s)_
- ✅ parallel logins leave exactly one valid session _(1.37s)_
- ✅ token without session id is rejected _(0.01s)_

### NeftWindowTest

- ✅ other window sizes _(0.00s)_
- ✅ just before aboundary waits for it _(0.00s)_
- ✅ windows are aligned in the configured zone _(0.00s)_
- ✅ exactly on aboundary waits for the next one _(0.00s)_
- ✅ always strictly after and never more than one window away _(0.04s)_
- ✅ bad neft configuration fails fast at startup _(0.00s)_
- ✅ rolls over the day boundary _(0.00s)_

## Slowest tests

- MoneyConcurrencyTest.manySendersToOneReceiverAllArrive: 6.78s
- NeftTransferTest.settlementLockTimeoutIsRecordedAndRetriedNotLost: 5.86s
- NeftTransferTest.lockTimeoutRollsBackCleanlyIsTransientAndRetryingTheSameKeyWorks: 5.41s
- AdminConsoleTest.stuckTransfersAreListedWithTheirReasonAndDisappearOnceResolved: 2.53s
- MoneyConcurrencyTest.circularTransfersDoNotDeadlock: 1.79s
