# OpsDeck — 1-Click Signed PUBLIC Release APK Builder & Installer (Windows PowerShell)
# Usage: .\build_release.ps1 [-SkipTests] [-Install]
param(
    [switch]$SkipTests,
    [switch]$Install
)

$ErrorActionPreference = "Stop"
Set-Location $PSScriptRoot

Write-Host "=== OpsDeck Signed Public Release Builder ===" -ForegroundColor Cyan

# 1. Ensure keystore.properties and release-keystore.jks exist
if (-not (Test-Path "keystore.properties")) {
    Write-Host "No keystore.properties found. Setting up a local release signing keystore..." -ForegroundColor Yellow
    $pw = Read-Host -Prompt "Enter a password for your new release keystore (min 6 chars)"
    if ($pw.Length -lt 6) {
        throw "Keystore password must be at least 6 characters."
    }
    if (-not (Test-Path "release-keystore.jks")) {
        & keytool -genkey -v `
            -keystore release-keystore.jks `
            -keyalg RSA -keysize 2048 -validity 10000 `
            -alias opsdeck `
            -storepass $pw -keypass $pw `
            -dname "CN=OpsDeck"
        if ($LASTEXITCODE -ne 0) { throw "keytool failed. Ensure JDK 17 is on PATH." }
    }
    @"
storeFile=release-keystore.jks
storePassword=$pw
keyAlias=opsdeck
keyPassword=$pw
"@ | Set-Content -Encoding UTF8 keystore.properties
    Write-Host "Created release-keystore.jks and keystore.properties (both ignored by Git)." -ForegroundColor Green
}

# 2. Run unit tests unless skipped
if (-not $SkipTests) {
    Write-Host "`n[1/2] Running unit tests..." -ForegroundColor Cyan
    & .\gradlew.bat :app:testPublicDebugUnitTest
    if ($LASTEXITCODE -ne 0) { throw "Unit tests failed." }
}

# 3. Build R8-minified signed Release APKs
Write-Host "`n[2/2] Building signed Release APKs..." -ForegroundColor Cyan
& .\gradlew.bat :app:assemblePublicRelease
if ($LASTEXITCODE -ne 0) { throw "Release build failed." }

$arm64Apk = "app\build\outputs\apk\public\release\app-public-arm64-v8a-release.apk"
$univApk  = "app\build\outputs\apk\public\release\app-public-universal-release.apk"

Write-Host "`n=== Release Build Succeeded ===" -ForegroundColor Green
foreach ($apk in @($arm64Apk, $univApk)) {
    if (Test-Path $apk) {
        $mb = [Math]::Round((Get-Item $apk).Length / 1MB, 2)
        Write-Host ("  {0} ({1} MB)" -f $apk, $mb) -ForegroundColor White
    }
}

# 4. Optional direct install via ADB
if ($Install -and (Test-Path $arm64Apk)) {
    Write-Host "`nInstalling $arm64Apk via adb..." -ForegroundColor Cyan
    & adb install -r $arm64Apk
    if ($LASTEXITCODE -ne 0) {
        Write-Host "Install failed (if a Debug build is installed, run 'adb uninstall com.opsdeck.app' first)." -ForegroundColor Yellow
    } else {
        Write-Host "Installed cleanly on device!" -ForegroundColor Green
    }
}
