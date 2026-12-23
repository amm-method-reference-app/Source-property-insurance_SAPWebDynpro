# Build and run

## Prerequisites (this host, checked)

| Item | Value | Where |
|---|---|---|
| JDK | Temurin OpenJDK 1.8.0_514-b01 | `..\_tools-sapwebdynpro\jdk8\jdk8u514-b01` |
| Derby | 10.8.3.0 | `..\_tools-sapwebdynpro\derby-10.8.3.0.jar` |
| JUnit | 4.12 | `..\_tools-sapwebdynpro\junit-4.12.jar` |
| Hamcrest | 1.3 | `..\_tools-sapwebdynpro\hamcrest-core-1.3.jar` |
| Node | v24.18.0 (for `scripts/loc.js` only) | PATH |
| PowerShell | Windows PowerShell 5.1 | built in |

Downloads were checked before use. The JDK archive matched the SHA-256 published with the release; the three jars
matched their published SHA-1 values (the tool folder keeps the `.sha1` files).

| File | Algorithm | Value |
|---|---|---|
| `OpenJDK8U-jdk_x64_windows_hotspot_8u514b01.zip` | SHA-256 | `c26f8d03fdebd096851fd1affedf1bffea065073931caa898ea4af64d06e8a47` |
| `derby-10.8.3.0.jar` | SHA-1 | `4013f1afcd5175bf5107c68992679b62902c413c` |
| `junit-4.12.jar` | SHA-1 | `2973d150c0dc1fefe998f834810d68f278ea58ec` |
| `hamcrest-core-1.3.jar` | SHA-1 | `42a25dc3219429f0e5d060061f71acb49bf010a0` |

The downloaded files are untrusted data and sit in their own folder, outside the project, and the scripts live in the
project. The `*.jar`, `*.zip` and `*.class` patterns are git-ignored.

## Build and test

```powershell
$env:PI_JAVA_HOME = "C:\Users\ShubhamSaini\Downloads\_tools-sapwebdynpro\jdk8\jdk8u514-b01"
powershell -ExecutionPolicy Bypass -File scripts\build.ps1
```

`scripts\build.ps1` recreates `build\classes` and `build\test-classes`, compiles with `-source 1.6 -target 1.6`, then runs
every `*Test` class with JUnit. Add `-SkipTests` to compile only. Set `PI_TOOLS` if the tool folder is elsewhere.
Last result: 32 application files and 17 test files compiled, **OK (190 tests)**, 220.764 s (Verified by execution).

## Run the back end from the command line

```powershell
powershell -ExecutionPolicy Bypass -File scripts\demo.ps1 init
powershell -ExecutionPolicy Bypass -File scripts\demo.ps1 seed -AsOf 2026-12-22
powershell -ExecutionPolicy Bypass -File scripts\demo.ps1 jobs ALL -AsOf 2026-12-22
powershell -ExecutionPolicy Bypass -File scripts\demo.ps1 report POLICIES -Out build\policies-report.csv
powershell -ExecutionPolicy Bypass -File scripts\demo.ps1 info
```

- `init` refuses an existing database folder.
- `seed` writes generated demo credentials to `local\demo-credentials.txt` and prints counts only.
- `jobs NAME|ALL` signs in as the seeded administrator using that file. The password is never printed.
- `reset` asks for the phrase `DELETE SYNTHETIC DEMO DATA` on standard input and checks the demo marker.
- Exit codes: 0 success, 1 failure, 2 usage. `-Dpi.root` sets the project root.

## Checks that need no running program

```powershell
node scripts\loc.js
powershell -ExecutionPolicy Bypass -File scripts\static-check.ps1
```

## Web Dynpro layer

Not built here. See [NATIVE_BRINGUP.md](NATIVE_BRINGUP.md).

## Configuration

`config\pi.properties.template` lists the deployment keys (`db.directory`, `db.schema_file`, `log.directory`,
`seed.credentials_file`, `jobs.sequence`). Copy it to `config\pi.properties` to override (that file is git-ignored).
Business limits (lockout, session timeout, search rows, thresholds, renewal window) are rows in `config_setting`. No
database credentials exist, because embedded Derby has no network login.
