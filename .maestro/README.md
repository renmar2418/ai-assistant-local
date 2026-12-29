# Automated Mobile UI E2E Suite (Maestro)

This directory contains the permanent end-to-end UI regression flows for **`com.localagent.app`**, executed automatically on a cloud Android 15 (API 35) emulator in GitHub Actions via [`.github/workflows/ui-e2e.yml`](../.github/workflows/ui-e2e.yml).

## How CI Runs These Flows

Every `push` to `main`, every `pull_request`, and every manual `workflow_dispatch` triggers `.github/workflows/ui-e2e.yml`, which:

1. Enables KVM hardware acceleration on `ubuntu-latest`.
2. Builds `app/build/outputs/apk/debug/app-debug.apk` with `./gradlew assembleDebug`.
3. Installs the open-source **Maestro CLI** and boots an API 35 `x86_64` emulator via `reactivecircus/android-emulator-runner@v2` (with animations disabled and cached AVD snapshot).
4. Installs the APK with `adb install -r -g` (pre-granting runtime permissions) and clears logcat.
5. **Pass 1 (Standard Phone Density):** Runs every flow in `.maestro/` and writes JUnit output to `maestro-report-phone.xml`.
6. **Pass 2 (600dp Portrait Stress Check):** Sets `adb shell wm density 288` (`1080px` -> `600dp` width), runs all flows tagged `layout600dp`, writes `maestro-report-600dp.xml`, and resets density.
7. **Zero-Tolerance Logcat Gate:** Captures `adb logcat -d '*:E' > logcat-errors.txt` and fails the job on any `FATAL EXCEPTION` involving `com.localagent.app` (and on any `E SQLiteLog` error once `STRICT_SQLITE_LOG` is flipped to `"true"` after `P1-01`).
8. Always uploads `maestro-report-*.xml`, `maestro-artifacts/`, screenshots, and `logcat-errors.txt` as workflow artifacts.

## Running Locally

### Prerequisites
- Java 17+
- Android SDK `platform-tools` (`adb`) and a booted emulator or connected device
- Maestro CLI installed (`curl -fsSL "https://get.maestro.mobile.dev" | bash` on macOS/Linux/WSL, or official Windows zip/WSL2)

### Run the Full Suite
```bash
./gradlew assembleDebug
adb install -r -g app/build/outputs/apk/debug/app-debug.apk
maestro test .maestro/
```

### Run Only 600dp Portrait Stress Flows
```bash
adb shell wm density 288
maestro test .maestro/ --include-tags layout600dp --format junit --output maestro-report-600dp.xml
adb shell wm density reset
```

### Run a Single Flow
```bash
maestro test .maestro/00-smoke-launch.yaml
```

## Interactive Debugging with MCP

When debugging selectors or building new regression flows interactively against a local emulator or wireless ADB device:

- **Maestro MCP (built into Maestro CLI):**
  ```bash
  maestro mcp
  ```
  Connect your MCP client to inspect the live view hierarchy, run individual Maestro commands, and verify `testTag` / text selectors before committing a `.yaml` flow.

- **Mobile MCP (`@mobilenext/mobile-mcp`):**
  ```bash
  npx -y @mobilenext/mobile-mcp@latest
  ```
  Useful for exploratory taps, screenshots, and verifying responsive layouts across phone and `600dp` portrait densities.

## Flow Naming & Tags

| Flow | Tags | Purpose |
| --- | --- | --- |
| `00-smoke-launch.yaml` | `smoke`, `layout600dp` | Cold launch & main chat composer render check |
| `01-chat-sqlite-clean.yaml` | *(Phase 2)* | P1-01 FTS fallback & zero `E SQLiteLog` verification |
| `02-gguf-hub-validation-and-delete.yaml` | *(Phase 2)* | P1-02 / P1-03 / P1-04 & Models P2 regressions |
| `03-split-pane-back-and-inputs.yaml` | `layout600dp` *(Phase 2)* | P1-05 / P1-06 & UI/input P2 regressions |
| `04-skills-marketplace-and-cost.yaml` | *(Phase 2)* | P2-01 / P2-02 / P2-05 / P2-06 regressions |
