package com.localagent.app

import com.localagent.app.core.github.GitHubClient
import com.localagent.app.core.llm.AnthropicMessagesClient
import com.localagent.app.core.llm.LlmConfig
import com.localagent.app.core.llm.LlmRequest
import com.localagent.app.core.llm.LocalEmbedder
import com.localagent.app.core.llm.OpenAiCompatibleClient
import com.localagent.app.core.mcp.HttpMcpClient
import com.localagent.app.core.mcp.LocalMcpServer
import com.localagent.app.core.mcp.McpClientManager
import com.localagent.app.core.model.ChatMessage
import com.localagent.app.core.model.ChatRole
import com.localagent.app.core.model.McpServerConfig
import com.localagent.app.core.model.MediaAttachment
import com.localagent.app.core.model.ModelProviderType
import com.localagent.app.core.rag.DocumentChunker
import com.localagent.app.core.rag.HybridRagEngine
import com.localagent.app.core.runtime.AutomationScheduler
import com.localagent.app.core.runtime.ScheduledAutomationConfig
import com.localagent.app.core.storage.BackupManager
import com.localagent.app.core.storage.InMemoryMcpServerConfigStore
import com.localagent.app.core.storage.InMemoryNotesTasksStore
import com.localagent.app.core.storage.InMemoryRagStore
import com.localagent.app.core.tools.FileAccessManager
import com.localagent.app.core.tools.ImageAttachmentHelper
import com.localagent.app.core.tools.ToolRegistry
import com.localagent.app.core.tools.UnifiedDiffGenerator
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import java.util.zip.Deflater
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class V148FeaturesAndMcpTest {

    @Test
    fun multimodalOpenAiAndAnthropicSerializeImageAttachments() = runBlocking {
        val tmpDir = Files.createTempDirectory("v148_vision").toFile()
        try {
            val fakeJpeg = File(tmpDir, "sample.jpg").apply {
                writeBytes(byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte(), 0x11, 0x22))
            }
            val att = MediaAttachment(
                id = "img-1",
                path = fakeJpeg.absolutePath,
                mimeType = "image/jpeg",
                displayName = "sample.jpg",
                width = 640,
                height = 480
            )
            assertEquals(1, ImageAttachmentHelper.computeInSampleSize(800, 600, 1280))
            assertEquals(2, ImageAttachmentHelper.computeInSampleSize(3000, 2000, 1280))
            assertTrue(ImageAttachmentHelper.encodeDataUrl(att)!!.startsWith("data:image/jpeg;base64,"))

            // 1) OpenAI image_url serialization
            val openAiServer = MockWebServer()
            openAiServer.enqueue(
                MockResponse().setBody("""{"choices":[{"message":{"role":"assistant","content":"Saw image"}}]}""")
            )
            openAiServer.start()
            try {
                val client = OpenAiCompatibleClient()
                val cfg = LlmConfig(
                    providerType = ModelProviderType.OPENAI_COMPATIBLE,
                    baseUrl = openAiServer.url("/v1").toString(),
                    apiKey = "test-key",
                    modelName = "gpt-4o-mini"
                )
                val msg = ChatMessage("u1", ChatRole.USER, "What is in this photo?", attachments = listOf(att))
                val resp = client.generate(LlmRequest(messages = listOf(msg), config = cfg))
                assertEquals("Saw image", resp.content)
                val reqBody = openAiServer.takeRequest().body.readUtf8()
                assertTrue("Expected image_url block", reqBody.contains("\"type\":\"image_url\""))
                assertTrue("Expected data:image/jpeg;base64,", reqBody.contains("data:image/jpeg;base64,"))
            } finally {
                openAiServer.shutdown()
            }

            // 2) Anthropic base64 image block serialization
            val anthServer = MockWebServer()
            anthServer.enqueue(
                MockResponse().setBody("""{"content":[{"type":"text","text":"Claude sees image"}]}""")
            )
            anthServer.start()
            try {
                val anth = AnthropicMessagesClient()
                val cfg = LlmConfig(
                    providerType = ModelProviderType.OPENAI_COMPATIBLE,
                    baseUrl = anthServer.url("/v1").toString(),
                    apiKey = "sk-ant-test",
                    modelName = "claude-3-5-sonnet-latest"
                )
                val msg = ChatMessage("u2", ChatRole.USER, "Inspect screenshot", attachments = listOf(att))
                val resp = anth.generate(LlmRequest(messages = listOf(msg), config = cfg))
                assertEquals("Claude sees image", resp.content)
                val reqBody = anthServer.takeRequest().body.readUtf8()
                assertTrue("Expected Anthropic image block", reqBody.contains("\"type\":\"image\""))
                assertTrue("Expected media_type image/jpeg", reqBody.contains("\"media_type\":\"image/jpeg\""))
            } finally {
                anthServer.shutdown()
            }
        } finally {
            tmpDir.deleteRecursively()
        }
    }

    @Test
    fun unicodeEmbeddingsBinaryRoundTripAndFlatePdfExtraction() {
        // Unicode CJK + Cyrillic + Accented embeddings should produce non-zero normalized vectors
        val cjk = LocalEmbedder.embed("人工智能本地助手离线搜索")
        val cyr = LocalEmbedder.embed("локальный ассистент поиск")
        val acc = LocalEmbedder.embed("résumé naïve café")
        assertTrue("CJK vector should be non-zero", cjk.any { it != 0f })
        assertTrue("Cyrillic vector should be non-zero", cyr.any { it != 0f })
        assertTrue("Accented vector should be non-zero", acc.any { it != 0f })
        assertTrue(LocalEmbedder.cosineSimilarity(cjk, LocalEmbedder.embed("人工智能本地助手")) > 0.3)

        // Binary BLOB embedding round-trip
        val blob = LocalEmbedder.encodeEmbeddingBytes(cjk)
        assertEquals(cjk.size * 4, blob.size)
        val decoded = LocalEmbedder.decodeEmbeddingBytes(blob)
        assertEquals(cjk.size, decoded.size)
        for (i in cjk.indices) {
            assertEquals(cjk[i], decoded[i], 1e-6f)
        }

        // FlateDecode compressed PDF stream extraction
        val pdfOpContent = "BT /F1 12 Tf 72 720 Td (Hello Compressed PDF World) Tj [(Multi) -20 (Part)] TJ ET"
        val deflater = Deflater()
        deflater.setInput(pdfOpContent.toByteArray(Charsets.ISO_8859_1))
        deflater.finish()
        val compOut = ByteArrayOutputStream()
        val buf = ByteArray(256)
        while (!deflater.finished()) {
            val n = deflater.deflate(buf)
            compOut.write(buf, 0, n)
        }
        deflater.end()

        val fakePdf = ByteArrayOutputStream().apply {
            write("%PDF-1.4\n1 0 obj << /Filter /FlateDecode >>\nstream\n".toByteArray(Charsets.ISO_8859_1))
            write(compOut.toByteArray())
            write("\nendstream\nendobj\n%%EOF".toByteArray(Charsets.ISO_8859_1))
        }.toByteArray()

        val extracted = DocumentChunker.extractPlainTextFromPdfBytes(fakePdf)
        assertTrue("Expected inflated Tj text, got: $extracted", extracted.contains("Hello Compressed PDF World"))
        assertTrue("Expected inflated TJ text, got: $extracted", extracted.contains("MultiPart"))
    }

    @Test
    fun ragCollectionsAndCacheInvalidationWork() {
        val engine = HybridRagEngine(InMemoryRagStore())
        val docA = engine.ingestText("Work Spec", "Quarterly roadmap for Android studio release", "work.md", collection = "work")
        engine.ingestText("Recipes", "Sourdough starter hydration and fermentation notes", "bread.md", collection = "personal")

        assertTrue("work" in engine.listCollections())
        assertTrue("personal" in engine.listCollections())

        val workHits = engine.search("roadmap release", topK = 5, collection = "work")
        assertEquals(1, workHits.size)
        assertEquals("Work Spec", workHits.first().docTitle)

        val personalHits = engine.search("roadmap release", topK = 5, collection = "personal")
        assertTrue(personalHits.none { it.docTitle == "Work Spec" })

        engine.deleteDocument(docA.docId)
        assertTrue(engine.search("roadmap release", topK = 5, collection = "work").isEmpty())
    }

    @Test
    fun backupExportRestoreRoundTripAndZipSlipRejected() {
        val root = Files.createTempDirectory("v148_backup").toFile()
        try {
            val wsA = File(root, "wsA").apply { mkdirs() }
            File(wsA, "AGENTS.md").writeText("# Agent Rules\nAlways test.")
            File(wsA, ".harness/memory.md").apply { parentFile?.mkdirs(); writeText("Remember Kotlin 2.1") }
            File(wsA, ".harness/personas/custom.md").apply { parentFile?.mkdirs(); writeText("# Custom Persona") }
            val zipFile = File(root, "backup.zip")

            val summary = BackupManager.exportBackupZip(
                workspaceDir = wsA,
                destZipFile = zipFile,
                nonSecretSettingsJson = """{"theme":"OLED","secretsExcluded":true}"""
            ).getOrThrow()
            assertTrue(summary.secretsExcluded)
            assertTrue(summary.includedEntries >= 4)

            // Restore into clean workspace B
            val wsB = File(root, "wsB").apply { mkdirs() }
            var restoredSettings = ""
            val restore = BackupManager.restoreBackupZip(
                sourceZipFile = zipFile,
                workspaceDir = wsB,
                onNonSecretSettingsJson = { restoredSettings = it }
            ).getOrThrow()
            assertEquals(4, restore.restoredEntries)
            assertEquals("# Agent Rules\nAlways test.", File(wsB, "AGENTS.md").readText())
            assertEquals("Remember Kotlin 2.1", File(wsB, ".harness/memory.md").readText())
            assertTrue(restoredSettings.contains("OLED"))

            // Zip-slip traversal archive must be safely skipped
            val evilZip = File(root, "evil.zip")
            ZipOutputStream(evilZip.outputStream()).use { zos ->
                zos.putNextEntry(ZipEntry("workspace/../../escaped.txt"))
                zos.write("pwned".toByteArray())
                zos.closeEntry()
            }
            val wsC = File(root, "wsC").apply { mkdirs() }
            val evilRes = BackupManager.restoreBackupZip(evilZip, wsC).getOrThrow()
            assertEquals(0, evilRes.restoredEntries)
            assertEquals(1, evilRes.skippedUnsafeEntries)
            assertFalse(File(root, "escaped.txt").exists())
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun lcsMultiHunkUnifiedDiffAndUpgradedFileSearch() {
        val before = (1..40).joinToString("\n") { "line $it" }
        val after = (1..40).joinToString("\n") { idx ->
            when (idx) {
                2 -> "line 2 UPDATED"
                38 -> "line 38 UPDATED"
                else -> "line $idx"
            }
        }
        val diff = UnifiedDiffGenerator.diff("demo.kt", before, after, contextLines = 1)
        val hunkHeaders = diff.lines().filter { it.startsWith("@@") }
        assertEquals("Distant edits should emit 2 distinct hunks:\n$diff", 2, hunkHeaders.size)
        assertFalse("Middle unchanged line 20 must NOT appear in diff", diff.contains("line 20"))

        // Upgraded file_search with regex, glob, .gitignore, binary skipping, and contextLines
        val ws = Files.createTempDirectory("v148_search").toFile()
        try {
            File(ws, ".gitignore").writeText("ignored_dir\n*.tmp\n")
            File(ws, "ignored_dir/secret.kt").apply { parentFile?.mkdirs(); writeText("val TOKEN_123 = 1") }
            File(ws, "cache.tmp").writeText("val TOKEN_999 = 1")
            File(ws, "binary.dat").writeBytes(byteArrayOf(0x00, 0x01, 0x02, 0x54, 0x4F, 0x4B))
            File(ws, "src/Main.kt").apply {
                parentFile?.mkdirs()
                writeText("package demo\n// before line\nval TOKEN_42 = 42\n// after line\n")
            }
            File(ws, "notes.txt").writeText("TOKEN_77 in text file")

            val fm = FileAccessManager(null, ws)
            val hits = fm.searchFiles(
                path = ".",
                query = "TOKEN_\\d+",
                allFilesEnabled = false,
                isRegex = true,
                glob = "**/*.kt",
                contextLines = 1
            ).getOrThrow()
            assertEquals("Only src/Main.kt should match glob + .gitignore: $hits", 1, hits.size)
            assertTrue(hits.first().contains("src/Main.kt:3:"))
            assertTrue(hits.first().contains("// before line"))
            assertTrue(hits.first().contains("// after line"))
        } finally {
            ws.deleteRecursively()
        }
    }

    @Test
    fun mcpStreamableHttpLifecycleSessionResourcesAndContentFormatting() = runBlocking {
        val seenMethods = mutableListOf<String>()
        val seenSessionHeaders = mutableListOf<String?>()
        var sawInitProtocolVersion = false

        val server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val body = request.body.readUtf8()
                seenSessionHeaders.add(request.getHeader("Mcp-Session-Id"))
                val obj = Json.parseToJsonElement(body).jsonObject
                val method = obj["method"]?.jsonPrimitive?.content.orEmpty()
                val id = obj["id"]?.jsonPrimitive?.content ?: "1"
                seenMethods.add(method)
                return when (method) {
                    "initialize" -> {
                        val pv = obj["params"]?.jsonObject?.get("protocolVersion")?.jsonPrimitive?.content
                        sawInitProtocolVersion = pv == HttpMcpClient.MCP_PROTOCOL_VERSION
                        MockResponse()
                            .addHeader("Mcp-Session-Id", "sess-xyz-99")
                            .setBody("""{"jsonrpc":"2.0","id":"$id","result":{"protocolVersion":"2025-03-26","capabilities":{"tools":{},"resources":{}}}}""")
                    }
                    "notifications/initialized" -> MockResponse().setResponseCode(202).setBody("")
                    "tools/list" -> MockResponse().setBody(
                        """{"jsonrpc":"2.0","id":"$id","result":{"tools":[{"name":"inspect_chart","description":"Returns image+text","inputSchema":{"type":"object"}}]}}"""
                    )
                    "resources/list" -> MockResponse().setBody(
                        """{"jsonrpc":"2.0","id":"$id","result":{"resources":[{"uri":"docs://guide","name":"Guide","description":"API Guide"}]}}"""
                    )
                    "resources/read" -> MockResponse().setBody(
                        """{"jsonrpc":"2.0","id":"$id","result":{"contents":[{"uri":"docs://guide","text":"Guide body text"}]}}"""
                    )
                    "tools/call" -> MockResponse().setBody(
                        """{"jsonrpc":"2.0","id":"$id","result":{"content":[{"type":"text","text":"Chart ready"},{"type":"image","mimeType":"image/png","data":"AAAA"}]}}"""
                    )
                    else -> MockResponse().setBody("""{"jsonrpc":"2.0","id":"$id","result":{}}""")
                }
            }
        }
        server.start()
        try {
            val store = InMemoryMcpServerConfigStore()
            store.upsertServer(McpServerConfig("remote1", "Remote", "HTTP", server.url("/mcp").toString(), enabled = true))
            val registry = ToolRegistry()
            val mgr = McpClientManager(LocalMcpServer(InMemoryNotesTasksStore()), store, registry)

            val tools = mgr.refreshAndRegisterAll()
            assertTrue("Expected remote tool registered", tools.any { it == "mcp_remote1_inspect_chart" })
            assertTrue("initialize must send MCP protocolVersion", sawInitProtocolVersion)
            assertTrue("notifications/initialized must be sent", "notifications/initialized" in seenMethods)
            assertTrue("Mcp-Session-Id should be forwarded after initialize", seenSessionHeaders.drop(1).any { it == "sess-xyz-99" })

            // Verify non-text MCP content formatting
            val callOut = mgr.testInvokeTool("mcp_remote1_inspect_chart", "{}").getOrThrow()
            assertTrue(callOut.contains("Chart ready"))
            assertTrue(callOut.contains("[MCP Image: image/png"))

            // Verify resources discovery & read (includes both local & remote resources)
            assertTrue(mgr.discoveredResources().any { it.serverId == "remote1" && it.uri == "docs://guide" })
            val resOut = mgr.readResource("remote1", "docs://guide").getOrThrow()
            assertTrue(resOut.contains("Guide body text"))
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun expandedGitHubClientEndpointsAndAutomationDefaults() = runBlocking {
        val server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val p = request.path.orEmpty()
                return when {
                    p.endsWith("/issues/7") -> MockResponse().setBody(
                        """{"number":7,"state":"open","title":"Fix crash","body":"Stack trace here","html_url":"https://gh/7","user":{"login":"alice"}}"""
                    )
                    p.contains("/issues/7/comments") && request.method == "GET" -> MockResponse().setBody(
                        """[{"user":{"login":"bob"},"body":"Confirmed!"}]"""
                    )
                    p.contains("/issues/7/comments") && request.method == "POST" -> MockResponse().setBody(
                        """{"html_url":"https://gh/7#comment-1"}"""
                    )
                    p.endsWith("/pulls/7") -> MockResponse().setBody("diff --git a/a.kt b/a.kt\n+fixed")
                    p.startsWith("/search/code") -> MockResponse().setBody(
                        """{"items":[{"path":"src/App.kt","html_url":"https://gh/App.kt","repository":{"full_name":"o/r"}}]}"""
                    )
                    p.contains("/commits") -> MockResponse().setBody(
                        """[{"sha":"1234567abcdef","commit":{"message":"Initial commit","author":{"name":"Dev"}}}]"""
                    )
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }
        server.start()
        try {
            val client = GitHubClient(tokenProvider = { "ghp_test" }, apiBaseUrl = server.url("").toString())
            val issue = client.getIssueOrPr("o", "r", 7).getOrThrow()
            assertTrue(issue.contains("Fix crash") && issue.contains("@bob: Confirmed!"))

            val diff = client.getPrDiff("o", "r", 7).getOrThrow()
            assertTrue(diff.contains("+fixed"))

            val code = client.searchCode("App", "o", "r").getOrThrow()
            assertTrue(code.contains("o/r/src/App.kt"))

            val comment = client.addComment("o", "r", 7, "LGTM").getOrThrow()
            assertTrue(comment.contains("Posted comment on #7"))

            val commits = client.listCommits("o", "r").getOrThrow()
            assertTrue(commits.contains("1234567 Initial commit"))
        } finally {
            server.shutdown()
        }

        // Scheduled Automations defaults & serialization round-trip
        val routines = AutomationScheduler.defaultRoutines()
        assertEquals(2, routines.size)
        assertTrue(routines.all { !it.enabled })
        val json = Json { encodeDefaults = true }
        val encoded = json.encodeToString(routines)
        val decoded = json.decodeFromString<List<ScheduledAutomationConfig>>(encoded)
        assertEquals(routines, decoded)
    }
}
