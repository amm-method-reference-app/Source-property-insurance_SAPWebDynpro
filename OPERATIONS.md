# Operations

Labels: **Verified by execution**, **Statically checked**, **Not run**.

## Batch jobs (Verified by execution through the command line)

| Job | What it does | Result on the final run (as-of 2026-12-22) |
|---|---|---|
| EXPIRATION | Expires ACTIVE policies past their expiry date | 16 processed |
| RENEWAL | Renews ACTIVE policies inside the renewal window (`renewal.window_days`, 30) | 10 processed |
| PAYMENT | Finds OPEN invoices past their due date, creates one BILLING task per invoice (not duplicated on a repeat run) and notifies the BILLING role | 80 processed |
| FRAUD | Screens claims against the frequency (`fraud.frequency_claims_per_year`) and early-loss (`fraud.early_loss_days`) rules | 39 processed |
| RESERVE | Creates a review task for each OPEN claim whose paid amount has reached 80 percent of its reserve | 0 processed |

All five finished SUCCEEDED with 0 failed items. Each run writes a `job_run` row (status RUNNING, SUCCEEDED or FAILED,
processed count, message, timestamps) and one log line. Work is done per item in its own transaction, so one bad item
does not roll back the others. The jobs run in the order of the `jobs.sequence` key. An unknown job name raises a
VALIDATION error; names after it are not run. A job that runs and fails is recorded FAILED and the sequence continues.

```powershell
powershell -ExecutionPolicy Bypass -File scripts\demo.ps1 jobs ALL -AsOf 2026-12-22
powershell -ExecutionPolicy Bypass -File scripts\demo.ps1 jobs FRAUD
```

Scheduling: there is no scheduler in this build. A repeating run would call the command above from Windows Task
Scheduler (or from an SAP background mechanism in the intended deployment). This was **not set up and not run**. The
job code states that each job is idempotent for the same date, but only the expiration job has a test for a repeat run;
the others are unproven. No overlapping-run lock exists, so run one sequence at a time. Note that the final run above
used the host date (2026-12-22), the same date as the seed.

## Logs

- Application log: `logs\pi-<n>.log`, rotating at 1 MB, 5 files, with ISO timestamps. It records job status, startup
  and failures. Passwords and tokens are never logged.
- Audit: `audit_log` table (actor, action_code, entity, outcome SUCCESS, DENIED or FAILURE, correlation id). After the
  final run it held 2,279 rows.
- Derby writes its own `derby.log` into the working directory; that file is git-ignored.

## Dashboard and status

`demo.ps1 info` prints version, Java version, OS, database folder, the demo marker role, active sessions and row counts.
Inside the application the same data comes from `AdminService.systemInfo` (permission SYSTEM_INFO).

## Reset and re-seed

`demo.ps1 reset` asks for the phrase `DELETE SYNTHETIC DEMO DATA`. It refuses unless the database carries the demo marker.
Verified: a wrong phrase was refused with nothing deleted. The phrase constant and the marker checks are unit-tested in
`GuardAndConfigTest`. The delete itself (file removal in `Main`) has **no test and was not run** in the final pass.

## Backup and restore (Not run)

Derby is a folder of files. A safe offline backup is: stop every process that has the database open, copy `data\pidb`
to a dated folder, and restore by copying it back. Do not copy while a program is running. No backup code or script
exists in this project, and no restore was tried.

## Accounts

Thirteen synthetic accounts (one administrator, two supervisors, two underwriters, three adjusters, two billing clerks,
one auditor, two agents) are created by the seed, each with a generated temporary password written to
`local\demo-credentials.txt`. Every account must change its password at first login. The passwords are not printed or
documented anywhere.

## Failure messages

Users see messages from `PiException` (validation, state, denied, conflict, not found). Anything else is logged with a
correlation id and replaced by a generic message.
