package com.pocket.app.core.llm

import com.pocket.app.core.model.ChatMessage
import com.pocket.app.core.model.ChatRole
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
                pruneScratchDir(scratchDir)
                val displaySpillPath = formatSpillPath(file)
                spillRef = " Full output saved to $displaySpillPath — use file_read(path, startLine, endLine) or file_search to inspect."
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
            listOf(
                ChatMessage(
                    id = "compacted-summary",
                    role = ChatRole.SYSTEM,
                    content = buildStructuredCompactionSummary(droppedMessages, safeBudget)
                )
            )
        } else {
            emptyList()
        }

        return systemMessages + summary + keptTail
    }

    /**
     * Structured Semantic Compaction (Component 8):
     * Preserves User Goals, Modified Files, Tools Used, Key Decisions, and Recent Errors instead of
     * blind 90-character slices when compacting long sessions.
     */
    fun buildStructuredCompactionSummary(droppedMessages: List<ChatMessage>, tokenBudget: Int): String {
        val userGoals = droppedMessages
            .filter { it.role == ChatRole.USER && it.content.isNotBlank() }
            .takeLast(3)
            .map { it.content.replace('\n', ' ').trim().take(110) }

        val modifiedFiles = droppedMessages
            .filter { it.role == ChatRole.TOOL && !it.diffPreview.isNullOrBlank() }
            .mapNotNull { m ->
                m.diffPreview?.lines()?.firstOrNull { it.startsWith("+++ b/") }?.removePrefix("+++ b/")?.trim()
            }
            .distinct()
            .takeLast(8)

        val toolsUsed = droppedMessages
            .filter { it.role == ChatRole.TOOL && !it.toolName.isNullOrBlank() }
            .mapNotNull { it.toolName }
            .groupingBy { it }
            .eachCount()
            .entries
            .sortedByDescending { it.value }
            .take(6)
            .map { "${it.key}×${it.value}" }

        val keyReplies = droppedMessages
            .filter { it.role == ChatRole.ASSISTANT && it.content.isNotBlank() && it.toolCalls.isEmpty() }
            .takeLast(2)
            .map { it.content.replace('\n', ' ').trim().take(130) }

        val errors = droppedMessages
            .filter { it.role == ChatRole.TOOL && !it.toolSuccess }
            .takeLast(2)
            .map { "${it.toolName ?: "tool"}: ${it.content.replace('\n', ' ').take(90)}" }

        return buildString {
            appendLine("[Compacted ${droppedMessages.size} earlier messages (budget=$tokenBudget)]:")
            if (userGoals.isNotEmpty()) appendLine("- Goals: ${userGoals.joinToString(" | ")}")
            if (modifiedFiles.isNotEmpty()) appendLine("- Modified files: ${modifiedFiles.joinToString(", ")}")
            if (toolsUsed.isNotEmpty()) appendLine("- Tools run: ${toolsUsed.joinToString(", ")}")
            if (keyReplies.isNotEmpty()) appendLine("- Decisions/Findings: ${keyReplies.joinToString(" | ")}")
            if (errors.isNotEmpty()) appendLine("- Prior errors: ${errors.joinToString(" | ")}")
        }.trimEnd()
    }

    /**
     * Formats a spilled tool-output file path cleanly for the agent prompt:
     * returns `.pocket/...` when inside `.pocket/`, otherwise `.harness/scratch/<name>`.
     */
    fun formatSpillPath(file: File): String {
        val norm = file.absolutePath.replace('\\', '/')
        val idx = norm.indexOf("/.pocket/")
        if (idx >= 0) {
            return norm.substring(idx + 1)
        }
        return ".harness/scratch/${file.name}"
    }

    /**
     * Scratch-file garbage collector (Component 5: Filesystem):
     * Prunes `.harness/scratch/` or `.pocket/pocket/brain/<id>/scratch/` files exceeding age, count,
     * or total byte ceilings so long-lived workspaces never accumulate unbounded spilled tool outputs.
     */
    fun pruneScratchDir(
        scratchDir: File,
        maxFiles: Int = 40,
        maxTotalBytes: Long = 2_000_000L,
        maxAgeMs: Long = 7L * 24 * 60 * 60 * 1000L,
        nowMs: Long = System.currentTimeMillis()
    ): Int {
        if (!scratchDir.exists() || !scratchDir.isDirectory) return 0
        val files = scratchDir.listFiles { f -> f.isFile }?.toMutableList() ?: return 0
        if (files.isEmpty()) return 0

        var deleted = 0
        val iter = files.iterator()
        while (iter.hasNext()) {
            val f = iter.next()
            if (nowMs - f.lastModified() > maxAgeMs) {
                if (runCatching { f.delete() }.getOrDefault(false)) {
                    deleted++
                    iter.remove()
                }
            }
        }

        // Oldest first for count and byte-budget trimming
        files.sortBy { it.lastModified() }
        var totalBytes = files.sumOf { it.length() }
        var idx = 0
        while (idx < files.size && (files.size - idx > maxFiles || totalBytes > maxTotalBytes)) {
            val f = files[idx]
            val len = f.length()
            if (runCatching { f.delete() }.getOrDefault(false)) {
                deleted++
                totalBytes -= len
            }
            idx++
        }
        return deleted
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

    /**
     * Unicode-aware token splitter supporting Latin, accented scripts, Cyrillic, Arabic,
     * Devanagari, and CJK characters (fixes Wave 3 ASCII-only zero-vector bug).
     */
    fun tokenizeUnicode(text: String): List<String> {
        val rawTokens = text.lowercase()
            .split(Regex("[^\\p{L}\\p{N}_]+"))
            .filter { it.isNotEmpty() }
        val result = mutableListOf<String>()
        for (tok in rawTokens) {
            if (tok in stopwords) continue
            val hasNonAscii = tok.any { it.code > 0x2E7F }
            if (hasNonAscii) {
                if (tok.length == 1) {
                    result.add(tok)
                } else {
                    result.add(tok)
                    // Emit overlapping character bigrams for CJK / unsegmented non-Latin scripts
                    for (i in 0 until tok.length - 1) {
                        result.add(tok.substring(i, i + 2))
                    }
                }
            } else if (tok.length >= 2) {
                result.add(tok)
            }
        }
        return result
    }

    fun embed(text: String): List<Float> {
        val vec = FloatArray(DIMENSIONS)
        val tokens = tokenizeUnicode(text)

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

    fun encodeEmbeddingBytes(embedding: List<Float>): ByteArray {
        val buf = java.nio.ByteBuffer.allocate(embedding.size * 4).order(java.nio.ByteOrder.LITTLE_ENDIAN)
        for (v in embedding) buf.putFloat(v)
        return buf.array()
    }

    fun decodeEmbeddingBytes(bytes: ByteArray): List<Float> {
        if (bytes.isEmpty() || bytes.size % 4 != 0) return emptyList()
        val buf = java.nio.ByteBuffer.wrap(bytes).order(java.nio.ByteOrder.LITTLE_ENDIAN)
        val count = bytes.size / 4
        return List(count) { buf.float }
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
