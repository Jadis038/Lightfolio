# Run unit tests from an ASCII mirror of the project.
#
# Why: AGP 8.13.2 / Windows cannot load test classes when the project path
# contains non-ASCII characters (ClassNotFoundException at test init).
# The project lives in the workspace (which has a non-ASCII name), so for
# unit tests we mirror the sources to an ASCII path and run them there.
#
# Usage: powershell -File tools\test-ascii.ps1 [-Mirror D:\yingce-test]

param(
    [string]$Mirror = 'D:\yingce-test'
)

$ErrorActionPreference = 'Continue'

# Resolve project root from this script location (avoid hard-coded non-ASCII paths).
$projDir = Split-Path -Parent (Split-Path -Parent $MyInvocation.MyCommand.Definition)
Write-Output ("project : " + $projDir)
Write-Output ("mirror  : " + $Mirror)

if ($projDir -notmatch '^[A-Za-z]:\\') { throw "unexpected project path" }

# 1) Mirror sources (exclude build outputs and local caches).
robocopy $projDir $Mirror /E /NFL /NDL /NJH /NJS /NP `
    /XD (Join-Path $projDir 'build') (Join-Path $projDir '.gradle') (Join-Path $projDir '.kotlin') (Join-Path $projDir '.cxx') `
    (Join-Path $projDir 'app\build') (Join-Path $projDir 'app\.cxx') | Out-Null

# 2) Run unit tests in the ASCII mirror.
$env:JAVA_HOME = 'C:\dev\jdk21\jdk-21.0.2'
$env:ANDROID_HOME = 'C:\dev\android-sdk'
$env:ANDROID_SDK_ROOT = 'C:\dev\android-sdk'
$env:PATH = "C:\dev\jdk21\jdk-21.0.2\bin;C:\dev\android-sdk\platform-tools;" + $env:PATH

$gradle = 'C:\dev\gradle\gradle-8.14.3\bin\gradle.bat'
& cmd /c "`"$gradle`" -p `"$Mirror`" testDebugUnitTest --console=plain --no-daemon 2>&1" |
    Select-String -Pattern 'BUILD SUCCESSFUL|BUILD FAILED|FAILED|initializationError' |
    ForEach-Object { $_.Line.Trim() }

# 3) Summarise results.
$results = Join-Path $Mirror 'app\build\test-results\testDebugUnitTest'
$total = 0
$fail = 0
if (Test-Path $results) {
    foreach ($f in Get-ChildItem $results -Filter '*.xml') {
        [xml]$d = Get-Content $f.FullName
        $total += [int]$d.testsuite.tests
        $fail += [int]$d.testsuite.failures + [int]$d.testsuite.errors
    }
}
Write-Output ("tests=" + $total + " failures=" + $fail)
