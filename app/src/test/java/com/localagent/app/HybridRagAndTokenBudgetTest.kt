package com.localagent.app

import com.localagent.app.core.llm.TokenBudgetManager
import com.localagent.app.core.llm.ToolSchemaParser
import com.localagent.app.core.model.ChatMessage
import com.localagent.app.core.model.ChatRole
import com.localagent.app.core.rag.DocumentChunker
import com.localagent.app.core.rag.HybridRagEngine
import com.localagent.app.core.storage.InMemoryRagStore
import org.junit.Assert.*
import org.junit.Test

class HybridRagAndTokenBudgetTest {

    @Test
    fun hybridRagChunksAndReranksRelevantDocsFirst() {
        val rag = HybridRagEngine(InMemoryRagStore())
        rag.ingestText("Cooking", "Simmer tomatoes with basil and olive oil for twenty minutes.", "doc://cook")
        rag.ingestText("Agentic Graphs", "LangGraph checkpoints enable crash-proof resume, human-in-the-loop approvals, and idempotency keys.", "doc://graph")
        rag.ingestText("Gardening", "Water succulent plants lightly once every two weeks in sunny soil.", "doc://garden")

        val hits = rag.search("LangGraph checkpoints resume idempotency", topK = 2)
        assertTrue(hits.isNotEmpty())
        assertEquals("Agentic Graphs", hits.first().docTitle)
        assertTrue(hits.first().rrfScore > 0.0)
    }

    @Test
    fun chunkerProducesOverlappingChunks() {
        val longText = (1..20).joinToString("\n\n") { "Paragraph $it contains details about local on-device AI agents and memory." }
        val chunks = DocumentChunker.chunkText(longText, maxChars = 220, overlapChars = 40)
        assertTrue(chunks.size >= 4)
    }

    @Test
    fun tokenBudgetCompactsOlderMessages() {
        val msgs = listOf(ChatMessage("s", ChatRole.SYSTEM, "System instructions")) +
            (1..25).map { ChatMessage("m$it", ChatRole.USER, "Message number $it " + "token ".repeat(40)) }
        val compacted = TokenBudgetManager.compactMessages(msgs, tokenBudget = 400)
        assertTrue(compacted.size < msgs.size)
        assertEquals(ChatRole.SYSTEM, compacted.first().role)
        assertEquals(msgs.last().id, compacted.last().id)
    }

    @Test
    fun toolSchemaParserExtractsXmlAndFencedJsonCalls() {
        val xmlRaw = """Thinking... <tool_call>{"name":"file_read","arguments":{"path":"welcome.md"}}</tool_call>"""
        val (clean, calls) = ToolSchemaParser.extractToolCalls(xmlRaw, setOf("file_read"))
        assertEquals("Thinking...", clean)
        assertEquals(1, calls.size)
        assertEquals("file_read", calls.first().name)

        val fenced = "```json\n{\"tool\":\"terminal_exec\",\"arguments\":{\"command\":\"pwd\"}}\n```"
        val (_, fCalls) = ToolSchemaParser.extractToolCalls(fenced, setOf("terminal_exec"))
        assertEquals(1, fCalls.size)
        assertEquals("terminal_exec", fCalls.first().name)
    }

    @Test
    fun allKotlinRegexesAvoidUnescapedClosingBraceForAndroidIcu() {
        val srcDir = java.io.File("src/main/java")
        if (!srcDir.exists()) return
        val offenders = mutableListOf<String>()
        srcDir.walkTopDown().filter { it.extension == "kt" }.forEach { file ->
            file.readLines().forEachIndexed { idx, line ->
                // Check for literal .*?} (the exact Android ICU PatternSyntaxException culprit)
                if (line.contains("Regex(") && line.contains(".*?") && Regex("""\.\*\?(?<!\\)\}""").containsMatchIn(line)) {
                    offenders.add("${file.name}:${idx + 1}: ${line.trim()}")
                }
            }
        }
        assertTrue("Found unescaped '}' in Android Regex (crashes ICU): $offenders", offenders.isEmpty())
    }
}
