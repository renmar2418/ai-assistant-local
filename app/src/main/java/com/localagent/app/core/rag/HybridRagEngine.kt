package com.localagent.app.core.rag

import com.localagent.app.core.llm.LocalEmbedder
import com.localagent.app.core.llm.TokenBudgetManager
import com.localagent.app.core.model.RagChunkRecord
import com.localagent.app.core.model.RagDocumentRecord
import com.localagent.app.core.storage.RagStore
import java.util.UUID

/**
 * Recursive text chunker with overlap respecting markdown headers, paragraphs, and sentences.
 */
object DocumentChunker {
    fun chunkText(
        text: String,
        maxChars: Int = 900,
        overlapChars: Int = 140
    ): List<String> {
        val cleaned = text.replace("\r\n", "\n").trim()
        if (cleaned.isEmpty()) return emptyList()
        if (cleaned.length <= maxChars) return listOf(cleaned)

        val paragraphs = cleaned.split(Regex("\n{2,}"))
        val chunks = mutableListOf<String>()
        val current = StringBuilder()

        for (para in paragraphs) {
            val trimmed = para.trim()
            if (trimmed.isEmpty()) continue
            if (current.isNotEmpty() && current.length + trimmed.length + 2 > maxChars) {
                chunks.add(current.toString().trim())
                val overlap = current.toString().takeLast(overlapChars)
                current.clear()
                if (overlap.isNotBlank()) current.append(overlap).append("\n")
            }
            if (trimmed.length > maxChars) {
                // Split oversized paragraph into sliding slices
                var start = 0
                while (start < trimmed.length) {
                    val end = (start + maxChars).coerceAtMost(trimmed.length)
                    chunks.add(trimmed.substring(start, end).trim())
                    if (end == trimmed.length) break
                    start = (end - overlapChars).coerceAtLeast(start + 1)
                }
            } else {
                if (current.isNotEmpty()) current.append("\n\n")
                current.append(trimmed)
            }
        }
        if (current.isNotBlank()) {
            chunks.add(current.toString().trim())
        }
        return chunks
    }

    /**
     * Lightweight offline PDF text stream extractor (handles uncompressed/simple literal text strings).
     */
    fun extractPlainTextFromPdfBytes(bytes: ByteArray): String {
        val raw = String(bytes, Charsets.ISO_8859_1)
        val matches = Regex("\\(([^()\\\\]{3,240})\\)\\s*Tj").findAll(raw)
        val extracted = matches.map { it.groupValues[1].trim() }.filter { it.any(Char::isLetter) }.joinToString(" ")
        return extracted.ifBlank {
            raw.replace(Regex("[^\\x20-\\x7E\\n]"), " ").replace(Regex("\\s+"), " ").trim().take(12_000)
        }
    }
}

data class RagSearchHit(
    val chunkId: String,
    val docId: String,
    val docTitle: String,
    val content: String,
    val rrfScore: Double,
    val keywordRank: Int?,
    val vectorRank: Int?,
    val cosineScore: Double
)

/**
 * Step 4: Hybrid RAG engine combining BM25/FTS5 keyword search + local vector cosine similarity
 * fused via Reciprocal Rank Fusion (RRF) reranking and packed within a token budget.
 */
class HybridRagEngine(private val ragStore: RagStore) {

    fun ingestText(
        title: String,
        content: String,
        sourceUri: String,
        mimeType: String = "text/plain",
        docId: String = "doc-${UUID.randomUUID().toString().take(8)}"
    ): RagDocumentRecord {
        val slices = DocumentChunker.chunkText(content)
        val chunks = slices.mapIndexed { idx, slice ->
            RagChunkRecord(
                chunkId = "$docId-c$idx",
                docId = docId,
                chunkIndex = idx,
                content = slice,
                embedding = LocalEmbedder.embed(slice),
                tokenCount = TokenBudgetManager.estimateTokens(slice)
            )
        }
        val doc = RagDocumentRecord(
            docId = docId,
            title = title,
            sourceUri = sourceUri,
            mimeType = mimeType,
            chunkCount = chunks.size
        )
        ragStore.upsertDocument(doc, chunks)
        return doc
    }

    fun listDocuments(): List<RagDocumentRecord> = ragStore.listDocuments()

    fun deleteDocument(docId: String) = ragStore.deleteDocument(docId)

    fun search(
        query: String,
        topK: Int = 5,
        tokenBudget: Int = 1400,
        rrfK: Int = 60
    ): List<RagSearchHit> {
        if (query.isBlank()) return emptyList()
        val docsById = ragStore.listDocuments().associateBy { it.docId }

        val keywordHits = ragStore.searchKeyword(query, limit = topK * 4)
        val keywordRankMap = HashMap<String, Int>()
        keywordHits.forEachIndexed { idx, (chunk, _) -> keywordRankMap[chunk.chunkId] = idx + 1 }

        val queryVec = LocalEmbedder.embed(query)
        val allChunks = ragStore.getAllChunks()
        val vectorRanked = allChunks.map { chunk ->
            chunk to LocalEmbedder.cosineSimilarity(queryVec, chunk.embedding)
        }.filter { it.second > 0.02 }
            .sortedByDescending { it.second }
            .take(topK * 4)

        val vectorRankMap = HashMap<String, Pair<Int, Double>>()
        vectorRanked.forEachIndexed { idx, (chunk, cos) -> vectorRankMap[chunk.chunkId] = (idx + 1) to cos }

        val candidateChunks = LinkedHashMap<String, RagChunkRecord>()
        keywordHits.forEach { candidateChunks[it.first.chunkId] = it.first }
        vectorRanked.forEach { candidateChunks[it.first.chunkId] = it.first }

        val fused = candidateChunks.values.map { chunk ->
            val kwRank = keywordRankMap[chunk.chunkId]
            val vecEntry = vectorRankMap[chunk.chunkId]
            val rrf = (if (kwRank != null) 1.0 / (rrfK + kwRank) else 0.0) +
                (if (vecEntry != null) 1.0 / (rrfK + vecEntry.first) else 0.0)
            RagSearchHit(
                chunkId = chunk.chunkId,
                docId = chunk.docId,
                docTitle = docsById[chunk.docId]?.title ?: chunk.docId,
                content = chunk.content,
                rrfScore = rrf,
                keywordRank = kwRank,
                vectorRank = vecEntry?.first,
                cosineScore = vecEntry?.second ?: 0.0
            )
        }.sortedByDescending { it.rrfScore }

        val packed = mutableListOf<RagSearchHit>()
        var usedTokens = 0
        for (hit in fused) {
            val tokens = TokenBudgetManager.estimateTokens(hit.content) + 12
            if (packed.size >= topK) break
            if (packed.isNotEmpty() && usedTokens + tokens > tokenBudget) break
            packed.add(hit)
            usedTokens += tokens
        }
        return packed
    }
}
