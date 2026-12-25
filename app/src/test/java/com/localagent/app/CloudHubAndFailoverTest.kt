package com.localagent.app

import com.localagent.app.core.llm.*
import com.localagent.app.core.model.ChatMessage
import com.localagent.app.core.model.ChatRole
import com.localagent.app.core.model.ModelProviderType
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
import java.io.IOException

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
            autoFailoverEnabled = true,
            offlineLocalFallbackEnabled = true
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

        // Offline IOException falls back to local GGUF candidate
        val offlinePrimary = object : LlmClient {
            override val providerType = ModelProviderType.OPENAI_COMPATIBLE
            override suspend fun generate(request: LlmRequest): LlmResponse {
                throw IOException("Unable to resolve host api.groq.com")
            }
        }
        val localFallback = MockLlmClient { LlmResponse("Offline GGUF reply", providerName = "llama.cpp") }
        val offlineFailover = FailoverLlmClient(
            primaryClient = offlinePrimary,
            fallbackCandidatesProvider = {
                listOf(
                    FailoverCandidate(
                        id = "local_gguf",
                        label = "Offline GGUF",
                        client = localFallback,
                        config = LlmConfig(providerType = ModelProviderType.LOCAL_GGUF, modelName = "qwen-1.5b")
                    )
                )
            },
            autoFailoverEnabled = { true },
            onFailoverNotice = { notices.add(it) }
        )
        val offlineResp = offlineFailover.generate(req)
        assertEquals("Offline GGUF reply", offlineResp.content)
    }
}
