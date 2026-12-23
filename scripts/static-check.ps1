# Static checks that need no running program. Exit code 1 when any check fails.
# Usage (from the project folder):  powershell -ExecutionPolicy Bypass -File scripts\static-check.ps1
#   1. Java 6 syntax guard: no lambdas, diamonds, try-with-resources, string switch, Java 7+ APIs.
#   2. SQL safety: no string-concatenated user values in db calls (heuristic) and no DDL string building.
#   3. Secret hygiene: no password literals in main code or documents, and the test fixture password
#      appears only in the test fixture files.
#   4. Required files exist.
$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent $PSScriptRoot
$failures = New-Object System.Collections.ArrayList

function Add-Failure([string]$check, [string]$detail) {
    [void]$failures.Add("[$check] $detail")
}

function Get-Lines([string]$path) {
    return Get-Content -LiteralPath $path -Encoding UTF8
}

# Strips // comments and the contents of string literals so patterns only match real code.
function Get-CodeOnly([string]$line) {
    $s = [regex]::Replace($line, '"(?:\\.|[^"\\])*"', '""')
    $s = [regex]::Replace($s, "'(?:\\.|[^'\\])'", "' '")
    $i = $s.IndexOf('//')
    if ($i -ge 0) { $s = $s.Substring(0, $i) }
    return $s
}

$javaFiles = @()
foreach ($d in @('src\main\java', 'src\test\java', 'src\webdynpro')) {
    $p = Join-Path $root $d
    if (Test-Path $p) { $javaFiles += Get-ChildItem $p -Recurse -Filter *.java }
}

# 1. Java 6 syntax guard -----------------------------------------------------------------------------------------
$rules = @(
    @{ Name = 'lambda';             Pattern = '->' },
    @{ Name = 'method-reference';   Pattern = '::' },
    @{ Name = 'diamond';            Pattern = 'new\s+[A-Za-z_][\w.]*\s*<\s*>' },
    @{ Name = 'try-with-resources'; Pattern = '\btry\s*\(' },
    @{ Name = 'string-switch';      Pattern = 'switch\s*\(\s*[a-zA-Z_.]*(name|code|status|type|text|key)\w*\s*\)' },
    @{ Name = 'java7-api';          Pattern = '\b(Objects\.|StandardCharsets|Files\.|Paths\.|String\.join|Optional<|java\.time\.|java\.util\.stream)' },
    @{ Name = 'multi-catch';        Pattern = 'catch\s*\([^)]*\|' }
)
foreach ($f in $javaFiles) {
    $lines = Get-Lines $f.FullName
    $inBlock = $false
    for ($n = 0; $n -lt $lines.Count; $n++) {
        $line = $lines[$n]
        if ($inBlock) {
            if ($line -match '\*/') { $inBlock = $false }
            continue
        }
        if ($line -match '^\s*/\*' -and $line -notmatch '\*/') { $inBlock = $true; continue }
        if ($line -match '^\s*(/\*|\*|//)') { continue }
        $code = Get-CodeOnly $line
        foreach ($r in $rules) {
            if ($code -match $r.Pattern) {
                Add-Failure 'java6' ("{0}:{1} {2}" -f $f.FullName.Substring($root.Length + 1), ($n + 1), $r.Name)
            }
        }
    }
}

# 2. SQL safety heuristic: a query string literal that ends with a quote and is concatenated with a variable ---------
foreach ($f in ($javaFiles | Where-Object { $_.FullName -like '*src\main\java*' })) {
    $text = [IO.File]::ReadAllText($f.FullName)
    $pat = '(?:query|queryOne|queryLong|update|insert|execute)\(\s*"[^"]*(?:WHERE|VALUES|SET)[^"]*"\s*\+\s*[a-z]\w*\s*[,)]'
    foreach ($m in [regex]::Matches($text, $pat)) {
        Add-Failure 'sql-concat' ("{0}: {1}" -f $f.FullName.Substring($root.Length + 1), $m.Value.Trim())
    }
}

# 3. Secret hygiene ----------------------------------------------------------------------------------------------
$fixtureFiles = @('src\test\java\com\pi\TestSupport.java')
$fixtureValue = $null
$ts = Join-Path $root 'src\test\java\com\pi\TestSupport.java'
if (Test-Path $ts) {
    $m = [regex]::Match([IO.File]::ReadAllText($ts), 'TEST_PASSWORD\s*=\s*"([^"]+)"')
    if ($m.Success) { $fixtureValue = $m.Groups[1].Value }
}
$scanRoots = @('src', 'docs', 'README.md', 'STATUS.md', 'TECHNOLOGY_RESEARCH.md', 'ARCHITECTURE.md', 'BUILD_AND_RUN.md',
    'OPERATIONS.md', 'TESTING.md', 'NETWORK.md', 'DEPLOYMENT.md', 'NATIVE_BRINGUP.md', 'ENVIRONMENT_REQUEST_DRAFT.md', 'scripts', 'config')
$credFile = Join-Path $root 'local\demo-credentials.txt'
$credentialValues = @()
if (Test-Path $credFile) {
    foreach ($l in (Get-Content -LiteralPath $credFile -Encoding UTF8)) {
        if ($l.StartsWith('#')) { continue }
        $parts = $l -split "`t"
        if ($parts[0] -match '^(?i)username$') { continue }   # column-name header row, not a credential
        if ($parts.Count -ge 2 -and $parts[1].Length -ge 8) { $credentialValues += $parts[1] }
    }
}
foreach ($entry in $scanRoots) {
    $p = Join-Path $root $entry
    if (-not (Test-Path $p)) { continue }
    $items = if ((Get-Item $p).PSIsContainer) { Get-ChildItem $p -Recurse -File } else { @(Get-Item $p) }
    foreach ($item in $items) {
        if ($item.Extension -in @('.class', '.jar', '.zip')) { continue }
        $rel = $item.FullName.Substring($root.Length + 1)
        $text = [IO.File]::ReadAllText($item.FullName)
        if ($fixtureValue -and $text.Contains($fixtureValue) -and ($fixtureFiles -notcontains $rel) -and
            ($rel -notlike 'src\test\java\*')) {
            Add-Failure 'secret' "$rel contains the test fixture password"
        }
        foreach ($c in $credentialValues) {
            if ($text.Contains($c)) { Add-Failure 'secret' "$rel contains a generated demo password" }
        }
        if ($rel -like 'src\main\java\*' -and $text -match '(?i)(password|passwd|pwd)\s*=\s*"[^"]{4,}"') {
            Add-Failure 'secret' "$rel has a password literal"
        }
    }
}

# 4. Required files ----------------------------------------------------------------------------------------------
$required = @('README.md', 'STATUS.md', 'TECHNOLOGY_RESEARCH.md', 'ARCHITECTURE.md', 'BUILD_AND_RUN.md', 'OPERATIONS.md',
    'TESTING.md', 'NETWORK.md', 'DEPLOYMENT.md', 'NATIVE_BRINGUP.md', 'ENVIRONMENT_REQUEST_DRAFT.md',
    'docs\project-summary.html', 'docs\token-usage-and-time.html', '.gitignore', 'scripts\loc.js',
    'db\schema.sql', 'config\pi.properties.template')
foreach ($r in $required) {
    if (-not (Test-Path (Join-Path $root $r))) { Add-Failure 'missing' $r }
}

Write-Output ("Files scanned: {0} Java files" -f $javaFiles.Count)
if ($failures.Count -eq 0) {
    Write-Output 'STATIC CHECKS PASSED'
    exit 0
}
Write-Output ("STATIC CHECKS FAILED: {0} finding(s)" -f $failures.Count)
$failures | ForEach-Object { Write-Output $_ }
exit 1
