param(
    [ValidateSet("release", "debug")]
    [string]$Mode = "release",
    [string]$Serial = ""
)

$ErrorActionPreference = "Stop"
$root = Split-Path -Parent $PSScriptRoot
$apk = if ($Mode -eq "debug") {
    Join-Path $root "app\build\outputs\apk\debug\AVBox_debug.apk"
} else {
    Join-Path $root "app\build\outputs\apk\release\AVBox_release.apk"
}

if (-not (Test-Path $apk)) {
    Write-Error "APK not found: $apk (build assembleDebug / assembleRelease first)"
    exit 1
}

$adb = (Get-Command adb -ErrorAction SilentlyContinue).Source
if (-not $adb) {
    Write-Error "adb not found in PATH (Android SDK platform-tools required)"
    exit 1
}

if (-not $Serial) {
    $devices = @(& $adb devices | Select-String "`tdevice$" | ForEach-Object { ($_ -split "`t")[0] })
    if ($devices.Count -eq 1) {
        $Serial = $devices[0]
    } elseif ($devices.Count -eq 0) {
        Write-Error "No adb device detected"
        exit 1
    } else {
        Write-Error "Multiple devices detected, specify -Serial"
        exit 1
    }
}

Write-Host "Installing $Mode APK: $apk"
& $adb -s $Serial install -r $apk
if ($LASTEXITCODE -ne 0) {
    Write-Host "Install failed: confirm the install prompt on the phone and retry."
    exit $LASTEXITCODE
}
