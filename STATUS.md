# Status

Date of the final run: 2026-12-22 (host clock). Host: Windows 11 Enterprise, Windows PowerShell 5.1, Node v24.18.0,
Temurin OpenJDK 1.8.0_514-b01. No commit was made.

Labels: **Verified by execution**, **Statically checked**, **Not run**.

## Checks

| # | Check | Result | Label |
|---|---|---|---|
| 1 | Compile 32 application files, `-source 1.6 -target 1.6`, Derby 10.8.3.0 | Exit 0 | Verified by execution |
| 2 | Compile 17 test files | Exit 0 (one deprecation note in `CoreHelpersTest`, harmless) | Verified by execution |
| 3 | JUnit, all 17 classes, clean rebuild | OK (190 tests), 220.764 s | Verified by execution |
| 4 | CLI `init` on a new folder | Schema created, marker `PI-LOCAL-SYNTHETIC-DEMO` read back | Verified by execution |
| 5 | CLI `seed --as-of 2026-12-22` | Exit 0, 13 accounts, 3 expected rejections shown, 0 skipped steps | Verified by execution |
| 6 | CLI `jobs ALL` in a separate JVM | EXPIRATION 16, RENEWAL 10, PAYMENT 80, FRAUD 39, RESERVE 0 processed; 0 failed items | Verified by execution |
| 7 | CLI `report POLICIES` | 180 data rows written, header and escaping checked | Verified by execution |
| 8 | CLI `info` after restart | Counts persisted across JVMs (policies 180, claims 66, job runs 5) | Verified by execution |
| 9 | Second `seed` on a populated database | Refused (CONFLICT), exit 1 | Verified by execution |
| 10 | `reset` with a wrong phrase | Refused (VALIDATION), exit 1, data still present | Verified by execution |
| 11 | `reset` with the correct phrase | Not run in the final pass (the data is kept for inspection) | Not run |
| 12 | Static check script `scripts/static-check.ps1` (Java 6 syntax guard, SQL concatenation heuristic, secret scan, required files) | See the last section of this file | Statically checked |
| 13 | Web Dynpro Java: javac parser, `-source 1.6`, 31 files | 0 syntax errors | Statically checked |
| 14 | Web Dynpro `AppGateway`, `SessionAware`, `SessionListener` compiled against the back end | Exit 0 | Verified by execution |
| 15 | Web Dynpro `ViewSupport`, `WdAdapter` | Compile stops on 52 unresolved `com.sap.tc.webdynpro` symbols, no other kind of error | Not run |
| 16 | The 26 view and component classes | Parsed only; they use generated `IPrivate*` types that exist only inside NWDS | Not run |
| 17 | NetWeaver deployment, browser UI, screenshots | No SAP runtime on this host | Not run |
| 18 | Concurrent users and load | No test exists | Not run |

## Size

`node scripts/loc.js` after the last edit: application 4,995 and tests 3,527 code lines, **8,522** together (target
8,500-11,500, margin 22 lines). Web Dynpro Java 2,351 code lines, design notes 666, SQL 442, scripts 305, config 5.

## Seed targets versus measured

| Item | Target | Measured at seed | Measured after jobs |
|---|---|---|---|
| Users | at least 10 | 13 | 13 |
| Customers | at least 100 | 120 | 120 |
| Policies | at least 150 | 170 | 180 |
| Related operational records | at least 500 | 1,585 | not recounted |
| Audit log rows (separate) | none | 2,157 | 2,279 |

## Known gaps

- The Web Dynpro layer has never been compiled against SAP libraries. API names are marked for confirmation.
- No real NWDS component metadata (component, view, window, context XML). The `.component.txt` and `.layout.txt`
  files describe the design in plain text. An earlier version of these notes used the `.xml` extension although they
  were not XML; they were renamed.
- Six back-end methods have no gateway method because only batch jobs call them: `PolicyService.expireOverdue`,
  `PolicyService.renewPolicy`, `ClaimService.screenForFraud`, `ClaimService.reviewReserves`,
  `BillingService.paymentReminders`, `AuthService.adminResetPassword`. The Operations screen reaches them through
  `JobService`.
- Several research gaps are listed in [TECHNOLOGY_RESEARCH.md](TECHNOLOGY_RESEARCH.md).
- Java 8 is not the JDK of the SAP era; the source stays at Java 6 syntax and was compiled with the Java 6 language
  level, but the JVM that ran it is 8.

## Static check result

`scripts\static-check.ps1`, run after all documents were written: 80 Java files scanned, **STATIC CHECKS PASSED**
(exit 0). A separate scan found no generated demo password in any document, source or script file. The first run of
this script, before the documents existed, failed on the 13 missing files and on a false positive (the credential
file's column-header row was treated as a password); the script was fixed to skip that row, and the documents were then
written. Limits: the SQL check is a pattern heuristic, and the secret scan only knows the passwords in the current
`local\demo-credentials.txt`.
