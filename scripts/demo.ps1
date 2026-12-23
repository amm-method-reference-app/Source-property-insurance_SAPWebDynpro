# Runs the demo CLI: init, seed, jobs, report, info, reset.
# Usage (from the project folder):
#   powershell -ExecutionPolicy Bypass -File scripts\demo.ps1 init
#   powershell -ExecutionPolicy Bypass -File scripts\demo.ps1 seed -AsOf 2026-12-22
#   powershell -ExecutionPolicy Bypass -File scripts\demo.ps1 jobs ALL
#   powershell -ExecutionPolicy Bypass -File scripts\demo.ps1 report POLICIES -Out build\policies.csv
#   powershell -ExecutionPolicy Bypass -File scripts\demo.ps1 info
#   powershell -ExecutionPolicy Bypass -File scripts\demo.ps1 reset
# Passwords are read from local\demo-credentials.txt by the CLI and never printed here.
param(
    [Parameter(Mandatory = $true, Position = 0)][string]$Command,
    [Parameter(Position = 1)][string]$Target,
    [string]$AsOf,
    [string]$Out
)
$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent $PSScriptRoot
$tools = if ($env:PI_TOOLS) { $env:PI_TOOLS } else { Join-Path (Split-Path -Parent $root) '_tools-sapwebdynpro' }
$javaHome = $env:PI_JAVA_HOME
$java = if ($javaHome) { Join-Path $javaHome 'bin\java.exe' } else { 'java' }
$classes = Join-Path $root 'build\classes'
if (-not (Test-Path $classes)) { throw 'Compiled classes not found. Run scripts\build.ps1 first.' }

$cliArgs = @($Command)
if ($Target) { $cliArgs += $Target }
if ($AsOf) { $cliArgs += @('--as-of', $AsOf) }
if ($Out) { $cliArgs += @('--out', $Out) }

$prop = "-Dpi.root=$root"
$cp = "$classes;$(Join-Path $tools 'derby-10.8.3.0.jar')"
& $java $prop -cp $cp com.pi.cli.Main @cliArgs
exit $LASTEXITCODE
