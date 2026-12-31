package com.pocket.app

import com.pocket.app.core.graph.AgentGraphEngine
import com.pocket.app.core.llm.*
import com.pocket.app.core.model.*
import com.pocket.app.core.storage.InMemoryCheckpointStore
import com.pocket.app.core.storage.InMemoryTraceStore
import com.pocket.app.core.tools.FileAccessManager
import com.pocket.app.core.tools.ToolRegistry
import com.pocket.app.core.tools.createFileTools
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.io.IOException
import java.nio.file.Files

class CloudHubAndFailoverTest {

    @Test
    fun cloudProviderCatalogIncludesAllFreePresetsAndSerializesCleanly() {
        val ids = CloudProviderCatalog.presets.map { it.id }.toSet()
        assertTrue(setOf("gemini", "groq", "openrouter", "cerebras", "github", "custom").all { it in ids })

        val gemini = CloudProviderCatalog.byId("gemini")!!
        val emptyProf = CloudProviderCatalog.defaultProfileFor(gemini)
        assertFalse("Key-required cloud profile must not be ready without apiKey", emptyProf.isReady(gemini.requiresApiKey))
        assertTrue(emptyProf.copy(apiKey = "AIzaTest123").isReady(gemini.requiresApiKey))

        val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
        val cfg = LlmConfig(
            providerType = ModelProviderType.OPENAI_COMPATIBLE,
            baseUrl = gemini.baseUrl,
            apiKey = "AIzaTest123",
            modelName = gemini.defaultModel,
            contextLength = gemini.defaultContextLength,
            maxTokens = gemini.defaultMaxTokens,
            activeCloudPresetId = "gemini",
            autoFailoverEnabled = true
        )
        val roundTrip = json.decodeFromString<LlmConfig>(json.encodeToString(cfg))
        assertEquals(cfg, roundTrip)
    }

    @Test
    fun openAiClientFetchesLiveModelsAndTestsEndpoint() = runTest {
        val server = MockWebServer()
        server.start()
        try {
            server.enqueue(
                MockResponse().setResponseCode(200).setBody(
                    """{"data":[{"id":"models/gemini-2.5-flash"},{"id":"models/gemini-2.5-pro"}]}"""
                )
            )
            server.enqueue(
                MockResponse().setResponseCode(200).setBody(
                    """{"choices":[{"message":{"role":"assistant","content":"OK"}}]}"""
                )
            )

            val client = OpenAiCompatibleClient()
            val base = server.url("/v1").toString().trimEnd('/')
            val models = client.fetchAvailableModels(base, "test-key").getOrThrow()
            assertEquals(listOf("gemini-2.5-flash", "gemini-2.5-pro"), models)

            val ping = client.testEndpoint(base, "test-key", "gemini-2.5-flash").getOrThrow()
            assertTrue(ping.contains("gemini-2.5-flash"))
            assertTrue(ping.contains("OK"))
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun failoverClientRotatesOnHttp429AndOfflineIoException() = runTest {
        val notices = mutableListOf<String>()
        val failing429 = object : LlmClient {
            override val providerType = ModelProviderType.OPENAI_COMPATIBLE
            override suspend fun generate(request: LlmRequest): LlmResponse {
                throw IllegalStateException("OpenAI-compatible endpoint HTTP 429: rate limit exceeded")
            }
            override fun streamGenerate(request: LlmRequest): Flow<LlmStreamChunk> = flow {
                throw IllegalStateException("OpenAI-compatible endpoint HTTP 429: rate limit exceeded")
            }
        }
        val backupGroq = MockLlmClient { LlmResponse("Answered by Groq backup", providerName = "groq") }

        val failover = FailoverLlmClient(
            primaryClient = failing429,
            fallbackCandidatesProvider = {
                listOf(
                    FailoverCandidate(
                        id = "groq",
                        label = "Groq (llama-3.3-70b)",
                        client = backupGroq,
                        config = LlmConfig(
                            providerType = ModelProviderType.OPENAI_COMPATIBLE,
                            baseUrl = "https://api.groq.com/openai/v1",
                            modelName = "llama-3.3-70b-versatile"
                        )
                    )
                )
            },
            autoFailoverEnabled = { true },
            onFailoverNotice = { notices.add(it) }
        )

        val req = LlmRequest(
            messages = listOf(ChatMessage("u1", ChatRole.USER, "hello")),
            config = LlmConfig(
                providerType = ModelProviderType.OPENAI_COMPATIBLE,
                baseUrl = "https://generativelanguage.googleapis.com/v1beta/openai",
                modelName = "gemini-2.5-flash"
            )
        )

        val resp = failover.generate(req)
        assertEquals("Answered by Groq backup", resp.content)
        assertTrue(notices.any { it.contains("Groq") && it.contains("429") })

        // Stream failover also rotates cleanly before any tokens are emitted
        notices.clear()
        val streamChunks = failover.streamGenerate(req).toList()
        assertEquals("Answered by Groq backup", streamChunks.last().finalResponse?.content)
        assertTrue(notices.any { it.contains("Groq") })

        // Offline IOException falls back to LAN / secondary OpenAI-compatible candidate
        val offlinePrimary = object : LlmClient {
            override val providerType = ModelProviderType.OPENAI_COMPATIBLE
            override suspend fun generate(request: LlmRequest): LlmResponse {
                throw IOException("Unable to resolve host api.groq.com")
            }
        }
        val lanFallback = MockLlmClient { LlmResponse("LAN Ollama reply", providerName = "ollama-lan") }
        val offlineFailover = FailoverLlmClient(
            primaryClient = offlinePrimary,
            fallbackCandidatesProvider = {
                listOf(
                    FailoverCandidate(
                        id = "lan_ollama",
                        label = "LAN Ollama",
                        client = lanFallback,
                        config = LlmConfig(
                            providerType = ModelProviderType.OPENAI_COMPATIBLE,
                            baseUrl = "http://192.168.1.10:11434/v1",
                            modelName = "qwen2.5:7b"
                        )
                    )
                )
            },
            autoFailoverEnabled = { true },
            onFailoverNotice = { notices.add(it) }
        )
        val offlineResp = offlineFailover.generate(req)
        assertEquals("LAN Ollama reply", offlineResp.content)
    }

    @Test
    fun normalizesMisconfiguredBaseUrlsSortsFreeModelsFirstAndRejectsHtmlCleanly() = runTest {
        assertEquals("https://openrouter.ai/api/v1", OpenAiCompatibleClient.normalizeBaseUrl("https://openrouter.ai"))
        assertEquals("https://openrouter.ai/api/v1", OpenAiCompatibleClient.normalizeBaseUrl("https://openrouter.ai/v1"))
        assertEquals("https://openrouter.ai/api/v1", OpenAiCompatibleClient.normalizeBaseUrl("https://openrouter.ai/api/v1/chat/completions"))
        assertEquals("https://openrouter.ai/api/v1", OpenAiCompatibleClient.normalizeBaseUrl("https://openrouter.ai/nvidia/nemotron-3-ultra-550b-a55b:free"))
        assertEquals("https://api.groq.com/openai/v1", OpenAiCompatibleClient.normalizeBaseUrl("https://api.groq.com"))
        assertEquals("https://generativelanguage.googleapis.com/v1beta/openai", OpenAiCompatibleClient.normalizeBaseUrl("https://generativelanguage.googleapis.com"))

        val server = MockWebServer()
        server.start()
        try {
            val client = OpenAiCompatibleClient()
            val base = server.url("/v1").toString().trimEnd('/')

            // 1) HTML HTTP 200 yields clear diagnostic error (never raw JsonDecodingException)
            server.enqueue(
                MockResponse()
                    .setResponseCode(200)
                    .setHeader("Content-Type", "text/html; charset=utf-8")
                    .setBody("<!DOCTYPE html><html data-dpl-id=\"dpl_5dk\"><body>Not an API</body></html>")
            )
            val htmlErr = runCatching {
                client.generate(
                    LlmRequest(
                        messages = listOf(ChatMessage("u", ChatRole.USER, "hi")),
                        config = LlmConfig(ModelProviderType.OPENAI_COMPATIBLE, baseUrl = base, modelName = "test")
                    )
                )
            }.exceptionOrNull()
            assertNotNull(htmlErr)
            assertTrue("Expected clear HTML error message, got: ${htmlErr!!.message}", htmlErr.message!!.contains("returned HTML instead of JSON"))

            // 2) Inline SSE error JSON triggers HTTP 429 error cleanly (so FailoverLlmClient rotates!)
            server.enqueue(
                MockResponse()
                    .setResponseCode(200)
                    .setHeader("Content-Type", "text/event-stream")
                    .setBody("data: {\"error\":{\"message\":\"Provider rate limited\",\"code\":429}}\n\n")
            )
            val sseErr = runCatching {
                client.streamGenerate(
                    LlmRequest(
                        messages = listOf(ChatMessage("u", ChatRole.USER, "hi")),
                        config = LlmConfig(ModelProviderType.OPENAI_COMPATIBLE, baseUrl = base, modelName = "nvidia/nemotron-3-ultra-550b-a55b:free")
                    )
                ).toList()
            }.exceptionOrNull()
            assertNotNull(sseErr)
            assertTrue("SSE inline 429 must be detected as rate limit", FailoverLlmClient.isRateLimitError(sseErr))

            // 3) fetchAvailableModels sorts openrouter/free & :free models FIRST before paid models
            server.enqueue(
                MockResponse()
                    .setResponseCode(200)
                    .setBody("""{"data":[{"id":"anthropic/claude-sonnet"},{"id":"nvidia/nemotron-3-ultra-550b-a55b:free"},{"id":"openrouter/free"}]}""")
            )
            val sorted = client.fetchAvailableModels(base, "k").getOrThrow()
            assertEquals("openrouter/free", sorted[0])
            assertEquals("nvidia/nemotron-3-ultra-550b-a55b:free", sorted[1])
            assertEquals("anthropic/claude-sonnet", sorted[2])
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun detectsCloudProviderFromApiKeyPrefixAndFailsOverOnUpstream404() = runTest {
        assertEquals("openrouter", CloudProviderCatalog.detectFromApiKey("sk-or-v1-abc123456")?.id)
        assertEquals("gemini", CloudProviderCatalog.detectFromApiKey("AIzaSyD-1234567890")?.id)
        assertEquals("groq", CloudProviderCatalog.detectFromApiKey("gsk_abcdef123456")?.id)
        assertEquals("cerebras", CloudProviderCatalog.detectFromApiKey("csk-abcdef123456")?.id)
        assertEquals("github", CloudProviderCatalog.detectFromApiKey("ghp_1234567890")?.id)
        assertEquals("github", CloudProviderCatalog.detectFromApiKey("github_pat_1234567890")?.id)
        assertEquals("nvidia", CloudProviderCatalog.detectFromApiKey("nvapi-1234567890")?.id)
        assertEquals("openai", CloudProviderCatalog.detectFromApiKey("sk-proj-1234567890")?.id)
        assertNull(CloudProviderCatalog.detectFromApiKey("custom-unknown-token"))

        // Upstream Nvidia HTTP 404 "Provider returned error" triggers same-key openrouter/free failover!
        val nvidia404 = object : LlmClient {
            override val providerType = ModelProviderType.OPENAI_COMPATIBLE
            override suspend fun generate(request: LlmRequest): LlmResponse {
                throw IllegalStateException("""OpenAI-compatible endpoint HTTP 404: {"error":{"message":"Provider returned error","code":404,"metadata":{"provider_name":"Nvidia"}}}""")
            }
        }
        val openRouterAuto = MockLlmClient { LlmResponse("Recovered via openrouter/free") }
        val failover = FailoverLlmClient(
            primaryClient = nvidia404,
            fallbackCandidatesProvider = {
                listOf(
                    FailoverCandidate(
                        id = "openrouter_fallback_openrouter/free",
                        label = "OpenRouter (openrouter/free)",
                        client = openRouterAuto,
                        config = LlmConfig(ModelProviderType.OPENAI_COMPATIBLE, "https://openrouter.ai/api/v1", "sk-or-v1-test", "openrouter/free")
                    )
                )
            }
        )
        val resp = failover.generate(
            LlmRequest(
                messages = listOf(ChatMessage("u", ChatRole.USER, "hello")),
                config = LlmConfig(ModelProviderType.OPENAI_COMPATIBLE, "https://openrouter.ai/api/v1", "sk-or-v1-test", "nvidia/nemotron-3-ultra-550b-a55b:free")
            )
        )
        assertEquals("Recovered via openrouter/free", resp.content)
    }

    @Test
    fun fullHarnessRewindRestoresEditedAndDeletesNewlyCreatedFilesAndExportsMarkdown() = runTest {
        val ws = Files.createTempDirectory("la_rewind_").toFile()
        try {
            val existingFile = File(ws, "notes.txt").apply { writeText("ORIGINAL_CONTENT", Charsets.UTF_8) }
            val fm = FileAccessManager(null, ws)
            val registry = ToolRegistry().apply { registerAll(createFileTools(fm)) }
            val cpStore = InMemoryCheckpointStore()
            val traceStore = InMemoryTraceStore()

            // Turn 1 edits notes.txt; Turn 2 creates brand_new.txt
            var turn = 0
            val mock = MockLlmClient { req ->
                val hasToolResultInLatestTurn = req.messages.lastOrNull()?.role == ChatRole.TOOL
                if (hasToolResultInLatestTurn) {
                    LlmResponse("Done turn $turn")
                } else {
                    turn++
                    if (turn == 1) {
                        LlmResponse("", listOf(ToolCallRequest("tc-edit", "file_edit", """{"path":"notes.txt","target":"ORIGINAL_CONTENT","replacement":"MODIFIED_V2"}""", "k1")))
                    } else {
                        LlmResponse("", listOf(ToolCallRequest("tc-new", "file_write", """{"path":"brand_new.txt","content":"hello"}""", "k2")))
                    }
                }
            }

            val engine = AgentGraphEngine({ mock }, { LlmConfig(ModelProviderType.MOCK) }, registry, cpStore, traceStore, workspaceDir = ws, fileAccessManager = fm)
            val policy = PermissionPolicy(mode = PermissionMode.UNRESTRICTED)

            engine.startRun("t-rw", "Edit notes.txt", policy).toList()
            assertEquals("MODIFIED_V2", existingFile.readText())

            engine.startRun("t-rw", "Create brand_new.txt", policy).toList()
            val createdFile = File(ws, "brand_new.txt")
            assertTrue(createdFile.exists())

            val latest = engine.getLatestState("t-rw")!!
            val userMsgs = latest.messages.filter { it.role == ChatRole.USER }
            assertEquals(2, userMsgs.size)

            // Verify Markdown export includes both turns
            val md = AgentGraphEngine.exportMessagesAsMarkdown("Rewind Test", latest.messages)
            assertTrue(md.contains("# Rewind Test"))
            assertTrue(md.contains("Edit notes.txt"))
            assertTrue(md.contains("Create brand_new.txt"))

            // Rewind Turn 2 with restoreFiles=true -> brand_new.txt is deleted, notes.txt remains MODIFIED_V2
            assertEquals(listOf("brand_new.txt"), engine.getRollbackFilesFromMessage("t-rw", userMsgs[1].id))
            val rw2 = engine.rewindToMessage("t-rw", userMsgs[1].id, restoreFiles = true)!!
            assertFalse("Newly created file should be removed on rewind", createdFile.exists())
            assertEquals("MODIFIED_V2", existingFile.readText())
            assertTrue("brand_new.txt" in rw2.restoredFiles)

            // Rewind Turn 1 with restoreFiles=true -> notes.txt is restored back to ORIGINAL_CONTENT!
            val rw1 = engine.rewindToMessage("t-rw", userMsgs[0].id, restoreFiles = true)!!
            assertEquals("ORIGINAL_CONTENT", existingFile.readText())
            assertTrue(rw1.newState.messages.isEmpty())
            assertTrue("notes.txt" in rw1.restoredFiles)
        } finally {
            ws.deleteRecursively()
        }
    }
}
