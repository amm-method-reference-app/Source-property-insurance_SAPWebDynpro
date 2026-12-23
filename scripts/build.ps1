# Compiles the application and tests with Java 6 source/target syntax, then runs the JUnit suite.
# Usage (from the project folder):  powershell -ExecutionPolicy Bypass -File scripts\build.ps1
# Requires: JDK 8 (set PI_JAVA_HOME or put java/javac on PATH) and the jars in PI_TOOLS
# (default: ..\_tools-sapwebdynpro): derby-10.8.3.0.jar, junit-4.12.jar, hamcrest-core-1.3.jar.
param(
    [switch]$SkipTests
)
$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent $PSScriptRoot
$tools = if ($env:PI_TOOLS) { $env:PI_TOOLS } else { Join-Path (Split-Path -Parent $root) '_tools-sapwebdynpro' }
$javaHome = $env:PI_JAVA_HOME
$javac = if ($javaHome) { Join-Path $javaHome 'bin\javac.exe' } else { 'javac' }
$java = if ($javaHome) { Join-Path $javaHome 'bin\java.exe' } else { 'java' }

$derby = Join-Path $tools 'derby-10.8.3.0.jar'
$junit = Join-Path $tools 'junit-4.12.jar'
$hamcrest = Join-Path $tools 'hamcrest-core-1.3.jar'
foreach ($j in @($derby, $junit, $hamcrest)) { if (-not (Test-Path $j)) { throw "Missing jar: $j" } }

$classes = Join-Path $root 'build\classes'
$testClasses = Join-Path $root 'build\test-classes'
foreach ($d in @($classes, $testClasses)) {
    if (Test-Path $d) { Remove-Item $d -Recurse -Force }
    New-Item -ItemType Directory -Force $d | Out-Null
}

$main = Get-ChildItem (Join-Path $root 'src\main\java') -Recurse -Filter *.java | ForEach-Object { $_.FullName }
& $javac -source 1.6 -target 1.6 -encoding UTF-8 -Xlint:-options -cp $derby -d $classes $main
if ($LASTEXITCODE -ne 0) { throw "Application compilation failed" }
Write-Output "Compiled $($main.Count) application source files."

$tests = Get-ChildItem (Join-Path $root 'src\test\java') -Recurse -Filter *.java | ForEach-Object { $_.FullName }
& $javac -source 1.6 -target 1.6 -encoding UTF-8 -Xlint:-options -cp "$classes;$derby;$junit;$hamcrest" -d $testClasses $tests
if ($LASTEXITCODE -ne 0) { throw "Test compilation failed" }
Write-Output "Compiled $($tests.Count) test source files."

if ($SkipTests) { exit 0 }

$testRoot = Join-Path $root 'src\test\java'
$testNames = Get-ChildItem $testRoot -Recurse -Filter *Test.java | ForEach-Object {
    # Derive the fully qualified class name from the path, so tests in subpackages resolve correctly.
    $rel = $_.FullName.Substring($testRoot.Length + 1)
    ($rel -replace '\.java$', '') -replace '[\\/]', '.'
}
$prop = "-Dpi.root=$root"
$cp = "$classes;$testClasses;$derby;$junit;$hamcrest"
& $java $prop -cp $cp org.junit.runner.JUnitCore @testNames
if ($LASTEXITCODE -ne 0) { throw "JUnit reported failures (exit $LASTEXITCODE)" }
