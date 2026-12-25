param(
    [switch]$UseReleaseApk,
    [switch]$Universal,
    [switch]$RunInstrumentedTests,
    [switch]$ShowLogcat
)

$ErrorActionPreference = "Stop"
$RepoRoot = Split-Path -Parent $PSScriptRoot
$Adb = "D:\Android\Sdk\platform-tools\adb.exe"
$env:JAVA_HOME = "D:\Program Files\Android Studio\jbr"

if (-not (Test-Path $Adb)) {
    throw "adb.exe not found at $Adb"
}

Write-Host "=== Checking connected Android devices ==="
$devicesOutput = & $Adb devices
Write-Host $devicesOutput
$attached = $devicesOutput | Select-String -Pattern "\s+device$"
if (-not $attached) {
    Write-Host ""
    Write-Host "No Android device connected." -ForegroundColor Yellow
    Write-Host "Connect your phone via USB (with USB Debugging ON) or Wireless Debugging:"
    Write-Host "  1. Settings -> Developer Options -> USB Debugging"
    Write-Host "  2. Plug in USB cable and tap 'Allow USB debugging' on phone"
    Write-Host "  3. Re-run: .\scripts\test-on-phone.ps1 -UseReleaseApk -RunInstrumentedTests"
    exit 1
}

if ($UseReleaseApk) {
    $dlDir = Join-Path $RepoRoot "build\release-apks"
    New-Item -ItemType Directory -Force -Path $dlDir | Out-Null
    $pattern = if ($Universal) { "*-universal-llama.apk" } else { "*-arm64-llama.apk" }
    Write-Host "=== Downloading latest cloud llama.cpp APK ($pattern) from GitHub Releases ==="
    gh release download --repo renmar2418/ai-assistant-local --pattern $pattern --dir $dlDir --clobber
    $apk = Get-ChildItem $dlDir -Filter $pattern | Sort-Object LastWriteTime -Descending | Select-Object -First 1
    if (-not $apk) { throw "No release APK matching $pattern found in $dlDir" }
    $apkPath = $apk.FullName
} else {
    $apkPath = Join-Path $RepoRoot "app\build\outputs\apk\debug\app-debug.apk"
    if (-not (Test-Path $apkPath)) {
        Write-Host "Debug APK not found locally; building..."
        Push-Location $RepoRoot
        .\gradlew.bat assembleDebug
        Pop-Location
    }
}

Write-Host "=== Installing APK: $apkPath ==="
& $Adb install -r "$apkPath"
if ($LASTEXITCODE -ne 0) { throw "adb install failed" }

Write-Host "=== Launching AI Assistant Local ==="
& $Adb shell am start -n com.localagent.app/.ui.MainActivity | Out-Null

if ($RunInstrumentedTests) {
    Write-Host "=== Running Jetpack Compose instrumented UI tests on device ==="
    Push-Location $RepoRoot
    .\gradlew.bat connectedDebugAndroidTest --console=plain
    $testExit = $LASTEXITCODE
    Pop-Location
    if ($testExit -ne 0) { throw "connectedDebugAndroidTest failed ($testExit)" }
}

if ($ShowLogcat) {
    Write-Host "=== Streaming filtered logcat (Ctrl+C to stop) ==="
    & $Adb logcat -c
    & $Adb logcat -v time LocalAgentLlama:V AndroidRuntime:E *:S
}

Write-Host "Done! Use the 7-point phone checklist to finish verification."
