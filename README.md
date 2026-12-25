# AI Assistant Local — 100% On-Device Android Agentic Studio

[![CI — Tests, Evals & Debug Build](https://github.com/renmar2418/ai-assistant-local/actions/workflows/ci.yml/badge.svg)](https://github.com/renmar2418/ai-assistant-local/actions/workflows/ci.yml)
[![Latest Release](https://img.shields.io/github/v/release/renmar2418/ai-assistant-local)](https://github.com/renmar2418/ai-assistant-local/releases/latest)

A native **Android (Kotlin + Jetpack Compose)** application implementing all **10 steps** of the Agentic AI roadmap directly on-device, with desktop-class power tools:
- **Built-in Terminal** (`Shell` tab): live interactive shell + pure-Kotlin utilities (`ls`, `tree`, `find`, `grep`, `cat`, `head`, `tail`, `wc`, `calc`, `zip`, `unzip`) + optional Termux intent bridge
- **Built-in Browser** (`Web` tab): live Android `WebView` with JS bridge so the agent can navigate, read text/links, click, fill forms, and ingest pages directly to RAG
- **Full File Access** (`Files` tab): authorized Android SAF folders (`OpenDocumentTree`) by default + optional All Files Access (`MANAGE_EXTERNAL_STORAGE`) toggle
- **Chatbox Permission Control Strip**: switch between **Sandboxed**, **Balanced**, and **Unrestricted** and toggle **Files / Terminal / Browser / GitHub / MCP** right inside the chat composer!
- **Offline Model Library** (`Models` tab): curated starter catalog (Gemma 3, Qwen 2.5/3, Llama 3.2, Phi-4 Mini) + **live Hugging Face GGUF search** + resumable downloader + Bring-Your-Own `.gguf` importer + OpenAI-compatible LAN endpoint + offline Mock provider
- **GitHub Integration & Self-Updater** (`Lab` tab): 6 agent tools (`github_repo_info`, `github_read_file`, `github_search_repos`, `github_list_issues`, `github_list_prs`, `github_create_issue`) + in-app release checker/APK installer via `FileProvider`

## 10-Step Agentic Roadmap → Code Map

| Step | Concept | Implementation |
| --- | --- | --- |
| 1 | Async & Backend / Storage | Kotlin Coroutines, `kotlinx.serialization`, SQLite WAL ([LocalAgentDbHelper.kt](app/src/main/java/com/localagent/app/core/storage/LocalAgentDbHelper.kt), [SqliteStores.kt](app/src/main/java/com/localagent/app/core/storage/SqliteStores.kt)) |
| 2 | How LLMs Work (Tokens & Embeddings) | [TokenBudgetManager.kt](app/src/main/java/com/localagent/app/core/llm/TokenBudgetManager.kt) (`TokenBudgetManager`, `LocalEmbedder`) |
| 3 | LLM Inference & Tool Calling | [LlmClient.kt](app/src/main/java/com/localagent/app/core/llm/LlmClient.kt), [ToolSchemaParser.kt](app/src/main/java/com/localagent/app/core/llm/ToolSchemaParser.kt), [LlamaCppClient.kt](app/src/main/java/com/localagent/app/core/llm/LlamaCppClient.kt), [OpenAiCompatibleClient.kt](app/src/main/java/com/localagent/app/core/llm/OpenAiCompatibleClient.kt), [ModelHubRepository.kt](app/src/main/java/com/localagent/app/core/llm/ModelHubRepository.kt) |
| 4 | Context, Memory & Hybrid RAG | [HybridRagEngine.kt](app/src/main/java/com/localagent/app/core/rag/HybridRagEngine.kt) (recursive chunking + FTS5 BM25 + vector cosine + RRF reranking) |
| 5 | The Agent Loop & Tool Design | [ToolSystem.kt](app/src/main/java/com/localagent/app/core/tools/ToolSystem.kt), [FileTools.kt](app/src/main/java/com/localagent/app/core/tools/FileTools.kt), [TerminalSessionManager.kt](app/src/main/java/com/localagent/app/core/tools/TerminalSessionManager.kt), [BrowserController.kt](app/src/main/java/com/localagent/app/core/tools/BrowserController.kt) |
| 6 | Crash-Proof Stateful Graph | [AgentGraphEngine.kt](app/src/main/java/com/localagent/app/core/graph/AgentGraphEngine.kt), [ControlsNode.kt](app/src/main/java/com/localagent/app/core/graph/ControlsNode.kt), [VerifyNode.kt](app/src/main/java/com/localagent/app/core/graph/VerifyNode.kt) (checkpoints, HITL resume, `whoMayResume`, idempotency keys, recursion limits, 30-run test) |
| 7 | Agentic Patterns (Plan/Replan/Reflect) | `PLAN` & `REFLECT` nodes in [AgentGraphEngine.kt](app/src/main/java/com/localagent/app/core/graph/AgentGraphEngine.kt) |
| 8 | Multi-Agent Systems | [MultiAgentCoordinator.kt](app/src/main/java/com/localagent/app/core/multiagent/MultiAgentCoordinator.kt) (parallel supervisor fan-out/merge & handoff) |
| 9 | MCP (Server & Client) | [McpProtocol.kt](app/src/main/java/com/localagent/app/core/mcp/McpProtocol.kt), [LocalMcpServer.kt](app/src/main/java/com/localagent/app/core/mcp/LocalMcpServer.kt), [McpClientManager.kt](app/src/main/java/com/localagent/app/core/mcp/McpClientManager.kt) |
| 10 | Evals, Tracing & Guardrails | [GuardrailsEngine.kt](app/src/main/java/com/localagent/app/core/guardrails/GuardrailsEngine.kt), [TracingRecorder.kt](app/src/main/java/com/localagent/app/core/evals/TracingRecorder.kt), [EvalSuite.kt](app/src/main/java/com/localagent/app/core/evals/EvalSuite.kt) |

## Build & Verify (Windows PowerShell)

```powershell
$env:JAVA_HOME = 'D:\Program Files\Android Studio\jbr'
Set-Location 'd:\My Interest\AI Assistant Local'

# Run unit tests, golden dataset evals, red-team checks & 30-run reliability test
.\gradlew.bat testDebugUnitTest

# Build Debug APK
.\gradlew.bat assembleDebug
```

Install on an Android phone over USB:
```powershell
& 'D:\Android\Sdk\platform-tools\adb.exe' install -r app\build\outputs\apk\debug\app-debug.apk
```

## Enable Full Native `llama.cpp` On-Device GGUF Inference

By default, `app/src/main/cpp/CMakeLists.txt` compiles the JNI bridge cleanly in bridge-ready mode (`HAVE_LLAMA_CPP=0`). To compile full native `llama.cpp` inference into the APK:
```powershell
.\scripts\setup-llama-cpp.ps1
$env:JAVA_HOME = 'D:\Program Files\Android Studio\jbr'
.\gradlew.bat assembleDebug
```
CMake automatically detects `app/src/main/cpp/llama.cpp/CMakeLists.txt` and links `llama` + `ggml` (`HAVE_LLAMA_CPP=1`).

## GitHub Actions CI & Cloud APK Releases

- **CI ([ci.yml](.github/workflows/ci.yml)):** Every push/PR to `main` runs unit tests, Golden Dataset Evals, Red-Team guardrails, the 30-Run Reliability test, and builds `app-debug.apk`.
- **Release ([release.yml](.github/workflows/release.yml)):** Pushing a semantic version tag (e.g. `git tag -a v1.1.0 -m "Release v1.1.0" && git push origin v1.1.0`) clones `llama.cpp`, compiles native **`HAVE_LLAMA_CPP=1`** inference, signs **both** the lean `arm64-v8a` APK (`*-arm64-llama.apk`) and a Universal `arm64-v8a` + `x86_64` APK (`*-universal-llama.apk`) using encrypted GitHub Secrets (`KEYSTORE_BASE64`, `KEYSTORE_PASSWORD`, `KEY_ALIAS`, `KEY_PASSWORD`, falling back to debug signing on forks), and publishes both APKs + `.sha256` checksums to **GitHub Releases**.
- **In-App Updates:** Open **Lab → GitHub & App Updates** to check for the latest release; the updater automatically picks the best APK for your device's CPU ABI, downloads it, and installs in-place without losing your `.gguf` models, RAG index, or checkpoints.
