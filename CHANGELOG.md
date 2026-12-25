# Changelog

All notable changes to **AI Assistant Local** are documented in this file.

The format follows [Keep a Changelog](https://keepachangelog.com/en/1.1.0/) and uses [Semantic Versioning](https://semver.org/).

## [1.0.3] - 2026-12-25

### Added
- **Gemini Antigravity–style Floating Chatbox:** Borderless multi-line composer card with `[+]` Tools & Attach bottom sheet (quick workspace file reference, per-tool switches, Single/Team toggle), `[Mode ▾]` permission pill & sheet, `[✦ Model ▾]` instant model switcher sheet, circular Send/Stop button, centered sparkle empty state, editorial AI replies with styled fenced code blocks, and collapsible tool activity accordion.
- **Adaptive System Light & Dark Theme:** Migrated all 6 screens to semantic `MaterialTheme.colorScheme` + `LocalAgentColors` tokens supporting **Antigravity Light** and **Obsidian Dark** automatically, with a persisted `System / Dark / Light` override in **Lab → Appearance**.
- **3-Tab Models Studio (`Installed | Discover | Providers`):** Clear separation of local installed models, Hugging Face/Curated discovery (with `Installed`/`Downloading` states & per-repo loading spinner), and provider/HF token/inference tuning sliders (`Context Length`, `CPU Threads`, `Temperature`).

### Fixed
- Replaced broken `404` curated Qwen 2.5 7B URL with live-verified single-file `bartowski/Qwen2.5-7B-Instruct-GGUF` URL.
- Moved `LlamaCppBridge.loadModel()` / `unloadModel()` onto `Dispatchers.IO` with a loading spinner so loading multi-GB `.gguf` files never freezes the UI thread.
- Fixed Hugging Face search double-filtering `"gguf"`, switched repo file listing to `?recursive=true` to find subfolder `.gguf` files, added optional Hugging Face Bearer token support for gated repos (`HTTP 401/403`), and added automatic `HTTP 416` stale `.part` file reset & retry.
- Added Pause / Retry / Dismiss controls to the model download card so downloads never get stuck on screen.

## [1.0.2] - 2026-12-25

### Added
- Release workflow now publishes **both** a lean `arm64-v8a` APK (`*-arm64-llama.apk`) and a Universal `arm64-v8a` + `x86_64` APK (`*-universal-llama.apk`) via conditional Gradle ABI splits (`-PenableAbiSplits=true`), each with `.sha256` checksums.
- ABI-aware in-app self-updater (`AppUpdater.selectBestApkAsset`) automatically picks the best APK for the device's `Build.SUPPORTED_ABIS` (`arm64-v8a` phones get the lean APK; `x86_64` emulators/Chromebooks get Universal).
- `-Universal` switch on `scripts/test-on-phone.ps1` and multi-ABI unit tests in `GitHubAndUpdaterTest`.

## [1.0.1] - 2026-12-25

### Fixed
- `ModelHubRepository.downloadModel`: close `RandomAccessFile` / output streams *before* renaming `.part` to final `.gguf` (with copy+delete fallback), eliminating open-handle rename failures on Windows and ensuring safe atomic completion.

### Added
- `HttpContractTest`: OkHttp `MockWebServer` contract tests covering GitHub REST API, Hugging Face GGUF search + resumable HTTP `206 Range` downloads, OpenAI-compatible tool calling + retry on HTTP 500, and HTTP MCP JSON-RPC.
- `androidTest` instrumented suite: `LocalAgentComposeUiTest` (6-tab navigation, Chatbox permission strip + HITL Approve & Resume, Terminal `calc`, Lab updates card) and `SqliteRealPersistenceTest` (real Android SQLite WAL + FTS5 checkpoint reopen, RAG cascade deletes, and store round-trips).
- `scripts/test-on-phone.ps1`: helper script to download/install the latest release APK via `adb`, run `connectedDebugAndroidTest`, and capture filtered `logcat`.

## [1.0.0] - 2026-12-25

### Added
- 100% on-device Native Android (Kotlin + Jetpack Compose) agentic assistant implementing all 10 roadmap steps.
- Chatbox Permission Control Strip (`Sandboxed` / `Balanced` / `Unrestricted`) with per-tool toggles (`Files`, `Terminal`, `Browser`, `GitHub`, `MCP`).
- Crash-proof stateful graph engine (`PLAN`, `AGENT`, `CONTROLS`, `TOOL`, `VERIFY`, `REFLECT`) with SQLite WAL checkpoints, HITL approval cards, `whoMayResume` enforcement, idempotency keys, and recursion limits.
- Built-in Terminal (`Shell` tab) with pure-Kotlin utilities (`ls`, `tree`, `find`, `grep`, `cat`, `head`, `tail`, `wc`, `calc`, `zip`, `unzip`), `/system/bin/sh`, and optional Termux intent bridge.
- Built-in Android `WebView` Browser (`Web` tab) with JS bridge, egress filtering, untrusted-data framing, and one-tap RAG ingestion.
- Authorized SAF folder grants (`OpenDocumentTree`) + optional All Files Access toggle + local Hybrid FTS5 BM25 + vector cosine RRF RAG engine.
- Offline GGUF Model Library (`Models` tab) with curated starter picks (Gemma 3, Qwen 2.5/3, Llama 3.2, Phi-4 Mini), live Hugging Face GGUF search, resumable downloader, BYO `.gguf` importer, and native `llama.cpp` JNI bridge.
- Built-in Local MCP Server (Notes, Tasks, Preferences) + external HTTP MCP client manager.
- Multi-Agent Supervisor (parallel fan-out & merge) + Handoff coordinator.
- Security Guardrails (prompt/indirect injection detection, Lethal Trifecta composition check, Dual-LLM verifier).
- OpenTelemetry-style trace viewer, JSONL export, Golden Dataset Evals, LLM-as-Judge + calibration, Red-Team suite, and 30-Run Reliability test harness.
- In-app GitHub agent tools (`github_repo_info`, `github_read_file`, `github_search_repos`, `github_list_issues`, `github_list_prs`, `github_create_issue`) and GitHub Releases APK self-updater.
- GitHub Actions CI (`ci.yml`) and automated cloud `llama.cpp` signed APK Release workflow (`release.yml`).
