package com.localagent.app.core.evals

import com.localagent.app.core.llm.LlmConfig
import com.localagent.app.core.model.ChatMessage
import com.localagent.app.core.model.ChatRole
import com.localagent.app.core.model.ModelProviderType
import com.localagent.app.core.skills.InstantComposerPrefix
import com.localagent.app.core.skills.UnifiedRulesAndMemoryEngine
import com.localagent.app.ui.resolveInstantMemoryBubbleText
import com.localagent.app.ui.tryAcquireBusyMarketplaceId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CostSummaryAndMarketplaceGuardTest {

    private val sampleMessages = listOf(
        ChatMessage(id = "u1", role = ChatRole.USER, content = "Hello"),
        ChatMessage(
            id = "a1",
            role = ChatRole.ASSISTANT,
            content = "Hi there!",
            promptTokens = 2_000,
            completionTokens = 500,
            cachedTokens = 1_000,
            cacheWriteTokens = 200
        )
    )

    @Test
    fun costSummary_localGguf_labelsAsOnDeviceLocalInference() {
        val summary = HarnessDoctor.computeSessionCost(
            messages = sampleMessages,
            config = LlmConfig(
                providerType = ModelProviderType.LOCAL_GGUF,
                modelName = "qwen2.5-3b-instruct-q4_k_m.gguf"
            )
        )
        assertTrue(summary.isLocalFree)
        assertFalse(summary.isCloudFreeTier)
        assertEquals(0.0, summary.estimatedCostUsd, 0.0)
        assertEquals(0.0, summary.cacheSavingsUsd, 0.0)

        val md = summary.toMarkdown()
        assertTrue(md.contains("100% On-Device / Free"))
        assertTrue(md.contains("(local inference)"))
        assertFalse(md.contains("Cloud API"))
    }

    @Test
    fun costSummary_cloudFreeTier_labelsAsCloudFreeTierNotLocal() {
        val summary = HarnessDoctor.computeSessionCost(
            messages = sampleMessages,
            config = LlmConfig(
                providerType = ModelProviderType.OPENAI_COMPATIBLE,
                modelName = "z-ai/glm-5.3:free"
            )
        )
        assertTrue(summary.isLocalFree)
        assertTrue(summary.isCloudFreeTier)
        assertEquals(0.0, summary.estimatedCostUsd, 0.0)
        assertEquals(0.0, summary.cacheSavingsUsd, 0.0)

        val md = summary.toMarkdown()
        assertTrue(md.contains("Cloud API · Free Tier"))
        assertTrue(md.contains("(cloud free tier)"))
        assertFalse(md.contains("On-Device"))
        assertFalse(md.contains("local inference"))
    }

    @Test
    fun costSummary_openrouterFree_labelsAsCloudFreeTierNotLocal() {
        val summary = HarnessDoctor.computeSessionCost(
            messages = sampleMessages,
            config = LlmConfig(
                providerType = ModelProviderType.OPENAI_COMPATIBLE,
                modelName = "openrouter/free"
            )
        )
        assertTrue(summary.isCloudFreeTier)
        val md = summary.toMarkdown()
        assertTrue(md.contains("Cloud API · Free Tier"))
        assertTrue(md.contains("(cloud free tier)"))
        assertFalse(md.contains("On-Device"))
        assertFalse(md.contains("local inference"))
    }

    @Test
    fun costSummary_paidCloud_labelsAsCloudApiWithCost() {
        val summary = HarnessDoctor.computeSessionCost(
            messages = sampleMessages,
            config = LlmConfig(
                providerType = ModelProviderType.OPENAI_COMPATIBLE,
                modelName = "claude-sonnet-4-6"
            )
        )
        assertFalse(summary.isLocalFree)
        assertFalse(summary.isCloudFreeTier)
        assertTrue(summary.estimatedCostUsd > 0.0)
        assertTrue(summary.cacheSavingsUsd > 0.0)

        val md = summary.toMarkdown()
        assertTrue(md.contains("(Cloud API)"))
        assertFalse(md.contains("Free Tier"))
        assertFalse(md.contains("On-Device"))
        assertFalse(md.contains("local inference"))
    }

    @Test
    fun costSummary_defaultConstructor_keepsBackwardsCompatibility() {
        val summary = SessionCostSummary(
            turnCount = 1,
            inputTokens = 100,
            outputTokens = 50,
            cachedReadTokens = 0,
            cacheWriteTokens = 0,
            cacheHitPercent = 0.0,
            estimatedCostUsd = 0.0,
            cacheSavingsUsd = 0.0,
            isLocalFree = true,
            modelLabel = "local-model"
        )
        assertFalse(summary.isCloudFreeTier)
        assertTrue(summary.toMarkdown().contains("100% On-Device / Free"))
    }

    @Test
    fun instantMemoryBubbleText_preservesRawTopicPrefixVerbatim() {
        val raw = "#topic:qa test_memory_entry"
        val parsed = UnifiedRulesAndMemoryEngine.parseInstantPrefix(raw) as InstantComposerPrefix.MemoryNote
        assertEquals("qa", parsed.topic)
        assertEquals("test_memory_entry", parsed.entry)

        assertEquals(raw, resolveInstantMemoryBubbleText(raw, parsed.entry))
        assertEquals("#fallback_entry", resolveInstantMemoryBubbleText("", "fallback_entry"))
        assertEquals("#fallback_entry", resolveInstantMemoryBubbleText(null, "fallback_entry"))
    }

    @Test
    fun marketplaceBusyGuard_rejectsDuplicateAcquireUntilReleased() {
        val (firstOk, afterFirst) = tryAcquireBusyMarketplaceId(emptySet(), "mcp-context7")
        assertTrue(firstOk)
        assertTrue("mcp-context7" in afterFirst)

        val (dupOk, afterDup) = tryAcquireBusyMarketplaceId(afterFirst, "mcp-context7")
        assertFalse(dupOk)
        assertEquals(afterFirst, afterDup)

        val (otherOk, afterOther) = tryAcquireBusyMarketplaceId(afterFirst, "skill-code-review")
        assertTrue(otherOk)
        assertEquals(setOf("mcp-context7", "skill-code-review"), afterOther)

        val released = afterOther - "mcp-context7"
        val (reacquireOk, afterReacquire) = tryAcquireBusyMarketplaceId(released, "mcp-context7")
        assertTrue(reacquireOk)
        assertTrue("mcp-context7" in afterReacquire)
    }
}
