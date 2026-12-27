package com.localagent.app.core.rag

import com.localagent.app.core.llm.LocalEmbedder
import com.localagent.app.core.llm.TokenBudgetManager
import com.localagent.app.core.model.RagChunkRecord
import com.localagent.app.core.model.RagDocumentRecord
import com.localagent.app.core.storage.RagStore
import java.io.ByteArrayOutputStream
import java.util.UUID
import java.util.zip.Inflater

/**
 * Recursive text chunker with overlap + real offline FlateDecode PDF text extractor (Wave 3 v1.4.8).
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
     * Offline PDF text extractor supporting BOTH uncompressed PDF streams AND FlateDecode (`zlib`)
     * compressed streams (`stream ... endstream`), extracting `Tj` and `TJ` literal text operators.
     */
    fun extractPlainTextFromPdfBytes(bytes: ByteArray): String {
        val raw = String(bytes, Charsets.ISO_8859_1)
        val textParts = mutableListOf<String>()

        // 1) Scan & inflate FlateDecode streams inside `stream ... endstream`
        var searchFrom = 0
        val streamMarker = "stream"
        val endMarker = "endstream"
        while (searchFrom < raw.length) {
            val sIdx = raw.indexOf(streamMarker, searchFrom)
            if (sIdx < 0) break
            var dataStart = sIdx + streamMarker.length
            if (dataStart < raw.length && raw[dataStart] == '\r') dataStart++
            if (dataStart < raw.length && raw[dataStart] == '\n') dataStart++
            val eIdx = raw.indexOf(endMarker, dataStart)
            if (eIdx < 0) break
            var dataEnd = eIdx
            while (dataEnd > dataStart && (raw[dataEnd - 1] == '\n' || raw[dataEnd - 1] == '\r')) {
                dataEnd--
            }
            searchFrom = eIdx + endMarker.length

            val streamBytes = bytes.copyOfRange(dataStart, dataEnd)
            val inflated = tryInflateFlateStream(streamBytes)
            val candidateText = if (inflated != null) {
                String(inflated, Charsets.ISO_8859_1)
            } else {
                raw.substring(dataStart, dataEnd)
            }
            val extractedFromStream = extractPdfOperators(candidateText)
            if (extractedFromStream.isNotBlank()) {
                textParts.add(extractedFromStream)
            }
        }

        // 2) Also check top-level uncompressed PDF operators outside streams if needed
        if (textParts.isEmpty()) {
            val topLevel = extractPdfOperators(raw)
            if (topLevel.isNotBlank()) textParts.add(topLevel)
        }

        val combined = textParts.joinToString("\n").replace(Regex("[ \t]+"), " ").trim()
        return combined.ifBlank {
            raw.replace(Regex("[^\\x20-\\x7E\\n]"), " ").replace(Regex("\\s+"), " ").trim().take(12_000)
        }
    }

    private fun tryInflateFlateStream(compressed: ByteArray): ByteArray? {
        if (compressed.size < 2) return null
        val inflater = Inflater()
        return try {
            inflater.setInput(compressed)
            val out = ByteArrayOutputStream()
            val buf = ByteArray(4096)
            var total = 0
            while (!inflater.finished() && total < 2 * 1024 * 1024) {
                val n = inflater.inflate(buf)
                if (n <= 0) {
                    if (inflater.needsInput() || inflater.needsDictionary()) break
                    break
                }
                out.write(buf, 0, n)
                total += n
            }
            if (total > 0) out.toByteArray() else null
        } catch (_: Throwable) {
            null
        } finally {
            inflater.end()
        }
    }

    private fun extractPdfOperators(content: String): String {
        val sb = StringBuilder()
        // Match `(literal) Tj` and `[(lit1) -20 (lit2)] TJ`
        val tjRegex = Regex("\\(((?:\\\\.|[^()\\\\])*)\\)\\s*Tj")
        tjRegex.findAll(content).forEach { m ->
            val unescaped = unescapePdfLiteral(m.groupValues[1])
            if (unescaped.any { it.isLetterOrDigit() }) {
                if (sb.isNotEmpty()) sb.append(' ')
                sb.append(unescaped)
            }
        }
        val tjArrRegex = Regex("\\[(.*?)]\\s*TJ", RegexOption.DOT_MATCHES_ALL)
        val innerLitRegex = Regex("\\(((?:\\\\.|[^()\\\\])*)\\)")
        tjArrRegex.findAll(content).forEach { arrMatch ->
            val piece = StringBuilder()
            innerLitRegex.findAll(arrMatch.groupValues[1]).forEach { lit ->
                piece.append(unescapePdfLiteral(lit.groupValues[1]))
            }
            val text = piece.toString().trim()
            if (text.any { it.isLetterOrDigit() }) {
                if (sb.isNotEmpty()) sb.append(' ')
                sb.append(text)
            }
        }
        return sb.toString().trim()
    }

    private fun unescapePdfLiteral(raw: String): String = raw
        .replace("\\n", "\n")
        .replace("\\r", "\r")
        .replace("\\t", "\t")
        .replace("\\(", "(")
        .replace("\\)", ")")
        .replace("\\\\", "\\")
}

data class RagSearchHit(
    val chunkId: String,
    val docId: String,
    val docTitle: String,
    val content: String,
    val rrfScore: Double,
    val keywordRank: Int?,
    val vectorRank: Int?,
    val cosineScore: Double,
    val collection: String = "default"
)

/**
 * Step 4 + Wave 3 Hybrid RAG engine:
 * - Unicode BM25/FTS5 keyword search + local Unicode vector cosine similarity with RRF reranking
 * - Named RAG Collections (`collection = "default" | "Codebase" | "Work" | ...`)
 * - In-memory chunk vector cache invalidated cleanly on ingest/delete (avoids full SQLite scans)
 */
class HybridRagEngine(private val ragStore: RagStore) {

    @Volatile
    private var cachedChunks: List<RagChunkRecord>? = null

    fun invalidateCache() {
        cachedChunks = null
    }

    fun ingestText(
        title: String,
        content: String,
        sourceUri: String,
        mimeType: String = "text/plain",
        docId: String = "doc-${UUID.randomUUID().toString().take(8)}",
        collection: String = "default"
    ): RagDocumentRecord {
        val normCollection = collection.trim().ifBlank { "default" }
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
            chunkCount = chunks.size,
            collection = normCollection
        )
        ragStore.upsertDocument(doc, chunks)
        cachedChunks = null
        return doc
    }

    fun listDocuments(collection: String? = null): List<RagDocumentRecord> {
        val all = ragStore.listDocuments()
        val filter = collection?.trim()?.takeIf { it.isNotBlank() } ?: return all
        return all.filter { it.collection.equals(filter, ignoreCase = true) }
    }

    fun listCollections(): List<String> =
        (listOf("default") + ragStore.listDocuments().map { it.collection.ifBlank { "default" } })
            .distinct()
            .sorted()

    fun deleteDocument(docId: String) {
        ragStore.deleteDocument(docId)
        cachedChunks = null
    }

    fun search(
        query: String,
        topK: Int = 5,
        tokenBudget: Int = 1400,
        rrfK: Int = 60,
        collection: String? = null
    ): List<RagSearchHit> {
        if (query.isBlank()) return emptyList()
        val filterCollection = collection?.trim()?.takeIf { it.isNotBlank() }
        val allDocs = ragStore.listDocuments()
        val docsById = allDocs.associateBy { it.docId }
        val allowedDocIds = if (filterCollection != null) {
            allDocs.filter { it.collection.equals(filterCollection, ignoreCase = true) }.map { it.docId }.toSet()
        } else null
        if (allowedDocIds != null && allowedDocIds.isEmpty()) return emptyList()

        val keywordHits = ragStore.searchKeyword(query, limit = topK * 4)
            .filter { allowedDocIds == null || it.first.docId in allowedDocIds }
        val keywordRankMap = HashMap<String, Int>()
        keywordHits.forEachIndexed { idx, (chunk, _) -> keywordRankMap[chunk.chunkId] = idx + 1 }

        val queryVec = LocalEmbedder.embed(query)
        val allChunks = cachedChunks ?: ragStore.getAllChunks().also { cachedChunks = it }
        val scopedChunks = if (allowedDocIds != null) allChunks.filter { it.docId in allowedDocIds } else allChunks
        val vectorRanked = scopedChunks.map { chunk ->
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
            val doc = docsById[chunk.docId]
            RagSearchHit(
                chunkId = chunk.chunkId,
                docId = chunk.docId,
                docTitle = doc?.title ?: chunk.docId,
                content = chunk.content,
                rrfScore = rrf,
                keywordRank = kwRank,
                vectorRank = vecEntry?.first,
                cosineScore = vecEntry?.second ?: 0.0,
                collection = doc?.collection ?: "default"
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
