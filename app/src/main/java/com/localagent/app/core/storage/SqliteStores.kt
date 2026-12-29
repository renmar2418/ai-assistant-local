package com.localagent.app.core.storage

import android.content.ContentValues
import android.database.sqlite.SQLiteDatabase
import com.localagent.app.core.llm.LocalEmbedder
import com.localagent.app.core.model.*
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

internal val storeJson = Json {
    ignoreUnknownKeys = true
    encodeDefaults = true
}

internal fun parseGraphRunStatus(raw: String?): GraphRunStatus {
    if (raw.isNullOrBlank()) return GraphRunStatus.FAILED
    return runCatching { GraphRunStatus.valueOf(raw) }.getOrDefault(GraphRunStatus.FAILED)
}

internal fun extractLastPreview(state: AgentGraphState): String {
    val msgPreview = state.messages
        .lastOrNull { it.role != ChatRole.SYSTEM && it.content.isNotBlank() }
        ?.content?.trim()
    return (msgPreview ?: state.finalAnswer?.trim().orEmpty()).take(160)
}

class SqliteCheckpointStore(
    private val dbHelper: LocalAgentDbHelper,
    private val maxCheckpointsPerThread: Int = MAX_CHECKPOINTS_PER_THREAD
) : CheckpointStore {

    override fun saveCheckpoint(record: CheckpointRecord) {
        val db = dbHelper.writableDatabase
        val stateJson = storeJson.encodeToString(record.state)
        val cpCv = ContentValues().apply {
            put("checkpoint_id", record.checkpointId)
            put("thread_id", record.threadId)
            put("parent_checkpoint_id", record.parentCheckpointId)
            put("state_json", stateJson)
            put("status", record.status.name)
            put("updated_at", record.updatedAtMs)
        }
        val summaryCv = ContentValues().apply {
            put("thread_id", record.threadId)
            put("user_prompt", record.state.userPrompt)
            put("status", record.status.name)
            put("step_count", record.state.stepCount)
            put("updated_at", record.updatedAtMs)
            put("message_count", record.state.messages.count { it.role != ChatRole.SYSTEM })
            put("last_preview", extractLastPreview(record.state))
        }
        db.beginTransaction()
        try {
            db.insertWithOnConflict("checkpoints", null, cpCv, SQLiteDatabase.CONFLICT_REPLACE)
            db.insertWithOnConflict("thread_summaries", null, summaryCv, SQLiteDatabase.CONFLICT_REPLACE)
            if (dbHelper.getTableFtsBackend(db, LocalAgentDbHelper.TABLE_CHAT_MESSAGES_FTS) != FtsBackend.NONE) {
                runCatching {
                    val indexedText = record.state.messages
                        .filter { it.role != ChatRole.SYSTEM && it.content.isNotBlank() }
                        .joinToString("\n") { it.content.take(2000) }
                        .take(40_000)
                    db.execSQL("DELETE FROM chat_messages_fts WHERE thread_id = ?", arrayOf(record.threadId))
                    if (indexedText.isNotBlank()) {
                        val ftsCv = ContentValues().apply {
                            put("thread_id", record.threadId)
                            put("content", indexedText)
                        }
                        db.insert(LocalAgentDbHelper.TABLE_CHAT_MESSAGES_FTS, null, ftsCv)
                    }
                }
            }
            if (maxCheckpointsPerThread > 0) {
                db.execSQL(
                    """
                    DELETE FROM checkpoints
                    WHERE thread_id = ?
                      AND rowid NOT IN (
                          SELECT rowid FROM checkpoints
                          WHERE thread_id = ?
                          ORDER BY updated_at DESC, rowid DESC
                          LIMIT ?
                      )
                    """.trimIndent(),
                    arrayOf(record.threadId, record.threadId, maxCheckpointsPerThread.toString())
                )
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    override fun getLatestCheckpoint(threadId: String): CheckpointRecord? {
        val db = dbHelper.readableDatabase
        db.rawQuery(
            "SELECT checkpoint_id, thread_id, parent_checkpoint_id, state_json, status, updated_at " +
                "FROM checkpoints WHERE thread_id = ? ORDER BY updated_at DESC, rowid DESC LIMIT 1",
            arrayOf(threadId)
        ).use { c ->
            if (!c.moveToFirst()) return null
            return runCatching {
                CheckpointRecord(
                    checkpointId = c.getString(0),
                    threadId = c.getString(1),
                    parentCheckpointId = c.getString(2),
                    state = storeJson.decodeFromString(c.getString(3)),
                    status = parseGraphRunStatus(c.getString(4)),
                    updatedAtMs = c.getLong(5)
                )
            }.getOrNull()
        }
    }

    override fun getCheckpoints(threadId: String): List<CheckpointRecord> {
        val list = mutableListOf<CheckpointRecord>()
        dbHelper.readableDatabase.rawQuery(
            "SELECT checkpoint_id, thread_id, parent_checkpoint_id, state_json, status, updated_at " +
                "FROM checkpoints WHERE thread_id = ? ORDER BY updated_at ASC, rowid ASC",
            arrayOf(threadId)
        ).use { c ->
            while (c.moveToNext()) {
                runCatching {
                    CheckpointRecord(
                        checkpointId = c.getString(0),
                        threadId = c.getString(1),
                        parentCheckpointId = c.getString(2),
                        state = storeJson.decodeFromString(c.getString(3)),
                        status = parseGraphRunStatus(c.getString(4)),
                        updatedAtMs = c.getLong(5)
                    )
                }.getOrNull()?.let { list.add(it) }
            }
        }
        return list
    }

    override fun listThreadSummaries(): List<ThreadSummary> {
        val list = mutableListOf<ThreadSummary>()
        dbHelper.readableDatabase.rawQuery(
            "SELECT thread_id, user_prompt, status, step_count, updated_at, message_count, last_preview " +
                "FROM thread_summaries ORDER BY updated_at DESC",
            null
        ).use { c ->
            while (c.moveToNext()) {
                runCatching {
                    ThreadSummary(
                        threadId = c.getString(0),
                        userPrompt = c.getString(1).orEmpty(),
                        status = parseGraphRunStatus(c.getString(2)),
                        stepCount = c.getInt(3),
                        updatedAtMs = c.getLong(4),
                        messageCount = c.getInt(5),
                        lastPreview = c.getString(6).orEmpty()
                    )
                }.getOrNull()?.let { list.add(it) }
            }
        }
        return list
    }

    override fun listThreads(): List<CheckpointRecord> {
        // Prefer lightweight thread_summaries table so large state_json blobs never hit the 2 MB CursorWindow limit.
        val summaries = listThreadSummaries()
        if (summaries.isNotEmpty()) {
            return summaries.map { s ->
                CheckpointRecord(
                    threadId = s.threadId,
                    checkpointId = "summary-${s.threadId}",
                    parentCheckpointId = null,
                    state = AgentGraphState(
                        threadId = s.threadId,
                        traceId = "",
                        userPrompt = s.userPrompt,
                        status = s.status,
                        stepCount = s.stepCount,
                        finalAnswer = s.lastPreview.takeIf { it.isNotBlank() },
                        updatedAtMs = s.updatedAtMs
                    ),
                    status = s.status,
                    updatedAtMs = s.updatedAtMs
                )
            }
        }

        // Safe fallback if rows exist only in checkpoints (latest-per-thread subquery + per-row runCatching).
        val list = mutableListOf<CheckpointRecord>()
        dbHelper.readableDatabase.rawQuery(
            """
            SELECT c.checkpoint_id, c.thread_id, c.parent_checkpoint_id, c.state_json, c.status, c.updated_at
            FROM checkpoints c
            WHERE c.rowid = (
                SELECT c2.rowid
                FROM checkpoints c2
                WHERE c2.thread_id = c.thread_id
                ORDER BY c2.updated_at DESC, c2.rowid DESC
                LIMIT 1
            )
            ORDER BY c.updated_at DESC, c.rowid DESC
            """.trimIndent(),
            null
        ).use { c ->
            while (c.moveToNext()) {
                runCatching {
                    val threadId = c.getString(1)
                    val status = parseGraphRunStatus(c.getString(4))
                    val updatedAt = c.getLong(5)
                    val decodedState = runCatching {
                        storeJson.decodeFromString<AgentGraphState>(c.getString(3))
                    }.getOrElse {
                        AgentGraphState(
                            threadId = threadId,
                            traceId = "",
                            userPrompt = "",
                            status = status,
                            updatedAtMs = updatedAt
                        )
                    }
                    CheckpointRecord(
                        checkpointId = c.getString(0),
                        threadId = threadId,
                        parentCheckpointId = c.getString(2),
                        state = decodedState,
                        status = status,
                        updatedAtMs = updatedAt
                    )
                }.getOrNull()?.let { list.add(it) }
            }
        }
        return list
    }

    override fun deleteThread(threadId: String) {
        val db = dbHelper.writableDatabase
        db.beginTransaction()
        try {
            db.delete("checkpoints", "thread_id = ?", arrayOf(threadId))
            db.delete("thread_summaries", "thread_id = ?", arrayOf(threadId))
            db.delete("traces", "thread_id = ?", arrayOf(threadId))
            if (dbHelper.getTableFtsBackend(db, LocalAgentDbHelper.TABLE_CHAT_MESSAGES_FTS) != FtsBackend.NONE) {
                runCatching { db.execSQL("DELETE FROM chat_messages_fts WHERE thread_id = ?", arrayOf(threadId)) }
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    override fun searchThreadIdsByContent(query: String, limit: Int): Set<String> {
        val terms = LocalEmbedder.tokenizeUnicode(query).distinct().take(8)
        if (terms.isEmpty()) return emptySet()
        val hits = LinkedHashSet<String>()
        val db = dbHelper.readableDatabase
        val ftsBackend = dbHelper.getTableFtsBackend(db, LocalAgentDbHelper.TABLE_CHAT_MESSAGES_FTS)
        val matchQuery = buildFtsMatchQuery(terms, ftsBackend)
        if (matchQuery != null) {
            runCatching {
                db.rawQuery(
                    "SELECT DISTINCT thread_id FROM chat_messages_fts WHERE chat_messages_fts MATCH ? LIMIT ?",
                    arrayOf(matchQuery, limit.toString())
                ).use { c ->
                    while (c.moveToNext()) hits.add(c.getString(0))
                }
            }
        }
        if (hits.isNotEmpty()) return hits
        val like = "%${query.trim().lowercase()}%"
        runCatching {
            db.rawQuery(
                "SELECT thread_id FROM thread_summaries WHERE LOWER(user_prompt) LIKE ? OR LOWER(last_preview) LIKE ? LIMIT ?",
                arrayOf(like, like, limit.toString())
            ).use { c ->
                while (c.moveToNext()) hits.add(c.getString(0))
            }
        }
        return hits
    }

    override fun getStorageHealthStats(): StorageHealthStats = dbHelper.getStorageHealthStats()

    override fun pruneAndVacuum(): StorageHealthStats =
        dbHelper.pruneAndVacuum(maxCheckpointsPerThread = maxCheckpointsPerThread)

    companion object {
        const val MAX_CHECKPOINTS_PER_THREAD = 15
    }
}

class SqliteRagStore(private val dbHelper: LocalAgentDbHelper) : RagStore {
    override fun upsertDocument(doc: RagDocumentRecord, chunks: List<RagChunkRecord>) {
        val db = dbHelper.writableDatabase
        db.beginTransaction()
        try {
            deleteDocumentInternal(db, doc.docId)
            val docCv = ContentValues().apply {
                put("doc_id", doc.docId)
                put("title", doc.title)
                put("source_uri", doc.sourceUri)
                put("mime_type", doc.mimeType)
                put("chunk_count", chunks.size)
                put("created_at", doc.createdAtMs)
                put("collection", doc.collection.ifBlank { "default" })
            }
            db.insertWithOnConflict("rag_documents", null, docCv, SQLiteDatabase.CONFLICT_REPLACE)

            val hasRagFts = dbHelper.getTableFtsBackend(db, LocalAgentDbHelper.TABLE_RAG_CHUNKS_FTS) != FtsBackend.NONE
            for (ch in chunks) {
                val cv = ContentValues().apply {
                    put("chunk_id", ch.chunkId)
                    put("doc_id", ch.docId)
                    put("chunk_index", ch.chunkIndex)
                    put("content", ch.content)
                    put("embedding_json", "[]")
                    put("embedding_blob", LocalEmbedder.encodeEmbeddingBytes(ch.embedding))
                    put("token_count", ch.tokenCount)
                }
                db.insertWithOnConflict("rag_chunks", null, cv, SQLiteDatabase.CONFLICT_REPLACE)
                if (hasRagFts) {
                    runCatching {
                        val ftsCv = ContentValues().apply {
                            put("chunk_id", ch.chunkId)
                            put("content", ch.content)
                        }
                        db.insert(LocalAgentDbHelper.TABLE_RAG_CHUNKS_FTS, null, ftsCv)
                    }
                }
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    override fun listDocuments(): List<RagDocumentRecord> {
        val list = mutableListOf<RagDocumentRecord>()
        dbHelper.readableDatabase.rawQuery(
            "SELECT doc_id, title, source_uri, mime_type, chunk_count, created_at, collection FROM rag_documents ORDER BY created_at DESC",
            null
        ).use { c ->
            while (c.moveToNext()) {
                list.add(
                    RagDocumentRecord(
                        docId = c.getString(0),
                        title = c.getString(1),
                        sourceUri = c.getString(2),
                        mimeType = c.getString(3),
                        chunkCount = c.getInt(4),
                        createdAtMs = c.getLong(5),
                        collection = c.getString(6)?.ifBlank { "default" } ?: "default"
                    )
                )
            }
        }
        return list
    }

    override fun deleteDocument(docId: String) {
        val db = dbHelper.writableDatabase
        db.beginTransaction()
        try {
            deleteDocumentInternal(db, docId)
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    private fun deleteDocumentInternal(db: SQLiteDatabase, docId: String) {
        if (dbHelper.getTableFtsBackend(db, LocalAgentDbHelper.TABLE_RAG_CHUNKS_FTS) != FtsBackend.NONE) {
            runCatching {
                db.execSQL(
                    "DELETE FROM rag_chunks_fts WHERE chunk_id IN (SELECT chunk_id FROM rag_chunks WHERE doc_id = ?)",
                    arrayOf(docId)
                )
            }
        }
        db.delete("rag_chunks", "doc_id = ?", arrayOf(docId))
        db.delete("rag_documents", "doc_id = ?", arrayOf(docId))
    }

    private fun decodeChunkEmbedding(blob: ByteArray?, jsonFallback: String?): List<Float> {
        if (blob != null && blob.isNotEmpty()) {
            val decoded = LocalEmbedder.decodeEmbeddingBytes(blob)
            if (decoded.isNotEmpty()) return decoded
        }
        if (!jsonFallback.isNullOrBlank() && jsonFallback != "[]") {
            return runCatching { storeJson.decodeFromString<List<Float>>(jsonFallback) }.getOrDefault(emptyList())
        }
        return emptyList()
    }

    override fun getAllChunks(): List<RagChunkRecord> {
        val list = mutableListOf<RagChunkRecord>()
        dbHelper.readableDatabase.rawQuery(
            "SELECT chunk_id, doc_id, chunk_index, content, embedding_json, embedding_blob, token_count FROM rag_chunks",
            null
        ).use { c ->
            while (c.moveToNext()) {
                runCatching {
                    RagChunkRecord(
                        chunkId = c.getString(0),
                        docId = c.getString(1),
                        chunkIndex = c.getInt(2),
                        content = c.getString(3),
                        embedding = decodeChunkEmbedding(c.getBlob(5), c.getString(4)),
                        tokenCount = c.getInt(6)
                    )
                }.getOrNull()?.let { list.add(it) }
            }
        }
        return list
    }

    override fun searchKeyword(query: String, limit: Int): List<Pair<RagChunkRecord, Double>> {
        val safeTerms = LocalEmbedder.tokenizeUnicode(query).distinct().take(12)
        if (safeTerms.isEmpty()) return emptyList()

        val db = dbHelper.readableDatabase
        val ftsBackend = dbHelper.getTableFtsBackend(db, LocalAgentDbHelper.TABLE_RAG_CHUNKS_FTS)
        val matchQuery = buildFtsMatchQuery(safeTerms, ftsBackend)
        if (matchQuery != null) {
            try {
                val ftsSql = if (ftsBackend == FtsBackend.FTS5) {
                    """
                    SELECT rc.chunk_id, rc.doc_id, rc.chunk_index, rc.content, rc.embedding_json, rc.embedding_blob, rc.token_count,
                           bm25(rag_chunks_fts) AS rank
                    FROM rag_chunks_fts
                    JOIN rag_chunks rc ON rc.chunk_id = rag_chunks_fts.chunk_id
                    WHERE rag_chunks_fts MATCH ?
                    ORDER BY rank ASC
                    LIMIT ?
                    """.trimIndent()
                } else {
                    """
                    SELECT rc.chunk_id, rc.doc_id, rc.chunk_index, rc.content, rc.embedding_json, rc.embedding_blob, rc.token_count,
                           0.0 AS rank
                    FROM rag_chunks_fts
                    JOIN rag_chunks rc ON rc.chunk_id = rag_chunks_fts.chunk_id
                    WHERE rag_chunks_fts MATCH ?
                    LIMIT ?
                    """.trimIndent()
                }
                val ftsResults = mutableListOf<Pair<RagChunkRecord, Double>>()
                db.rawQuery(ftsSql, arrayOf(matchQuery, limit.toString())).use { c ->
                    while (c.moveToNext()) {
                        val chunk = RagChunkRecord(
                            chunkId = c.getString(0),
                            docId = c.getString(1),
                            chunkIndex = c.getInt(2),
                            content = c.getString(3),
                            embedding = decodeChunkEmbedding(c.getBlob(5), c.getString(4)),
                            tokenCount = c.getInt(6)
                        )
                        ftsResults.add(chunk to (-c.getDouble(7) + 1.0))
                    }
                }
                if (ftsResults.isNotEmpty()) return ftsResults
            } catch (_: Throwable) {
                // Fall through to Kotlin scan if FTS query fails unexpectedly
            }
        }

        val termSet = safeTerms.toSet()
        return getAllChunks().mapNotNull { chunk ->
            val lower = chunk.content.lowercase()
            val hits = termSet.count { lower.contains(it) }
            if (hits > 0) chunk to hits.toDouble() else null
        }.sortedByDescending { it.second }.take(limit)
    }
}

class SqliteNotesTasksStore(private val dbHelper: LocalAgentDbHelper) : NotesTasksStore {
    override fun upsertNote(note: NoteRecord) {
        val cv = ContentValues().apply {
            put("id", note.id)
            put("title", note.title)
            put("content", note.content)
            put("tags_json", storeJson.encodeToString(note.tags))
            put("updated_at", note.updatedAtMs)
        }
        dbHelper.writableDatabase.insertWithOnConflict("notes", null, cv, SQLiteDatabase.CONFLICT_REPLACE)
    }

    override fun listNotes(): List<NoteRecord> {
        val list = mutableListOf<NoteRecord>()
        dbHelper.readableDatabase.rawQuery(
            "SELECT id, title, content, tags_json, updated_at FROM notes ORDER BY updated_at DESC", null
        ).use { c ->
            while (c.moveToNext()) {
                runCatching {
                    NoteRecord(
                        id = c.getString(0),
                        title = c.getString(1),
                        content = c.getString(2),
                        tags = storeJson.decodeFromString(c.getString(3)),
                        updatedAtMs = c.getLong(4)
                    )
                }.getOrNull()?.let { list.add(it) }
            }
        }
        return list
    }

    override fun searchNotes(query: String): List<NoteRecord> {
        val like = "%${query.trim().lowercase()}%"
        val list = mutableListOf<NoteRecord>()
        dbHelper.readableDatabase.rawQuery(
            """
            SELECT id, title, content, tags_json, updated_at
            FROM notes
            WHERE LOWER(title) LIKE ? OR LOWER(content) LIKE ? OR LOWER(tags_json) LIKE ?
            ORDER BY updated_at DESC
            """.trimIndent(),
            arrayOf(like, like, like)
        ).use { c ->
            while (c.moveToNext()) {
                runCatching {
                    NoteRecord(
                        id = c.getString(0),
                        title = c.getString(1),
                        content = c.getString(2),
                        tags = storeJson.decodeFromString(c.getString(3)),
                        updatedAtMs = c.getLong(4)
                    )
                }.getOrNull()?.let { list.add(it) }
            }
        }
        return list
    }

    override fun deleteNote(id: String) {
        dbHelper.writableDatabase.delete("notes", "id = ?", arrayOf(id))
    }

    override fun upsertTask(task: TaskRecord) {
        val cv = ContentValues().apply {
            put("id", task.id)
            put("title", task.title)
            put("details", task.details)
            put("completed", if (task.completed) 1 else 0)
            put("priority", task.priority)
            put("updated_at", task.updatedAtMs)
        }
        dbHelper.writableDatabase.insertWithOnConflict("tasks", null, cv, SQLiteDatabase.CONFLICT_REPLACE)
    }

    override fun listTasks(): List<TaskRecord> {
        val list = mutableListOf<TaskRecord>()
        dbHelper.readableDatabase.rawQuery(
            "SELECT id, title, details, completed, priority, updated_at FROM tasks ORDER BY completed ASC, priority ASC, updated_at DESC",
            null
        ).use { c ->
            while (c.moveToNext()) {
                list.add(
                    TaskRecord(
                        id = c.getString(0),
                        title = c.getString(1),
                        details = c.getString(2),
                        completed = c.getInt(3) == 1,
                        priority = c.getInt(4),
                        updatedAtMs = c.getLong(5)
                    )
                )
            }
        }
        return list
    }

    override fun completeTask(id: String): Boolean {
        val cv = ContentValues().apply {
            put("completed", 1)
            put("updated_at", System.currentTimeMillis())
        }
        return dbHelper.writableDatabase.update("tasks", cv, "id = ?", arrayOf(id)) > 0
    }

    override fun deleteTask(id: String) {
        dbHelper.writableDatabase.delete("tasks", "id = ?", arrayOf(id))
    }

    override fun setPreference(key: String, value: String) {
        val cv = ContentValues().apply {
            put("pref_key", key)
            put("pref_value", value)
            put("updated_at", System.currentTimeMillis())
        }
        dbHelper.writableDatabase.insertWithOnConflict("preferences", null, cv, SQLiteDatabase.CONFLICT_REPLACE)
    }

    override fun getPreference(key: String): String? {
        dbHelper.readableDatabase.rawQuery(
            "SELECT pref_value FROM preferences WHERE pref_key = ?", arrayOf(key)
        ).use { c ->
            return if (c.moveToFirst()) c.getString(0) else null
        }
    }

    override fun listPreferences(): Map<String, String> {
        val map = LinkedHashMap<String, String>()
        dbHelper.readableDatabase.rawQuery(
            "SELECT pref_key, pref_value FROM preferences ORDER BY pref_key ASC", null
        ).use { c ->
            while (c.moveToNext()) {
                map[c.getString(0)] = c.getString(1)
            }
        }
        return map
    }
}

class SqliteTraceStore(
    private val dbHelper: LocalAgentDbHelper,
    private val maxTraceRows: Int = MAX_TRACE_ROWS
) : TraceStore {

    override fun recordSpan(span: TraceSpan) {
        val db = dbHelper.writableDatabase
        val cv = ContentValues().apply {
            put("span_id", span.spanId)
            put("trace_id", span.traceId)
            put("parent_span_id", span.parentSpanId)
            put("thread_id", span.threadId)
            put("name", span.name)
            put("node_name", span.nodeName)
            put("status", span.status)
            put("start_ms", span.startMs)
            put("end_ms", span.endMs)
            put("attributes_json", storeJson.encodeToString(span.attributes))
        }
        db.beginTransaction()
        try {
            db.insertWithOnConflict("traces", null, cv, SQLiteDatabase.CONFLICT_REPLACE)
            if (maxTraceRows > 0) {
                val count = db.rawQuery("SELECT COUNT(*) FROM traces", null).use { c ->
                    if (c.moveToFirst()) c.getLong(0) else 0L
                }
                if (count > maxTraceRows) {
                    db.execSQL(
                        """
                        DELETE FROM traces
                        WHERE rowid NOT IN (
                            SELECT rowid FROM traces
                            ORDER BY start_ms DESC, rowid DESC
                            LIMIT ?
                        )
                        """.trimIndent(),
                        arrayOf(maxTraceRows.toString())
                    )
                }
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    override fun listSpans(threadId: String?, limit: Int): List<TraceSpan> {
        val list = mutableListOf<TraceSpan>()
        val sql = if (threadId == null) {
            "SELECT span_id, trace_id, parent_span_id, thread_id, name, node_name, status, start_ms, end_ms, attributes_json FROM traces ORDER BY start_ms DESC, rowid DESC LIMIT ?"
        } else {
            "SELECT span_id, trace_id, parent_span_id, thread_id, name, node_name, status, start_ms, end_ms, attributes_json FROM traces WHERE thread_id = ? ORDER BY start_ms DESC, rowid DESC LIMIT ?"
        }
        val args = if (threadId == null) arrayOf(limit.toString()) else arrayOf(threadId, limit.toString())
        dbHelper.readableDatabase.rawQuery(sql, args).use { c ->
            while (c.moveToNext()) {
                runCatching {
                    TraceSpan(
                        spanId = c.getString(0),
                        traceId = c.getString(1),
                        parentSpanId = c.getString(2),
                        threadId = c.getString(3),
                        name = c.getString(4),
                        nodeName = c.getString(5),
                        status = c.getString(6),
                        startMs = c.getLong(7),
                        endMs = c.getLong(8),
                        attributes = runCatching {
                            storeJson.decodeFromString<Map<String, String>>(c.getString(9))
                        }.getOrDefault(emptyMap())
                    )
                }.getOrNull()?.let { list.add(it) }
            }
        }
        return list
    }

    override fun clear() {
        dbHelper.writableDatabase.delete("traces", null, null)
    }

    companion object {
        const val MAX_TRACE_ROWS = 2_000
    }
}

class SqliteModelRegistryStore(private val dbHelper: LocalAgentDbHelper) : ModelRegistryStore {
    override fun upsertModel(model: LocalModelInfo) {
        val db = dbHelper.writableDatabase
        db.beginTransaction()
        try {
            if (model.isActive) {
                db.execSQL("UPDATE local_models SET is_active = 0 WHERE id != ?", arrayOf(model.id))
            }
            val cv = ContentValues().apply {
                put("id", model.id)
                put("name", model.name)
                put("file_path", model.filePath)
                put("size_bytes", model.sizeBytes)
                put("quant", model.quant)
                put("context_length", model.contextLength)
                put("source_url", model.sourceUrl)
                put("is_active", if (model.isActive) 1 else 0)
            }
            db.insertWithOnConflict("local_models", null, cv, SQLiteDatabase.CONFLICT_REPLACE)
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    override fun listModels(): List<LocalModelInfo> {
        val list = mutableListOf<LocalModelInfo>()
        dbHelper.readableDatabase.rawQuery(
            "SELECT id, name, file_path, size_bytes, quant, context_length, source_url, is_active FROM local_models ORDER BY name ASC",
            null
        ).use { c ->
            while (c.moveToNext()) {
                list.add(
                    LocalModelInfo(
                        id = c.getString(0),
                        name = c.getString(1),
                        filePath = c.getString(2),
                        sizeBytes = c.getLong(3),
                        quant = c.getString(4),
                        contextLength = c.getInt(5),
                        sourceUrl = c.getString(6),
                        isActive = c.getInt(7) == 1
                    )
                )
            }
        }
        return list
    }

    override fun getActiveModel(): LocalModelInfo? = listModels().firstOrNull { it.isActive }

    override fun setActiveModel(id: String?) {
        val db = dbHelper.writableDatabase
        db.beginTransaction()
        try {
            db.execSQL("UPDATE local_models SET is_active = 0")
            if (id != null) {
                db.execSQL("UPDATE local_models SET is_active = 1 WHERE id = ?", arrayOf(id))
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    override fun deleteModel(id: String) {
        dbHelper.writableDatabase.delete("local_models", "id = ?", arrayOf(id))
    }
}

class SqliteMcpServerConfigStore(
    private val dbHelper: LocalAgentDbHelper,
    private val secretCodec: (String) -> String = { it },
    private val secretDecoder: (String) -> String = { it }
) : McpServerConfigStore {
    override fun upsertServer(server: McpServerConfig) {
        val encodedAuth = if (server.authHeader.isBlank()) "" else {
            runCatching { secretCodec(server.authHeader) }.getOrDefault(server.authHeader)
        }
        val cv = ContentValues().apply {
            put("id", server.id)
            put("name", server.name)
            put("transport_type", server.transportType)
            put("endpoint_url", server.endpointUrl)
            put("enabled", if (server.enabled) 1 else 0)
            put("auth_header", encodedAuth)
        }
        dbHelper.writableDatabase.insertWithOnConflict("mcp_servers", null, cv, SQLiteDatabase.CONFLICT_REPLACE)
    }

    override fun listServers(): List<McpServerConfig> {
        val list = mutableListOf<McpServerConfig>()
        dbHelper.readableDatabase.rawQuery(
            "SELECT id, name, transport_type, endpoint_url, enabled, auth_header FROM mcp_servers ORDER BY name ASC",
            null
        ).use { c ->
            while (c.moveToNext()) {
                val rawAuth = if (c.columnCount > 5 && !c.isNull(5)) c.getString(5) else ""
                val decodedAuth = if (rawAuth.isBlank()) "" else {
                    runCatching { secretDecoder(rawAuth) }.getOrDefault("")
                }
                list.add(
                    McpServerConfig(
                        id = c.getString(0),
                        name = c.getString(1),
                        transportType = c.getString(2),
                        endpointUrl = c.getString(3),
                        enabled = c.getInt(4) == 1,
                        authHeader = decodedAuth
                    )
                )
            }
        }
        return list
    }

    override fun deleteServer(id: String) {
        dbHelper.writableDatabase.delete("mcp_servers", "id = ?", arrayOf(id))
    }
}
