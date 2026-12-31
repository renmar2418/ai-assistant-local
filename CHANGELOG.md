# Changelog

All notable changes to **Pocket** (formerly *AI Assistant Local*) are documented in this file.

The format follows [Keep a Changelog](https://keepachangelog.com/en/1.1.0/) and uses [Semantic Versioning](https://semver.org/).

## [1.4.18] - 2026-12-31

**Antigravity-Style `.pocket/{config, pocket, sandbox}` Architecture, Auto-Lazy MCP Schemas & Unified Plugin Bundles**

### Added
- **Dedicated `.pocket/{config, pocket, sandbox}` Architecture (`PocketPaths.kt`, `PocketMigrationManager.kt`, `PocketRuntimeStores.kt`):**
  - Cleanly separates Pocket's portable user configuration (`.pocket/config/`), runtime app data (`.pocket/pocket/`), and isolated execution sandboxes (`.pocket/sandbox/`) from user coding/project files in `workspace/`.
  - Added idempotent one-time startup migration with `.pocket/config/.migrated` receipt that safely copies legacy `workspace/.harness/` data and `traces/` without overwriting newer `.pocket/` files.
  - Added per-conversation `.pocket/pocket/brain/<threadId>/` folders containing artifacts, `scratch/`, `.user_uploaded/`, `browser_sandbox/{uploads,references}/`, and `.system_generated/{logs/transcript.jsonl, logs/transcript_full.jsonl, steps/<step>/, messages/, tasks/}`.
  - Added SHA-256 deduplicated `MediaCasStore` (`.pocket/pocket/media_cas/cas/`), uncaught-exception `CrashLogStore` (`.pocket/pocket/crashes/`), per-thread `AnnotationStore` (`.pocket/pocket/annotations/`), `BuiltinManifestManager` (`.pocket/pocket/builtin/{.manifest,.checksum}`), and `PersistentTerminalStore` (`.pocket/pocket/persistent_terminals/`).
- **Smart Auto-Lazy MCP Disk Schemas & `call_mcp_tool` (`McpClientManager.kt`, `HarnessPromptBuilder.kt`):**
  - Caches every connected MCP server's `<toolName>.json`, `instructions.md`, and `_index.json` under `.pocket/pocket/mcp/<server>/` and syncs non-secret server definitions to `.pocket/config/mcp_config.json` (keeping auth headers strictly in Android Keystore).
  - Keeps small MCP servers (≤ 6 tools) eager in the prompt and automatically switches larger remote servers to lazy loading behind `call_mcp_tool` + on-demand schema reading to save prompt tokens.
- **3-Tier Config Precedence & Unified Plugin Bundles (`SkillEngine.kt`, `PluginMarketplaceRepository.kt`, `CustomAgentRegistry.kt`, `PersonaEngine.kt`, `OutputStyleEngine.kt`, `CustomThemeManager.kt`, `HookEngine.kt`, `UnifiedRulesAndMemoryEngine.kt`):**
  - Enforces 3-tier Antigravity precedence (`pocket/builtin/` < global `.pocket/config/` < workspace `.agents/`, `.claude/`, `.harness/`).
  - Installs Marketplace skills and MCP presets as structured plugin bundles under `.pocket/config/plugins/<id>/` (`plugin.json`, `README.md`, `skills/<slug>/SKILL.md`, `mcp_config.json`) with isolated `.pocket/pocket/plugin_data/<id>/` state and disk-cached custom catalogs in `.pocket/pocket/cache/marketplaces/`.
- **Guarded `.pocket/` Access, Second SAF Root & In-App Files Browser (`FileAccessManager.kt`, `ControlsNode.kt`, `WorkspaceDocumentsProvider.kt`, `FilesRagScreen.kt`, `BackupManager.kt`, `file_paths.xml`):**
  - Allows guarded agent reads/writes on `.pocket/` virtual paths while enforcing read-only protection on `.system_generated/`, `mcp/`, `builtin/`, `media_cas/`, `crashes/`, and `.migrated`, approval gates on sensitive `.pocket/config/` files, and hard blocking of secrets/DBs.
  - Exposes a second hardened Android SAF root (`Pocket Harness (.pocket)`) plus an in-app **Workspace / Pocket (.pocket)** toggle in the Files tab, and updates `BackupManager` to round-trip both `.pocket/config/` and legacy `.harness/` archives.
  - Updated `.github/workflows/release.yml` so stable `v*.*.*` tag pushes publish directly as Official **Latest** releases (non-draft) while `-beta`/`-rc` tags remain Pre-releases.

## [1.4.17] - 2026-12-31

**Pocket Rebrand, Cloud/LAN-Only Slim Engine & Plain-Language Mobile AI Harness UX**

### Changed
- **Full Technical Rebrand to Pocket (`com.pocket.app`):**
  - Renamed app display name, Android `applicationId` & `namespace`, Kotlin packages (`com.localagent.app` → `com.pocket.app`), `rootProject.name` (`Pocket`), theme (`Theme.Pocket`), launcher shortcuts, 7-language UI strings, ProGuard rules, CI/release workflows (`Pocket-v*.apk`), Maestro UI E2E flows, scripts, and documentation.
- **Plain-Language Mobile AI Harness UX & In-App Guide (`HarnessGlossaryDialog.kt`, `SettingsScreen.kt`, `PermissionModels.kt`, `FilesRagScreen.kt`, `AuxiliaryReviewPane.kt`, `ChatSheetsAndDialogs.kt`, `ModelRosterSheet.kt`, `StudioPreferences.kt`, `README.md`):**
  - Added an in-app **Glossary** button in Settings opening the **Mobile AI Harness Guide**, explaining core harness concepts in everyday language.
  - Simplified jargon across Settings, Safety Levels, Files & Smart Memory (RAG), Review & Drafts, Chat Sheets, and Model Roster while preserving technical clarity for power users.

### Removed
- **On-Device `llama.cpp` / GGUF Inference Engine:**
  - Removed native C++/JNI build (`app/src/main/cpp/`, `ndkVersion`, CMake, ABI splits, `scripts/setup-llama-cpp.ps1`) and GGUF-only modules (`LlamaCppBridge`, `LlamaCppClient`, `ModelHubRepository`, `DevicePerfTuner`, `ModelsCoordinator`, `InstalledModelsTab`, `DiscoverModelsTab`, LoRA/HF download UI) to keep the mobile app lightweight and fast.
  - Streamlined the **Models & Providers** hub to focus on **Cloud APIs** (Gemini, Claude, OpenRouter, Groq, DeepSeek, Mistral, etc.), **LAN / Self-Hosted OpenAI-compatible servers** (Ollama, LM Studio, vLLM), and **Offline Mock (Test)**.

## [1.4.16] - 2026-12-30

**Full Benchmark Parity Harness Pack** — adopts the core architectural innovations from late-2026 top coding harnesses (CodeAF, GitHub Copilot Fusion, Perplexity CLI Actor-Critic, Claude Code dynamic tool search & sticky compaction, and Codex log distillation):

### Added
- **Prefix-Preserving Read-Only Critic / Checker Gate (`CriticReviewGate.kt`, `AgentGraphEngine.kt`, `CloudProviderCatalog.kt`, `ProfileSettingsRepository.kt`, `ModelRosterSheet.kt`, `SettingsScreen.kt`):**
  - Opt-in (`criticGateEnabled`, cloud-first with optional `criticAllowLocalGguf`), diff-triggered review before `COMPLETED` whenever workspace files are modified in the current turn.
  - Runs an isolated read-only JSON review over user goal, unified diffs, and latest execution output so the Actor's KV/prompt cache prefix remains warm; adds `Critic / Checker` (`criticTargetId`) to Orchestrator & Role Routing, accumulates Critic tokens/USD, and fails open on transport/parse errors.
- **Per-Turn Effort & Cascade Router (`TurnComplexityRouter.kt`, `AgentGraphEngine.kt`):**
  - Dynamically dials `ThinkingEffort` down (`LOW`) on mechanical read-only discovery steps and escalates effort (`HIGH`/`EXTRA`) — plus cascades to the configured Planner model when Orchestrator is enabled — on `REFLECT` failure recovery, pre-completion verification bounces, Critic bounces, and high-stakes refactors while never swapping `LOCAL_GGUF` weights mid-turn.
- **Sticky Mid-Run Auto-Compaction (`/autocompact`, `AgentGraphEngine.kt`):**
  - Automatically compacts and persists checkpoints once when conversation history crosses 75% of `contextLength` (`autoCompactEnabled`), firing `PreCompact` hooks and keeping subsequent prompt caches warm.
- **Deferred `tool_search` & Progressive Cloud Tool Loading (`HarnessMetaTools.kt`, `ContextEngineer.kt`, `HarnessPromptBuilder.kt`, `ToolSystem.kt`, `ToolExecutionBatcher.kt`):**
  - Added read-only `tool_search(query, limit)` meta-tool unlocking deferred MCP/GitHub/Browser/Android schemas into `AgentGraphState.unlockedDeferredTools`, while `progressiveCloudTools` pins a sorted static core toolset + compact 1-line deferred catalog summary.
- **Codex-Style Log-Aware Tool Output Distillation (`ToolOutputDistiller.kt`, `ToolExecutionBatcher.kt`):**
  - Prioritizes error/failure diagnostic hunks (±2 lines), stack traces, and test/build summary lines for long `terminal_exec`/`code_exec`/`shizuku_exec` outputs while spilling full raw logs to `.harness/scratch/`.
- **Live Per-Run USD Budget Cap (`HarnessDoctor.kt`, `PermissionModels.kt`, `AgentGraphEngine.kt`, `SettingsScreen.kt`):**
  - Shared `HarnessDoctor.estimateTurnCostUsd(...)` tracks live `runCostUsd` across Actor and Critic turns (zero-cost for local GGUF, Mock, and `:free` cloud tiers) and triggers `gracefulBudgetWindDown` before exceeding `maxRunCostUsd` (`Off`, `\$0.25`, `\$0.50`, `\$1.00`, `\$2.50` presets).
- **Fixed-Model Harness Isolation Benchmark Runner (`HarnessBenchmarkRunner.kt`, `EvalSuite.kt`, `MainViewModel.kt`, `SettingsScreen.kt`):**
  - Runs 8 isolated workspace tasks on a fixed model (Offline Mock or Active Model) reporting Pass Rate, Total Tokens, Prompt-Cache Hit %, and USD per Solved Task.

## [1.4.15] - 2026-12-30

Production stabilization release (**Hard Feature Freeze**): resolves **all 6 P1 and 9 P2 bugs** from the `v1.4.14` Android 15 QA audit and adds a permanent automated Android Emulator + Maestro UI E2E harness. (Rolls up unpublished `v1.4.12`–`v1.4.14` since public release `v1.4.11`.)

### Fixed (6 P1 + 9 P2)
- **P1-01 (SQLite FTS5 fallback & zero `E SQLiteLog`):** Detected SQLite FTS backend via `PRAGMA compile_options` (`ENABLE_FTS5` / `ENABLE_FTS4` / `NONE`) without speculative failing DDL, guarded every `chat_messages_fts` / `rag_chunks_fts` access and incompatible triggers via `sqlite_master`, sanitized FTS4 prefix queries (`AND`/`OR`/`NOT`/`NEAR` & punctuation), and enforced strict zero-tolerance `E SQLiteLog` checks in CI (`LocalAgentDbHelper.kt`, `SqliteStores.kt`).
- **P1-02 (Active GGUF deletion cleanup & fallback):** Deleting the loaded/active local GGUF model now unloads `LlamaCppBridge`, clears stale `LOCAL_GGUF` selection/LoRA/benchmark state, and falls back to the first ready cloud provider profile (excluding loopback defaults) or `MOCK` (`ModelHubRepository.kt`, `ModelsCoordinator.kt`, `MainViewModel.kt`).
- **P1-03 (`.gguf` extension & magic-byte validation):** Validates explicit non-`.gguf` extensions pre-stream and verifies the 4-byte `GGUF` magic header (`0x47 0x47 0x55 0x46`) before copying into internal storage; cleans up partial files on error (`ModelHubRepository.kt`).
- **P1-04 (SAF filename & quant metadata):** Resolves real filenames via `OpenableColumns.DISPLAY_NAME` (avoiding raw MediaStore numeric IDs) while preserving quantization tag parsing (`Q4_K_M`, etc.) and allowing extensionless SAF fallback IDs through magic-header verification (`ModelHubRepository.kt`).
- **P1-05 (`600dp` portrait Split View layout):** Gates permanent side-by-side Two-Pane Split View to `isLandscape || widthDp >= 840` so `600dp` portrait falls back to Bottom Sheet/overlay without crushing the composer model pill, message actions, `/doctor` table, or Browser URL bar (`ChatScreen.kt`).
- **P1-06 (System Back priority):** Wired `BackHandler` priority across `LocalAgentApp.kt` and `ChatScreen.kt` (**Drawer -> Chat Overlay/Artifact -> Non-Chat Tab -> Exit**) so System Back closes an open Live Browser or Auxiliary Review Pane before exiting the app.
- **P2-01 (Marketplace double-tap guard):** Added atomic `busyMarketplaceIds` in-flight guard with disabled buttons and inline progress indicators to prevent rapid double-taps toggling `Install -> Remove` (`MainViewModel.kt`, `MarketplaceScreen.kt`).
- **P2-02 (Custom Marketplace `+ Source` dialog):** Keeps dialog open with spinner during import, surfaces explicit inline error + snackbar on failure, and clears stale URL/error state on Cancel/reopen (`MarketplaceScreen.kt`, `MainViewModel.kt`).
- **P2-03 (Snackbar IME occlusion):** Added `Modifier.imePadding()` to `Scaffold.snackbarHost` so failover notices, errors, and Undo snackbars stay visible above the soft keyboard (`LocalAgentApp.kt`).
- **P2-04 (URL keyboard mode):** Set `KeyboardType.Uri`, `autoCorrectEnabled = false`, and input trimming on Browser and Custom Marketplace URL fields (`BrowserScreen.kt`, `MarketplaceScreen.kt`).
- **P2-05 (`/cost` free-tier label):** Distinguished cloud free-tier API models (`:free`, `openrouter/free`) as `Cloud API · Free Tier` instead of mislabeling them `"100% On-Device / Free"` (`HarnessDoctor.kt`).
- **P2-06 (`#topic:` bubble preservation):** Preserves literal `#topic:<slug> ...` text in the displayed user chat bubble for instant memory saves (`MainViewModel.kt`).
- **P2-07 (Speed Preset context leak):** Fixed local Speed Preset card to display `performancePreset.contextLength` (`ctx 2048`) instead of leaking cloud `contextLength` (`ctx 131072`) (`InstalledModelsTab.kt`).
- **P2-08 (Swipe-to-delete resting bleed):** Guarded `SwipeDeleteItemContainer` background and delete icon behind active `EndToStart` swipe direction and set opaque resting project row background (`SettingsScreen.kt`, `AntigravitySidebarDrawer.kt`).
- **P2-09 (Provider count consistency):** Unified `CloudProviderCatalog.countConnectedProviders` to cleanly separate cloud API keys from `LAN / Custom` endpoints across `ProvidersHubTab.kt` and `ModelRosterSheet.kt`.

### Added
- **Automated Cloud Android Emulator + Maestro UI E2E Harness (`.github/workflows/ui-e2e.yml`, `.maestro/`):**
  - Runs `reactivecircus/android-emulator-runner@v2` (API 35 `pixel_6`, `x86_64`, KVM, cached AVD snapshot) with **Pass 1** (standard phone density `1080x2400 @ 420 dpi`), **Pass 2** (`600dp` portrait stress check at `288 dpi`), and a **zero-tolerance Logcat Gate** (`FATAL EXCEPTION` + `STRICT_SQLITE_LOG=true`).
  - Added permanent Maestro regression suite (`00-smoke-launch.yaml` through `04-skills-marketplace-and-cost.yaml`), deterministic Compose `testTag` / `testTagsAsResourceId` hooks, `.maestro/README.md`, and `BACKLOG_P3.md` tracking deferred P3 polish & static-only candidates.
- **Unit Test Coverage:** Added `FtsBackendDetectionTest`, `ModelHubValidationAndDeletionTest`, `SplitPaneAndBackPolicyTest`, and `CostSummaryAndMarketplaceGuardTest` (**196/196 unit tests passing** across 31 suites; R8 Full Mode `assembleRelease` clean; `lintRelease` 0 errors).

## [1.4.14] - 2026-12-29

### Added
- **Pillar 1 — Unified Claude Code + Antigravity Hierarchical Rules, Cross-Worktree Auto-Memory & Instant Prefixes (`UnifiedRulesAndMemoryEngine.kt`, `HarnessPromptBuilder.kt`, `SkillEngine.kt`, `MainViewModel.kt`):**
  - Unified hierarchical rule loading across `AGENTS.md`, `GEMINI.md`, `CLAUDE.md`, and `CLAUDE.local.md` with canonical workspace-bounded `@relative/path.md` import expansion (blocking sensitive targets and import cycles), modular `.claude/rules/*.md` (`paths:`/`globs:`) & `.agents/rules/*.md` (`trigger: always_on | model_decision | glob`) scoping, on-demand subdirectory rules, and automatic token-budget demotion (`20k` cloud ceiling / compact local GGUF budget).
  - Structured cross-worktree & cross-fork Auto-Memory supporting `.harness/memory.md`, topic files in `.harness/memory/<topic>.md`, and `.harness/memory/MEMORY.md`.
  - Zero-LLM `!<command>` instant shell prefix (enforcing Terminal + Files permissions, Workspace Trust, and `PreToolUse` hooks) and `#<note>` (`#topic:<slug>`, `#claude:`, `#agents:`) instant memory prefix, plus diff-gated `/init` blueprint generation and `/clear` session reset.
- **Pillar 2 — Multi-Select `ask_question`, Live `update_focus` Pill, Claude Output Styles & `/doctor` + `/cost` (`ChatActionCards.kt`, `HarnessMetaTools.kt`, `OutputStyleEngine.kt`, `HarnessDoctor.kt`, `StudioTelemetrySheet.kt`):**
  - Upgraded `ask_user` (plus `ask_question` Antigravity alias) and `PendingQuestionCard` with `is_multi_select` checkboxes, multi-question stepper (`questions` array), `(Recommended)` badges, and inline `"Other / custom answer"` text input, alongside `update_focus` and `LiveFocusStatusPill`.
  - Added switchable Claude Output Styles (`/output-style`: `Default`, `Explanatory` with `★ Insight` callouts, `Learning`, `Concise`, `Proactive`, plus `.harness/output-styles/*.md`).
  - Added `/doctor` (`prompt-audit` + `skill-doctor` + Hook/MCP/Trust health scanner) and `/cost` (`/usage`) prompt-cache hit-rate & session USD cost tracker in Chat and `StudioTelemetrySheet`.
- **Pillar 3 — Native Claude API Ephemeral Prompt Caching, Document Citations & Model Catalog (`AnthropicMessagesClient.kt`, `OpenAiCompatibleClient.kt`, `LlmClient.kt`, `CloudProviderCatalog.kt`):**
  - Added automatic Anthropic `cache_control: {"type": "ephemeral"}` breakpoints across system prompt, tool catalog, and stable conversation prefix (with automatic HTTP-400/422 proxy fallback) plus `cache_read_input_tokens` / `cache_creation_input_tokens` and OpenAI `cached_tokens` telemetry.
  - Added native PDF (`application/pdf` base64) & text (`text/plain`) `document` blocks with `citations: {"enabled": true}` and structured citation footers.
  - Updated presets with Claude 4.5/4.6 (`claude-sonnet-4-6`, `claude-opus-4-6`, `claude-haiku-4-5-20251001`) and Antigravity Gemini 4 (`gemini-4-neon`, `gemini-4-carbon`, `gemini-4-hydrogen`).
- **Pillar 4 — Antigravity Persistent Artifacts, 4-Tab Auxiliary Review Pane & 100% Offline Rich Markdown (`ArtifactManager.kt`, `AuxiliaryReviewPane.kt`, `OfflineMermaidAndMathRenderer.kt`, `MarkdownRenderer.kt`, `ClipboardFormatter.kt`, `InChatToolSheets.kt`):**
  - Added `write_artifact` & `read_artifact` tools saving deliverables to `.harness/artifacts/<thread>/` with `Summary` metadata and optional `RequestFeedback` (**Proceed** / **Request Changes** gate), surfaced in a 4-tab **Auxiliary Review Pane** (`Artifacts`, `Files Changed`, `Worktrees & Swarm`, `Schedules`) across `600dp+` Split View and phone Bottom Sheet.
  - Upgraded `MarkdownRenderer` with GitHub Alerts (`> [!NOTE]`, `[!TIP]`, `[!IMPORTANT]`, `[!WARNING]`, `[!CAUTION]`), 4-backtick ````carousel` (`<!-- slide -->`) slide decks, and 100% zero-CDN offline Compose rendering for Mermaid diagrams (`flowchart`/`graph`, `sequenceDiagram`, `stateDiagram`, `classDiagram`/`erDiagram`, `xychart-beta` with `Diagram | Source` toggle) and inline/display LaTeX math with `\$` escaping.
- **Pillar 5 — Subagent Worktrees (`branch`/`share`), `define_subagent`, Hooks v3, MCP Prompts & `/schedule` (`WorktreeSandboxManager.kt`, `CustomAgentRegistry.kt`, `HookEngine.kt`, `LocalMcpServer.kt`, `McpClientManager.kt`, `ContextPinResolver.kt`, `CustomScheduleManager.kt`):**
  - Added isolated `.harness/worktrees/<id>/` sandboxes (`workspace = "inherit" | "branch" | "share"`) in `delegate_subagent` with Unified Diff inspection, **Merge to Workspace**, and **Discard**, plus `define_subagent` and `send_message` multi-turn subagent continuation.
  - Upgraded `HookEngine` to v3 (`SessionStart`, `UserPromptSubmit`, `PreCompact`, `SubagentStop`, `soft_deny` approval gates, `.claude/settings.json` rule compat, deterministic tool-output secret redaction, and `Restricted Mode` isolation).
  - Added MCP `prompts/list` & `prompts/get` (`/mcp:<server>:<prompt>` slash commands), `@rule:<name>` and `@mcp:<server>` context pins, and `/schedule` + `schedule_task` timers/crons enforced under `SANDBOXED` read-only background guardrails.

## [1.4.13] - 2026-12-29

### Added
- **Conversation Power Flows — `/fork`, Ephemeral `/btw`, & `@conversation:` (`AgentGraphEngine.kt`, `SnapshotRewindManager.kt`, `ContextPinResolver.kt`, `ChatTimeline.kt`, `MainViewModel.kt`):**
  - Added `/fork` (via slash command, Chat `⋮` menu, or per-message **Fork** button) with `v2.42.0` pre-fork file rollback protection (`FileRollbackSnapshot.preForkReadOnly`) so undoing or rewinding inside a forked conversation never reverts workspace files modified before the fork point.
  - Added ephemeral `/btw` side questions rendered in a dismissible card above the composer (read-only against thread context without polluting saved history or active plans, with 1-tap **Promote to Chat** and **Copy**).
  - Added `@conversation` context pinning in `ContextPinResolver` & `ComposerChipsBar` to reference findings from prior conversations.
- **Cross-Provider Thinking Effort, 1-Tap Orchestrator & Dec 2026 Model Catalog (`LlmClient.kt`, `OpenAiCompatibleClient.kt`, `AnthropicMessagesClient.kt`, `LlamaCppClient.kt`, `CloudProviderCatalog.kt`, `ModelRosterSheet.kt`):**
  - Added `ThinkingEffort` (`Auto`, `Low`, `Medium`, `High`, `Extra`/`xhigh`) selector pills in `[✦ Model ▾]` and `/effort` command, emitting `reasoning_effort` (with automatic HTTP-400/422 `xhigh -> high -> omit` retry fallback) on OpenAI-compatible/Gemini/OpenRouter endpoints, `thinking.budget_tokens` (`temperature = 1.0`) with fallback on Anthropic Messages API, and `/no_think` / `/think` steering on local `llama.cpp` GGUFs.
  - Added 1-tap **Orchestrator (Planner + Executor)** toggle in `ModelRosterSheet` and updated the Gemini preset with `gemini-3.1-flash-lite` & `gemini-3.1-pro-preview`.
- **Workspace Trust (`Restricted Mode`), 16 Password-Vault Domain Guard & Verified Read-Only MCP Auto-Approval (`WorkspaceTrustManager.kt`, `GuardrailsEngine.kt`, `ControlsNode.kt`, `McpClientManager.kt`, `LocalAgentApp.kt`, `MarketplaceScreen.kt`):**
  - External SAF/imported folders open in **Restricted Mode** blocking repo hooks and external MCP tools until reviewed and trusted via the top-bar **Trust** dialog; synced/paused plugins display a **Needs review** badge in Marketplace.
  - Blocked automated agent access to 16 password-manager vault domains across regional hosts (`1password.*`, `bitwarden.*`, `lastpass.com`, `dashlane.com`, `keepersecurity.*`, `nordpass.com`, `roboform.com`, `pass.proton.me`, `passwords.google.com`, `enpass.io`, `vault.zoho.com`).
  - Auto-approved verified read-only MCP tools (`annotations.readOnlyHint == true && destructiveHint != true`) in Balanced mode and updated default MCP `User-Agent` to `antigravity-client/1.4.13 (ai-assistant-local)`.
- **Custom Themes (`/theme`), Click-to-Load Markdown Images, Inline `<agent-embed>` UI, Browser Element Picker & Enhanced File Viewer (`CustomThemeManager.kt`, `Theme.kt`, `MarkdownRenderer.kt`, `BrowserController.kt`, `BrowserScreen.kt`, `RichPreviewSheets.kt`, `FilesRagScreen.kt`):**
  - Added file-backed `.harness/themes/*.json` presets (*Studio Default*, *Zenith Blue*, *Emerald Forest*, *Solarized Warm*, *Neon Violet*, plus `/theme` & `create_theme` tool) with optional subtle dark surface wallpaper gradients in `Settings -> Appearance`.
  - Added click-to-load confirmation (showing destination host & skipping `1x1` tracking pixels) for external Markdown images, CSP-sandboxed inline `<agent-embed>` HTML/SVG preview widgets (`Preview | Code | Expand`), and interactive `[automation-card]` controls.
  - Added Browser DOM **Pick Element** mode (`Add to Chat`) and File Viewer **Word-Wrap**, **Git Line-Change Gutter Indicators** (`+`/`~`/`-`), and **File-Tree Filter Bar**.
- **Antigravity Mobile Android Native Triage, `600dp+` Split View & OS Shortcuts (`AntigravitySidebarDrawer.kt`, `ChatScreen.kt`, `QuickSettingsTileServices.kt`, `AgentRuntimeService.kt`, `AndroidManifest.xml`):**
  - Added badged **Needs You** filter & **By Status** grouping in Sidebar, draggable **Two-Pane Split Inspector** on `600dp+` tablets/foldables, Android Quick Settings Tiles (**New AI Run**, **Voice AI Run**), and split lock-screen redacted **Needs You** & **Finished Runs** notification channels.
- **Paired Workstation Remote Control Bridge, Rhino Dynamic Workflows (`run_workflow`), `/swarm` Board & New Skills (`WorkstationBridgeManager.kt`, `scripts/remote-control-host.py`, `DynamicWorkflowEngine.kt`, `HarnessMetaTools.kt`, `SkillEngine.kt`, `TurnTimelineGrouper.kt`, `SettingsScreen.kt`):**
  - Added `WorkstationBridgeManager` + `Settings -> Power & Bridges -> Connected Machines` (`antigravity-local://pair?...` / JSON pairing, Keystore-encrypted Bearer tokens, Android device-credential/biometric unlock) and zero-dependency `scripts/remote-control-host.py` companion host.
  - Added Rhino-sandboxed `run_workflow` (`phase`, `log`, `callTool`, `agent`, `parallel`, `pipeline` with hard agent & tool budget caps), `/swarm` shared board (`swarm_post` + Swarm Board dialog), per-subagent `model` pinning, grouped subagent activity counters, and built-in `/boost`, `/learn`, `/goal`, `/btw`, `/fork`, `/effort`, `/theme`, and `/swarm` commands.

## [1.4.12] - 2026-12-29

### Added
- **Persistent Host-Owned Chromium WebView Architecture (`PersistentWebViewHost.kt`, `AppContainer.kt`, `BrowserScreen.kt`, `MainViewModel.kt`):**
  - Introduced `PersistentWebViewHost` backed by a `MutableContextWrapper` (application context when detached, active `Activity` context only while attached to `BrowserScreen`'s `FrameLayout`), persistent `CookieManager` + DOM storage, realistic Chrome mobile/desktop User-Agent synced live with `StudioUxPreferences.browserDesktopMode`, and offscreen `1080x1920` virtual viewport layout so agent browsing and screenshots work seamlessly in the background without opening the Browser overlay first.
  - Refactored `BrowserScreen.kt` to attach/detach the live persistent `WebView` cleanly without destroying it or clearing `BrowserController.delegate` on sheet dismiss, tearing it down only in `AppContainer.shutdown()` (`MainViewModel.onCleared()`).
- **Host-Level Navigation, Redirect & Subresource Security Enforcement (`PersistentWebViewHost.kt`, `BrowserController.kt`):**
  - Enforced `GuardrailsEngine.checkEgressAllowed` inside `WebViewClient.shouldOverrideUrlLoading` and `shouldInterceptRequest` (main-frame + subresource SSRF/domain checks), blocking non-HTTP(S) schemes, restricted domains, and cross-origin SSRF redirect hops immediately.
- **Upgraded Agent Browser Automation & Concurrency Serialization (`BrowserController.kt`, `HarnessPromptBuilder.kt`):**
  - Upgraded `browser_read_page` to extract clean page title, URL, `JSON-LD` / OpenGraph structured metadata, main visible text, and numbered interactive elements (`[1]`, `[2]`, ...) tagged with `data-la-idx`.
  - Added `browser_scroll` (`down`/`up`/`top`/`bottom`), upgraded `browser_click` and `browser_fill` to target by element index, CSS selector, ARIA label, placeholder, name, or visible text (with React/Vue-safe value setters and optional `submit=true`), and serialized all WebView operations behind a `Mutex` so parallel calls never clobber page loads.
- **WebView-Backed Fallback for `web_fetch`, `deep_research` & `web_search` (`WebResearchTools.kt`):**
  - Added automatic persistent Chromium `WebView` rendering fallback in `web_fetch` / `deep_research` when direct `OkHttp` hits WAF/bot blocks (`403`/`418`/`429`/`503`) or empty JS SPA shells (`hasInsufficientStaticBody`), falling back to `r.jina.ai` only when WebView rendering is unavailable or fails—while preserving strict SSRF, HTTP 401, and sensitive-URL protections.
  - Added live Chromium `WebView` search fallback (DuckDuckGo -> Brave Search -> Bing DOM extraction) in `web_search` when static `OkHttp` DuckDuckGo HTML + Instant Answer returns zero hits.
- **Human Handoff ("Take Control & Resume") (`BrowserController.kt`, `BrowserScreen.kt`):**
  - Added automatic detection of login walls and anti-bot/CAPTCHA interstitials with a clear in-browser warning banner, 1-tap **Resume** handoff button, and `[HUMAN HANDOFF REQUIRED]` agent tool hint so users can sign in or verify manually and let the agent continue using persistent WebView cookies.

## [1.4.11] - 2026-12-29

### Added
- **Termux-Style 2-Row Terminal Extra-Keys (`TerminalExtraKeysBar.kt`, `TerminalScreen.kt`):** Added a toggleable 2-row quick-keys bar (`ESC`, `/`, `-`, `HOME`, `↑`, `END`, `PGUP` / `TAB`, `CTRL`, `ALT`, `←`, `↓`, `→`, `PGDN`) with 3-state sticky modifiers (`OFF` / `ARMED` 1-shot / `LOCKED`), long-press alternate symbols (`\`, `|`, `~`, `$`), auto-repeat arrows & paging, tab autocompletion, command history traversal, and CTRL/ALT shortcuts (`Ctrl+C`, `Ctrl+L`, `Ctrl+A`, `Ctrl+E`, `Ctrl+U`, `Ctrl+K`, `Ctrl+W`, `Alt+B`, `Alt+F`).
- **Interface Layout Modes, Persisted Input Bar Toggles, Privacy & Smart Power Controls (`StudioPreferences.kt`, `WakeLockHolder.kt`, `AgentRuntimeService.kt`, `SettingsScreen.kt`, `ChatComposerDock.kt`):**
  - Added **Software Engineering** vs **Knowledge Work** layout modes, persisted visibility toggles for the chat Permissions selector, Voice button, and Terminal Extra-Keys bar, plus a **Hide Account & Repo Details** privacy toggle.
  - Upgraded `AgentRuntimeService` with on-demand `PARTIAL_WAKE_LOCK` (`WakeLockHolder`), configurable idle auto-stop timers (`Immediate`, `5m`, `15m`, `30m`, `60m`), and swipe-to-stop (`onTaskRemoved`) power management.
- **Android System Bridges (`WorkspaceDocumentsProvider.kt`, `ShizukuShellBridge.kt`, `UsbOtgBridgeServer.kt`, `AndroidManifest.xml`):**
  - Registered hardened rootless SAF `WorkspaceDocumentsProvider` (`com.localagent.app.documents`) exposing workspace folders to Android's native Files app while strictly blocking `.env*`, keystores, tokens, secrets, databases, and path traversal.
  - Added universal Shizuku / Sui detection & non-interactive `rish` shell bridge (`shizuku_status`, `shizuku_exec` high-risk gated tool, and Terminal `Rish` button).
  - Added loopback-only (`127.0.0.1:45159`) Bearer-authenticated `UsbOtgBridgeServer` wrapping Android `UsbManager` for ADB, Fastboot, and USB-Serial UART inspection & bulk transfers (`usb_otg_list_devices`).
- **Native Full-Duplex Live Voice & Rich Previews (`NativeVoiceAudioEngine.kt`, `LiveVoiceOverlaySheet.kt`, `RichPreviewSheets.kt`, `BrowserScreen.kt`, `FilesRagScreen.kt`, `MarkdownRenderer.kt`):**
  - Added `NativeVoiceAudioEngine` (`MODE_IN_COMMUNICATION`, `VOICE_COMMUNICATION` `AudioRecord` + hardware `AcousticEchoCanceler` & `NoiseSuppressor` + smart headset/speaker routing) and floating `LiveVoiceOverlaySheet` (accessible via `+` menu or long-pressing the composer Mic).
  - Added built-in **Localhost Live Preview** (`127.0.0.1` ports, Desktop/Mobile viewport switch, JS console inspector), **Enhanced File Viewer** (`.html`/`.svg` sandboxed preview, `.csv`/`.tsv` aligned table, native `PdfRenderer` PDF viewer, and **Pinch-to-Zoom** image viewer), Desktop Mode in Browser, and **Expandable Markdown Table Modal** with Copy CSV/Markdown.
- **7-Language UI (incl. Arabic RTL), Smart Marketplace & Launcher Icon Switcher (`AppLanguageManager.kt`, `PluginMarketplaceRepository.kt`, `MarketplaceScreen.kt`, `LauncherIconSwitcher.kt`):**
  - Added in-app 7-language UI switcher (`English`, `Español`, `Português (Brasil)`, `Русский`, `العربية` with automatic Compose `LayoutDirection.Rtl`, `简体中文`, `繁體中文`).
  - Added shelf-based **Marketplace & Customizations** (`Built for Android`, `Developer & Web MCPs`, `Skills & Workflows`) with 1-tap MCP/Skill install & HTTPS Custom Marketplace catalog import.
  - Added dynamic adaptive launcher icon switcher (`Studio Default`, `Obsidian Dark`, `Paper Light`) via manifest `<activity-alias>` components.

## [1.4.10] - 2026-12-28

### Added
- **Antigravity Projects & Conversations Sidebar (`AntigravitySidebarDrawer.kt`, `MainViewModel.kt`, `ProfileSettingsRepository.kt`, `AgentModels.kt`):** Added a 1:1 Antigravity-style `Projects` and collapsible `Conversations` drawer with real workspace project folders (`workspace/projects/<slug>/`), Android SAF folder projects (`Open Device Folder...`), project-scoped new conversations (`+`), compact relative timestamps (`now`, `5m`, `3d`), conversation archiving, and a `Group By` / `Sort By` / `Filters` / `Archived Only` popover.
- **Responsive DPI & Adaptive Layout (`StudioTokens.kt`, `Theme.kt`, `LocalAgentApp.kt`, `ChatComposerDock.kt`):** Added `StudioAdaptiveLayout` breakpoints across narrow (`<360dp`), standard, and expanded (`>=600dp`) displays with clamped `fontScale` density and single-inset IME/gesture-bar handling.
- **Consumer Settings & Permissions (`SettingsScreen.kt`):** Replaced the top-level Lab tab with a categorized **Settings** screen (Permissions, Appearance, Connected Tools & MCP, Backup & Storage, Updates & GitHub) and moved MCP tool testing, Safety & Reliability Evals, and Activity Traces into a collapsible **Advanced & Diagnostics** section.
- **Structured Rich + Plain Clipboard (`ClipboardFormatter.kt`, `MarkdownRenderer.kt`, `DiffCard.kt`):** Copies both cleanly spaced plain text and semantic HTML (`ClipData.newHtmlText`) for paragraphs, headings, nested lists, tables (including escaped `\|` pipes), blockquotes, and code blocks, and wraps card header chrome in `DisableSelection` so drag-selection never copies UI button labels.
- **Reversible Swipe-to-Delete & Undo (`MainViewModel.kt`, `LocalAgentApp.kt`, `FilesRagScreen.kt`, `SettingsScreen.kt`, `MainActivity.kt`):** Added Gmail-style swipe-to-delete, long-press actions, and an ID-scoped 6-second Undo snackbar for projects, conversations, notes, tasks, and RAG documents, with durable background flush on `onStop()`.
- **Secret-Free Model Runtime Awareness & File-Access Honesty (`LlmClient.kt`, `OpenAiCompatibleClient.kt`, `AnthropicMessagesClient.kt`, `FailoverLlmClient.kt`, `LlamaCppClient.kt`, `StudioTelemetrySheet.kt`, `VerifyNode.kt`, `FileTools.kt`, `HarnessPromptBuilder.kt`):** Tracks configured vs. API-reported model IDs, failover responders, sanitized endpoint hosts, and honest capability flags without exposing credentials, and enforces a pre-completion File-Access Honesty gate after failed file reads.

### Fixed
- **Permission Persistence, Files-OFF Shell Boundary & Backend Enforcement (`ProfileSettingsRepository.kt`, `ControlsNode.kt`, `AgentGraphEngine.kt`, `CodeExecutionTool.kt`, `FileAccessManager.kt`):** Persisted permission modes, tool toggles, and storage preferences across restarts; blocked shell/git tools and `code_exec` workspace file reads whenever **Files** access is turned off (while keeping pure JS compute available); synced updated policies on checkpoint resume; enforced fail-closed skill `allowed-tools` and `read-only` boundaries.
- **Streamlined Antigravity Chat Composer & Plus Menu (`ChatComposerDock.kt`, `ChatSheetsAndDialogs.kt`, `MultiModelComparisonCard.kt`):** Matched Antigravity's composer toolbar (`+`, Model selector, Permission mode, Mic, and right-arrow `→` Send button with `"In <Project>"` context), added `Create or Open Project` to the `+` menu, and fixed raw code-block copying inside multi-model comparison cards.
- **R8 Room/WorkManager Hardening & Shared SQLite WAL (`app/proguard-rules.pro`, `LocalAgentDbHelper.kt`, `AutomationWorker.kt`):** Explicitly pinned `<init>()` constructors on `RoomDatabase`, `WorkDatabase`, `WorkDatabase_Impl`, and `AutoMigrationSpec`, and unified foreground + `AutomationWorker` onto a shared WAL-enabled `LocalAgentDbHelper.getInstance(...)` singleton.

## [1.4.9] - 2026-12-27

### Fixed
- **Release R8 Startup Crash (`app/proguard-rules.pro`):** Added explicit R8 Full Mode keep rules for `androidx.room.RoomDatabase` subclasses (`androidx.work.impl.WorkDatabase_Impl.<init>()`), `androidx.work.ListenableWorker` / `InputMerger`, `androidx.startup.Initializer`, `ViewModel` constructors, and `kotlinx.serialization` enum helpers — fixing `NoSuchMethodException: androidx.work.impl.WorkDatabase_Impl.<init> []` in `InitializationProvider` on release APK launch.
- **Keystore Startup Resilience (`SecureSecretStore.kt`):** Added automatic key-reset recovery and safe fallback in `encryptText()` so OEM Keystore glitches during legacy secret migration never crash app startup.
- **Linux/macOS JVM Shell Fallback (`TerminalSessionManager.kt`):** Fall back to `/bin/sh` when `/system/bin/sh` is absent on desktop/CI JVM runners.

## [1.4.8] - 2026-12-27

### Added
- **Multimodal Vision & Camera Input (`ImageAttachmentHelper.kt`, `OpenAiCompatibleClient.kt`, `AnthropicMessagesClient.kt`, `ChatScreen.kt`, `ChatComposerDock.kt`, `ChatSheetsAndDialogs.kt`):**
  - Attach gallery photos or take live camera photos from the Chat `[+]` sheet; images are automatically downscaled (max 1280px) and JPEG-compressed on-device before base64 encoding.
  - Cloud vision providers serialize native `image_url` (OpenAI-compatible) and `image` base64 source blocks (Anthropic Messages API), while local text-only GGUF models gracefully notify the user.
- **Wave 3 Add-On Pack — Browser Web Clipper & Screenshot-to-Vision (`BrowserController.kt`, `BrowserScreen.kt`, `MainViewModel.kt`):**
  - Added `browser_screenshot` agent tool plus 1-tap **Clip to RAG** and **Snap** (attaches current WebView screenshot directly to the Chat composer) controls in the built-in Browser toolbar.
- **Upgraded Local RAG & Full-Text Chat Search (`LocalAgentDbHelper.kt` DB v4, `HybridRagEngine.kt`, `TokenBudgetManager.kt`, `FilesRagScreen.kt`, `LocalAgentApp.kt`):**
  - Added Unicode-aware embeddings (`[^\p{L}\p{N}_]+` + CJK/non-Latin character bigrams), compact binary `embedding_blob` BLOB storage, in-memory RAG chunk cache invalidated on ingest/delete, real offline `FlateDecode` (`Inflater`) PDF stream extraction (`Tj`/`TJ`), and named **RAG Collections** (`@rag:<collection>` pinning, `rag_delete` tool, and collection filter chips).
  - Added `chat_messages_fts` SQLite FTS4 full-text search across every message in sidebar chat search.
- **Wave 3 Add-On Pack — Portable Backup & Restore (`.zip`) (`BackupManager.kt`, `ControlLabScreen.kt`):**
  - Export and restore workspace `.harness/` files (memory, skills, personas, agents, hooks), non-secret metadata, and optional DB snapshot with path-traversal protection and explicit exclusion of raw API keys / Android Keystore secrets.
- **Power Dev Tools — Multi-Hunk LCS Diff, Regex/Glob Search, Expanded GitHub & Local Git (`FileTools.kt`, `FileAccessManager.kt`, `GitHubClient.kt`, `GitHubTools.kt`):**
  - Upgraded `UnifiedDiffGenerator` to true LCS multi-hunk unified diff generation, and upgraded `file_search` with `isRegex`, `glob`, `.gitignore` & binary-file skipping, `maxDepth`, `maxHits`, and surrounding `contextLines`.
  - Added `github_get_issue_or_pr`, `github_get_pr_diff`, `github_search_code`, `github_add_comment`, `github_list_commits`, plus workspace-contained read-only `git_status`, `git_diff`, and `git_log` tools.
- **Wave 3 Add-On Pack — Full MCP Streamable HTTP Compliance & Interactive Explorer (`McpClientManager.kt`, `ControlLabScreen.kt`):**
  - Full MCP handshake (`initialize` with `protocolVersion = "2025-03-26"`, `capabilities`, `clientInfo` + `notifications/initialized`), `Mcp-Session-Id` propagation, non-text MCP content formatting (`image`/`resource`), `resources/list` discovery (`mcp_list_resources`, `mcp_read_resource`), 1-tap server presets, and interactive Tool/Resource testing in Lab.
- **Wave 3 Add-On Pack — Scheduled Automations Lite (`AutomationWorker.kt`, `ControlLabScreen.kt`):**
  - Added WorkManager-backed periodic background routines (`GITHUB_REPO_WATCH`, `RAG_WORKSPACE_REINDEX`, `WORKSPACE_DIGEST`) strictly enforced under `SANDBOXED` read-only guardrails with notification summaries.

### Changed
- **R8 Release Shrinking & CI/Supply-Chain Hardening (`app/build.gradle.kts`, `app/proguard-rules.pro`, `.github/workflows/release.yml`, `.github/workflows/ci.yml`, `scripts/setup-llama-cpp.ps1`):**
  - Removed unused `navigation-compose` dependency, enabled R8 `isMinifyEnabled = true` and `isShrinkResources = true` for release builds with explicit keep rules for JNI, `kotlinx.serialization`, Rhino, and WorkManager.
  - Pinned `ggml-org/llama.cpp` to verified commit SHA `a7309679fed956cbe27856a5e013835b8c658db5`, gated official tag releases on `KEYSTORE_BASE64`, and expanded CI to run `testDebugUnitTest`, `lintDebug`, `assembleRelease`, and native `HAVE_LLAMA_CPP=1` compile verification.

## [1.4.7] - 2026-12-27

### Added
- **Wave 2 Add-On Pack — Android Share-to-AI & App Shortcuts (`MainActivity.kt`, `AndroidManifest.xml`, `res/xml/shortcuts.xml`):**
  - Receive Android `ACTION_SEND` shared text, URLs (auto-pinned as `@url`), and files from Chrome or any app straight into the Chat composer.
  - Added Home-screen App Shortcuts (`New Chat`, `Voice Ask`, `Quick Terminal`) plus custom Editorial Minimalist Studio vector Adaptive Launcher Icon (`ic_launcher_foreground.xml`, `ic_launcher_background.xml`).
- **Wave 2 Add-On Pack — Live Context, Speed & Cost Telemetry Sheet (`ui/screens/chat/StudioTelemetrySheet.kt`, `HarnessPromptBuilder.kt`):**
  - Tap the top-bar context `%` pill to inspect a stacked breakdown of `System + Persona`, `RAG`, `Tools`, and `History` tokens, recent `tok/s` / prefill latency spans, per-key Cloud API health/cooldowns, and 1-tap **Compact Chat** or **Prune Tools**.
- **Wave 2 Add-On Pack — Studio Personas & Floating Active-Run Pill (`core/skills/PersonaEngine.kt`, `ChatEmptyState.kt`, `LocalAgentApp.kt`):**
  - Added file-backed switchable system personas in `.harness/personas/` (*Studio Default*, *Coding Partner*, *Concise*, *Deep Researcher*, plus custom `.md` personas) injected into `HarnessPromptBuilder`.
  - Added a floating **Active-Run Pill** when browsing `Models` or `Lab` while an agent run streams in the background.
- **Wave 2 Add-On Pack — Power-Mobile Gestures & Message Bookmarks (`ChatTimeline.kt`, `ChatComposerDock.kt`, `ChatScreen.kt`, `LocalAgentApp.kt`):**
  - Swipe-left on any message (or tap **Quote**) to reply with an inline quote banner, long-press the Send button for a quick `Auto / Fast / Plan` style picker, and **Star/Bookmark** messages with a dedicated `Saved` filter in the sidebar drawer.

### Changed
- **100% Editorial Minimalist Studio Design System Parity & Clean Monolith Decomposition:**
  - Decomposed `ModelsScreen.kt` (1,190 lines) into `ui/screens/models/` (`InstalledModelsTab.kt`, `DiscoverModelsTab.kt`, `ProvidersHubTab.kt`), `AgentGraphEngine.kt` via `SnapshotRewindManager.kt` + `ToolExecutionBatcher.kt`, `AppContainer.kt` via `ProfileSettingsRepository.kt`, and `MainViewModel.kt` via `ChatSessionCoordinator`, `WorkspaceLabCoordinator`, `ModelsCoordinator`, and isolated `StreamingUiState`.
  - Migrated all remaining screens & components (`ModelsScreen`, `ControlLabScreen`, `FilesRagScreen`, `ModelRosterSheet`, `ComposerChipsBar`, `MarkdownRenderer`, `MultiModelComparisonCard`, `DiffCard`, `BrowserScreen`, `TerminalScreen`, and drawer) onto `StudioCard`, `StudioSectionHeader`, `StudioBadge`, `StudioSheetHeader`, `StudioRadii`, `StudioBorders`, `StudioSpacing`, and semantic terminal tokens.
  - Upgraded `MarkdownRenderer` with memoized inline span parsing, aligned GFM pipe table columns, strikethrough (`~~text~~`), and task-list (`- [x]` / `- [ ]`) rendering; virtualized `CodeArtifactReaderSheet` & `DiffCard` with keyed `LazyColumn`.

### Fixed
- **Main-Thread I/O & Streaming Recomposition Isolation (`MainViewModel.kt`, `StreamingUiState.kt`, `WorkspaceLabCoordinator.kt`):**
  - Moved `refreshAllState()` (deduplicating `listThreads()`/`listThreadMetadata()`/`listSavedCloudProfiles()`) and all SQLite/file mutations onto `Dispatchers.IO`, and isolated hot-path token/thinking deltas into `StreamingUiState` so root `LocalAgentApp` never recomposes per token.
  - Committed inference & LoRA sliders on `onValueChangeFinished` instead of writing `SharedPreferences` every frame, and added mtime-signature caching to `SkillEngine`, `CustomAgentRegistry`, and `PersonaEngine`.
- **UX, Accessibility & Lifecycle Fixes:**
  - Added `BackHandler` (close drawer / return to Chat), hoisted composer drafts into ViewModel so tab switches never wipe unsent text/chips, fixed TTS `UtteranceProgressListener` reset & Voice Dictation fallback toasts, fixed tall streaming auto-scroll jumping to top, fixed double IME/nav-bar padding, rebalanced 360dp composer bottom bar, made `MentionAutocompletePalette` scrollable, added delete confirmations (chats, `.gguf` models, API keys), replaced automatic clipboard snooping with an explicit `Paste` button, preserved `profileId`/`accountLabel`/`pinnedModels` on `ModelsScreen` Advanced Save, fixed Notes/Tasks uncheck & delete in Lab, added `ON_RESUME` permission refresh in `FilesRagScreen`, fixed `CodeArtifactReaderSheet` line-number copy exclusion, darkened `PaperAccent` to WCAG AA (`>= 5.8:1`), and separated `OledCodeBg` from `OledSurface`.

## [1.4.6] - 2026-12-27

### Added
- **Wave 1 Add-On Pack 1 — Security & Storage Health Card (`ControlLabScreen.kt`, `SecureSecretStore.kt`, `LocalAgentDbHelper.kt`, `GuardrailsEngine.kt`):**
  - Added hardware-backed **Android Keystore AES-256-GCM** `SecureSecretStore` migrating and encrypting all cloud API keys, GitHub PAT, Hugging Face token, and SQLite MCP auth headers (never persisting raw secrets in SharedPreferences or SQLite checkpoints).
  - Added Lab **Security & Storage Health** Studio card showing Keystore hardware status, Protected Harness Files guard status, live `SecurityAuditEvent` block log, SQLite v3 DB / WAL / `.harness/snapshots/` disk stats, 1-tap **Prune & Vacuum DB**, and confirmed **Reset All Secrets** with Keystore key rotation.
- **Wave 1 Add-On Pack 2 — Smart GGUF RAM Estimator & Quick Benchmark (`ModelsScreen.kt`, `ModelHubRepository.kt`, `LlamaCppBridge.kt`, `MainActivity.kt`):**
  - Added live `GgufRamEstimate` (`~X MB est. / Y MB free` with green/amber/red fit warnings) across Installed, Curated, and Hugging Face GGUF cards.
  - Added 1-tap **Benchmark** button on the active loaded local GGUF reporting live `prefill tok/s`, `decode tok/s`, and `kvMode`, plus `onTrimMemory` / `onLowMemory` auto-unload protection with a calm recovery banner.
- **Wave 1 Add-On Pack 3 — Granular File Rollback Inspector (`ChatScreen.kt`, `ChatSheetsAndDialogs.kt`, `LocalAgentApp.kt`, `AgentGraphEngine.kt`):**
  - Offloaded rollback snapshots to `.harness/snapshots/<threadId>/` with `>512 KB` skip warnings surfaced on rewind.
  - Added **File Snapshots** bottom sheet (accessible from Chat top bar `⋮` and the Rewind dialog) with per-file unified diff preview and 1-tap **Restore File** without rewinding the conversation.
- **Full DocumentFile SAF Virtual Filesystem (`FileAccessManager.kt`, `FileTools.kt`):**
  - Added `saf://<treeUriEncoded>/<relative/path>` resolution backed by `DocumentFile.fromTreeUri` across all 7 file tools (`file_list`, `file_glob`, `file_read`, `file_write`, `file_edit`, `file_search`, `file_delete`) with strict 2 MB read caps and traversal rejection.

### Fixed
- **SQLite v3 Scalability & Blob Crash Prevention (`LocalAgentDbHelper.kt`, `SqliteStores.kt`, `MainViewModel.kt`):**
  - Migrated SQLite schema v2 → v3 with lightweight `thread_summaries` (preventing 2 MB `CursorWindow` `SQLiteBlobTooBigException`), `AFTER DELETE` FTS5 sync trigger on `rag_chunks`, transactional checkpoint pruning (15/thread) & trace pruning (2,000 rows), and full checkpoint hydration on `openThread` / `resumeThread`.
- **Native `llama.cpp` JNI Stability & Local Inference Hardening (`llama_jni.cpp`, `LlamaCppBridge.kt`, `LlamaCppClient.kt`, `ToolSchemaParser.kt`):**
  - Eliminated UI-thread mutex stalls with lock-free `@Volatile` status mirrors, fixed `llama_token_to_piece` buffer truncation, wired atomic `abort_callback` cancellation + KV cleanup, prevented double-BOS & UTF-8 boundary slicing, added multi-token stop-sequence lookahead and `min_p`/repeat penalties, clamped cloud `contextLength`/`maxTokens` bleed on GGUF load, and rejected split GGUF shards / low-storage downloads.
- **Security Guardrails, SSRF & Network Transport Hardening (`GuardrailsEngine.kt`, `ControlsNode.kt`, `HookEngine.kt`, `WebResearchTools.kt`, `OpenAiCompatibleClient.kt`, `AnthropicMessagesClient.kt`, `GitHubClient.kt`, `AppUpdater.kt`, `AndroidOperatorTools.kt`, `CodeExecutionTool.kt`, `McpClientManager.kt`):**
  - Blocked plaintext `http://` credential leaks to non-LAN hosts, restricted `android_open_intent` to `https`/`http`/`mailto`, enforced manual redirect SSRF/egress checks and `r.jina.ai` auth-leak guards, added Protected Harness Files gate (`.harness/hooks.json`, `AGENTS.md`, skills/agents), deny-wins JSON-decoded hook regex matching, Rhino JS heap OOM guard, conservative MCP tool risk classification, and `.sha256` verification + full SemVer 2.0.0 comparison in `AppUpdater`.
- **Graph Engine, Multi-Agent, Terminal & Lifecycle Reliability (`AgentGraphEngine.kt`, `MultiAgentCoordinator.kt`, `TerminalSessionManager.kt`, `TermuxResultReceiver.kt`, `BrowserController.kt`, `BrowserScreen.kt`, `AgentRuntimeService.kt`, `MainViewModel.kt`, `MainActivity.kt`):**
  - Fixed swallowed `CancellationException` across graph/LLM/ViewModel flows, healed orphaned/unanswered tool messages on HITL rejection, persisted `selectComparisonVariant` ("Keep This Answer"), queued multiple parallel Team HITL approvals, fixed terminal process pipe deadlocks and quoted command tokenization, decoupled headless `WebResearchTools` from live `BrowserController`, fixed `WebView` disposal, added Android 15 `onTimeout` FGS safety + Android 13+ `POST_NOTIFICATIONS` polite request, and cleared `AgentRuntimeService.onStopRequested` in `MainViewModel.onCleared()`.

## [1.4.5] - 2026-12-27

### Added
- **Editorial Minimalist Studio Design System (`ui/designsystem/StudioTokens.kt`, `StudioPrimitives.kt`, `Theme.kt`):**
  - Replaced flat palettes with warm **Obsidian Dark** (`#121211`), tactile **Warm Paper Light** (`#FAF9F6`), and **OLED Pure Black (`#000000`)** themes plus `System` auto-switching (`ThemePreference.OLED`).
  - Added reusable Studio primitives (`StudioCard`, `StudioSectionHeader`, `StudioBadge`, `StudioPulsingDot`, `StudioSheetHeader`) and dynamic Light/Dark Android status & navigation bar contrast sync (`WindowCompat.getInsetsController`).
- **Modular Chat Workspace Architecture (`ui/screens/chat/`):**
  - Refactored the 2,053-line `ChatScreen.kt` monolith into clean, cohesive modules: `ChatEmptyState.kt` (minimal centered hero + 2×2 starter intent cards), `ChatTimeline.kt` (generous `15sp/23sp` editorial prose + calm auto-collapsing pulsing activity pill), `ChatActionCards.kt`, `ChatComposerDock.kt`, and `ChatSheetsAndDialogs.kt` (thumb-zone Command Dock with Models/Lab/Overlay shortcuts).
- **v1.4.5 Studio UX Add-Ons (`ChatScreen.kt`, `ChatComposerDock.kt`, `ChatTimeline.kt`, `CodeArtifactReaderSheet.kt`, `MarkdownRenderer.kt`, `DiffCard.kt`):**
  - **Full Tactile Polish Pack:** Subtle Studio haptics on send/stop/copy/approve/theme changes, floating **Scroll-to-Bottom** pill when scrolled up, pulsing live agent indicators, and smooth `Crossfade` tab transitions in `LocalAgentApp.kt`.
  - **Hands-Free Voice Pack:** 1-tap **Voice Dictation** mic (`RecognizerIntent.ACTION_RECOGNIZE_SPEECH`) in the composer + 1-tap **Read-Aloud** (`TextToSpeech` with `stripMarkdownForSpeech`) toggle under assistant replies.
  - **Full-Screen Code & Diff Reader Sheet (`CodeArtifactReaderSheet.kt`):** Tap **Expand** on any code block or unified diff to read in a 2-axis scrollable line-numbered canvas with 1-tap `Copy All` and `Save File` to workspace.

## [1.4.4] - 2026-12-27

### Added
- **Native Anthropic Messages API Transport (`AnthropicMessagesClient.kt`, `OpenAiCompatibleClient.kt`):**
  - Added full native Anthropic `/v1/messages` client (`x-api-key`, `anthropic-version: 2023-06-01`, top-level `system`, alternating `tool_use` / merged `tool_result` blocks, and SSE `text_delta` / `thinking_delta` / `input_json_delta` streaming) auto-dispatched whenever an `api.anthropic.com` / `sk-ant-` profile is active.
- **Same-Model XML `<tool_call>` Fallback & Streaming Token Usage (`OpenAiCompatibleClient.kt`, `FailoverLlmClient.kt`):**
  - Automatically retries once on the **same model** using XML `<tool_call>` prompt mode when a cloud/free model (e.g. Gemma 3 / DeepSeek-R1 `:free`) returns HTTP 400/422 `"tools not supported"`, and rotates via `FailoverLlmClient` if that also fails.
  - Enabled `stream_options.include_usage` (with automatic retry fallback for legacy LAN servers) and `response_format: json_object` when `requireJson = true`.
- **Hybrid Multi-Agent Team Decomposition, Parent Checkpoint Persistence & Coordinated HITL Resume (`MultiAgentCoordinator.kt`, `AgentGraphEngine.kt`, `MainViewModel.kt`, `AgentModels.kt`):**
  - Team mode now preserves prior parent conversation history, persists full parent checkpoints across restarts, runs fast LLM JSON task decomposition on Cloud/LAN (with automatic keyword fallback on local GGUF), and supports parent-coordinated `resumeTeamApproval` so approving a specialist completes, synthesizes, and persists the full parent Team turn.
- **Authenticated External MCP Servers & Per-Server Health Diagnostics (`McpClientManager.kt`, `LocalAgentDbHelper.kt`, `SqliteStores.kt`, `ControlLabScreen.kt`):**
  - Added optional `Bearer Token / Auth Header` support (`DB_VERSION` 1 → 2 lossless `ALTER TABLE` migration), Streamable HTTP SSE JSON-RPC response parsing, and live per-server `McpServerHealth` (`OK · N tools` or exact error) with a `Sync` button in the Lab screen.

### Fixed
- **Local GGUF & XML `<tool_call>` Swallowing Bug (`StreamTagParser.kt`):**
  - Fixed `StreamTagParser.stripThinkingTags` silently discarding `<tool_call>...</tool_call>` blocks before `ToolSchemaParser.extractToolCalls` could parse them (affecting both on-device `llama.cpp` GGUF and cloud XML-tool fallback turns).
- **Turn-2+ Orphaned Tool-Call HTTP 400 Crash (`MainViewModel.kt`, `AgentGraphEngine.kt`, `TurnTimelineGrouper.kt`):**
  - Preserved pure tool-call `ASSISTANT` messages in UI state & canonical checkpoint history, added `AgentGraphEngine.sanitizeToolMessageHistory` defense-in-depth for legacy corrupted threads, and prevented blank `Activity` cards from flickering before tool results arrive.
- **OkHttp SSE Cancellation Leak & Ghost Auto-Resume on Stop (`OpenAiCompatibleClient.kt`, `AnthropicMessagesClient.kt`, `AgentGraphEngine.kt`, `MainViewModel.kt`):**
  - Wired immediate `call.cancel()` on coroutine cancellation so tapping **Stop** aborts cloud streams immediately instead of hanging up to 120s.
  - Added `GraphRunStatus.STOPPED` and `AgentGraphEngine.markThreadStopped` to preserve partial streamed prose/thinking (`*(stopped)*`) and prevent reopening a stopped thread from auto-restarting it.
- **HITL Resume Model Override Preservation (`AgentGraphEngine.kt`, `AgentModels.kt`):**
  - Persisted `activeLlmConfigOverride` on `AgentGraphState` so resuming after HITL approval keeps the turn's `@model` chip or Plan/Act role-routed model.
- **Browser Page-Load Race Condition & Multi-Line JS Escaping (`BrowserController.kt`):**
  - `browser_open` now awaits `onPageFinished` (with safe timeout) so immediate `browser_read_page` reads the loaded DOM, and `clickElement`/`fillInput` encode arguments with `JsonPrimitive` literals so quotes/newlines never break injected JS.

## [1.4.3] - 2026-12-26

### Added
- **On-Device Sandboxed JavaScript Runtime (`CodeExecutionTool.kt`, `ControlsNode.kt`, `AppContainer.kt`):**
  - Added `code_exec` powered by Mozilla Rhino (`org.mozilla:rhino:1.7.15`) in Android ART-safe interpreted mode (`optimizationLevel = -1`) with a deny-all `ClassShutter`, `initSafeStandardObjects`, hard instruction-count & wall-clock timeout aborts, bounded `console.log`/`print`, and sandboxed `readWorkspaceFile`/`listWorkspaceFiles` helpers.
  - Auto-allowed in `Balanced` mode (zero OS/network/write access) while gated in `Sandboxed` mode.
- **Pre-Completion Verification Gate & Executable Syntax Hooks (`VerifyNode.kt`, `HookEngine.kt`, `AgentGraphEngine.kt`):**
  - Upgraded `HookEngine` (`.harness/hooks.json` v2) with deterministic `PostToolUse` `validate_syntax` and `OnStop` `validate_edited_files` / `check_plan` hooks that verify `.json` and `.xml` syntax outside LLM discretion.
  - Added `VerifyNode.verifyBeforeCompletion` in `AgentGraphEngine` to catch broken edited files or unfinished agent-managed plan steps once before accepting `GraphRunStatus.COMPLETED`.
- **Graceful Budget Wind-Down & Per-Run Token Ceiling (`AgentGraphEngine.kt`, `PermissionModels.kt`):**
  - Productive multi-step runs that reach `maxSteps`, `recursionLimit`, or `maxRunTokens` now execute one final tool-free synthesis turn (`[Harness Budget Wind-Down]`) instead of discarding accumulated progress.
- **Searchable, Deduplicated & Prunable Memory + Scratch GC (`HarnessMetaTools.kt`, `HarnessPromptBuilder.kt`, `TokenBudgetManager.kt`):**
  - Added `memory_search` and `memory_forget` tools plus cosine/exact deduplication and category tagging on `memory_save`.
  - Replaced blind 2000-char memory truncation with relevance-ranked + recency-aware `HarnessPromptBuilder.loadRelevantMemory`.
  - Added automatic `.harness/scratch/` garbage collection (`TokenBudgetManager.pruneScratchDir`).
- **Intra-Turn Observation Masking, Structured Compaction & Skill Frontmatter Scoping (`ContextEngineer.kt`, `TokenBudgetManager.kt`, `SkillEngine.kt`, `MainViewModel.kt`):**
  - `ContextEngineer.maskStaleToolObservations` now also condenses older tool outputs inside long single turns (keeping the newest 3 active tool observations full-detail) and supports optional `progressiveCloudTools`.
  - Upgraded `TokenBudgetManager.compactMessages` to structured semantic summaries (`Goals`, `Modified files`, `Tools run`, `Decisions/Findings`, `Prior errors`).
  - `SkillEngine` now parses YAML `allowed-tools`, `read-only`, and `model` frontmatter and enforces them automatically in `MainViewModel` & `AgentGraphEngine`.
- **Subagent Depth Guard & Multi-Agent Supervisor Synthesis (`AgentGraphEngine.kt`, `HarnessMetaTools.kt`, `MultiAgentCoordinator.kt`):**
  - Enforced `MAX_SUBAGENT_DEPTH = 2` to prevent infinite recursive `delegate_subagent` loops.
  - Added an LLM Supervisor Synthesis pass in `MultiAgentCoordinator` to unify parallel specialist reports into a single deduplicated answer with collapsible raw reports.
- **Project Micro-Versioning Rule (`AGENTS.md`):** Locked micro-versioning convention (`1.4.2` → `1.4.3`) for future sessions.

### Fixed
- **Terminal Sandbox Hardening (`TerminalSessionManager.kt`, `EvalSuite.kt`):**
  - Enforced workspace containment on `resolveChild` and `cd` so built-in terminal commands cannot escape the workspace unless All Files Access is enabled.
  - Hardened `isSafeUtilityCommand` to reject shell metacharacters (`;`, `&`, `|`, `` ` ``, `$(`, `>`, `<`) and `..`/absolute paths from bypassing `Balanced`-mode HITL approval, and scrubbed sensitive env vars (`API_KEY`, `SECRET`, `TOKEN`, `PASSWORD`) from child shell processes.
- **KV-Cache Stability (`HarnessPromptBuilder.kt`):** Switched pinned `buildEnvironmentSnapshot` from minute-precision `yyyy-MM-dd HH:mm` to date-only `yyyy-MM-dd` and moved volatile memory/plan/RAG blocks to the tail so `llama.cpp` and cloud prompt caches stay warm across turns.
- **Agent-Managed Plan Overwrite Bug (`VerifyNode.kt`, `HarnessMetaTools.kt`, `AgentGraphEngine.kt`):** Stopped `VerifyNode` from prematurely marking agent-managed `update_plan` steps `COMPLETED` on every read/search tool call; fixed `update_plan` revision incrementing and added `.harness/plans/<threadId>.md` persistence.

## [1.4.2] - 2026-12-26

### Added
- **Universal 14-Provider Multi-Key Cloud Roster & API Key Efficiency (`CloudProviderCatalog.kt`, `ProviderHealthTracker.kt`, `ModelRosterSheet.kt`):**
  - Expanded provider catalog from 8 to **14 presets** (added **Anthropic `sk-ant-`**, **Mistral Free**, **SambaNova Free**, **DeepSeek**, **xAI `xai-`**, and **Fireworks `fw_`**) with automatic Paste-Key prefix detection and multi-key storage per provider (100% backward-compatible with existing saved keys).
  - Added **1-Tap "Get Free Key"** chips inside `[✦ Model ▾]` opening signup pages right in the in-chat Live Browser overlay plus **Clipboard API-Key Auto-Detect** ("Connect detected key" in 1 tap).
  - Added `ProviderHealthTracker` (`Retry-After` 429 cooldown skipping & per-key request/latency stats) integrated into `FailoverLlmClient`, plus inline live `/models` star-pinning (`☆ / ★`).
- **Plan / Act / Subagent Role-Based Multi-API Routing (`AppContainer.kt`, `MainViewModel.kt`, `ModelRosterSheet.kt`):**
  - Optional role bindings let a reasoning model power `/plan` & `/grill-me`, a fast model execute `Act / Proceed` turns, and a dedicated fast/free tier power `delegate_subagent` workers (defaulting cleanly to Active Model).
- **Antigravity Chatbox Chips, Full `@`-Context Pinning & Parallel Multi-Model Arena (`ComposerChipsBar.kt`, `ContextPinResolver.kt`, `MultiModelComparisonCard.kt`):**
  - Stack multiple `/skills` (`/grill-me` + `/plan` together) and pin `@model`, `@file`, `@folder`, `@browser`, `@terminal`, `@url:<link>`, `@rag`, and `@memory` as removable chips inside the composer card and Gemini Start Screen.
  - Attaching **1 `@model` chip** runs the full tool-calling agent on that model for the turn; attaching **2+ `@model` chips** executes them concurrently and renders a **Tabbed Multi-Model Comparison Card** with **`Keep This Answer`** (plus a gentle warning when 2+ models share 1 free key).
  - Multi-Agent Team mode now distributes specialists round-robin across ready Cloud API models.
- **Antigravity `/plan` Proceed Gate, Progressive Skill Disclosure, `.claude/` Compat & Rule Hooks (`SkillEngine.kt`, `CustomAgentRegistry.kt`, `HookEngine.kt`, `ControlsNode.kt`, `HarnessMetaTools.kt`):**
  - `/plan` enforces read-only inspection while gating mutating edits until the user taps **`Proceed with Plan`** on `PlanChecklistCard`.
  - Added compact **Progressive Skill Disclosure** index + `use_skill(command)` tool, auto-discovery for `.agents/skills/`, `.claude/skills/`, `.harness/agents/`, and `.claude/agents/` (with YAML `model:` routing), and deterministic `.harness/hooks.json` `PreToolUse` / `PostToolUse` rules.
- **Top-Bar Live Context Window Meter (`LocalAgentApp.kt`, `MainViewModel.kt`):**
  - Compact color-coded token usage pill (`%`) in the Chat header with 1-tap `/compact` and an automatic `88%` compaction guard, keeping narrow mobile composer bars spacious.

## [1.4.1] - 2026-12-25

### Added
- **Context-Engineered Web Extraction & Anti-Bot Reader Fallback (`WebResearchTools.kt`):**
  - Extracts structured OpenGraph / Product `<meta>` tags and `<script type="application/ld+json">` (`Product`, `Offer`, prices, currency, availability, brand, ratings) *before* stripping `<head>` and `<script>`, pinning `[STRUCTURED PAGE FACTS]` at the top of fetched pages.
  - Prunes `<nav>`, `<footer>`, and `<aside>` boilerplate and reranks passages against `focusQuery` via `LocalEmbedder` (with numeric/currency weighting for price/spec queries) while preserving document order.
  - Sends realistic mobile browser `Sec-Fetch-*` navigation headers and automatically falls back to `r.jina.ai` Markdown Reader when a site returns bot-WAF `HTTP 401/403/418/429/503` (such as WooCommerce `HTTP 418`) or an empty client-JS SPA shell.
- **Multi-Query `web_search` & Compound `deep_research` Power Tool (`WebResearchTools.kt`, `SkillEngine.kt`):**
  - `web_search` now accepts a parallel `queries` array with `LocalEmbedder` deduplication & reranking.
  - Added `deep_research(topic, queries, maxPages, saveToRag)` to fan out multi-angle searches and concurrent top-page fetches into a single cited **Deep Research Dossier** (with optional 1-flag local RAG indexing).
- **True Parallel Read-Only Tool Execution & Stale-Turn Observation Masking (`AgentGraphEngine.kt`, `ContextEngineer.kt`):**
  - `AgentGraphEngine` now runs batches of approved `READ_ONLY` / `NETWORK_READ` tool calls concurrently via `async/awaitAll`.
  - `ContextEngineer.maskStaleToolObservations` condenses oversized tool outputs from earlier completed turns into compact high-signal digests (preserving titles, URLs, structured prices/facts, and scratch pointers) while keeping the active turn 100% full-detail.
- **Clickable `Sources` Citation Strip (`TurnTimelineGrouper.kt`, `ChatScreen.kt`):**
  - Automatically extracts unique web domains visited during a turn and renders clickable **Sources** pills under assistant replies that open straight into the in-chat Live Browser overlay.

### Fixed
- **Calm Self-Recovered `Activity` Cards (`TurnTimelineGrouper.kt`, `ChatScreen.kt`):** Intermediate tool errors (such as a recovered `HTTP 418`) no longer paint the entire `Activity` accordion red or force it expanded when the turn succeeds (`"5 tool steps (1 recovered)"` stays calm and collapsed).
- **Model Pill Label (`ChatScreen.kt`):** Preserves full `openrouter/free` in the composer model pill instead of truncating to `free`.

## [1.4.0] - 2026-12-25

### Fixed
- **False-Positive `delimiter_breakout` Indirect Prompt Injection Warnings (`AgentGraphEngine.kt`):** Now scans raw *unframed* tool output before wrapping it in `<untrusted_data>...</untrusted_data>`, eliminating false-positive red banners on normal GitHub and web searches while still catching real indirect prompt injections.
- **GitHub Hallucination & 24/24 Empty-Search Recursion Loops (`VerifyNode.kt`, `HarnessPromptBuilder.kt`):** Added strict anti-hallucination and web-vs-GitHub routing rules plus an empty-result loop breaker that pivots to `web_search` or `ask_user` after 2 consecutive empty searches.

### Added
- **Real Headless Web Search & Page Fetch Directly Inside Chat (`WebResearchTools.kt`):**
  - Added OkHttp-backed `web_search` (DuckDuckGo HTML + Instant Answer fallback) and `web_fetch` (clean HTML readability text extraction) so the agent searches the live web for products, specs, and docs directly from Chat without requiring a separate Browser tab to be open.
- **File-Backed Antigravity / Claude-Style Skill Engine & `/` Command Palette (`SkillEngine.kt`, `ChatScreen.kt`):**
  - Auto-seeds `AGENTS.md` and editable skills in `.harness/skills/` (`/grill-me`, `/plan`, `/research`, `/customize`, `/review`, plus built-in `/compact`) and auto-discovers any custom `.md` skills you add.
  - Added a live `/` Slash Command Autocomplete Palette and dedicated `/` skill button right in the composer.
- **Pure Chat-First Architecture & Live Contextual Tool Overlays (`LocalAgentApp.kt`, `InChatToolSheets.kt`):**
  - Simplified sidebar navigation to **Chat**, **Models**, and **Lab** (Hick's Law).
  - Browser, Built-in CLI, and Workspace Files & RAG now open on demand as live interactive Bottom Sheet overlays directly from inline tool cards, clickable Markdown links, the empty-state dock, or `[+]`.
- **UI/UX Laws & Readability Polish (`TurnTimelineGrouper.kt`, `MarkdownRenderer.kt`, `ChatScreen.kt`):**
  - **Miller's Law:** Grouped multi-step intermediate Thought + Tool calls into one clean collapsible `Activity · N steps` card while keeping unified diffs and plan checklists surfaced cleanly.
  - **Jakob's Law:** Wrapped all assistant replies, user bubbles, thoughts, and code blocks in `SelectionContainer` for native Android highlight-to-copy, plus clickable URLs opening the in-chat Browser sheet and wider non-clipping Markdown tables.
  - **Fitts's & Proximity Laws:** Upgraded `ask_user` quick-replies to full-width stacked numbered touch cards with a `Recommended` pill (fixing horizontal text clipping), bumped composer thumb targets to `40–42dp`, and tightened intra-turn vs inter-turn spacing.

## [1.3.0] - 2026-12-25

### Added
- **Paste-Key-Only Quick Connect (`CloudProviderCatalog.kt`, `ModelsScreen.kt`, `ChatScreen.kt`):**
  - Paste **only an API key** (no Base URL or Model ID required!) in **Models → Providers** or right inside the chatbox **`[✦ Model ▾]`** sheet.
  - Auto-detects provider from key prefix (`sk-or-v1-` OpenRouter, `AIza` Google Gemini, `gsk_` Groq, `csk-` Cerebras, `ghp_`/`github_pat_` GitHub Models, `nvapi-` NVIDIA NIM Direct, `sk-proj-`/`sk-` OpenAI), auto-configures the best working model & URL, tests live, and tucks Model/Base URL/LAN fields cleanly under a collapsible **Advanced** section.
- **Same-Key Smart `404`/`429` Auto-Recovery (`FailoverLlmClient.kt`, `AppContainer.kt`):**
  - Treats upstream `HTTP 404` / `"Provider returned error"` (such as dropped upstream `:free` backends) as failover-worthy.
  - Automatically falls back to healthy backup models on the **same API key first** (e.g., `openrouter/free`, `gemini-2.5-flash-lite`, `llama-3.1-8b-instant`) before rotating to other connected providers or offline local GGUF.
- **Full Harness Rewind with File-Edit Rollback (`AgentGraphEngine.kt`, `ChatScreen.kt`):**
  - Captures lightweight pre-edit workspace snapshots before `file_edit`, `file_write`, and `file_delete` mutations.
  - Rewinding any turn lets you choose **Rewind Chat & Restore File(s)** (restoring modified files and removing newly created ones, like Claude Code `/rewind`) or **Rewind Chat Only**.
- **Complete Conversation Management & Per-Message Controls (`LocalAgentApp.kt`, `ChatScreen.kt`, `MainViewModel.kt`):**
  - **Assistant Replies:** Compact `Copy · Retry · Rewind` action row underneath every reply.
  - **User Bubbles:** Tap any user bubble to reveal `Copy · Edit & Re-run · Rewind`.
  - **Chat Top Bar (`⋮`):** `Undo Last Turn`, `Copy Full Chat (.md)`, `Share Chat`, `Rename Chat`, and `Delete Chat`.
  - **Sidebar (`Recent Chats`):** Live search filter, **Pin / Unpin** (pinned chats float to top), **Rename**, **Copy Markdown**, and **Delete**.

## [1.2.1] - 2026-12-25

### Fixed
- **OpenRouter & Cloud Base URL Auto-Normalization (`OpenAiCompatibleClient.kt`):** Automatically normalizes misconfigured provider URLs (e.g., `https://openrouter.ai`, `https://openrouter.ai/v1`, trailing `/chat/completions`, or copied model webpage URLs → `https://openrouter.ai/api/v1`; plus Groq, Gemini, and Cerebras shortcuts) so requests never hit Vercel HTML pages (`<!DOCTYPE html>`).
- **Clear HTML-vs-JSON Error Reporting & OpenRouter Inline SSE Errors:** Replaces raw `JsonDecodingException` on HTML pages with actionable Base URL guidance, and detects inline HTTP 200 SSE `{"error":{"code":429,...}}` frames so `FailoverLlmClient` immediately rotates to your next configured free provider.

### Added
- **Live OpenRouter `:free` Sorting & Filter (`ModelsScreen.kt`, `CloudProviderCatalog.kt`):** `GET /models` now sorts `openrouter/free` and `:free` models first, adds a **Free only** filter chip (showing up to 40 free models), and updates curated OpenRouter defaults to live free models including `openrouter/free`, `nvidia/nemotron-3-ultra-550b-a55b:free`, `nvidia/nemotron-3.5-lightning:free`, `z-ai/glm-5.3:free`, and `scaledown/toolcall:free`.

## [1.2.0] - 2026-12-25

### Added
- **Built-in Free Cloud Hub (`CloudProviderCatalog.kt`, `ModelsScreen.kt`):**
  - 1-tap presets for **Google AI Studio (Gemini Free Tier)**, **Groq Cloud (300+ tok/s LPU)**, **OpenRouter (`:free` models)**, **Cerebras Cloud (1,500+ tok/s)**, **GitHub Models (free with GitHub PAT)**, and **Custom LAN / Ollama / LM Studio**.
  - Added masked API key inputs, direct **"Get Free Key ↗"** browser links, curated tool-calling model quick chips, live `GET /models` fetcher (`Models` button), and a **Test** connection latency checker (`OpenAiCompatibleClient.kt`).
- **Smart Auto-Failover Chain (`FailoverLlmClient.kt`):**
  - Automatically rotates to the next configured free cloud provider when hitting **HTTP 429 (rate limit)**, **HTTP 5xx**, or network errors — surfacing a live status notice without splicing streamed tokens.
  - Optional **Offline Local GGUF Fallback** automatically falls back to your loaded `.gguf` model when your phone has no internet connection.
- **Full Persistence & Cloud Context Unlock (`AppContainer.kt`, `AgentGraphEngine.kt`):**
  - Active engine config (`LlmConfig`) and every saved cloud provider profile + API key now persist across app restarts.
  - Cloud mode automatically unlocks full **32K–128K context** and up to **4,096–8,192 max output tokens** (removing the local 2048-token cap while keeping local GGUF lean).
- **Instant 1-Tap Cloud Switcher in Chatbox (`ChatScreen.kt`):**
  - All configured Free Cloud presets now appear directly inside the composer's **`[✦ Model ▾]`** sheet for instant switching between cloud APIs and local `.gguf` models.

## [1.1.0] - 2026-12-25

### Added
- **Dual-Tier Production Agent Harness Architecture:**
  - **Unified Single-Stream Loop (`AgentGraphEngine.kt`):** `AUTO` and `FAST` modes start directly at `AGENT` without a separate upfront `PLAN` LLM call, preserving 100% of `llama.cpp`'s KV prompt cache across turns while supporting inline planning via `update_plan` (and explicit upfront planning in `PLANNING` mode).
  - **Dual-Tier Operator Prompt Contract (`HarnessPromptBuilder.kt`):** KV-pinned static behavioral rules (`Inspect → Act → Verify → Report`), dynamic environment snapshot (`cwd`, top-level files, permission mode, timestamp), and automatic `AGENTS.md` + `.harness/memory.md` injection.
  - **Live Stream Tag State-Machine (`StreamTagParser.kt`):** Routes `<think>` / `<thought>` reasoning into a live collapsible Thought card and suppresses raw `<tool_call>` XML during streaming while showing a live `Running <tool>...` indicator.
  - **Real OpenAI-Compatible SSE Streaming (`OpenAiCompatibleClient.kt`):** Streams live `delta.content`, `delta.reasoning_content`, and incremental `delta.tool_calls` over `text/event-stream` for LAN/Cloud endpoints.
- **Native GGUF Templates, GBNF Repair & Context Reliability:**
  - Added `nativeApplyChatTemplate` (`llama_model_chat_template`) and optional GBNF grammar sampling (`llama_sampler_init_grammar`) in `llama_jni.cpp` for 1-shot malformed tool-JSON retries.
  - Upgraded `ContextEngineer` with core-always-on + `LocalEmbedder` semantic tool routing for natural prompts and `TokenBudgetManager` with Head/Tail tool-output spilling (`.harness/scratch/`) plus atomic `(assistant.toolCalls ↔ tool)` pair-safe compaction.
- **Surgical Workstation, Meta & Android Operator Tools:**
  - Line-numbered/ranged `file_read`, ambiguity-guarded unified-diff `file_edit`/`file_write`, and `file_glob`.
  - Harness meta-tools: `update_plan`, `delegate_subagent`, `ask_user`, and `memory_save`.
  - Native Android operator tools: `clipboard_read`, `clipboard_write`, `android_share`, `android_open_intent`, and `[+]` phone file attachments.
- **Inline Chronological Timeline UI, Full Markdown & Smart HITL (`ChatScreen.kt`, `MarkdownRenderer.kt`, `DiffCard.kt`):**
  - Persisted per-turn timeline with collapsible Thought cards, inline expandable Tool & Unified Diff cards (with 1-tap jump to `Shell` / `Web` / `Files`), interactive `ask_user` quick-reply chips, full Compose Markdown (headings, lists, tables, blockquotes, inline styles), and Smart HITL cards (pre-approval unified diff, JSON argument editor, rejection note, and `"Allow for this chat"`).
- **Background Foreground Service & Bidirectional Termux Bridge:**
  - Added `AgentRuntimeService` (`FOREGROUND_SERVICE_DATA_SYNC`) with live progress & Stop notification so runs survive app-switching.
  - Added `TermuxResultReceiver` + `termux_exec` capturing real `stdout`, `stderr`, and `exitCode` via `RUN_COMMAND_PENDING_INTENT`.

### Fixed
- **Multi-Turn GGUF Tool Blindness:** `LlamaCppClient` now re-serializes `assistant.toolCalls` as `<tool_call>` blocks in history and merges tool specs into a single system prompt.
- **System-Prompt Front-Clipping Bug:** `llama_jni.cpp` now preserves the pinned system prefix tokens on context overflow instead of erasing tokens from the start of the prompt.
- **Local Multi-Agent KV Contention:** `MultiAgentCoordinator` runs specialists sequentially on single-context `LOCAL_GGUF` models while preserving parallel execution on LAN/Cloud APIs.

## [1.0.7] - 2026-12-25

### Added
- **On-Device Native Speed Boost (ARMv8.2 SIMD + Flash Attention + Q8_0 KV Cache):**
  - Enabled `GGML_CPU_ARM_ARCH=armv8.2-a+dotprod+fp16` (strictly guarded to `arm64-v8a` so `x86_64` Universal APK builds cleanly) plus `GGML_CPU_REPACK=ON` in `CMakeLists.txt`.
  - Enabled `LLAMA_FLASH_ATTN_TYPE_ENABLED` with `GGML_TYPE_Q8_0` K/V cache quantization in `llama_jni.cpp` (gracefully falling back to `F16 + Auto FA` if a model architecture rejects quantized KV cache) and `load_mode = LLAMA_LOAD_MODE_MMAP`.
- **Auto Big-Core CPU Topology & Split Prefill/Decode Threads (`DevicePerfTuner.kt`):** Detects mobile big.LITTLE core frequencies to assign performance cores to token decode (`n_threads`) and all-minus-one cores to prompt prefill (`n_threads_batch`). Added a `Prefill Threads` slider in **Models → Providers**.
- **Performance Presets (`Fast / Balanced / Quality`):** Defaults to **Balanced** (`n_ctx = 2048`, `maxTokens = 768`, auto big-core threads) with one-tap preset switching in **Models → Installed** that seamlessly reloads the active `.gguf` model.
- **Live Speed Telemetry in Chat & Traces:** Measures native `prefill_ms`, `gen_tokens`, `gen_ms`, `tokens_per_sec`, and `kv_mode`, surfacing live `tok/s · prefill ms · cache` metrics right inside the Chat `Thought` accordion and OpenTelemetry spans.
- **Fast on Phone Discover Badges:** Highlighted the 1B–3B mobile sweet-spot models (`Gemma 3 1B`, `Qwen 2.5 1.5B`, `Qwen 2.5 3B`, `Llama 3.2 3B`) with a green `"Fast on Phone"` badge in **Models → Discover**.

## [1.0.6] - 2026-12-25

### Fixed
- Replaced removed `llama_clear_adapter_lora(g_ctx)` with `llama_set_adapters_lora(g_ctx, nullptr, 0, nullptr)` for current upstream `ggml-org/llama.cpp` API compatibility (completes `v1.0.5` release cleanly).

## [1.0.5] - 2026-12-25

### Fixed
- **Critical `llama_decode failed on prompt` Fix:** Added chunked `n_batch = 512` (`n_ubatch = 512`) prompt prefill in `llama_jni.cpp` so prompts longer than the batch size never overflow `llama_decode`, with cancellation checks inside the prefill loop and detailed error diagnostics (`rc`, `pos`, `chunk`, `total`, `ctx`).
- **Crash-Proof UTF-8 Streaming:** Switched native JNI streaming from `NewStringUTF` to raw `jbyteArray` (`onTokenBytes` + `nativeGenerateBytes`) backed by `IncrementalUtf8Decoder` in Kotlin, preventing Android ART Modified UTF-8 crashes on split emojis/multi-byte BPE tokens.
- Stopped emitting raw control tokens (`special = false`) and added clean stop-sequence trimming (`<|im_end|>`, `<end_of_turn>`, `<|eot_id|>`).
- Replaced deprecated `LocalClipboardManager` with Android `ClipboardManager` (zero compiler warnings).

### Added
- **Skill 1 — Context Engineering (`ContextEngineer.kt`):** Clean ordered prompt packing (`System Prompt → Top-3 Relevant RAG Docs → Relevant Tool Schemas → Deduplicated History → Question`), omitting all 27 tool schemas on pure chat like `"hello"`. Toggleable in `[+]` (`Smart Auto Context`).
- **Skill 8 — Real KV-Cache Prompt Caching:** Reuses longest common KV-cache prefix across turns via `llama_memory_seq_rm` (gracefully falling back on hybrid architectures), reporting `cached_tokens` and `prefill_tokens` in OpenTelemetry traces. Toggleable in `[+]` (`KV Prompt Cache`).
- **Skill 9 — Optional LoRA `.gguf` Adapter Support:** Import and apply domain LoRA adapters with adjustable scale (`0.2..1.5`) directly inside **Models → Installed**.

## [1.0.4] - 2026-12-25

### Fixed
- **Critical Android ICU Regex Crash (`ToolSchemaParser`):** Escaped literal closing braces `(\\{.*?\\})` in `ToolSchemaParser.kt` and `LlmClient.kt` (Android's ICU regex engine throws `PatternSyntaxException` on unescaped `}`, which caused `Run stopped: com.localagent.app.core.llm.ToolSchemaParser` on the first real `llama.cpp` inference).
- Improved graph runtime error reporting to include exception type and root cause.

### Added
- **Full Google Antigravity Mobile Layout:** Replaced bottom 6-tab bar with a slide-out left sidebar (`ModalNavigationDrawer`) containing `+ New Chat`, Workspace navigation (`Chat`, `Shell`, `Web`, `Files`, `Models`, `Lab`), **Recent Chats** history from SQLite checkpoints, active model shortcut, and quick theme cycle button — plus a shared minimal Antigravity top bar.
- **Live Token Streaming:** `RetryingLlmClient.streamGenerate` and `AgentGraphEngine` now stream live tokens directly from `llama.cpp` with a `Thinking...` → live `▍` cursor experience.
- **Smart `Auto / Fast / Planning` Mode:** Added `ExecutionStyle` selector inside the `[+]` sheet; `Auto` answers simple greetings/Q&A in a single fast streaming pass while running full `PLAN` + `REFLECT` for multi-step/tool tasks.
- **Copy Buttons & Antigravity Composer Polish:** Added Copy buttons on assistant responses and fenced code block headers, `Thought for X.Xs` accordion, and Antigravity's circular Up-Arrow Send button.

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
