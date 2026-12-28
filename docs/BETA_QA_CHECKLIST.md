# AI Assistant Local — Real-Device Beta QA Checklist (`v1.4.10-beta.1` / `v1.4.10`)

> **Release status:** Pre-release beta validation only. Do **not** promote to Stable until every on-device check below passes with captured ADB / Logcat evidence.
> **Preserved releases:** `v1.4.9` remains `Latest` (Stable); `v1.4.10-beta.1` remains `Pre-release` untouched.

---

## 1. Pre-Device Artifact Verification (Host / Windows PowerShell)

Run these commands from the repository root (`d:\My Interest\AI Assistant Local`) to download `v1.4.10-beta.1` without modifying the GitHub release, verify its SHA-256, production signing certificate, `versionCode`/`versionName`, and full `llama.cpp` native binaries:

```powershell
$env:JAVA_HOME = 'D:\Program Files\Android Studio\jbr'
$env:PATH      = "$env:JAVA_HOME\bin;$env:PATH"
$Adb           = 'D:\Android\Sdk\platform-tools\adb.exe'
$Aapt2         = 'D:\Android\Sdk\build-tools\36.0.0\aapt2.exe'
$ApkSigner     = 'D:\Android\Sdk\build-tools\36.0.0\apksigner.bat'
$Pkg           = 'com.localagent.app'
$BetaTag       = 'v1.4.10-beta.1'
$QaDir         = '.\build\beta-qa'

New-Item -ItemType Directory -Force -Path $QaDir | Out-Null

# 1) Download published beta APK + checksum (read-only; preserves GitHub release)
gh release download $BetaTag --repo renmar2418/ai-assistant-local -p '*-arm64-llama.apk*' -D $QaDir --clobber
$ApkPath = (Get-ChildItem $QaDir -Filter '*-arm64-llama.apk' | Select-Object -First 1).FullName

# 2) Verify SHA-256 matches published .sha256 file
$Expected = (Get-Content "$ApkPath.sha256").Split()[0].Trim().ToLower()
$Actual   = (Get-FileHash -Algorithm SHA256 $ApkPath).Hash.ToLower()
Write-Host "SHA-256 Match: $($Expected -eq $Actual) ($Actual)"

# 3) Verify versionCode / versionName / ABI
& $Aapt2 dump badging $ApkPath | Select-String -Pattern '^package:|^targetSdkVersion:|^native-code:'

# 4) Verify production signing certificate (must NOT be CN=Android Debug)
# Expected DN: CN=AI Assistant Local, O=renmar2418, C=US
# Expected Cert SHA-256: eb03dacab7f15a2527caf73fbe8de9ebb00745d434985e5a976b7d1f3c60e21a
& $ApkSigner verify --verbose --print-certs $ApkPath

# 5) Verify full llama.cpp native library (must be > 5 MB, NOT ~31 KB stub)
Add-Type -AssemblyName System.IO.Compression.FileSystem
$zip = [System.IO.Compression.ZipFile]::OpenRead($ApkPath)
$zip.Entries | Where-Object { $_.FullName -like 'lib/*.so' } | ForEach-Object {
    "{0}: {1:N0} bytes" -f $_.FullName, $_.Length
}
$zip.Dispose()
```

---

## 2. Device Connection, Clean Install & Package/Certificate Capture

```powershell
# Confirm device is connected and authorized
& $Adb devices -l

# Optional: capture timestamped log directory for this QA run
$RunDir = Join-Path $QaDir ("run-" + (Get-Date -Format 'yyyyMMdd-HHmmss'))
New-Item -ItemType Directory -Force -Path $RunDir | Out-Null

# Install beta APK (use -r to test upgrade over v1.4.9, or uninstall first for clean install)
& $Adb install -r "$ApkPath"

# Capture installed package version (versionCode, versionName, signing details)
& $Adb shell dumpsys package $Pkg |
    Select-String -Pattern 'versionCode=|versionName=|firstInstallTime=|lastUpdateTime=|SigningInfo|signatures:' |
    Tee-Object -FilePath (Join-Path $RunDir 'installed_package.txt')

# Pull the exact installed APK from device and verify its signing certificate on-host
$RemoteApk = (& $Adb shell pm path $Pkg | Select-String -Pattern '^package:(.+)$').Matches[0].Groups[1].Value.Trim()
$PulledApk = Join-Path $RunDir 'installed_base.apk'
& $Adb pull $RemoteApk $PulledApk
& $ApkSigner verify --verbose --print-certs $PulledApk |
    Tee-Object -FilePath (Join-Path $RunDir 'installed_signing_cert.txt')
```

**Pass criteria:**
- [ ] `versionCode=10410` and `versionName=1.4.10-beta.1` (or `1.4.10-beta.2` if testing a subsequent beta build).
- [ ] On-device pulled APK signing cert DN is `CN=AI Assistant Local, O=renmar2418, C=US` with SHA-256 `eb03dacab7f15a2527caf73fbe8de9ebb00745d434985e5a976b7d1f3c60e21a` (matching `v1.4.9`).

---

## 3. Cold Startup, WorkManager, Room & Fatal Exception Capture

```powershell
# Force-stop app and clear logcat buffer before cold launch
& $Adb shell am force-stop $Pkg
& $Adb logcat -c

# Cold-launch MainActivity and record startup timing
& $Adb shell am start -W -n "$Pkg/.ui.MainActivity" |
    Tee-Object -FilePath (Join-Path $RunDir 'launch_timing.txt')

# Wait 5 seconds for InitializationProvider, WorkManager, and UI settle
Start-Sleep -Seconds 5

# Capture full startup logcat snapshot
$StartupLog = Join-Path $RunDir 'startup_full.log'
& $Adb logcat -d -v threadtime | Out-File -FilePath $StartupLog -Encoding utf8

# Filter 1: Fatal exceptions / crashes / NoSuchMethodException
Write-Host "=== FATAL EXCEPTIONS / CRASHES ==="
Select-String -Path $StartupLog -Pattern 'FATAL EXCEPTION|AndroidRuntime|NoSuchMethodException|ClassNotFoundException|UnsatisfiedLinkError|SIGSEGV|SIGABRT' |
    Tee-Object -FilePath (Join-Path $RunDir 'fatal_exceptions.txt')

# Filter 2: AndroidX Startup + WorkManager + Room initialization
Write-Host "=== STARTUP / WORKMANAGER / ROOM ==="
Select-String -Path $StartupLog -Pattern 'InitializationProvider|WorkManager|WM-|WorkDatabase|Room|SQLite|LocalAgent' |
    Tee-Object -FilePath (Join-Path $RunDir 'workmanager_room_init.txt')

# Verify app process is still alive (non-empty PID)
& $Adb shell pidof $Pkg
```

**Pass criteria:**
- [ ] `am start -W` reports `Status: ok` and `pidof com.localagent.app` returns a live PID.
- [ ] `fatal_exceptions.txt` has **zero** entries for `com.localagent.app`, `InitializationProvider`, `WorkDatabase_Impl.<init>()`, or `UnsatisfiedLinkError`.
- [ ] No `WorkManagerInitializer` or `Room` initialization errors appear in `workmanager_room_init.txt`.

---

## 4. Scheduled Automation (`WorkManager` + `AutomationWorker`) Test

1. In the app, open **Settings → Connected Tools & MCP → Scheduled Background Checks**.
2. Toggle **Daily Workspace RAG Re-Index** (`localagent_auto_auto-rag-sync`) **ON** (and optionally **Daily GitHub Repo Watch** **ON**).
3. Run the following PowerShell commands to verify WorkManager persisted the Room DB job and scheduled it with Android `JobScheduler`:

```powershell
# Inspect scheduled WorkManager JobScheduler jobs for com.localagent.app
& $Adb shell dumpsys jobscheduler |
    Select-String -Pattern 'com\.localagent\.app|SystemJobService|JOB #' -Context 0,3 |
    Tee-Object -FilePath (Join-Path $RunDir 'workmanager_jobs.txt')

# Optional: inspect WorkManager internal state via DiagnosticsReceiver (if permitted) or force-run a job ID
# Replace <JOB_ID> with the numeric job ID shown in workmanager_jobs.txt for com.localagent.app/.SystemJobService
# & $Adb shell cmd jobscheduler run -f $Pkg <JOB_ID>

# Capture logs after toggling / running automation
& $Adb logcat -d -v threadtime |
    Select-String -Pattern 'WM-|WorkManager|AutomationWorker|WorkDatabase|FATAL EXCEPTION|AndroidRuntime' |
    Tee-Object -FilePath (Join-Path $RunDir 'automation_test.log')
```

4. Toggle the routine **OFF** and re-run `dumpsys jobscheduler` to confirm cancellation works without crashing.

**Pass criteria:**
- [ ] Toggling a routine ON enqueues a `SystemJobService` job for `com.localagent.app` with zero `WorkDatabase` / `Room` / `AutomationWorker` crashes.
- [ ] Force-running the job (`cmd jobscheduler run -f`) completes `AutomationWorker.doWork()` cleanly and updates the routine's `Last (...): ...` summary in Settings (read-only sandboxed execution).
- [ ] Toggling the routine OFF cancels the scheduled job cleanly.

---

## 5. Local GGUF Native Inference (`llama.cpp`) Test

1. Push a small quantized test `.gguf` model (e.g., Qwen2.5-0.5B or SmolLM2-360M Q4_K_M) to the device if not already present:

```powershell
# Example: push a local .gguf model to Downloads on device
# & $Adb push 'C:\path\to\model.gguf' '/sdcard/Download/test-model.gguf'
```

2. Clear Logcat before loading the model:

```powershell
& $Adb logcat -c
```

3. In the app:
   - Open **Models** (or composer Model selector) → **Local Offline (GGUF)** → import/select the `.gguf` file → load it.
   - Send a short prompt (e.g., `"Reply with exactly: LOCAL_GGUF_OK"`).
   - Send a second follow-up prompt in the same thread to test KV prefix caching and streaming.
4. Capture native `LocalAgentLlama` logs:

```powershell
& $Adb logcat -d -v threadtime LocalAgentLlama:V AndroidRuntime:E libc:E DEBUG:E *:S |
    Tee-Object -FilePath (Join-Path $RunDir 'local_gguf_inference.log')
```

**Pass criteria:**
- [ ] `local_gguf_inference.log` contains `Loaded GGUF model: ... (ctx=..., batch=..., threads=..., kv=...)`.
- [ ] `local_gguf_inference.log` does **NOT** contain `HAVE_LLAMA_CPP=0` or `UnsatisfiedLinkError` or `SIGSEGV`.
- [ ] `Prefill starting:` and `Generation done:` appear with positive token throughput and streamed text renders cleanly in Chat.
- [ ] Runtime telemetry sheet shows Local GGUF provider and loaded filename without exposing secrets.

---

## 6. Core v1.4.10 Feature & Honesty Smoke Checks

- [ ] **Settings & Permissions:** Verify Permissions, Appearance, Connected Tools & MCP, Backup & Storage, Updates & GitHub, and collapsible Advanced & Diagnostics; toggle a permission, force-stop & relaunch, confirm persistence.
- [ ] **Permission Enforcement:** Toggle **Files** OFF, ask the assistant to read `.harness/hooks.json`, confirm tool is blocked and response honestly states access was blocked/inaccessible.
- [ ] **Chat Composer & `+` Menu:** Verify every visible `+` menu action opens/runs its real feature across light & dark themes.
- [ ] **Swipe-to-Delete & Undo:** Swipe to delete a test chat/note/task, tap **Undo** within 6 seconds to confirm restoration, then delete again and verify permanent removal after timeout / backgrounding.
- [ ] **Structured Clipboard:** Copy a Markdown response with headings, lists, code block, and table; paste into Notes/Email/Docs to confirm paragraph and block spacing are preserved.
