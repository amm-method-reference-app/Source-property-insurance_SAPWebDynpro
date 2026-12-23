# Property Insurance Management - SAP Web Dynpro (UI-M049)

Synthetic property-insurance sample application for screenshot-matrix row UI-M049: UI / Front end, enterprise UI stack,
technology SAP Web Dynpro, era 2005-2015. No commit was made (this folder is not a git repository). The migration
target column (React/Angular, SAP Fiori, Salesforce LWC) was deliberately not built.

## What is and is not run

| Part | Result | Label |
|---|---|---|
| Back end (32 Java files under `src/main/java`): services, security, audit, reports, jobs, seeding, CLI | Compiled with `-source 1.6 -target 1.6` on Temurin JDK 1.8.0_514, against Apache Derby 10.8.3.0 | Verified by execution |
| Embedded Derby database, schema (30 tables), seed, five batch jobs, CSV report, restart persistence | Run through the command line on a fresh database | Verified by execution |
| JUnit suite (17 test classes) | OK (190 tests), 220.764 s | Verified by execution |
| Web Dynpro UI layer (`src/webdynpro`, 31 Java files plus 27 design notes) | Syntax parsed with the javac parser, 0 syntax errors. Three gateway classes that use no SAP API compiled. The two adapter classes and all 26 view and component classes were not compiled, because they need the SAP Web Dynpro runtime | Statically checked, Not run |
| SAP NetWeaver AS Java, Web Dynpro runtime, NWDS, browser UI | Not installed on this host. Nothing was deployed or opened in a browser | Not run |

This host has no SAP NetWeaver, no ABAP, no NWDS/Eclipse and no SAP JDK. The Web Dynpro layer is therefore
**source-complete and not run**. The technology and era were not substituted. Java 8 was used only because it is what
could be installed and checked here; it is not a NetWeaver-era JDK. Expect compile errors and API name differences on
the first import into NWDS (36 places are marked `UNVERIFIED WD4J API`).

## Size (from `node scripts/loc.js`, the figures every document quotes)

| Group | Files | Physical lines | Code lines (nonblank, not comment-only) |
|---|---|---|---|
| Application (`src/main/java`) | 32 | 5,830 | 4,995 |
| Tests (`src/test/java`) | 17 | 3,947 | 3,527 |
| **Application + tests** | 49 | 9,777 | **8,522** |
| Web Dynpro Java (`src/webdynpro`, reported separately) | 31 | 3,276 | 2,351 |
| Web Dynpro design notes (`.txt`, reported separately) | 27 | 797 | 666 |
| SQL schema | 1 | 515 | 442 |
| Scripts | 4 | 358 | 305 |
| Configuration | 1 | 10 | 5 |

The target range was 8,500-11,500 application and test lines. 8,522 is inside it but only 22 lines above the minimum.
The last five test classes were added late to cover helpers and wrappers that had no tests; they contain real
assertions, but the margin is thin and any edit changes the figure.

## Seed data (verified by execution, as-of 2026-12-22)

Targets were at least 100 customers, 150 policies, 500 related operational records and 10 users. Seed result: 13 users,
120 customers, 170 properties, 170 policies, 1,585 operational records (14 related business tables, audit log excluded).
After the five batch jobs ran the database held 180 policies. Every record is synthetic.

## Where to look

| Document | Content |
|---|---|
| [STATUS.md](STATUS.md) | Every check with its label and result |
| [TECHNOLOGY_RESEARCH.md](TECHNOLOGY_RESEARCH.md) | Research, sources, gaps, the web-search failure |
| [ARCHITECTURE.md](ARCHITECTURE.md) | Layers, data model, security, transactions |
| [BUILD_AND_RUN.md](BUILD_AND_RUN.md) | Commands on this host and the NWDS path |
| [OPERATIONS.md](OPERATIONS.md) | Jobs, logs, backup, reset |
| [TESTING.md](TESTING.md) | Test inventory, what is not tested |
| [NETWORK.md](NETWORK.md) | Ports and exposure |
| [DEPLOYMENT.md](DEPLOYMENT.md) | Intended NetWeaver deployment (not performed) |
| [NATIVE_BRINGUP.md](NATIVE_BRINGUP.md) | Steps to bring the UI up on a real NetWeaver |
| [ENVIRONMENT_REQUEST_DRAFT.md](ENVIRONMENT_REQUEST_DRAFT.md) | Draft request for an SAP environment (placeholders, not submitted) |
| [docs/project-summary.html](docs/project-summary.html) | One-page summary |
| [docs/token-usage-and-time.html](docs/token-usage-and-time.html) | Time and token report |

## Quick start (PowerShell 5.1)

```powershell
$env:PI_JAVA_HOME = "C:\Users\<you>\Downloads\_tools-sapwebdynpro\jdk8\jdk8u514-b01"
powershell -ExecutionPolicy Bypass -File scripts\build.ps1
powershell -ExecutionPolicy Bypass -File scripts\demo.ps1 init
powershell -ExecutionPolicy Bypass -File scripts\demo.ps1 seed -AsOf 2026-12-22
```

## Tool folder outside the project

`C:\Users\ShubhamSaini\Downloads\_tools-sapwebdynpro` holds the downloaded JDK, Derby, JUnit and Hamcrest. The JDK
archive SHA-256 matched the value published with the release; the three jars matched their published SHA-1 values. The
hashes are listed in [BUILD_AND_RUN.md](BUILD_AND_RUN.md). Nothing in the project folder was overwritten.

## Disclosures

- The web-search tool returned HTTP 400 once; research continued with direct page fetches. Several SAP help pages and
  wiki pages could not be read. See [TECHNOLOGY_RESEARCH.md](TECHNOLOGY_RESEARCH.md).
- No concurrent-access test exists. Optimistic conflicts are covered only through SQL-state translation.
- Application-level checks cannot stop someone with direct write access to the Derby files.
- Generated demo passwords are in `local/demo-credentials.txt` (git-ignored) and are never printed or documented.
