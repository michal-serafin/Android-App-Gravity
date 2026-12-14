<#
  Gravity Launcher – one-step install from a Windows PC over USB debugging.
  Usage:  powershell -ExecutionPolicy Bypass -File tools\install.ps1 [-Apk path\to\app.apk] [-NoSetup] [-Gestures]
  Installs the APK and (unless -NoSetup) sets it as the default home (Android 10+).
  On Xiaomi/POCO/Redmi (or with -Gestures) it also turns on the optional Gravity gestures:
    • accessibility service – edge gestures (added next to services already on)
    • usage access          – recent apps list
    • WRITE_SECURE_SETTINGS – hide the forced 3-button bar
#>
param([string]$Apk, [switch]$NoSetup, [switch]$Gestures)
$ErrorActionPreference = 'Stop'
$pkg = 'pl.gravity.launcher'
$svc = "$pkg/$pkg.GestureService"

$adb = (Get-Command adb -ErrorAction SilentlyContinue).Source
if (-not $adb) { $c = "$env:LOCALAPPDATA\Android\Sdk\platform-tools\adb.exe"; if (Test-Path $c) { $adb = $c } }
if (-not $adb) { throw 'adb not found. Install "Android SDK Platform-Tools" and add it to PATH.' }

if (-not $Apk) {
    $root = Split-Path $PSScriptRoot -Parent
    # najnowszy zbudowany plik: GravityLauncher-<wersja>-release.apk, potem -debug.apk
    $Apk = @("$root\app\build\outputs\apk\release", "$root\app\build\outputs\apk\debug") |
        Where-Object { Test-Path $_ } |
        ForEach-Object { Get-ChildItem $_ -Filter *.apk | Sort-Object LastWriteTime -Descending | Select-Object -First 1 } |
        Select-Object -First 1 -ExpandProperty FullName
}
if (-not $Apk -or -not (Test-Path $Apk)) { throw 'APK not found. Pass -Apk <file> or build it first: gradlew assembleDebug' }

$devices = & $adb devices | Select-Object -Skip 1 | Where-Object { $_ -match '\tdevice$' }
if (-not $devices) { throw 'No phone connected. Enable USB debugging, connect the phone and accept the prompt on it.' }

Write-Host "Installing $Apk ..."
& $adb install -r $Apk
if ($LASTEXITCODE -ne 0) { throw 'Install failed.' }
if ($NoSetup) { Write-Host 'Done.'; return }

$sdk = [int](& $adb shell getprop ro.build.version.sdk)
$maker = "$(& $adb shell getprop ro.product.manufacturer) $(& $adb shell getprop ro.product.brand)".ToLower()
if ($Gestures -or $maker -match 'xiaomi|redmi|poco') {
    Write-Host 'Turning on Gravity gestures (this phone forces 3 buttons with other launchers)...'
    & $adb shell pm grant $pkg android.permission.WRITE_SECURE_SETTINGS
    & $adb shell appops set $pkg GET_USAGE_STATS allow
    $cur = (& $adb shell settings get secure enabled_accessibility_services).Trim()
    if ($cur -eq 'null' -or -not $cur) { $cur = '' }
    if ($cur -notmatch [regex]::Escape($svc)) {
        $new = if ($cur) { "$cur`:$svc" } else { $svc }
        & $adb shell settings put secure enabled_accessibility_services "$new"
        & $adb shell settings put secure accessibility_enabled 1
    }
}
if ($sdk -ge 29) { & $adb shell cmd role add-role-holder android.app.role.HOME $pkg 0 }
& $adb shell am start -a android.intent.action.MAIN -c android.intent.category.HOME | Out-Null
Write-Host 'Done. Gravity Launcher is installed and set up.'
Write-Host 'Xiaomi/POCO: also allow Autostart for Gravity in the app info screen, so gestures survive a reboot.'
