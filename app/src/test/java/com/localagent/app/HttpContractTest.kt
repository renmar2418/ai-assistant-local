package com.localagent.app

import com.localagent.app.core.github.GitHubClient
import com.localagent.app.core.llm.*
import com.localagent.app.core.mcp.HttpMcpClient
import com.localagent.app.core.mcp.JsonRpcRequest
import com.localagent.app.core.mcp.LocalMcpServer
import com.localagent.app.core.mcp.McpClientManager
import com.localagent.app.core.model.*
import com.localagent.app.core.storage.InMemoryMcpServerConfigStore
import com.localagent.app.core.storage.InMemoryModelRegistryStore
import com.localagent.app.core.storage.InMemoryNotesTasksStore
import com.localagent.app.core.tools.ToolExecutionContext
import com.localagent.app.core.tools.ToolRegistry
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.util.Base64

class HttpContractTest {
    private lateinit var server: MockWebServer

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    private fun baseUrl(): String = server.url("").toString().trimEnd('/')

    @Test
    fun githubClientParsesRepoReadFileCreateIssueAndRelease() = runTest {
        val client = GitHubClient(tokenProvider = { "test-pat-123" }, apiBaseUrl = baseUrl())

        // 1) Repo info
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """{"full_name":"renmar2418/ai-assistant-local","description":"On-device agent","default_branch":"main","stargazers_count":42,"forks_count":5,"open_issues_count":1,"language":"Kotlin","html_url":"https://github.com/renmar2418/ai-assistant-local"}"""
            )
        )
        val info = client.getRepoInfo("renmar2418", "ai-assistant-local").getOrThrow()
        assertTrue(info.contains("renmar2418/ai-assistant-local"))
        assertTrue(info.contains("Stars: 42"))
        val req1 = server.takeRequest()
        assertEquals("Bearer test-pat-123", req1.getHeader("Authorization"))

        // 2) Read base64 file
        val encoded = Base64.getEncoder().encodeToString("hello from github".toByteArray(Charsets.UTF_8))
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """{"encoding":"base64","content":"$encoded"}"""
            )
        )
        val fileText = client.readFile("renmar2418", "ai-assistant-local", "README.md").getOrThrow()
        assertEquals("hello from github", fileText)
        assertTrue(server.takeRequest().path!!.contains("/contents/README.md"))

        // 3) Create issue (checks PAT header & body)
        server.enqueue(
            MockResponse().setResponseCode(201).setBody(
                """{"number":7,"html_url":"https://github.com/renmar2418/ai-assistant-local/issues/7"}"""
            )
        )
        val created = client.createIssue("renmar2418", "ai-assistant-local", "Test Issue", "Body text").getOrThrow()
        assertTrue(created.contains("#7"))
        val req3 = server.takeRequest()
        assertEquals("POST", req3.method)
        assertEquals("Bearer test-pat-123", req3.getHeader("Authorization"))
        assertTrue(req3.body.readUtf8().contains("Test Issue"))

        // 4) Latest release & APK download
        val apkUrl = "${baseUrl()}/releases/ai-assistant-local-v1.1.0-arm64-llama.apk"
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """{"tag_name":"v1.1.0","name":"v1.1.0","body":"Notes","html_url":"https://example.com","assets":[{"name":"app.apk","size":12,"browser_download_url":"$apkUrl"}]}"""
            )
        )
        server.enqueue(MockResponse().setResponseCode(200).setBody("FAKEAPKBYTES"))

        val release = client.getLatestRelease("renmar2418", "ai-assistant-local").getOrThrow()
        assertEquals("v1.1.0", release.tagName)
        assertEquals(apkUrl, release.apkDownloadUrl)

        val tempDir = Files.createTempDirectory("gh_apk_test_").toFile()
        try {
            val dest = File(tempDir, "app.apk")
            val events = client.downloadApk(release.apkDownloadUrl!!, dest, release.tagName).toList()
            assertTrue(events.last().isComplete)
            assertEquals("FAKEAPKBYTES", dest.readText())
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun modelHubSearchesHuggingFaceAndResumesHttp206Download() = runTest {
        val modelsDir = Files.createTempDirectory("hf_hub_test_").toFile()
        try {
            val registry = InMemoryModelRegistryStore()
            val hub = ModelHubRepository(null, modelsDir, registry, hfBaseUrl = baseUrl())

            // 1) Search HF GGUF models
            server.enqueue(
                MockResponse().setResponseCode(200).setBody(
                    """[{"id":"Qwen/Qwen2.5-1.5B-Instruct-GGUF","downloads":99999,"likes":300,"tags":["gguf","qwen2"]}]"""
                )
            )
            val hits = hub.searchHuggingFace("qwen").getOrThrow()
            assertEquals(1, hits.size)
            assertEquals("Qwen/Qwen2.5-1.5B-Instruct-GGUF", hits.first().repoId)
            assertTrue(server.takeRequest().path!!.contains("filter=gguf"))

            // 2) List repo GGUF files (non-gguf filtered out)
            server.enqueue(
                MockResponse().setResponseCode(200).setBody(
                    """[{"path":"README.md","size":100},{"path":"model-Q4_K_M.gguf","size":500000}]"""
                )
            )
            val files = hub.listRepoGgufFiles("Qwen/Qwen2.5-1.5B-Instruct-GGUF").getOrThrow()
            assertEquals(1, files.size)
            assertEquals("model-Q4_K_M.gguf", files.first().fileName)
            assertEquals("${baseUrl()}/Qwen/Qwen2.5-1.5B-Instruct-GGUF/resolve/main/model-Q4_K_M.gguf", files.first().downloadUrl)
            server.takeRequest()

            // 3) Resumable HTTP 206 Range download
            val partFile = File(modelsDir, "tiny-Q4_K_M.gguf.part")
            partFile.writeText("HELLO_")
            server.enqueue(
                MockResponse().setResponseCode(206)
                    .setHeader("Content-Length", "5")
                    .setBody("WORLD")
            )
            val prog = hub.downloadModel(
                modelId = "tiny-q4",
                displayName = "Tiny Q4",
                fileName = "tiny-Q4_K_M.gguf",
                downloadUrl = "${baseUrl()}/tiny-Q4_K_M.gguf"
            ).toList()

            val rangeReq = server.takeRequest()
            assertEquals("bytes=6-", rangeReq.getHeader("Range"))
            assertTrue(prog.last().isComplete)
            val finalFile = File(modelsDir, "tiny-Q4_K_M.gguf")
            assertTrue(finalFile.exists())
            assertEquals("HELLO_WORLD", finalFile.readText())
            assertEquals(1, registry.listModels().size)
        } finally {
            modelsDir.deleteRecursively()
        }
    }

    @Test
    fun openAiClientParsesToolCallsAndRetriesOnHttp500() = runTest {
        server.enqueue(MockResponse().setResponseCode(500).setBody("""{"error":"transient"}"""))
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """
                {
                  "choices": [{
                    "message": {
                      "role": "assistant",
                      "content": "",
                      "tool_calls": [{
                        "id": "call_123",
                        "type": "function",
                        "function": {
                          "name": "file_list",
                          "arguments": "{\"path\":\".\"}"
                        }
                      }]
                    }
                  }],
                  "usage": { "prompt_tokens": 42, "completion_tokens": 11 }
                }
                """.trimIndent()
            )
        )

        val client = RetryingLlmClient(OpenAiCompatibleClient(), maxRetries = 2, baseDelayMs = 10L)
        val resp = client.generate(
            LlmRequest(
                messages = listOf(ChatMessage("u1", ChatRole.USER, "list files")),
                config = LlmConfig(
                    providerType = ModelProviderType.OPENAI_COMPATIBLE,
                    baseUrl = "${baseUrl()}/v1",
                    modelName = "qwen2.5:3b"
                )
            )
        )
        assertEquals(2, server.requestCount)
        assertEquals(1, resp.toolCalls.size)
        assertEquals("file_list", resp.toolCalls.first().name)
        assertEquals(42, resp.promptTokens)
        assertEquals(11, resp.completionTokens)
    }

    @Test
    fun httpMcpClientCompletesJsonRpcHandshakeAndToolCall() = runTest {
        val srvStore = InMemoryMcpServerConfigStore()
        srvStore.upsertServer(
            McpServerConfig(
                id = "remote",
                name = "Remote Test MCP",
                transportType = "HTTP",
                endpointUrl = "${baseUrl()}/mcp",
                enabled = true
            )
        )
        val registry = ToolRegistry()
        val manager = McpClientManager(LocalMcpServer(InMemoryNotesTasksStore()), srvStore, registry)

        // initialize -> notifications/initialized -> tools/list -> tools/call
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"jsonrpc":"2.0","id":"1","result":{"protocolVersion":"2024-11-05"}}"""))
        server.enqueue(MockResponse().setResponseCode(202).setBody(""))
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """{"jsonrpc":"2.0","id":"2","result":{"tools":[{"name":"echo_ping","description":"Echo back","inputSchema":{"type":"object","properties":{"msg":{"type":"string"}}}}]}}"""
            )
        )
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """{"jsonrpc":"2.0","id":"3","result":{"isError":false,"content":[{"type":"text","text":"pong:hello"}]}}"""
            )
        )

        val discovered = manager.refreshAndRegisterAll()
        assertTrue("mcp_remote_echo_ping" in discovered)
        val tool = registry.get("mcp_remote_echo_ping")!!
        val res = tool.execute("""{"msg":"hello"}""", ToolExecutionContext("t1", PermissionPolicy()))
        assertTrue(res.success)
        assertEquals("pong:hello", res.output)
        assertTrue(res.untrustedContent)
    }

    @Test
    fun modelHubRecoversFromHttp416AndSupportsRecursiveSubfolderGgufAndHfToken() = runTest {
        val modelsDir = Files.createTempDirectory("hf_416_test_").toFile()
        try {
            val registry = InMemoryModelRegistryStore()
            val hub = ModelHubRepository(
                context = null,
                modelsDir = modelsDir,
                registry = registry,
                hfBaseUrl = baseUrl(),
                hfTokenProvider = { "hf_test_tok" }
            )

            // 1) Recursive tree discovers subfolder .gguf & sends Bearer HF token
            server.enqueue(
                MockResponse().setResponseCode(200).setBody(
                    """[
                        {"type":"directory","path":"quant"},
                        {"type":"file","path":"quant/sub-model-Q4_K_M.gguf","size":123456}
                    ]"""
                )
            )
            val files = hub.listRepoGgufFiles("org/repo").getOrThrow()
            assertEquals(1, files.size)
            assertEquals("quant/sub-model-Q4_K_M.gguf", files.first().fileName)
            val treeReq = server.takeRequest()
            assertTrue(treeReq.path!!.contains("recursive=true"))
            assertEquals("Bearer hf_test_tok", treeReq.getHeader("Authorization"))

            // 2) Pre-existing oversized .part triggers HTTP 416 -> auto-reset -> retry HTTP 200 succeeds!
            val partFile = File(modelsDir, "sub-model-Q4_K_M.gguf.part")
            partFile.writeText("STALE_CORRUPT_BYTES_LONGER_THAN_REMOTE")
            server.enqueue(MockResponse().setResponseCode(416))
            server.enqueue(MockResponse().setResponseCode(200).setBody("FRESH_GGUF"))

            val events = hub.downloadModel(
                modelId = "sub-q4",
                displayName = "Sub Q4",
                fileName = "quant/sub-model-Q4_K_M.gguf",
                downloadUrl = "${baseUrl()}/quant/sub-model-Q4_K_M.gguf"
            ).toList()

            val firstReq = server.takeRequest()
            assertNotNull(firstReq.getHeader("Range"))
            assertEquals("Bearer hf_test_tok", firstReq.getHeader("Authorization"))
            val retryReq = server.takeRequest()
            assertNull("Retry after 416 must NOT include Range header", retryReq.getHeader("Range"))

            assertTrue(events.last().isComplete)
            val finalFile = File(modelsDir, "sub-model-Q4_K_M.gguf")
            assertEquals("FRESH_GGUF", finalFile.readText())
        } finally {
            modelsDir.deleteRecursively()
        }
    }
}
