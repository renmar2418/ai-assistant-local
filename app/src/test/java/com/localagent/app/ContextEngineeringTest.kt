package com.localagent.app

import com.localagent.app.core.llm.ContextEngineer
import com.localagent.app.core.llm.DevicePerfTuner
import com.localagent.app.core.llm.IncrementalUtf8Decoder
import com.localagent.app.core.llm.LlamaCppClient
import com.localagent.app.core.llm.LlmConfig
import com.localagent.app.core.llm.ModelHubRepository
import com.localagent.app.core.llm.PerformancePreset
import com.localagent.app.core.model.*
import com.localagent.app.core.rag.HybridRagEngine
import com.localagent.app.core.storage.InMemoryModelRegistryStore
import com.localagent.app.core.storage.InMemoryRagStore
import com.localagent.app.core.tools.ToolDefinition
import java.io.File
import org.junit.Assert.*
import org.junit.Test

class ContextEngineeringTest {

    private val sampleTools = listOf(
        ToolDefinition("file_list", "list files", ToolCategory.FILES, ToolRiskLevel.READ_ONLY),
        ToolDefinition("terminal_exec", "run shell", ToolCategory.TERMINAL, ToolRiskLevel.EXECUTE_COMMAND),
        ToolDefinition("browser_open", "open url", ToolCategory.BROWSER, ToolRiskLevel.NETWORK_READ),
        ToolDefinition("github_repo_info", "repo info", ToolCategory.GITHUB, ToolRiskLevel.NETWORK_READ),
        ToolDefinition("mcp_local_notes_create", "save note", ToolCategory.MCP, ToolRiskLevel.WRITE_LOCAL)
    )

    @Test
    fun pureChatPromptOmitsToolSchemasWhenSmartContextEnabled() {
        val selected = ContextEngineer.selectToolsForPrompt(
            prompt = "hello",
            history = emptyList(),
            enabledTools = sampleTools,
            policy = PermissionPolicy(smartContextEnabled = true, executionStyle = ExecutionStyle.AUTO)
        )
        assertTrue("Pure chat should attach 0 tools to keep prefill lean", selected.isEmpty())
    }

    @Test
    fun actionPromptSelectsOnlyRelevantToolCategories() {
        val selected = ContextEngineer.selectToolsForPrompt(
            prompt = "please check github issues and list files in workspace",
            history = emptyList(),
            enabledTools = sampleTools,
            policy = PermissionPolicy(smartContextEnabled = true, executionStyle = ExecutionStyle.AUTO)
        )
        val names = selected.map { it.name }.toSet()
        assertTrue("github_repo_info" in names)
        assertTrue("file_list" in names)
        assertFalse("browser_open" in names)
        assertFalse("mcp_local_notes_create" in names)
    }

    @Test
    fun smartContextDisabledAttachesAllEnabledTools() {
        val selected = ContextEngineer.selectToolsForPrompt(
            prompt = "hello",
            history = emptyList(),
            enabledTools = sampleTools,
            policy = PermissionPolicy(smartContextEnabled = false, executionStyle = ExecutionStyle.AUTO)
        )
        assertEquals(sampleTools.size, selected.size)
    }

    @Test
    fun autoRagInjectsTopRelevantDocsAndExcludesOffTopic() {
        val rag = HybridRagEngine(InMemoryRagStore())
        rag.ingestText("Refund Policy", "Customers can request a full refund within 30 days of purchase.", "doc://refund")
        rag.ingestText("Botany", "Succulents store water in thick fleshy leaves and prefer bright sunlight.", "doc://plants")

        val pack = ContextEngineer.buildRagContextBlock(
            prompt = "What is the refund window for a purchase?",
            ragEngine = rag,
            policy = PermissionPolicy(smartContextEnabled = true)
        )
        assertTrue(pack.docCount >= 1)
        assertTrue(pack.block.contains("Refund Policy"))
        assertTrue(pack.block.contains("30 days"))
        assertFalse(pack.block.contains("Succulents"))
    }

    @Test
    fun incrementalUtf8DecoderHandlesSplitMultiByteEmojiSafely() {
        val full = "Hello 🚀 World ✅".toByteArray(Charsets.UTF_8)
        val decoder = IncrementalUtf8Decoder()
        val sb = StringBuilder()
        // Split strictly 1 byte at a time (worst-case BPE token boundary splitting every emoji!)
        for (b in full) {
            sb.append(decoder.push(byteArrayOf(b), finish = false))
        }
        sb.append(decoder.push(ByteArray(0), finish = true))
        assertEquals("Hello 🚀 World ✅", sb.toString())
    }

    @Test
    fun parsesPromptCacheStatsCleanly() {
        val (cached, prefill) = LlamaCppClient.parseCacheStats("cached=384,prefill=27")
        assertEquals(384, cached)
        assertEquals(27, prefill)
    }

    @Test
    fun detectsBigLittleCpuTopologyAccurately() {
        // 1+3+4 flagship Snapdragon layout (kHz)
        val snap = DevicePerfTuner.computeTopologyFromFrequencies(
            listOf(1800000, 1800000, 1800000, 1800000, 2800000, 2800000, 2800000, 3200000),
            fallbackCores = 8
        )
        assertEquals(8, snap.totalCores)
        assertEquals(4, snap.performanceCores)
        assertEquals(4, snap.recommendedDecodeThreads)
        assertEquals(7, snap.recommendedPrefillThreads)

        // 4+4 mid-range SoC layout
        val mid = DevicePerfTuner.computeTopologyFromFrequencies(
            listOf(1800000, 1800000, 1800000, 1800000, 2400000, 2400000, 2400000, 2400000),
            fallbackCores = 8
        )
        assertEquals(4, mid.performanceCores)
        assertEquals(4, mid.recommendedDecodeThreads)
        assertEquals(7, mid.recommendedPrefillThreads)

        // Homogeneous 8-core layout
        val homo = DevicePerfTuner.computeTopologyFromFrequencies(
            List(8) { 2000000L },
            fallbackCores = 8
        )
        assertEquals(4, homo.recommendedDecodeThreads)
        assertEquals(7, homo.recommendedPrefillThreads)

        // Empty frequency fallback
        val fallback = DevicePerfTuner.computeTopologyFromFrequencies(emptyList(), fallbackCores = 6)
        assertEquals(6, fallback.totalCores)
        assertEquals(3, fallback.recommendedDecodeThreads)
        assertEquals(5, fallback.recommendedPrefillThreads)
    }

    @Test
    fun parsesFullNativePerfStatsAndLegacyStats() {
        val full = LlamaCppClient.parsePerfStats(
            "cached=128,prefill=42,prefill_ms=390,gen_tokens=84,gen_ms=10000,tps=8.40,kv=q8_fa"
        )
        assertEquals(128, full.cachedTokens)
        assertEquals(42, full.prefillTokens)
        assertEquals(390L, full.prefillMs)
        assertEquals(84, full.genTokens)
        assertEquals(10000L, full.genMs)
        assertEquals(8.40, full.tokensPerSec, 0.001)
        assertEquals("q8_fa", full.kvMode)

        val legacy = LlamaCppClient.parsePerfStats("cached=384,prefill=27")
        assertEquals(384, legacy.cachedTokens)
        assertEquals(27, legacy.prefillTokens)
        assertEquals(0L, legacy.prefillMs)
        assertEquals(0.0, legacy.tokensPerSec, 0.001)
        assertEquals("", legacy.kvMode)
    }

    @Test
    fun balancedPresetAndFastOnPhoneCatalogTagsConfigured() {
        val cfg = LlmConfig()
        assertEquals(PerformancePreset.BALANCED, cfg.performancePreset)
        assertEquals(2048, cfg.contextLength)

        val tempDir = File(System.getProperty("java.io.tmpdir"), "localagent-test-models")
        val hub = ModelHubRepository(
            context = null,
            modelsDir = tempDir,
            registry = InMemoryModelRegistryStore()
        )
        val fastIds = hub.curatedCatalog()
            .filter { "Fast on Phone" in it.tags }
            .map { it.id }
            .toSet()
        assertEquals(
            setOf(
                "gemma-3-1b-it-q4km",
                "qwen2.5-1.5b-instruct-q4km",
                "qwen2.5-3b-instruct-q4km",
                "llama-3.2-3b-instruct-q4km"
            ),
            fastIds
        )
    }
}
