package com.localagent.app.core.llm

import com.localagent.app.core.model.ChatMessage
import com.localagent.app.core.model.ChatRole
import kotlin.math.abs
import kotlin.math.sqrt

/**
 * Step 2: Token estimation, context window budgeting, compaction, and local offline embeddings.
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
        messages.sumOf { 6 + estimateTokens(it.content) + it.toolCalls.sumOf { tc -> estimateTokens(tc.name) + estimateTokens(tc.argumentsJson) } }

    /**
     * Fits conversation history inside [tokenBudget] while always keeping system messages
     * and the newest user/assistant turns. Older middle turns are compacted into a brief summary note.
     */
    fun compactMessages(messages: List<ChatMessage>, tokenBudget: Int): List<ChatMessage> {
        val safeBudget = tokenBudget.coerceAtLeast(256)
        if (estimateTokens(messages) <= safeBudget) return messages

        val systemMessages = messages.filter { it.role == ChatRole.SYSTEM }
        val nonSystem = messages.filter { it.role != ChatRole.SYSTEM }
        if (nonSystem.isEmpty()) return systemMessages

        val reserved = estimateTokens(systemMessages) + 64
        var remaining = (safeBudget - reserved).coerceAtLeast(128)
        val keptTail = ArrayDeque<ChatMessage>()
        val dropped = mutableListOf<ChatMessage>()

        for (i in nonSystem.indices.reversed()) {
            val msg = nonSystem[i]
            val cost = 6 + estimateTokens(msg.content)
            if (keptTail.isEmpty() || cost <= remaining) {
                keptTail.addFirst(msg)
                remaining -= cost
            } else {
                dropped.add(0, msg)
            }
        }

        val summary = if (dropped.isNotEmpty()) {
            val highlights = dropped.takeLast(4).joinToString(" | ") {
                "${it.role.name.lowercase()}: ${it.content.replace('\n', ' ').take(80)}"
            }
            listOf(
                ChatMessage(
                    id = "compacted-summary",
                    role = ChatRole.SYSTEM,
                    content = "[Compacted ${dropped.size} earlier messages to stay within token budget=$safeBudget]: $highlights"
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
            // Character 3-grams capture partial/morphological similarity
            if (tok.length >= 4) {
                for (i in 0..tok.length - 3) {
                    val tri = "#" + tok.substring(i, i + 3)
                    tf[tri] = (tf[tri] ?: 0f) + 0.35f
                }
            }
        }
        // Word bigrams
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
