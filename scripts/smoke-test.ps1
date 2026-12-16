# OpsDeck smoke test: fresh install -> launch -> no crash.
# Usage: .\scripts\smoke-test.ps1 [-Flavor public|private] [-BuildType debug|release] [-Apk <path>]
# Needs adb (Android SDK platform-tools) and one connected device or running emulator.
param(
    [ValidateSet("public", "private")] [string]$Flavor = "public",
    [ValidateSet("debug", "release")] [string]$BuildType = "debug",
    [string]$Apk = ""
)
# "Continue": Windows PowerShell 5.1 turns adb's harmless stderr output into terminating errors under "Stop"
$ErrorActionPreference = "Continue"
Set-Location (Split-Path $PSScriptRoot -Parent)

$adb = Join-Path $env:LOCALAPPDATA "Android\Sdk\platform-tools\adb.exe"
if (-not (Test-Path $adb)) { $adb = "adb" }
$pkg = if ($Flavor -eq "private") { "com.opsdeck.app.private" } else { "com.opsdeck.app" }
if (-not $Apk) {
    $suffix = if ($BuildType -eq "release" -and $Flavor -eq "public") { "release*.apk" } else { "$BuildType.apk" }
    $Apk = Get-ChildItem "app\build\outputs\apk\$Flavor\$BuildType" -Filter "app-$Flavor-universal-$suffix" | Select-Object -First 1 -ExpandProperty FullName
}
if (-not $Apk -or -not (Test-Path $Apk)) { throw "APK not found. Build it first: .\gradlew.bat :app:assemble$((Get-Culture).TextInfo.ToTitleCase($Flavor))$((Get-Culture).TextInfo.ToTitleCase($BuildType))" }

$results = [ordered]@{}
function Step($name, [scriptblock]$check) {
    try { $ok = & $check } catch { $ok = $false }
    $results[$name] = if ($ok) { "PASS" } else { "FAIL" }
    Write-Host ("{0,-5} {1}" -f $results[$name], $name) -ForegroundColor $(if ($ok) { "Green" } else { "Red" })
}

Step "device connected" { (& $adb devices) -match "\tdevice$" }
& $adb uninstall $pkg 2>$null | Out-Null
Step "fresh install of $(Split-Path $Apk -Leaf)" { (& $adb install -r $Apk) -match "Success" }
& $adb logcat -c
function Start-App { & $adb shell monkey -p $pkg -c android.intent.category.LAUNCHER 1 2>$null | Out-Null }
Start-App
# First launch right after a large install can be slow: poll up to 45 s, relaunch once
$alive = $false
for ($i = 0; $i -lt 45 -and -not $alive; $i++) {
    Start-Sleep -Seconds 1
    $alive = [bool](& $adb shell pidof $pkg 2>$null)
    if ($i -eq 20 -and -not $alive) { Start-App }
}
Start-Sleep -Seconds 8
Step "app process running" { [bool](& $adb shell pidof $pkg 2>$null) }
Step "no FATAL EXCEPTION in logcat" { -not ((& $adb logcat -d) -match "FATAL EXCEPTION.*|Process: $pkg") }
$debuggable = $BuildType -eq "debug"
if ($debuggable -and $Flavor -eq "private") {
    Step "first-launch seed imported" { (& $adb shell run-as $pkg cat shared_prefs/opsdeck_keystore_sec.xml) -match 'name="config_seed_applied"' }
    Step "fleet catalog stored" { (& $adb shell run-as $pkg cat shared_prefs/opsdeck_keystore_sec.xml) -match 'name="catalog_fleet_json"' }
}
if ($debuggable) {
    Step "no seed/import errors in app log" { -not ((& $adb shell run-as $pkg cat files/logs/app_error_log.txt 2>$null) -match "BuiltInSeed|ConfigImport") }
}
$shot = Join-Path $env:TEMP "opsdeck-smoke-$Flavor-$BuildType.png"
& $adb shell screencap -p /sdcard/opsdeck-smoke.png | Out-Null
& $adb pull /sdcard/opsdeck-smoke.png $shot 2>$null | Out-Null
& $adb shell rm /sdcard/opsdeck-smoke.png | Out-Null
Write-Host "Screenshot: $shot"
$failed = @($results.Values | Where-Object { $_ -eq "FAIL" }).Count
Write-Host ("`n{0} checks, {1} failed" -f $results.Count, $failed) -ForegroundColor $(if ($failed -eq 0) { "Green" } else { "Red" })
exit $failed
