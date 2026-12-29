package com.localagent.app.core.storage

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import com.localagent.app.core.model.AgentGraphState
import com.localagent.app.core.model.ChatRole
import java.io.File

enum class FtsBackend {
    FTS5,
    FTS4,
    NONE
}

internal fun resolveFtsBackend(compileOptions: Set<String>): FtsBackend {
    val normalized = compileOptions
        .map { it.trim().uppercase().removePrefix("SQLITE_") }
        .toSet()
    return when {
        "ENABLE_FTS5" in normalized -> FtsBackend.FTS5
        "ENABLE_FTS4" in normalized -> FtsBackend.FTS4
        else -> FtsBackend.NONE
    }
}

internal fun ftsCreateTableSql(tableName: String, keyColumn: String, backend: FtsBackend): String? = when (backend) {
    FtsBackend.FTS5 -> "CREATE VIRTUAL TABLE IF NOT EXISTS $tableName USING fts5($keyColumn UNINDEXED, content)"
    FtsBackend.FTS4 -> "CREATE VIRTUAL TABLE IF NOT EXISTS $tableName USING fts4($keyColumn, content, notindexed=$keyColumn)"
    FtsBackend.NONE -> null
}

private val FTS4_UNSAFE_CHARS_REGEX = Regex("[^A-Za-z0-9_]+")
private val FTS_OPERATOR_KEYWORDS = setOf("AND", "OR", "NOT", "NEAR")

internal fun buildFtsMatchQuery(terms: List<String>, backend: FtsBackend): String? {
    if (backend == FtsBackend.NONE || terms.isEmpty()) return null
    return when (backend) {
        FtsBackend.FTS5 -> {
            val cleaned = terms
                .map { it.replace("\"", "").replace("*", "").trim() }
                .filter { it.isNotEmpty() }
            if (cleaned.isEmpty()) null else cleaned.joinToString(" OR ") { "\"$it\"*" }
        }
        FtsBackend.FTS4 -> {
            val cleaned = terms
                .map { it.replace(FTS4_UNSAFE_CHARS_REGEX, "").trim() }
                .filter { it.isNotEmpty() && it.uppercase() !in FTS_OPERATOR_KEYWORDS }
            if (cleaned.isEmpty()) null else cleaned.joinToString(" OR ") { "$it*" }
        }
        FtsBackend.NONE -> null
    }
}

internal fun resolveTableFtsBackend(tableSql: String?): FtsBackend {
    if (tableSql.isNullOrBlank()) return FtsBackend.NONE
    return when {
        FTS5_MODULE_REGEX.containsMatchIn(tableSql) -> FtsBackend.FTS5
        FTS4_MODULE_REGEX.containsMatchIn(tableSql) -> FtsBackend.FTS4
        else -> FtsBackend.NONE
    }
}

internal fun resolveEffectiveTableFtsBackend(compileBackend: FtsBackend, tableSql: String?): FtsBackend {
    if (compileBackend == FtsBackend.NONE) return FtsBackend.NONE
    val tableBackend = resolveTableFtsBackend(tableSql)
    return when {
        tableBackend == FtsBackend.FTS5 && compileBackend != FtsBackend.FTS5 -> FtsBackend.NONE
        else -> tableBackend
    }
}

private val FTS5_MODULE_REGEX = Regex("""\bUSING\s+fts5\b""", RegexOption.IGNORE_CASE)
private val FTS4_MODULE_REGEX = Regex("""\bUSING\s+fts4\b""", RegexOption.IGNORE_CASE)

class LocalAgentDbHelper(context: Context) : SQLiteOpenHelper(context, DB_NAME, null, DB_VERSION) {

    private val appContext: Context = context.applicationContext ?: context

    init {
        runCatching { setWriteAheadLoggingEnabled(true) }
    }

    @Volatile
    private var lastPrunedAtMs: Long = 0L

    @Volatile
    private var cachedFtsBackend: FtsBackend? = null

    override fun onConfigure(db: SQLiteDatabase) {
        super.onConfigure(db)
        db.enableWriteAheadLogging()
        db.setForeignKeyConstraintsEnabled(true)
    }

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS checkpoints (
                checkpoint_id TEXT PRIMARY KEY,
                thread_id TEXT NOT NULL,
                parent_checkpoint_id TEXT,
                state_json TEXT NOT NULL,
                status TEXT NOT NULL,
                updated_at INTEGER NOT NULL
            )
            """.trimIndent()
        )
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_checkpoints_thread ON checkpoints(thread_id, updated_at DESC)")

        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS thread_summaries (
                thread_id TEXT PRIMARY KEY,
                user_prompt TEXT NOT NULL DEFAULT '',
                status TEXT NOT NULL DEFAULT 'COMPLETED',
                step_count INTEGER NOT NULL DEFAULT 0,
                updated_at INTEGER NOT NULL DEFAULT 0,
                message_count INTEGER NOT NULL DEFAULT 0,
                last_preview TEXT NOT NULL DEFAULT ''
            )
            """.trimIndent()
        )
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_thread_summaries_updated ON thread_summaries(updated_at DESC)")

        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS rag_documents (
                doc_id TEXT PRIMARY KEY,
                title TEXT NOT NULL,
                source_uri TEXT NOT NULL,
                mime_type TEXT NOT NULL,
                chunk_count INTEGER NOT NULL,
                created_at INTEGER NOT NULL,
                collection TEXT NOT NULL DEFAULT 'default'
            )
            """.trimIndent()
        )

        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS rag_chunks (
                chunk_id TEXT PRIMARY KEY,
                doc_id TEXT NOT NULL,
                chunk_index INTEGER NOT NULL,
                content TEXT NOT NULL,
                embedding_json TEXT NOT NULL,
                embedding_blob BLOB,
                token_count INTEGER NOT NULL,
                FOREIGN KEY(doc_id) REFERENCES rag_documents(doc_id) ON DELETE CASCADE
            )
            """.trimIndent()
        )
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_rag_chunks_doc ON rag_chunks(doc_id)")

        ensureFtsSchema(db)

        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS notes (
                id TEXT PRIMARY KEY,
                title TEXT NOT NULL,
                content TEXT NOT NULL,
                tags_json TEXT NOT NULL,
                updated_at INTEGER NOT NULL
            )
            """.trimIndent()
        )

        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS tasks (
                id TEXT PRIMARY KEY,
                title TEXT NOT NULL,
                details TEXT NOT NULL,
                completed INTEGER NOT NULL,
                priority INTEGER NOT NULL,
                updated_at INTEGER NOT NULL
            )
            """.trimIndent()
        )

        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS preferences (
                pref_key TEXT PRIMARY KEY,
                pref_value TEXT NOT NULL,
                updated_at INTEGER NOT NULL
            )
            """.trimIndent()
        )

        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS traces (
                span_id TEXT PRIMARY KEY,
                trace_id TEXT NOT NULL,
                parent_span_id TEXT,
                thread_id TEXT NOT NULL,
                name TEXT NOT NULL,
                node_name TEXT NOT NULL,
                status TEXT NOT NULL,
                start_ms INTEGER NOT NULL,
                end_ms INTEGER NOT NULL,
                attributes_json TEXT NOT NULL
            )
            """.trimIndent()
        )
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_traces_thread ON traces(thread_id, start_ms DESC)")
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_traces_start ON traces(start_ms DESC)")

        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS local_models (
                id TEXT PRIMARY KEY,
                name TEXT NOT NULL,
                file_path TEXT NOT NULL,
                size_bytes INTEGER NOT NULL,
                quant TEXT NOT NULL,
                context_length INTEGER NOT NULL,
                source_url TEXT NOT NULL,
                is_active INTEGER NOT NULL
            )
            """.trimIndent()
        )

        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS mcp_servers (
                id TEXT PRIMARY KEY,
                name TEXT NOT NULL,
                transport_type TEXT NOT NULL,
                endpoint_url TEXT NOT NULL,
                enabled INTEGER NOT NULL,
                auth_header TEXT NOT NULL DEFAULT ''
            )
            """.trimIndent()
        )
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        db.beginTransaction()
        try {
            onCreate(db)
            if (oldVersion < 2) {
                runCatching {
                    db.execSQL("ALTER TABLE mcp_servers ADD COLUMN auth_header TEXT NOT NULL DEFAULT ''")
                }
            }
            if (oldVersion < 3) {
                backfillThreadSummaries(db)
                if (getTableFtsBackend(db, TABLE_RAG_CHUNKS_FTS) != FtsBackend.NONE) {
                    runCatching {
                        db.execSQL("DELETE FROM rag_chunks_fts WHERE chunk_id NOT IN (SELECT chunk_id FROM rag_chunks)")
                    }
                }
            }
            if (oldVersion < 4) {
                runCatching { db.execSQL("ALTER TABLE rag_documents ADD COLUMN collection TEXT NOT NULL DEFAULT 'default'") }
                runCatching { db.execSQL("ALTER TABLE rag_chunks ADD COLUMN embedding_blob BLOB") }
                // FTS tables (chat_messages_fts / rag_chunks_fts) are ensured cleanly via onCreate -> ensureFtsSchema(db).
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    override fun onDowngrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        // Avoid uncaught SQLiteException on downgrade while preserving existing user data intact.
        runCatching { onCreate(db) }
    }

    private fun backfillThreadSummaries(db: SQLiteDatabase) {
        data class LatestRowRef(
            val threadId: String,
            val checkpointId: String,
            val status: String,
            val updatedAt: Long
        )

        val latestRefs = mutableListOf<LatestRowRef>()
        db.rawQuery(
            """
            SELECT c.thread_id, c.checkpoint_id, c.status, c.updated_at
            FROM checkpoints c
            WHERE c.rowid = (
                SELECT c2.rowid
                FROM checkpoints c2
                WHERE c2.thread_id = c.thread_id
                ORDER BY c2.updated_at DESC, c2.rowid DESC
                LIMIT 1
            )
            """.trimIndent(),
            null
        ).use { c ->
            while (c.moveToNext()) {
                latestRefs.add(
                    LatestRowRef(
                        threadId = c.getString(0),
                        checkpointId = c.getString(1),
                        status = c.getString(2),
                        updatedAt = c.getLong(3)
                    )
                )
            }
        }

        for (ref in latestRefs) {
            var userPrompt = ""
            var stepCount = 0
            var messageCount = 0
            var lastPreview = ""

            runCatching {
                val blobLen = db.rawQuery(
                    "SELECT LENGTH(state_json) FROM checkpoints WHERE checkpoint_id = ?",
                    arrayOf(ref.checkpointId)
                ).use { c -> if (c.moveToFirst()) c.getLong(0) else 0L }

                if (blobLen in 1..MAX_SAFE_MIGRATION_BLOB_BYTES) {
                    val stateJson = db.rawQuery(
                        "SELECT state_json FROM checkpoints WHERE checkpoint_id = ?",
                        arrayOf(ref.checkpointId)
                    ).use { c -> if (c.moveToFirst()) c.getString(0) else null }

                    if (!stateJson.isNullOrBlank()) {
                        val state = storeJson.decodeFromString<AgentGraphState>(stateJson)
                        userPrompt = state.userPrompt
                        stepCount = state.stepCount
                        messageCount = state.messages.count { it.role != ChatRole.SYSTEM }
                        lastPreview = extractLastPreview(state)
                    }
                }
            }

            val cv = ContentValues().apply {
                put("thread_id", ref.threadId)
                put("user_prompt", userPrompt)
                put("status", ref.status)
                put("step_count", stepCount)
                put("updated_at", ref.updatedAt)
                put("message_count", messageCount)
                put("last_preview", lastPreview)
            }
            db.insertWithOnConflict("thread_summaries", null, cv, SQLiteDatabase.CONFLICT_REPLACE)
        }
    }

    fun getStorageHealthStats(): StorageHealthStats {
        val db = readableDatabase
        val dbFile = runCatching { appContext.getDatabasePath(DB_NAME) }.getOrNull()
        val dbBytes = dbFile?.takeIf { it.exists() }?.length() ?: 0L
        val walBytes = dbFile?.let { File("${it.path}-wal") }?.takeIf { it.exists() }?.length() ?: 0L

        val checkpointCount = queryCount(db, "SELECT COUNT(*) FROM checkpoints")
        val summaryCount = queryCount(db, "SELECT COUNT(*) FROM thread_summaries")
        val threadCount = if (summaryCount > 0) summaryCount else queryCount(db, "SELECT COUNT(DISTINCT thread_id) FROM checkpoints")
        val traceCount = queryCount(db, "SELECT COUNT(*) FROM traces")
        val ragDocCount = queryCount(db, "SELECT COUNT(*) FROM rag_documents")
        val ragChunkCount = queryCount(db, "SELECT COUNT(*) FROM rag_chunks")

        return StorageHealthStats(
            dbVersion = db.version,
            dbSizeBytes = dbBytes,
            walSizeBytes = walBytes,
            checkpointCount = checkpointCount,
            threadCount = threadCount,
            traceCount = traceCount,
            ragDocumentCount = ragDocCount,
            ragChunkCount = ragChunkCount,
            lastPrunedAtMs = lastPrunedAtMs
        )
    }

    fun pruneAndVacuum(
        maxCheckpointsPerThread: Int = SqliteCheckpointStore.MAX_CHECKPOINTS_PER_THREAD,
        maxTraces: Int = SqliteTraceStore.MAX_TRACE_ROWS
    ): StorageHealthStats {
        val db = writableDatabase
        db.beginTransaction()
        try {
            val threadIds = mutableListOf<String>()
            db.rawQuery("SELECT DISTINCT thread_id FROM checkpoints", null).use { c ->
                while (c.moveToNext()) {
                    threadIds.add(c.getString(0))
                }
            }
            for (tid in threadIds) {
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
                    arrayOf(tid, tid, maxCheckpointsPerThread.coerceAtLeast(1).toString())
                )
            }

            db.execSQL(
                """
                DELETE FROM traces
                WHERE rowid NOT IN (
                    SELECT rowid FROM traces
                    ORDER BY start_ms DESC, rowid DESC
                    LIMIT ?
                )
                """.trimIndent(),
                arrayOf(maxTraces.coerceAtLeast(1).toString())
            )

            db.execSQL(
                "DELETE FROM thread_summaries WHERE thread_id NOT IN (SELECT DISTINCT thread_id FROM checkpoints)"
            )
            if (getTableFtsBackend(db, TABLE_RAG_CHUNKS_FTS) != FtsBackend.NONE) {
                runCatching {
                    db.execSQL("DELETE FROM rag_chunks_fts WHERE chunk_id NOT IN (SELECT chunk_id FROM rag_chunks)")
                }
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }

        // WAL checkpoint & VACUUM must run outside any transaction
        runCatching {
            db.rawQuery("PRAGMA wal_checkpoint(TRUNCATE)", null).use { it.moveToFirst() }
        }
        runCatching {
            db.execSQL("VACUUM")
        }
        lastPrunedAtMs = System.currentTimeMillis()
        return getStorageHealthStats()
    }

    private fun readCompileOptions(db: SQLiteDatabase): Set<String> {
        val options = HashSet<String>()
        runCatching {
            db.rawQuery("PRAGMA compile_options", null).use { c ->
                while (c.moveToNext()) {
                    val opt = c.getString(0)
                    if (!opt.isNullOrBlank()) options.add(opt)
                }
            }
        }
        return options
    }

    fun getFtsBackend(db: SQLiteDatabase = readableDatabase): FtsBackend {
        cachedFtsBackend?.let { return it }
        val detected = resolveFtsBackend(readCompileOptions(db))
        cachedFtsBackend = detected
        return detected
    }

    fun hasTable(tableName: String): Boolean = hasTable(readableDatabase, tableName)

    internal fun hasTable(db: SQLiteDatabase, tableName: String): Boolean =
        runCatching {
            db.rawQuery(
                "SELECT 1 FROM sqlite_master WHERE type = 'table' AND name = ? LIMIT 1",
                arrayOf(tableName)
            ).use { c -> c.moveToFirst() }
        }.getOrDefault(false)

    internal fun getTableFtsBackend(db: SQLiteDatabase, tableName: String): FtsBackend {
        val compileBackend = getFtsBackend(db)
        if (compileBackend == FtsBackend.NONE) return FtsBackend.NONE
        val tableSql = runCatching {
            db.rawQuery(
                "SELECT sql FROM sqlite_master WHERE type = 'table' AND name = ? LIMIT 1",
                arrayOf(tableName)
            ).use { c -> if (c.moveToFirst()) c.getString(0) else null }
        }.getOrNull()
        return resolveEffectiveTableFtsBackend(compileBackend, tableSql)
    }

    private fun ensureFtsSchema(db: SQLiteDatabase) {
        val backend = getFtsBackend(db)
        if (backend == FtsBackend.NONE) {
            runCatching { db.execSQL("DROP TRIGGER IF EXISTS trg_rag_chunks_after_delete") }
            return
        }

        val ragSql = ftsCreateTableSql(TABLE_RAG_CHUNKS_FTS, "chunk_id", backend)
        if (ragSql != null && !hasTable(db, TABLE_RAG_CHUNKS_FTS)) {
            runCatching { db.execSQL(ragSql) }
        }
        val chatSql = ftsCreateTableSql(TABLE_CHAT_MESSAGES_FTS, "thread_id", backend)
        if (chatSql != null && !hasTable(db, TABLE_CHAT_MESSAGES_FTS)) {
            runCatching { db.execSQL(chatSql) }
        }
        if (getTableFtsBackend(db, TABLE_RAG_CHUNKS_FTS) != FtsBackend.NONE) {
            runCatching {
                db.execSQL(
                    """
                    CREATE TRIGGER IF NOT EXISTS trg_rag_chunks_after_delete
                    AFTER DELETE ON rag_chunks
                    BEGIN
                        DELETE FROM rag_chunks_fts WHERE chunk_id = OLD.chunk_id;
                    END
                    """.trimIndent()
                )
            }
        } else {
            runCatching { db.execSQL("DROP TRIGGER IF EXISTS trg_rag_chunks_after_delete") }
        }
    }

    private fun queryCount(db: SQLiteDatabase, sql: String): Int =
        runCatching {
            db.rawQuery(sql, null).use { c -> if (c.moveToFirst()) c.getInt(0) else 0 }
        }.getOrDefault(0)

    companion object {
        const val DB_NAME = "local_agent.db"
        const val DB_VERSION = 4
        const val TABLE_RAG_CHUNKS_FTS = "rag_chunks_fts"
        const val TABLE_CHAT_MESSAGES_FTS = "chat_messages_fts"
        private const val MAX_SAFE_MIGRATION_BLOB_BYTES = 1_500_000L

        @Volatile
        private var sharedInstance: LocalAgentDbHelper? = null

        fun getInstance(context: Context): LocalAgentDbHelper {
            val appCtx = context.applicationContext ?: context
            return sharedInstance ?: synchronized(this) {
                sharedInstance ?: LocalAgentDbHelper(appCtx).also { sharedInstance = it }
            }
        }
    }
}
