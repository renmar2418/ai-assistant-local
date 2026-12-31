# Pocket — Universal AI Harness on Mobile

[![CI — Tests, Lint & R8 Release](https://github.com/renmar2418/ai-assistant-local/actions/workflows/ci.yml/badge.svg)](https://github.com/renmar2418/ai-assistant-local/actions/workflows/ci.yml)
[![Latest Release](https://img.shields.io/github/v/release/renmar2418/ai-assistant-local)](https://github.com/renmar2418/ai-assistant-local/releases/latest)

**Pocket** (`com.pocket.app`) is a universal **AI harness on mobile**—it lets any cloud or self-hosted LAN AI model chat, search your files, browse the web, run commands, and complete multi-step tasks autonomously, right from your phone without needing a desktop computer.

Built natively for **Android (Kotlin + Jetpack Compose)**, Pocket keeps your phone lightweight and responsive by offloading heavy LLM inference to fast cloud APIs or your own LAN servers (Ollama, LM Studio, vLLM), while running all agent tools, memory, checkpoints, and safety guardrails directly on your device.

## Plain-Language Guide (Technical Terms Made Simple)

New to AI engineering jargon? Here is what every core feature means in everyday language:

| Technical Term | Easy-to-Understand Meaning |
| --- | --- |
| **AI Harness** | The control layer around an AI model that gives it real tools (files, browser, terminal, memory) and safety guardrails so it can finish real work—not just chat. |
| **Cloud & LAN AI Models** | Connects fast cloud AI providers (Gemini, Claude, OpenRouter, Groq, OpenAI, etc.) or your own desktop/LAN server (Ollama, LM Studio, vLLM)—without straining phone RAM or battery. |
| **Smart File Memory (Hybrid RAG)** | Lets the AI search your documents by both exact keywords and meaning for accurate, grounded answers. |
| **Auto-Save Multi-Step Tasks (Stateful Graph)** | The AI plans steps, runs tools, and saves checkpoints so long tasks can pause, ask you questions, or resume after interruptions. |
| **Safety Levels (Request Review / Balanced / Full Access)** | Controls what the AI can do automatically vs. what requires your tap-to-approve permission first. |
| **Tool Plugins (MCP)** | Standard plugin connectors that give your AI extra tools and data sources. |
| **Helper AIs & Safe Draft Copies (Subagents & Worktrees)** | Delegates subtasks to helper agents and tests edits in isolated copies so you can review diffs before merging. |
| **Auto Double-Check (Diff Critic Gate)** | A second read-only AI review pass that checks edited files for mistakes before finishing. |
| **Auto-Summarize Long Chats (Auto-Compaction)** | Compacts long conversations automatically when memory fills up so sessions stay fast and accurate. |

## Core Capabilities

- **Built-in Terminal** (`Shell`): live interactive shell + pure-Kotlin utilities (`ls`, `tree`, `find`, `grep`, `cat`, `head`, `tail`, `wc`, `calc`, `zip`, `unzip`) + optional Termux/Shizuku/workstation bridges
- **Built-in Live Browser** (`Web`): live Android `WebView` with JS bridge so the AI can navigate, read pages, pick DOM elements, fill forms, and save pages into Smart File Memory
- **Safe File & Workspace Access** (`Files`): grant access to specific folders (`OpenDocumentTree`) by default + optional All Files Access toggle, automatic file rollback snapshots, and unified diffs
- **Inline Safety & Tool Controls**: switch between **Request Review**, **Balanced**, and **Full Access** and toggle **Files / Terminal / Browser / GitHub / Tool Plugins** right inside the chat composer
- **Multi-Provider Model Hub** (`Models`): 1-tap paste-key Quick Connect for Gemini, Claude, OpenRouter, Groq, DeepSeek, Mistral, and more + LAN / OpenAI-compatible servers (Ollama, LM Studio, vLLM) + multi-model Orchestrator routing & automatic rate-limit failover + offline Mock mode for testing
- **GitHub Integration & In-App Self-Updater** (`Settings → Updates`): 6 GitHub agent tools (`github_repo_info`, `github_read_file`, `github_search_repos`, `github_list_issues`, `github_list_prs`, `github_create_issue`) + in-app APK release checker and installer

---

## Technical Architecture: 10-Step Agentic Roadmap → Code Map

| Step | Concept | Implementation |
| --- | --- | --- |
| 1 | Async & Backend / Storage | Kotlin Coroutines, `kotlinx.serialization`, SQLite WAL ([LocalAgentDbHelper.kt](app/src/main/java/com/pocket/app/core/storage/LocalAgentDbHelper.kt), [SqliteStores.kt](app/src/main/java/com/pocket/app/core/storage/SqliteStores.kt)) |
| 2 | How LLMs Work (Tokens & Embeddings) | [TokenBudgetManager.kt](app/src/main/java/com/pocket/app/core/llm/TokenBudgetManager.kt) (`TokenBudgetManager`, `LocalEmbedder`) |
| 3 | LLM Inference & Tool Calling | [LlmClient.kt](app/src/main/java/com/pocket/app/core/llm/LlmClient.kt), [ToolSchemaParser.kt](app/src/main/java/com/pocket/app/core/llm/ToolSchemaParser.kt), [OpenAiCompatibleClient.kt](app/src/main/java/com/pocket/app/core/llm/OpenAiCompatibleClient.kt), [AnthropicMessagesClient.kt](app/src/main/java/com/pocket/app/core/llm/AnthropicMessagesClient.kt), [FailoverLlmClient.kt](app/src/main/java/com/pocket/app/core/llm/FailoverLlmClient.kt) |
| 4 | Context, Memory & Hybrid RAG | [HybridRagEngine.kt](app/src/main/java/com/pocket/app/core/rag/HybridRagEngine.kt) (recursive chunking + FTS5/FTS4 BM25 + vector cosine + RRF reranking) |
| 5 | The Agent Loop & Tool Design | [ToolSystem.kt](app/src/main/java/com/pocket/app/core/tools/ToolSystem.kt), [FileTools.kt](app/src/main/java/com/pocket/app/core/tools/FileTools.kt), [TerminalSessionManager.kt](app/src/main/java/com/pocket/app/core/tools/TerminalSessionManager.kt), [BrowserController.kt](app/src/main/java/com/pocket/app/core/tools/BrowserController.kt) |
| 6 | Crash-Proof Stateful Graph | [AgentGraphEngine.kt](app/src/main/java/com/pocket/app/core/graph/AgentGraphEngine.kt), [ControlsNode.kt](app/src/main/java/com/pocket/app/core/graph/ControlsNode.kt), [VerifyNode.kt](app/src/main/java/com/pocket/app/core/graph/VerifyNode.kt) (checkpoints, HITL resume, `whoMayResume`, idempotency keys, recursion limits, 30-run test) |
| 7 | Agentic Patterns (Plan/Replan/Reflect) | `PLAN` & `REFLECT` nodes + `CriticReviewGate` & `TurnComplexityRouter` in [AgentGraphEngine.kt](app/src/main/java/com/pocket/app/core/graph/AgentGraphEngine.kt) |
| 8 | Multi-Agent Systems | [MultiAgentCoordinator.kt](app/src/main/java/com/pocket/app/core/multiagent/MultiAgentCoordinator.kt) (parallel supervisor fan-out/merge & handoff) |
| 9 | MCP (Server & Client) | [McpProtocol.kt](app/src/main/java/com/pocket/app/core/mcp/McpProtocol.kt), [LocalMcpServer.kt](app/src/main/java/com/pocket/app/core/mcp/LocalMcpServer.kt), [McpClientManager.kt](app/src/main/java/com/pocket/app/core/mcp/McpClientManager.kt) |
| 10 | Evals, Tracing & Guardrails | [GuardrailsEngine.kt](app/src/main/java/com/pocket/app/core/guardrails/GuardrailsEngine.kt), [TracingRecorder.kt](app/src/main/java/com/pocket/app/core/evals/TracingRecorder.kt), [EvalSuite.kt](app/src/main/java/com/pocket/app/core/evals/EvalSuite.kt) |

## Build & Verify (Windows PowerShell)

```powershell
$env:JAVA_HOME = 'D:\Program Files\Android Studio\jbr'
Set-Location 'd:\My Interest\AI Assistant Local'

# Run unit tests, golden dataset evals, red-team checks & 30-run reliability test
.\gradlew.bat testDebugUnitTest

# Build Debug APK (pure Kotlin/Compose — no NDK/CMake required)
.\gradlew.bat assembleDebug
```

Install on an Android phone over USB:
```powershell
& 'D:\Android\Sdk\platform-tools\adb.exe' install -r app\build\outputs\apk\debug\app-debug.apk
```

## GitHub Actions CI & Cloud APK Releases

- **CI ([ci.yml](.github/workflows/ci.yml)):** Every push/PR to `main` runs unit tests, Golden Dataset Evals, Red-Team guardrails, the 30-Run Reliability test, Android Lint, and builds a verified R8-shrunk `app-release.apk`.
- **Release ([release.yml](.github/workflows/release.yml)):** Pushing a semantic version tag (e.g. `git tag -a v1.4.17 -m "Release v1.4.17" && git push origin v1.4.17`) signs the universal `Pocket-v*.apk` using encrypted GitHub Secrets and publishes the APK + `.sha256` checksum to **GitHub Releases**.
- **In-App Updates:** Open **Settings → Updates** to check for the latest release and install updates in-place without losing your workspace, Smart File Memory index, or checkpoints.
