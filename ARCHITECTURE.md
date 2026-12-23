# Architecture

Labels: **Verified by execution** (V), **Statically checked** (S), **Not run** (N).

## Layers

```
Browser (not run)
   |  HTTP on NetWeaver AS Java (not run)
Web Dynpro views and components      src/webdynpro/components/*     S / N
   |  plain Java calls
com.pi.web.AppGateway                src/webdynpro/java/com/pi/web  compiled (V); WdAdapter, ViewSupport N
   |
Services (com.pi.services.*)         src/main/java                  V
   |  Ctx.require(token, Perm) on every protected call
Database wrapper, AuditService       com.pi.db, com.pi.audit        V
   |  JDBC
Apache Derby 10.8.3.0 embedded       data/pidb                      V
```

The command-line tool `com.pi.cli.Main` is a second client of the same services. It is what allowed the back end to be
run end to end on this host.

## Packages (application code, 32 files)

| Package | Content |
|---|---|
| `core` | `PiException` (codes VALIDATION, DENIED, AUTH, NOT_FOUND, CONFLICT, STATE, INTERNAL), `Money` (long cents), `Dates` (ISO `yyyy-MM-dd`), `Clock` (`Wall`, `Fixed`), `AppConfig`, `AppLog` |
| `db` | `Database` (connection, `inTransaction`, SQLState translation), `Row` |
| `security` | `PasswordHasher`, `Perm` (23 permission codes), `Principal`, `AuthService` |
| `audit` | `AuditService` (columns actor, action_code, outcome, correlation id) |
| `services` | `ConfigService`, `Ctx`, `Shared`, `Rating`, `CustomerService`, `PolicyService`, `UnderwritingService`, `ClaimService`, `BillingService`, `ReinsuranceService`, `DocumentService`, `WorkflowService`, `AdminService` |
| `reports` | `ReportService` (policies, claims, aging, commissions), `Csv` |
| `jobs` | `JobService`: EXPIRATION, RENEWAL, PAYMENT, FRAUD, RESERVE |
| `seed` | `DemoGuard`, `DemoSeeder` |
| `cli` | `Main`: init, seed, reset, jobs, report, info |

## Data model

30 tables in `db/schema.sql`: role_def, permission_def, role_permission, app_user, config_setting, customer, property,
rating_factor, policy, endorsement, underwriting_referral, moratorium, claim, claim_activity, claim_payment,
claim_recovery, invoice, payment_txn, payment_plan, commission, treaty, cession, document, correspondence_template,
correspondence, task, notification, audit_log, job_run, system_marker. Constraints (primary and foreign keys, checks,
unique indexes) enforce uniqueness and referential rules inside the database as well as in the services.

## Rules that matter

- **Money** is `long` cents. `Money.mulBp` rounds half up; the ceiling is 90,000,000,000,000 cents. No floating point.
- **Dates** are ISO text; every service takes the date from an injected `Clock`, so tests and jobs run on a fixed date.
- **Transactions**: `Database.inTransaction` commits or rolls back one unit. A nested call joins the outer unit, and a
  `RuntimeException` rolls back everything. Ledger and audit rows are written inside the same unit as the change.
- **Errors**: SQLState 23505 and 40001 become CONFLICT; 23503, 23513 and 23502 become VALIDATION. Users see
  `PiException` messages only; other exceptions are logged and replaced by a generic message.
- **Policy states** (QUOTED, REFERRED, DECLINED, ACTIVE, CANCELLED, EXPIRED, RENEWED) are checked by the service,
  not the screen, and the database has a CHECK constraint on the same list. Only a QUOTED policy can be bound, only
  an ACTIVE one can be endorsed, cancelled or renewed, and only a CANCELLED one can be reinstated, and only within
  a configured window. A refused change raises a STATE error.
- **Approval thresholds** (claim payments, refunds, referral limit) come from `config_setting` rows.

## Security

| Requirement | Implementation | Label |
|---|---|---|
| Password storage | PBKDF2WithHmacSHA1, 20,000 iterations, 256-bit key, 16-byte per-user salt; login verifies against the stored salt and hash | V (tests) |
| Authorization | `Ctx.require(token, Perm)` at the start of each service method; a denial writes a DENIED audit row | V (tests) |
| Sessions | Opaque token, expiry from `auth.session_timeout_minutes` (30), logout | V (tests) |
| Lockout | `auth.max_failed_logins` (5), `auth.lockout_minutes` (15) | V (tests) |
| Password change and reset | Forced change at first login; admin reset issues a temporary password once | V (tests) |
| Demo guard | `system_marker` row `DATABASE_ROLE = PI-LOCAL-SYNTHETIC-DEMO`; seed refuses a database that is not the demo one or already holds data; reset also needs the typed phrase `DELETE SYNTHETIC DEMO DATA` | V |
| Web layer | Makes no authorization decision; menu entries are hidden only for convenience | S |

Limits: application-level checks cannot stop someone who can write the Derby files directly. Derby is embedded and has
no network listener. This is a training system, not a production design.

## Web Dynpro layer (statically checked, not run)

- 13 components: Login, Shell, Customers, Policies, Underwriting, Claims, Billing, Reinsurance, Documents, Workflow,
  Reports, Administration, Operations. Each has a component controller, a view controller, a design note
  (`<Area>.component.txt`) and a layout note (`<Area>View.layout.txt`).
- `AppGateway` owns one `Ctx` and all services. It converts `PiException` into a user message and hides other failures.
- `WdAdapter` is the only class that touches the context API (`IWDContextNode`, `IWDContextElement`). `ViewSupport` holds
  the busy guard, the `SubmitEnabled` flag and message helpers.
- Every view action calls the gateway with the session token; the back end checks the permission.
- Six back-end methods used only by batch jobs have no gateway method (see STATUS.md).
- No real NWDS metadata (component, view, window, context XML) exists. The notes describe it in plain text.

## Deviations from the generator's default

The default is a desktop thick client. The requested technology is a browser-based UI framework, so the UI is a web
UI, as the technology requires. There is no separate application server process in this build; on the intended
platform that role is the NetWeaver AS Java engine, which was not available.
