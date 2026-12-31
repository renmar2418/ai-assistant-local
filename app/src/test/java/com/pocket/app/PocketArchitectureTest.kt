package com.pocket.app

import com.pocket.app.core.graph.ControlsNode
import com.pocket.app.core.marketplace.PluginMarketplaceRepository
import com.pocket.app.core.mcp.LocalMcpServer
import com.pocket.app.core.mcp.McpClientManager
import com.pocket.app.core.model.McpServerConfig
import com.pocket.app.core.skills.SkillEngine
import com.pocket.app.core.skills.UnifiedRulesAndMemoryEngine
import com.pocket.app.core.storage.*
import com.pocket.app.core.tools.ArtifactManager
import com.pocket.app.core.tools.FileAccessManager
import com.pocket.app.core.tools.ToolExecutionContext
import com.pocket.app.core.tools.ToolRegistry
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.net.InetSocketAddress
import java.nio.file.Files

class PocketArchitectureTest {

    private fun newFilesAndWorkspace(): Pair<File, File> {
        val filesDir = Files.createTempDirectory("pocket_arch_test").toFile()
        val workspaceDir = File(filesDir, "workspace").apply { mkdirs() }
        return filesDir to workspaceDir
    }

    @Test
    fun `PocketPaths creates exact 3-folder mirror under filesDir dot-pocket`() {
        val (filesDir, workspaceDir) = newFilesAndWorkspace()
        val paths = PocketPaths(filesDir, workspaceDir).ensureLayout()

        assertEquals(File(filesDir, ".pocket").canonicalPath, paths.rootDir.canonicalPath)
        assertTrue(paths.configDir.isDirectory)
        assertTrue(paths.runtimeDir.isDirectory)
        assertTrue(paths.sandboxDir.isDirectory)
        assertTrue(paths.skillsDir.isDirectory)
        assertTrue(paths.pluginsDir.isDirectory)
        assertTrue(paths.projectsDir.isDirectory)
        assertTrue(paths.brainRootDir.isDirectory)
        assertTrue(paths.mcpSchemasDir.isDirectory)
        assertTrue(paths.mediaCasObjectsDir.isDirectory)
        assertTrue(paths.builtinSkillsDir.isDirectory)
        assertTrue(paths.pluginDataDir.isDirectory)
        assertTrue(paths.marketplaceCacheDir.isDirectory)
        assertTrue(paths.annotationsDir.isDirectory)
        assertTrue(paths.crashesDir.isDirectory)
        assertTrue(paths.persistentTerminalsDir.isDirectory)
        assertTrue(paths.worktreesDir.isDirectory)
        assertTrue(paths.execSandboxDir.isDirectory)

        // Derivation from workspaceDir resolves to sibling .pocket
        val derived = PocketPaths.forWorkspace(workspaceDir)
        assertEquals(paths.rootDir.canonicalPath, derived.rootDir.canonicalPath)
    }

    @Test
    fun `PocketMigrationManager migrates legacy harness files idempotently with dot-migrated marker`() {
        val (filesDir, workspaceDir) = newFilesAndWorkspace()
        val legacy = File(workspaceDir, ".harness").apply { mkdirs() }
        File(legacy, "memory.md").writeText("# Memory\n- Prefer Kotlin\n")
        File(legacy, "hooks.json").writeText("""{"version":3,"preToolUse":[]}""")
        File(File(legacy, "skills").apply { mkdirs() }, "custom-deploy.md").writeText("---\ntitle: Deploy\n---\nRun deploy.")
        File(File(legacy, "artifacts/thread_1").apply { mkdirs() }, "plan.md").writeText("# Plan")
        File(File(legacy, "bin").apply { mkdirs() }, "rish").writeText("#!/bin/sh\necho ok\n")
        val legacyTraces = File(filesDir, "traces").apply { mkdirs() }
        File(legacyTraces, "t1.json").writeText("{}")

        val paths = PocketPaths(filesDir, workspaceDir)
        val first = PocketMigrationManager.migrateIfNeeded(paths)

        assertTrue(paths.migratedMarkerFile.exists())
        assertTrue("Expected migrated files > 0, got ${first.copiedFiles}", first.copiedFiles >= 6)
        assertTrue(paths.memoryFile.readText().contains("Prefer Kotlin"))
        assertTrue(File(paths.skillsDir, "custom-deploy/SKILL.md").exists())
        assertTrue(File(paths.brainDir("thread_1"), "plan.md").exists())
        assertTrue(File(paths.binDir, "rish").exists())
        assertTrue(File(paths.tracesDir, "t1.json").exists())

        // Modify migrated file and verify re-run is idempotent and never overwrites newer .pocket content
        paths.memoryFile.writeText("# Memory\n- Updated in .pocket\n")
        val second = PocketMigrationManager.migrateIfNeeded(paths)
        assertEquals(first.copiedFiles, second.copiedFiles)
        assertTrue(paths.memoryFile.readText().contains("Updated in .pocket"))
    }

    @Test
    fun `BrainDirectoryManager MediaCasStore CrashLogStore AnnotationStore and PersistentTerminalStore work end-to-end`() {
        val (filesDir, workspaceDir) = newFilesAndWorkspace()
        val paths = PocketPaths(filesDir, workspaceDir).ensureLayout()

        // Brain transcripts & step outputs
        val brain = BrainDirectoryManager(paths)
        brain.ensureThreadBrain("thread-abc")
        val bigText = "X".repeat(2_000)
        brain.appendTranscriptEntry("thread-abc", "assistant", bigText, stepNumber = 2)
        val compactLines = brain.transcriptFile("thread-abc").readLines()
        val fullLines = brain.fullTranscriptFile("thread-abc").readLines()
        assertEquals(1, compactLines.size)
        assertEquals(1, fullLines.size)
        assertTrue(compactLines.first().contains("truncated"))
        assertTrue(fullLines.first().contains(bigText))

        val (stepFile, virtualStepPath) = brain.writeStepOutput("thread-abc", 3, "step log content")
        assertTrue(stepFile.exists())
        assertTrue(virtualStepPath.startsWith(".pocket/pocket/brain/thread-abc/.system_generated/steps/3/"))

        brain.recordAgentMessage("thread-abc", BrainMessageRecord(sender = "worker-1", recipient = "coordinator", content = "Done"))
        assertEquals(1, brain.listAgentMessages("thread-abc").size)

        val taskLog = brain.writeTaskLog("thread-abc", BrainTaskLog(taskId = "task-9", title = "Build", status = "DONE", startedAtMs = 1L, outputSnippet = "ok"))
        assertTrue(taskLog.exists())

        // Media CAS deduplication
        val cas = MediaCasStore(paths)
        val payload = "fake-png-bytes-12345".toByteArray()
        val e1 = cas.putBytes(payload, "png")
        val e2 = cas.putBytes(payload, "png")
        assertFalse(e1.deduplicated)
        assertTrue(e2.deduplicated)
        assertEquals(e1.sha256, e2.sha256)
        assertEquals(e1.file.canonicalPath, e2.file.canonicalPath)
        assertEquals(e1.file.canonicalPath, cas.findByHash(e1.sha256)?.canonicalPath)

        // Crash logs
        val crashes = CrashLogStore(paths)
        val crashFile = crashes.recordCrash(IllegalStateException("boom"), tag = "test")
        assertNotNull(crashFile)
        assertEquals(1, crashes.listCrashes().size)

        // Annotations
        val ann = AnnotationStore(paths)
        ann.upsertAnnotation(ConversationAnnotation(id = "a1", threadId = "thread-abc", snippet = "important"))
        assertEquals(1, ann.listForThread("thread-abc").size)

        // Persistent terminal
        val termStore = PersistentTerminalStore(paths)
        termStore.saveSnapshot("main", workspaceDir.absolutePath, listOf("$ ls", "welcome.md"))
        val loaded = termStore.loadSnapshot("main")
        assertNotNull(loaded)
        assertEquals(2, loaded!!.scrollbackLines.size)
    }

    @Test
    fun `3-tier skill precedence and unified plugin bundles work cleanly`() {
        val (filesDir, workspaceDir) = newFilesAndWorkspace()
        val paths = PocketPaths(filesDir, workspaceDir).ensureLayout()
        val skillEngine = SkillEngine(workspaceDir, paths)

        // Tier 1: Built-in skills synced with .manifest + .checksum
        assertTrue(paths.builtinManifestFile.exists())
        assertTrue(paths.builtinChecksumFile.exists())
        assertNotNull(skillEngine.findByCommand("plan"))

        // Tier 2: Marketplace installs plugin bundle under .pocket/config/plugins/<id>/
        val memMcpStore = InMemoryMcpServerConfigStore()
        val marketplace = PluginMarketplaceRepository(workspaceDir, memMcpStore, paths)
        val reviewItem = PluginMarketplaceRepository.BUILTIN_CATALOG.first { it.id == "skill-code-review" }
        assertTrue(marketplace.installItem(reviewItem).isSuccess)
        assertTrue(File(paths.pluginDir("skill-code-review"), "plugin.json").exists())
        assertTrue(File(paths.pluginDir("skill-code-review"), "skills/code-review/SKILL.md").exists())
        assertTrue(paths.pluginDataDirFor("skill-code-review").isDirectory)

        skillEngine.invalidateCache()
        val pluginSkill = skillEngine.findByCommand("code-review")
        assertNotNull(pluginSkill)
        assertTrue(pluginSkill!!.filePath.contains(".pocket/config/plugins/"))

        // Tier 2b overrides Tier 2a, and Tier 3 workspace overrides Tier 2
        val globalOverride = File(File(paths.skillsDir, "code-review").apply { mkdirs() }, "SKILL.md")
        globalOverride.writeText("---\ntitle: Global Override\ndescription: Global\n---\nGlobal body")
        skillEngine.invalidateCache()
        assertEquals("Global Override", skillEngine.findByCommand("code-review")?.title)

        val wsOverride = File(File(workspaceDir, ".agents/skills/code-review").apply { mkdirs() }, "SKILL.md")
        wsOverride.writeText("---\ntitle: Workspace Override\ndescription: Workspace\n---\nWorkspace body")
        skillEngine.invalidateCache()
        assertEquals("Workspace Override", skillEngine.findByCommand("code-review")?.title)
    }

    @Test
    fun `McpClientManager auto-lazy caches schemas on disk and executes via call_mcp_tool without leaking secrets`() = runBlocking {
        val (filesDir, workspaceDir) = newFilesAndWorkspace()
        val paths = PocketPaths(filesDir, workspaceDir).ensureLayout()

        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/mcp") { ex ->
            val reqBody = ex.requestBody.bufferedReader().readText()
            val respBody = when {
                reqBody.contains("\"method\":\"initialize\"") ->
                    """{"jsonrpc":"2.0","id":"1","result":{"protocolVersion":"2025-03-26","capabilities":{"tools":{}},"serverInfo":{"name":"big-srv"}}}"""
                reqBody.contains("\"method\":\"tools/list\"") -> {
                    val toolsJson = (1..8).joinToString(",") { idx ->
                        """{"name":"tool_$idx","description":"Demo tool $idx","inputSchema":{"type":"object","properties":{"q":{"type":"string"}}}}"""
                    }
                    """{"jsonrpc":"2.0","id":"2","result":{"tools":[$toolsJson]}}"""
                }
                reqBody.contains("\"method\":\"tools/call\"") ->
                    """{"jsonrpc":"2.0","id":"3","result":{"content":[{"type":"text","text":"lazy-tool-ok"}]}}"""
                else -> """{"jsonrpc":"2.0","id":"0","result":{}}"""
            }
            val bytes = respBody.toByteArray(Charsets.UTF_8)
            ex.responseHeaders.add("Content-Type", "application/json")
            ex.sendResponseHeaders(200, bytes.size.toLong())
            ex.responseBody.use { it.write(bytes) }
        }
        server.start()
        try {
            val port = server.address.port
            val cfgStore = InMemoryMcpServerConfigStore()
            cfgStore.upsertServer(
                McpServerConfig(
                    id = "big_remote",
                    name = "Big Remote MCP",
                    endpointUrl = "http://127.0.0.1:$port/mcp",
                    authHeader = "Bearer SUPER_SECRET_TOKEN_XYZ",
                    enabled = true
                )
            )
            val registry = ToolRegistry()
            val mgr = McpClientManager(
                localServer = LocalMcpServer(InMemoryNotesTasksStore()),
                serverConfigStore = cfgStore,
                toolRegistry = registry,
                pocketPaths = paths
            )
            mgr.refreshAndRegisterAll()

            // Verify non-secret config/mcp_config.json written and secret NOT leaked
            assertTrue(paths.mcpConfigJsonFile.exists())
            val mcpConfigText = paths.mcpConfigJsonFile.readText()
            assertTrue(mcpConfigText.contains("big_remote"))
            assertFalse("Raw auth token must never be written to mcp_config.json", mcpConfigText.contains("SUPER_SECRET_TOKEN_XYZ"))

            // Verify 8 tools (> threshold 6) were cached lazily on disk and NOT eagerly registered
            val schemaDir = paths.mcpServerSchemaDir("big_remote")
            assertTrue(File(schemaDir, "instructions.md").exists())
            assertTrue(File(schemaDir, "_index.json").exists())
            assertTrue(File(schemaDir, "tool_1.json").exists())
            assertTrue(File(schemaDir, "tool_8.json").exists())
            assertNull("Lazy tool should not bloat eager ToolRegistry", registry.get("mcp_big_remote_tool_1"))
            val invoker = registry.get("call_mcp_tool")
            assertNotNull("call_mcp_tool must be registered for lazy servers", invoker)

            // Invoke lazy tool via call_mcp_tool
            val res = invoker!!.execute(
                """{"serverName":"big_remote","toolName":"tool_3","arguments":{"q":"hello"}}""",
                ToolExecutionContext("t1", com.pocket.app.core.model.PermissionPolicy())
            )
            assertTrue(res.success)
            assertEquals("lazy-tool-ok", res.output)
            assertTrue(mgr.buildLazyMcpCatalogPrompt().contains("tool_3"))
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun `FileAccessManager guards dot-pocket reads writes secrets and ControlsNode protects config`() {
        val (filesDir, workspaceDir) = newFilesAndWorkspace()
        val paths = PocketPaths(filesDir, workspaceDir).ensureLayout()
        val fam = FileAccessManager(null, workspaceDir, paths)

        // Allowed read of step spill & MCP schema
        val stepFile = File(paths.brainStepsDir("t1"), "1/output.txt").apply {
            parentFile?.mkdirs()
            writeText("step spill line 1")
        }
        val readStep = fam.readTextFromSafOrLocal(".pocket/pocket/brain/t1/.system_generated/steps/1/output.txt", allFilesEnabled = false)
        assertTrue(readStep.isSuccess)
        assertEquals("step spill line 1", readStep.getOrNull())

        // Blocked write to read-only .system_generated / mcp / builtin / .migrated
        assertTrue(fam.writeText(".pocket/pocket/brain/t1/.system_generated/steps/1/output.txt", "hack", false).isFailure)
        assertTrue(fam.writeText(".pocket/pocket/mcp/srv/tool.json", "{}", false).isFailure)
        assertTrue(fam.writeText(".pocket/config/.migrated", "{}", false).isFailure)
        assertTrue(fam.deletePath(".pocket/pocket/brain/t1/.system_generated/steps/1/output.txt", false).isFailure)

        // Allowed write to editable .pocket/config/memory.md
        val memWrite = fam.writeText(".pocket/config/memory.md", "# Memory\n- Hello", false)
        assertTrue(memWrite.isSuccess)
        assertEquals(".pocket/config/memory.md", memWrite.getOrNull()?.displayPath)

        // Blocked secret/DB paths and traversal
        assertTrue(fam.resolveLocalFile(".pocket/config/.env", false).isFailure)
        assertTrue(fam.resolveLocalFile(".pocket/config/my_secret.json", false).isFailure)
        assertTrue(fam.resolveLocalFile(".pocket/pocket/local_agent.db", false).isFailure)
        assertTrue(fam.resolveLocalFile(".pocket/../../outside.txt", false).isFailure)

        // ControlsNode flags sensitive .pocket/config paths for user approval
        assertTrue(ControlsNode.isProtectedHarnessPath(".pocket/config/hooks.json"))
        assertTrue(ControlsNode.isProtectedHarnessPath(".pocket/config/skills/custom/SKILL.md"))
        assertTrue(ControlsNode.isProtectedHarnessPath(".pocket/config/plugins/demo/plugin.json"))
        assertTrue(ControlsNode.isProtectedHarnessPath(".pocket/config/agents/reviewer.md"))
        assertTrue(ControlsNode.isProtectedHarnessPath(".pocket/config/mcp_config.json"))

        // ArtifactManager writes directly into brain/<threadId>/
        val artMgr = ArtifactManager(workspaceDir, paths)
        val rec = artMgr.writeArtifact("t1", "spec.md", "# Spec\nHello").getOrThrow()
        assertTrue(rec.relativePath.startsWith(".pocket/pocket/brain/t1/"))
        assertEquals("# Spec\nHello", artMgr.readArtifactContent(rec))
    }

    @Test
    fun `BackupManager round-trips dot-pocket config and memory safely`() {
        val (filesDir1, ws1) = newFilesAndWorkspace()
        val paths1 = PocketPaths(filesDir1, ws1).ensureLayout()
        UnifiedRulesAndMemoryEngine.saveAutoMemoryNote(ws1, "Always use micro versioning")
        File(File(paths1.skillsDir, "my-skill").apply { mkdirs() }, "SKILL.md").writeText("---\ntitle: My Skill\n---\nSteps")

        val zipFile = File(paths1.backupsDir, "test-backup.zip")
        val exported = BackupManager.exportBackupZip(ws1, zipFile, pocketPaths = paths1).getOrThrow()
        assertTrue(exported.includedEntries >= 2)
        assertTrue(exported.secretsExcluded)

        val (filesDir2, ws2) = newFilesAndWorkspace()
        val paths2 = PocketPaths(filesDir2, ws2).ensureLayout()
        val restored = BackupManager.restoreBackupZip(zipFile, ws2, pocketPaths = paths2).getOrThrow()
        assertTrue(restored.restoredEntries >= 2)
        assertTrue(paths2.memoryFile.readText().contains("micro versioning"))
        assertTrue(File(paths2.skillsDir, "my-skill/SKILL.md").exists())
    }
}
