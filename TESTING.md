# Testing

Result of the final clean run: **OK (190 tests)**, 220.764 s, JUnit 4.12 on Temurin 1.8.0_514, compiled at Java 6
language level (Verified by execution). The tests run against real embedded Derby databases created per class in
scratch folders under `build\testdb` (git-ignored, deleted after the final run); no mocks stand in for the database.

## Inventory (count of `@Test` methods)

| Class | Tests | Covers |
|---|---|---|
| `SchemaSmokeTest` | 3 | Schema loads, constraints, marker |
| `CustomerServiceTest` | 10 | Search bounds, create, duplicate check, properties, permission denial |
| `PolicyServiceTest` | 20 | Quote, rating, referral, bind, endorse, cancel, reinstate, renew, state errors |
| `UnderwritingServiceTest` | 8 | Referral decisions, moratoria, risk evaluation, worksheet |
| `ClaimServiceTest` | 11 | Filing, assignment, reserves, payments and approval, settle, close, recovery |
| `BillingServiceTest` | 11 | Receipts, refunds, plans, balances, commissions |
| `ReinsuranceServiceTest` | 4 | Treaties, cessions, utilisation |
| `DocumentServiceTest` | 8 | Upload limits, content types, correspondence |
| `WorkflowServiceTest` | 7 | Tasks, notifications |
| `AdminServiceTest` | 9 | Users, settings, rating factors, audit search, system info |
| `ReportServiceTest` | 9 | Filters, aging, commissions, CSV |
| `CoreHelpersTest` | 23 | Money, Dates, Clock, PiException |
| `CsvAndHashTest` | 16 | CSV escaping and the password hasher |
| `DatabaseWrapperTest` | 12 | Rollback, nested transactions, nulls, SQLState translation, row accessors |
| `AuthAndJobsTest` | 23 | Login, lockout, expiry, change and reset, all five jobs |
| `GuardAndConfigTest` | 16 | Demo marker checks, empty-database check, seeder refusal, schema init refusal, configuration paths and defaults |
| **Total** | **190** | |

(`TestSupport` is a shared fixture, not a test class.)

## What the tests establish

- Business rules and permission denials at the service boundary, with the audit row written.
- Atomicity: a failure inside a unit rolls back the data and the ledger and audit rows written with it.
- Money arithmetic in cents, including rounding and the ceiling.
- Jobs: results, repeat runs and unknown names.

## What they do not establish

- **Concurrent access.** No test starts two threads. Version conflicts are exercised only through SQLState translation.
- **Any Web Dynpro behaviour.** Nothing in `src/webdynpro` is run by the suite.
- **Browser, accessibility, keyboard use, layout at 1024 x 768.** Not run.
- **Load and performance.** Not run.
- **The reset deletion itself** (`Main` removing the database folder and credentials file). No test, not run.
- **Repeat-run idempotency of RENEWAL, PAYMENT, FRAUD and RESERVE.** Only EXPIRATION has such a test.
- **Backup and restore, and scheduled jobs.** Not run.

## Static checks (Statically checked)

`scripts\static-check.ps1` checks: no Java 7+ syntax (lambdas, diamonds, try-with-resources, multi-catch, string switch)
or Java 7+ APIs in 80 Java files; no concatenated SQL values (a heuristic, not a proof); no generated password or
the test fixture password in docs, code or scripts; and that every required file exists. Separately, the javac parser
found 0 syntax errors in the 31 Web Dynpro files, and the three gateway classes without SAP imports compiled.
Compiling `WdAdapter` and `ViewSupport` failed with 52 errors, all unresolved `com.sap.tc.webdynpro` symbols.

## Commands

```powershell
$env:PI_JAVA_HOME = "C:\Users\ShubhamSaini\Downloads\_tools-sapwebdynpro\jdk8\jdk8u514-b01"
powershell -ExecutionPolicy Bypass -File scripts\build.ps1
powershell -ExecutionPolicy Bypass -File scripts\static-check.ps1
node scripts\loc.js
```
