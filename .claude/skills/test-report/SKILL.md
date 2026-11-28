---
name: test-report
description: Run the bank-app backend test suite and produce a readable test-results report (docs/test-report.md) with per-suite totals, what each suite proves, every test in plain English, slowest tests and any failures. Use when the user asks to run the tests, show test results, build a test report, or prepare test evidence for a review/panel/demo.
---

# test-report

Runs the backend tests and turns the Maven surefire XML into `docs/test-report.md`.

## Steps

1. **Run the tests** from the repo root (skip only if the user says to reuse the last run):
   ```bash
   bash run-tests.sh -q
   ```
   It starts its own throw-away PostgreSQL, so no Docker or setup is needed. Takes about 2 minutes.
   Noisy ERROR/stack-trace lines in the output are expected: several tests inject failures and lock timeouts on purpose. Judge the run by the summary, not by the log noise.

2. **Build the report** (works on whatever is in `backend/target/surefire-reports`):
   ```bash
   node .claude/skills/test-report/report.mjs
   ```
   Exit code 0 = all green, 1 = failures, 2 = no reports found (tests have not run or crashed before reporting, e.g. Spring context failed to load. Look at the first `Caused by` in the surefire `.txt` files).

3. **Tell the user the result** in a few lines: total / passed / failed / skipped, and the report path.
   - On failure, name each failing test with its one-line message, and say whether it looks like a product bug or a test-isolation problem. Several suites share one database, so a test that leaves rows due or pending can break the next one. Do not "fix" by weakening assertions.
   - Do not paste the whole report back; point to the file.

## Notes
- Options: `--out`, `--reports`, `--src` (see top of `report.mjs`).
- The "What it proves" column comes from the first sentence of each test class's Javadoc. When adding a test class, give it a one-sentence Javadoc so the report stays meaningful.
- `docs/test-report.md` is generated: regenerate it, never hand-edit it.
- Frontend has no test suite yet, so this report covers the backend only. Say so if asked about coverage.
