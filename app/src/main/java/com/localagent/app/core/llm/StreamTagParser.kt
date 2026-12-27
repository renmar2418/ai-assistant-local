package com.localagent.app.core.llm

/**
 * Real-time incremental stream parser that routes LLM output into three clean channels:
 * - Prose deltas (user-facing markdown response)
 * - Thinking deltas (<think>...</think> or <thought>...</thought>) -> folded into Thought accordion
 * - Tool-call drafting (<tool_call>...</tool_call>) -> hidden from live prose; emits tool name preview
 *
 * Uses a small tail lookahead buffer so partial XML tags split across BPE token boundaries
 * never leak into the visible chat stream.
 */
sealed class ParsedStreamChunk {
    data class ProseDelta(val text: String) : ParsedStreamChunk()
    data class ThinkingDelta(val text: String) : ParsedStreamChunk()
    data class ToolCallDrafting(val toolName: String?) : ParsedStreamChunk()
}

class StreamTagParser {
    private enum class Mode { PROSE, THINKING, TOOL_CALL }

    private var mode: Mode = Mode.PROSE
    private var activeCloseTag: String = ""
    private val pending = StringBuilder()
    private val toolDraftBuffer = StringBuilder()
    private var emittedDraftToolName: String? = null
    private val thinkingAccum = StringBuilder()
    private val proseAccum = StringBuilder()

    fun accumulatedThinking(): String = thinkingAccum.toString().trim()
    fun accumulatedProse(): String = proseAccum.toString().trim()

    fun push(chunk: String): List<ParsedStreamChunk> {
        if (chunk.isEmpty()) return emptyList()
        pending.append(chunk)
        return drain(flushAll = false)
    }

    fun finish(): List<ParsedStreamChunk> = drain(flushAll = true)

    private fun drain(flushAll: Boolean): List<ParsedStreamChunk> {
        val out = mutableListOf<ParsedStreamChunk>()

        while (pending.isNotEmpty()) {
            when (mode) {
                Mode.PROSE -> {
                    val text = pending.toString()
                    val match = findEarliestOpenTag(text)
                    if (match != null) {
                        val (idx, tag, targetMode, closeTag) = match
                        if (idx > 0) {
                            val safe = text.substring(0, idx)
                            proseAccum.append(safe)
                            out.add(ParsedStreamChunk.ProseDelta(safe))
                        }
                        pending.delete(0, idx + tag.length)
                        mode = targetMode
                        activeCloseTag = closeTag
                        if (targetMode == Mode.TOOL_CALL) {
                            toolDraftBuffer.clear()
                            emittedDraftToolName = null
                            out.add(ParsedStreamChunk.ToolCallDrafting(null))
                        }
                    } else if (flushAll) {
                        proseAccum.append(text)
                        out.add(ParsedStreamChunk.ProseDelta(text))
                        pending.clear()
                    } else {
                        val holdLen = longestPartialTagSuffix(text, OPEN_TAGS)
                        val emitLen = text.length - holdLen
                        if (emitLen > 0) {
                            val safe = text.substring(0, emitLen)
                            proseAccum.append(safe)
                            out.add(ParsedStreamChunk.ProseDelta(safe))
                            pending.delete(0, emitLen)
                        } else {
                            break
                        }
                    }
                }

                Mode.THINKING -> {
                    val text = pending.toString()
                    val closeIdx = text.indexOf(activeCloseTag, ignoreCase = true)
                    if (closeIdx >= 0) {
                        if (closeIdx > 0) {
                            val safe = text.substring(0, closeIdx)
                            thinkingAccum.append(safe)
                            out.add(ParsedStreamChunk.ThinkingDelta(safe))
                        }
                        pending.delete(0, closeIdx + activeCloseTag.length)
                        mode = Mode.PROSE
                        activeCloseTag = ""
                    } else if (flushAll) {
                        thinkingAccum.append(text)
                        out.add(ParsedStreamChunk.ThinkingDelta(text))
                        pending.clear()
                    } else {
                        val holdLen = longestPartialTagSuffix(text, listOf(activeCloseTag))
                        val emitLen = text.length - holdLen
                        if (emitLen > 0) {
                            val safe = text.substring(0, emitLen)
                            thinkingAccum.append(safe)
                            out.add(ParsedStreamChunk.ThinkingDelta(safe))
                            pending.delete(0, emitLen)
                        } else {
                            break
                        }
                    }
                }

                Mode.TOOL_CALL -> {
                    val text = pending.toString()
                    val closeIdx = text.indexOf(activeCloseTag, ignoreCase = true)
                    if (closeIdx >= 0) {
                        toolDraftBuffer.append(text.substring(0, closeIdx))
                        maybeDetectDraftToolName()?.let { out.add(ParsedStreamChunk.ToolCallDrafting(it)) }
                        pending.delete(0, closeIdx + activeCloseTag.length)
                        mode = Mode.PROSE
                        activeCloseTag = ""
                    } else if (flushAll) {
                        toolDraftBuffer.append(text)
                        maybeDetectDraftToolName()?.let { out.add(ParsedStreamChunk.ToolCallDrafting(it)) }
                        pending.clear()
                    } else {
                        val holdLen = longestPartialTagSuffix(text, listOf(activeCloseTag))
                        val emitLen = text.length - holdLen
                        if (emitLen > 0) {
                            toolDraftBuffer.append(text.substring(0, emitLen))
                            maybeDetectDraftToolName()?.let { out.add(ParsedStreamChunk.ToolCallDrafting(it)) }
                            pending.delete(0, emitLen)
                        } else {
                            break
                        }
                    }
                }
            }
        }
        return out
    }

    private fun maybeDetectDraftToolName(): String? {
        if (emittedDraftToolName != null) return null
        val m = TOOL_NAME_REGEX.find(toolDraftBuffer)
        val detected = m?.groupValues?.getOrNull(1)?.takeIf { it.isNotBlank() } ?: return null
        emittedDraftToolName = detected
        return detected
    }

    private data class TagHit(val index: Int, val tag: String, val mode: Mode, val closeTag: String)

    private fun findEarliestOpenTag(text: String): TagHit? {
        var best: TagHit? = null
        val specs = listOf(
            Triple("<think>", Mode.THINKING, "</think>"),
            Triple("<thought>", Mode.THINKING, "</thought>"),
            Triple("<tool_call>", Mode.TOOL_CALL, "</tool_call>")
        )
        for ((open, targetMode, close) in specs) {
            val idx = text.indexOf(open, ignoreCase = true)
            if (idx >= 0 && (best == null || idx < best.index)) {
                best = TagHit(idx, open, targetMode, close)
            }
        }
        return best
    }

    private fun longestPartialTagSuffix(text: String, tags: List<String>): Int {
        val lower = text.lowercase()
        var best = 0
        for (tag in tags) {
            val maxCheck = minOf(lower.length, tag.length - 1)
            for (len in maxCheck downTo 1) {
                if (lower.endsWith(tag.substring(0, len))) {
                    if (len > best) best = len
                    break
                }
            }
        }
        return best
    }

    companion object {
        private val OPEN_TAGS = listOf("<think>", "<thought>", "<tool_call>")
        private val TOOL_NAME_REGEX = Regex("\"(?:name|tool)\"\\s*:\\s*\"([a-zA-Z0-9_.-]+)\"")

        private val THINK_BLOCK_REGEX = Regex(
            "<(think|thought)>(.*?)(?:</\\1>|$)",
            setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE)
        )

        /**
         * Strips ONLY `<think>...</think>` / `<thought>...</thought>` from a finished response
         * while preserving `<tool_call>...</tool_call>` blocks intact for [ToolSchemaParser.extractToolCalls].
         * Returns Pair(textWithoutThink, extractedThinking).
         */
        fun stripThinkingTags(raw: String): Pair<String, String> {
            val thinkingParts = mutableListOf<String>()
            val withoutThink = THINK_BLOCK_REGEX.replace(raw) { m ->
                val inner = m.groupValues[2].trim()
                if (inner.isNotEmpty()) thinkingParts.add(inner)
                ""
            }
            return withoutThink.trim() to thinkingParts.joinToString("\n").trim()
        }
    }
}
