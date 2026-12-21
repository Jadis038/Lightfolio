# YingCe Gallery M1 - build + verify
# Usage: pwsh -File build.ps1 [-SkipTests]
# NOTE: keep this file ASCII-only. Windows PowerShell 5.1 reads BOM-less
# .ps1 as ANSI, so non-ASCII text here breaks parsing.
param(
    [switch]$SkipTests
)

$ErrorActionPreference = 'Stop'

# Resolve the project root from this script's own location, so the project can
# live wherever the user keeps it (including the workspace path).
# Note: APK builds work on non-ASCII paths, but *unit tests* need an ASCII path
# (AGP test class loading). Use tools\test-ascii.ps1 for unit tests.
$here = Split-Path -Parent $MyInvocation.MyCommand.Definition
if (-not (Test-Path (Join-Path $here 'settings.gradle.kts'))) {
    throw "build.ps1 must sit in the project root (no settings.gradle.kts in $here)"
}
Write-Host "project: $here"

$env:JAVA_HOME        = 'C:\dev\jdk21\jdk-21.0.2'
$env:ANDROID_HOME     = 'C:\dev\android-sdk'
$env:ANDROID_SDK_ROOT = 'C:\dev\android-sdk'
$env:PATH = "$env:JAVA_HOME\bin;$env:ANDROID_HOME\platform-tools;$env:ANDROID_HOME\build-tools\36.0.0;$env:PATH"

$gradle = 'C:\dev\gradle\gradle-8.14.3\bin\gradle.bat'
$bt     = "$env:ANDROID_HOME\build-tools\36.0.0"
$apk    = Join-Path $here 'app\build\outputs\apk\release\app-release.apk'

Write-Host '==> assembleRelease' -ForegroundColor Cyan
& $gradle -p $here assembleRelease --console=plain
if ($LASTEXITCODE -ne 0) { throw "assembleRelease failed ($LASTEXITCODE)" }

if (-not $SkipTests) {
    Write-Host '==> unit tests (via ASCII mirror)' -ForegroundColor Cyan
    # Unit tests cannot load classes from a non-ASCII project path, so run them
    # from an ASCII mirror of the sources.
    & powershell -NoProfile -ExecutionPolicy Bypass -File (Join-Path $here 'tools\test-ascii.ps1')
    if ($LASTEXITCODE -ne 0) { throw "unit tests failed ($LASTEXITCODE)" }
}

Write-Host '==> verify APK' -ForegroundColor Cyan
& "$bt\aapt2.exe" dump badging $apk | Select-String 'package:|sdkVersion|targetSdkVersion|native-code' | ForEach-Object { $_.Line }

Write-Host '--- permissions (expect NO INTERNET) ---'
& "$bt\aapt2.exe" dump permissions $apk

Write-Host '--- signature ---'
& "$bt\apksigner.bat" verify --print-certs $apk | Select-Object -First 3

Write-Host '--- 16KB page alignment ---'
& "$bt\zipalign.exe" -c -P 16 4 $apk
if ($LASTEXITCODE -ne 0) { throw 'zipalign 16K check failed' }

Write-Host '--- native libs ---'
Add-Type -AssemblyName System.IO.Compression.FileSystem
$zip = [System.IO.Compression.ZipFile]::OpenRead($apk)
$zip.Entries | Where-Object { $_.FullName -like 'lib/*' } | ForEach-Object { "  " + $_.FullName }
$zip.Dispose()

$size = [math]::Round((Get-Item $apk).Length / 1MB, 2)
Write-Host ("APK: " + $apk + " (" + $size + " MB)") -ForegroundColor Green
Get-FileHash $apk -Algorithm SHA256 | ForEach-Object { Write-Host ("SHA256: " + $_.Hash) }
