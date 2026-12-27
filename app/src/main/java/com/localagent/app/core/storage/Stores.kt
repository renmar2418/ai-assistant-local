package com.localagent.app.core.storage

import com.localagent.app.core.model.*
import java.util.concurrent.ConcurrentHashMap

data class ThreadSummary(
    val threadId: String,
    val userPrompt: String,
    val status: GraphRunStatus,
    val stepCount: Int,
    val updatedAtMs: Long,
    val messageCount: Int = 0,
    val lastPreview: String = ""
)

data class StorageHealthStats(
    val dbVersion: Int,
    val dbSizeBytes: Long,
    val walSizeBytes: Long,
    val checkpointCount: Int,
    val threadCount: Int,
    val traceCount: Int,
    val ragDocumentCount: Int,
    val ragChunkCount: Int,
    val lastPrunedAtMs: Long = 0L
)

interface CheckpointStore {
    fun saveCheckpoint(record: CheckpointRecord)
    fun getLatestCheckpoint(threadId: String): CheckpointRecord?
    fun getCheckpoints(threadId: String): List<CheckpointRecord>
    fun listThreads(): List<CheckpointRecord>
    fun listThreadSummaries(): List<ThreadSummary> = listThreads().map { cp ->
        val preview = cp.state.messages
            .lastOrNull { it.role != ChatRole.SYSTEM && it.content.isNotBlank() }
            ?.content?.trim()?.take(160)
            ?: cp.state.finalAnswer?.trim()?.take(160)
            ?: ""
        ThreadSummary(
            threadId = cp.threadId,
            userPrompt = cp.state.userPrompt,
            status = cp.status,
            stepCount = cp.state.stepCount,
            updatedAtMs = cp.updatedAtMs,
            messageCount = cp.state.messages.count { it.role != ChatRole.SYSTEM },
            lastPreview = preview
        )
    }
    fun deleteThread(threadId: String)
    fun searchThreadIdsByContent(query: String, limit: Int = 50): Set<String> {
        val q = query.trim().lowercase()
        if (q.isEmpty()) return emptySet()
        return listThreads()
            .filter { cp ->
                cp.state.userPrompt.lowercase().contains(q) ||
                    cp.state.finalAnswer.orEmpty().lowercase().contains(q) ||
                    cp.state.messages.any { it.content.lowercase().contains(q) }
            }
            .take(limit)
            .map { it.threadId }
            .toSet()
    }
    fun getStorageHealthStats(): StorageHealthStats? = null
    fun pruneAndVacuum(): StorageHealthStats? = null
}

interface RagStore {
    fun upsertDocument(doc: RagDocumentRecord, chunks: List<RagChunkRecord>)
    fun listDocuments(): List<RagDocumentRecord>
    fun deleteDocument(docId: String)
    fun getAllChunks(): List<RagChunkRecord>
    fun searchKeyword(query: String, limit: Int): List<Pair<RagChunkRecord, Double>>
}

interface NotesTasksStore {
    fun upsertNote(note: NoteRecord)
    fun listNotes(): List<NoteRecord>
    fun searchNotes(query: String): List<NoteRecord>
    fun deleteNote(id: String)

    fun upsertTask(task: TaskRecord)
    fun listTasks(): List<TaskRecord>
    fun completeTask(id: String): Boolean
    fun deleteTask(id: String)

    fun setPreference(key: String, value: String)
    fun getPreference(key: String): String?
    fun listPreferences(): Map<String, String>
}

interface TraceStore {
    fun recordSpan(span: TraceSpan)
    fun listSpans(threadId: String? = null, limit: Int = 200): List<TraceSpan>
    fun clear()
}

interface ModelRegistryStore {
    fun upsertModel(model: LocalModelInfo)
    fun listModels(): List<LocalModelInfo>
    fun getActiveModel(): LocalModelInfo?
    fun setActiveModel(id: String?)
    fun deleteModel(id: String)
}

interface McpServerConfigStore {
    fun upsertServer(server: McpServerConfig)
    fun listServers(): List<McpServerConfig>
    fun deleteServer(id: String)
}

class InMemoryCheckpointStore(
    private val maxCheckpointsPerThread: Int = 15
) : CheckpointStore {
    private val map = ConcurrentHashMap<String, MutableList<CheckpointRecord>>()

    @Synchronized
    override fun saveCheckpoint(record: CheckpointRecord) {
        val list = map.getOrPut(record.threadId) { mutableListOf() }
        list.removeAll { it.checkpointId == record.checkpointId }
        list.add(record)
        if (maxCheckpointsPerThread > 0 && list.size > maxCheckpointsPerThread) {
            val overflow = list.size - maxCheckpointsPerThread
            repeat(overflow) { list.removeAt(0) }
        }
    }

    @Synchronized
    override fun getLatestCheckpoint(threadId: String): CheckpointRecord? =
        map[threadId]?.lastOrNull()

    @Synchronized
    override fun getCheckpoints(threadId: String): List<CheckpointRecord> =
        map[threadId]?.toList().orEmpty()

    @Synchronized
    override fun listThreads(): List<CheckpointRecord> =
        map.values.mapNotNull { it.lastOrNull() }.sortedByDescending { it.updatedAtMs }

    @Synchronized
    override fun deleteThread(threadId: String) {
        map.remove(threadId)
    }
}

class InMemoryRagStore : RagStore {
    private val docs = ConcurrentHashMap<String, RagDocumentRecord>()
    private val chunks = ConcurrentHashMap<String, RagChunkRecord>()

    @Synchronized
    override fun upsertDocument(doc: RagDocumentRecord, chunks: List<RagChunkRecord>) {
        deleteDocument(doc.docId)
        docs[doc.docId] = doc
        chunks.forEach { this.chunks[it.chunkId] = it }
    }

    @Synchronized
    override fun listDocuments(): List<RagDocumentRecord> =
        docs.values.sortedByDescending { it.createdAtMs }

    @Synchronized
    override fun deleteDocument(docId: String) {
        docs.remove(docId)
        chunks.entries.removeIf { it.value.docId == docId }
    }

    @Synchronized
    override fun getAllChunks(): List<RagChunkRecord> = chunks.values.toList()

    @Synchronized
    override fun searchKeyword(query: String, limit: Int): List<Pair<RagChunkRecord, Double>> {
        val terms = query.lowercase().split(Regex("\\W+")).filter { it.length >= 2 }.toSet()
        if (terms.isEmpty()) return emptyList()
        return chunks.values.mapNotNull { chunk ->
            val lower = chunk.content.lowercase()
            var score = 0.0
            for (term in terms) {
                var idx = lower.indexOf(term)
                var count = 0
                while (idx >= 0) {
                    count++
                    idx = lower.indexOf(term, idx + term.length)
                }
                if (count > 0) score += 1.0 + kotlin.math.ln(1.0 + count)
            }
            if (score > 0.0) chunk to score else null
        }.sortedByDescending { it.second }.take(limit)
    }
}

class InMemoryNotesTasksStore : NotesTasksStore {
    private val notes = ConcurrentHashMap<String, NoteRecord>()
    private val tasks = ConcurrentHashMap<String, TaskRecord>()
    private val prefs = ConcurrentHashMap<String, String>()

    override fun upsertNote(note: NoteRecord) { notes[note.id] = note }
    override fun listNotes(): List<NoteRecord> = notes.values.sortedByDescending { it.updatedAtMs }
    override fun searchNotes(query: String): List<NoteRecord> {
        val q = query.lowercase()
        return listNotes().filter {
            it.title.lowercase().contains(q) || it.content.lowercase().contains(q) ||
                it.tags.any { t -> t.lowercase().contains(q) }
        }
    }
    override fun deleteNote(id: String) { notes.remove(id) }

    override fun upsertTask(task: TaskRecord) { tasks[task.id] = task }
    override fun listTasks(): List<TaskRecord> = tasks.values.sortedWith(
        compareBy<TaskRecord> { it.completed }.thenBy { it.priority }.thenByDescending { it.updatedAtMs }
    )
    override fun completeTask(id: String): Boolean {
        val existing = tasks[id] ?: return false
        tasks[id] = existing.copy(completed = true, updatedAtMs = System.currentTimeMillis())
        return true
    }
    override fun deleteTask(id: String) { tasks.remove(id) }

    override fun setPreference(key: String, value: String) { prefs[key] = value }
    override fun getPreference(key: String): String? = prefs[key]
    override fun listPreferences(): Map<String, String> = prefs.toMap()
}

class InMemoryTraceStore(
    private val maxTraceRows: Int = 2_000
) : TraceStore {
    private val spans = mutableListOf<TraceSpan>()

    @Synchronized
    override fun recordSpan(span: TraceSpan) {
        spans.add(span)
        if (spans.size > maxTraceRows) spans.removeAt(0)
    }

    @Synchronized
    override fun listSpans(threadId: String?, limit: Int): List<TraceSpan> {
        val filtered = if (threadId == null) spans else spans.filter { it.threadId == threadId }
        return filtered.takeLast(limit).reversed()
    }

    @Synchronized
    override fun clear() {
        spans.clear()
    }
}

class InMemoryModelRegistryStore : ModelRegistryStore {
    private val models = ConcurrentHashMap<String, LocalModelInfo>()

    @Synchronized
    override fun upsertModel(model: LocalModelInfo) {
        if (model.isActive) {
            models.replaceAll { key, value ->
                if (key != model.id && value.isActive) value.copy(isActive = false) else value
            }
        }
        models[model.id] = model
    }

    override fun listModels(): List<LocalModelInfo> = models.values.sortedBy { it.name }
    override fun getActiveModel(): LocalModelInfo? = models.values.firstOrNull { it.isActive }

    @Synchronized
    override fun setActiveModel(id: String?) {
        models.replaceAll { key, value -> value.copy(isActive = key == id) }
    }

    override fun deleteModel(id: String) { models.remove(id) }
}

class InMemoryMcpServerConfigStore : McpServerConfigStore {
    private val servers = ConcurrentHashMap<String, McpServerConfig>()

    override fun upsertServer(server: McpServerConfig) { servers[server.id] = server }
    override fun listServers(): List<McpServerConfig> = servers.values.sortedBy { it.name }
    override fun deleteServer(id: String) { servers.remove(id) }
}
