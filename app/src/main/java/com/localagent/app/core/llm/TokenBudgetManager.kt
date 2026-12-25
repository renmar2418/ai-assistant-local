package com.localagent.app.core.llm

import com.localagent.app.core.model.ChatMessage
import com.localagent.app.core.model.ChatRole
import java.io.File
import kotlin.math.abs
import kotlin.math.sqrt

/**
 * Step 2 + Harness Upgrade: Token estimation, atomic pair-safe context compaction,
 * Head/Tail tool-output truncation with scratch-file spilling, and local offline embeddings.
 */
object TokenBudgetManager {

    private val wordRegex = Regex("[A-Za-z0-9_]+|[^\\sA-Za-z0-9_]")

    fun estimateTokens(text: String): Int {
        if (text.isBlank()) return 0
        val roughByChars = (text.length + 3) / 4
        val roughByPieces = (wordRegex.findAll(text).count() * 1.25).toInt()
        return maxOf(1, (roughByChars + roughByPieces) / 2)
    }

    fun estimateTokens(messages: List<ChatMessage>): Int =
        messages.sumOf {
            6 + estimateTokens(it.content) + it.toolCalls.sumOf { tc -> estimateTokens(tc.name) + estimateTokens(tc.argumentsJson) }
        }

    /**
     * Head/Tail line-aware truncation for oversized tool outputs so a single `file_read` or `terminal_exec`
     * never overflows a 2048-token mobile GGUF context. When [scratchDir] is provided, the full raw output
     * is spilled to `.harness/scratch/tool_<id>.txt` so the agent can inspect any section on demand.
     */
    fun truncateToolOutputWithSpill(
        output: String,
        toolCallId: String,
        maxChars: Int,
        scratchDir: File? = null
    ): String {
        val safeMax = maxChars.coerceAtLeast(300)
        if (output.length <= safeMax) return output

        var spillRef = ""
        if (scratchDir != null) {
            runCatching {
                scratchDir.mkdirs()
                val safeId = toolCallId.replace(Regex("[^a-zA-Z0-9_-]"), "_").take(32).ifBlank { "out" }
                val file = File(scratchDir, "tool_$safeId.txt")
                file.writeText(output, Charsets.UTF_8)
                spillRef = " Full output saved to .harness/scratch/${file.name} — use file_read(path, startLine, endLine) or file_search to inspect."
            }
        }

        val lines = output.lines()
        val headBudget = (safeMax * 0.60).toInt()
        val tailBudget = (safeMax * 0.28).toInt()

        if (lines.size <= 4) {
            val omitted = output.length - headBudget - tailBudget
            return buildString {
                append(output.take(headBudget))
                append("\n...[$omitted chars omitted.$spillRef]\n")
                append(output.takeLast(tailBudget))
            }
        }

        val headLines = mutableListOf<String>()
        var hLen = 0
        for (l in lines) {
            if (hLen + l.length + 1 > headBudget && headLines.isNotEmpty()) break
            headLines.add(l)
            hLen += l.length + 1
        }

        val tailLines = ArrayDeque<String>()
        var tLen = 0
        for (i in lines.lastIndex downTo headLines.size) {
            val l = lines[i]
            if (tLen + l.length + 1 > tailBudget && tailLines.isNotEmpty()) break
            tailLines.addFirst(l)
            tLen += l.length + 1
        }

        val omittedLines = (lines.size - headLines.size - tailLines.size).coerceAtLeast(1)
        return buildString {
            appendLine(headLines.joinToString("\n"))
            appendLine("...[$omittedLines lines omitted (${output.length} chars total).$spillRef]")
            if (tailLines.isNotEmpty()) {
                append(tailLines.joinToString("\n"))
            }
        }.trimEnd()
    }

    /**
     * Atomic pair-safe compaction: keeps system messages and the newest complete turn units
     * inside [tokenBudget]. An ASSISTANT message containing `toolCalls` and all its immediately
     * following `TOOL` result messages are treated as ONE indivisible unit so compaction never
     * produces orphaned `role=tool` messages (which cause HTTP 400 errors on OpenAI APIs and
     * confuse local GGUF multi-turn loops).
     */
    fun compactMessages(messages: List<ChatMessage>, tokenBudget: Int): List<ChatMessage> {
        val safeBudget = tokenBudget.coerceAtLeast(256)
        if (estimateTokens(messages) <= safeBudget) return messages

        val systemMessages = messages.filter { it.role == ChatRole.SYSTEM }
        val nonSystem = messages.filter { it.role != ChatRole.SYSTEM }
        if (nonSystem.isEmpty()) return systemMessages

        // Group into atomic turn units: Assistant(toolCalls) + subsequent Tool results stay together
        val units = mutableListOf<List<ChatMessage>>()
        var idx = 0
        while (idx < nonSystem.size) {
            val m = nonSystem[idx]
            if (m.role == ChatRole.ASSISTANT && m.toolCalls.isNotEmpty()) {
                val group = mutableListOf(m)
                var j = idx + 1
                while (j < nonSystem.size && nonSystem[j].role == ChatRole.TOOL) {
                    group.add(nonSystem[j])
                    j++
                }
                units.add(group)
                idx = j
            } else {
                units.add(listOf(m))
                idx++
            }
        }

        val reserved = estimateTokens(systemMessages) + 64
        var remaining = (safeBudget - reserved).coerceAtLeast(128)
        val keptUnits = ArrayDeque<List<ChatMessage>>()
        val droppedMessages = mutableListOf<ChatMessage>()

        for (i in units.indices.reversed()) {
            val unit = units[i]
            val cost = estimateTokens(unit)
            if (keptUnits.isEmpty() || cost <= remaining) {
                keptUnits.addFirst(unit)
                remaining -= cost
            } else {
                droppedMessages.addAll(0, unit)
            }
        }

        val keptTail = keptUnits.flatten()
        val summary = if (droppedMessages.isNotEmpty()) {
            val highlights = droppedMessages
                .filter { it.role != ChatRole.TOOL || it.content.length <= 160 }
                .takeLast(5)
                .joinToString(" | ") { m ->
                    val tag = if (m.role == ChatRole.TOOL) "tool(${m.toolName ?: "tool"})" else m.role.name.lowercase()
                    "$tag: ${m.content.replace('\n', ' ').take(90)}"
                }
            listOf(
                ChatMessage(
                    id = "compacted-summary",
                    role = ChatRole.SYSTEM,
                    content = "[Compacted ${droppedMessages.size} earlier messages to stay within token budget=$safeBudget]: $highlights"
                )
            )
        } else {
            emptyList()
        }

        return systemMessages + summary + keptTail
    }
}

/**
 * Deterministic 256-dim local embedding generator using signed hashed word/char n-grams.
 * Runs 100% offline on Android and JVM with zero external model dependencies.
 */
object LocalEmbedder {
    const val DIMENSIONS = 256

    private val stopwords = setOf(
        "the", "and", "for", "that", "this", "with", "from", "are", "was", "were",
        "have", "has", "had", "not", "but", "you", "your", "our", "into", "about"
    )

    fun embed(text: String): List<Float> {
        val vec = FloatArray(DIMENSIONS)
        val tokens = text.lowercase()
            .split(Regex("[^a-z0-9_]+"))
            .filter { it.length >= 2 && it !in stopwords }

        if (tokens.isEmpty()) return vec.toList()

        val tf = HashMap<String, Float>()
        for (tok in tokens) {
            tf[tok] = (tf[tok] ?: 0f) + 1f
            if (tok.length >= 4) {
                for (i in 0..tok.length - 3) {
                    val tri = "#" + tok.substring(i, i + 3)
                    tf[tri] = (tf[tri] ?: 0f) + 0.35f
                }
            }
        }
        for (i in 0 until tokens.size - 1) {
            val bi = "${tokens[i]}_${tokens[i + 1]}"
            tf[bi] = (tf[bi] ?: 0f) + 0.6f
        }

        for ((feature, weight) in tf) {
            val h = feature.hashCode()
            val bucket = abs(h) % DIMENSIONS
            val sign = if ((h and 1) == 0) 1f else -1f
            vec[bucket] += sign * (1f + kotlin.math.ln(weight))
        }

        var normSq = 0.0
        for (v in vec) normSq += (v * v).toDouble()
        val norm = sqrt(normSq).toFloat()
        if (norm > 0f) {
            for (i in vec.indices) vec[i] /= norm
        }
        return vec.toList()
    }

    fun cosineSimilarity(a: List<Float>, b: List<Float>): Double {
        if (a.isEmpty() || b.isEmpty() || a.size != b.size) return 0.0
        var dot = 0.0
        var na = 0.0
        var nb = 0.0
        for (i in a.indices) {
            dot += a[i] * b[i]
            na += a[i] * a[i]
            nb += b[i] * b[i]
        }
        if (na == 0.0 || nb == 0.0) return 0.0
        return dot / (sqrt(na) * sqrt(nb))
    }
}
