package com.pocket.app.core.storage

import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.security.MessageDigest
import java.util.Locale
import java.util.UUID

// =================================================================================================
// 1. Per-Conversation Brain Directory Manager (mirrors .gemini/antigravity/brain/<conv-id>/)
// =================================================================================================

@Serializable
data class BrainTranscriptEntry(
    val seq: Int,
    val timestampMs: Long,
    val role: String,
    val content: String,
    val toolName: String? = null,
    val stepNumber: Int? = null,
    val truncatedFields: List<String> = emptyList()
)

@Serializable
data class BrainMessageRecord(
    val id: String = UUID.randomUUID().toString(),
    val timestampMs: Long = System.currentTimeMillis(),
    val sender: String,
    val recipient: String,
    val content: String,
    val status: String = "delivered"
)

@Serializable
data class BrainTaskLog(
    val taskId: String,
    val title: String,
    val status: String,
    val startedAtMs: Long,
    val updatedAtMs: Long = System.currentTimeMillis(),
    val outputSnippet: String = ""
)

/**
 * Manages per-conversation isolated `.pocket/pocket/brain/<threadId>/` folders:
 * - `scratch/` (per-thread scratchpad & tool output spills)
 * - `.user_uploaded/` (per-thread attachments)
 * - `browser_sandbox/{uploads,references}/` (staged browser files)
 * - `.system_generated/logs/{transcript.jsonl, transcript_full.jsonl}`
 * - `.system_generated/steps/<step>/output.txt`
 * - `.system_generated/messages/<msgId>.json`
 * - `.system_generated/tasks/<taskId>.log`
 */
class BrainDirectoryManager(val paths: PocketPaths) {
    private val jsonLine = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private val jsonPretty = Json { ignoreUnknownKeys = true; prettyPrint = true; encodeDefaults = true }

    fun ensureThreadBrain(threadId: String): File {
        val dir = paths.brainDir(threadId)
        paths.brainScratchDir(threadId)
        paths.brainUploadsDir(threadId)
        paths.brainBrowserUploadsDir(threadId)
        paths.brainBrowserReferencesDir(threadId)
        paths.brainLogsDir(threadId)
        paths.brainStepsDir(threadId)
        paths.brainMessagesDir(threadId)
        paths.brainTasksDir(threadId)
        return dir
    }

    fun transcriptFile(threadId: String): File =
        File(paths.brainLogsDir(threadId), "transcript.jsonl")

    fun fullTranscriptFile(threadId: String): File =
        File(paths.brainLogsDir(threadId), "transcript_full.jsonl")

    @Synchronized
    fun appendTranscriptEntry(
        threadId: String,
        role: String,
        content: String,
        toolName: String? = null,
        stepNumber: Int? = null,
        timestampMs: Long = System.currentTimeMillis()
    ) {
        runCatching {
            val compactFile = transcriptFile(threadId)
            val fullFile = fullTranscriptFile(threadId)
            val seq = if (compactFile.exists()) compactFile.readLines().size + 1 else 1

            val fullEntry = BrainTranscriptEntry(
                seq = seq,
                timestampMs = timestampMs,
                role = role,
                content = content,
                toolName = toolName,
                stepNumber = stepNumber
            )
            fullFile.appendText(jsonLine.encodeToString(fullEntry) + "\n", Charsets.UTF_8)

            val compactContent = if (content.length > COMPACT_CONTENT_LIMIT) {
                content.take(COMPACT_CONTENT_LIMIT) + "… [truncated; see transcript_full.jsonl line $seq]"
            } else {
                content
            }
            val compactEntry = fullEntry.copy(
                content = compactContent,
                truncatedFields = if (content.length > COMPACT_CONTENT_LIMIT) listOf("content") else emptyList()
            )
            compactFile.appendText(jsonLine.encodeToString(compactEntry) + "\n", Charsets.UTF_8)
        }
    }

    /**
     * Writes an oversized step tool output to `brain/<threadId>/.system_generated/steps/<step>/output.txt`
     * and returns its virtual `.pocket/...` path.
     */
    fun writeStepOutput(
        threadId: String,
        stepNumber: Int,
        output: String,
        fileName: String = "output.txt"
    ): Pair<File, String> {
        val safeStep = stepNumber.coerceAtLeast(1)
        val stepDir = File(paths.brainStepsDir(threadId), safeStep.toString()).apply { mkdirs() }
        val cleanName = fileName.replace(Regex("[^a-zA-Z0-9._-]"), "_").ifBlank { "output.txt" }
        val file = File(stepDir, cleanName)
        file.writeText(output, Charsets.UTF_8)
        val virtual = paths.toVirtualPath(file) ?: file.absolutePath
        return file to virtual
    }

    fun recordAgentMessage(threadId: String, record: BrainMessageRecord): File {
        val target = File(paths.brainMessagesDir(threadId), "${PocketPaths.safeSlug(record.id)}.json")
        runCatching { target.writeText(jsonPretty.encodeToString(record), Charsets.UTF_8) }
        return target
    }

    fun listAgentMessages(threadId: String): List<BrainMessageRecord> {
        val dir = paths.brainMessagesDir(threadId)
        return dir.listFiles { f -> f.isFile && f.extension.equals("json", ignoreCase = true) }
            ?.sortedBy { it.lastModified() }
            ?.mapNotNull { file ->
                runCatching { jsonPretty.decodeFromString<BrainMessageRecord>(file.readText(Charsets.UTF_8)) }.getOrNull()
            }
            .orEmpty()
    }

    fun writeTaskLog(threadId: String, taskLog: BrainTaskLog): File {
        val target = File(paths.brainTasksDir(threadId), "${PocketPaths.safeSlug(taskLog.taskId)}.log")
        val body = buildString {
            appendLine("task_id=${taskLog.taskId}")
            appendLine("title=${taskLog.title}")
            appendLine("status=${taskLog.status}")
            appendLine("started_at=${taskLog.startedAtMs}")
            appendLine("updated_at=${taskLog.updatedAtMs}")
            if (taskLog.outputSnippet.isNotBlank()) {
                appendLine("---")
                appendLine(taskLog.outputSnippet)
            }
        }
        runCatching { target.writeText(body, Charsets.UTF_8) }
        return target
    }

    fun deleteThreadBrain(threadId: String) {
        val dir = File(paths.brainRootDir, PocketPaths.safeSlug(threadId, fallback = "default"))
        if (dir.exists()) {
            runCatching { dir.deleteRecursively() }
        }
    }

    companion object {
        private const val COMPACT_CONTENT_LIMIT = 1_200
    }
}

// =================================================================================================
// 2. Content-Addressed Media Store (mirrors .gemini/antigravity/media_cas/cas/)
// =================================================================================================

data class MediaCasEntry(
    val sha256: String,
    val file: File,
    val virtualPath: String,
    val sizeBytes: Long,
    val deduplicated: Boolean
)

/**
 * SHA-256 content-addressed media store under `.pocket/pocket/media_cas/cas/<xx>/<sha256>.<ext>`.
 * Deduplicates identical screenshots, uploads, and camera attachments automatically.
 */
class MediaCasStore(val paths: PocketPaths) {
    private val casDir: File = paths.mediaCasObjectsDir

    fun putBytes(bytes: ByteArray, extension: String = "bin"): MediaCasEntry {
        val cleanExt = extension.lowercase(Locale.ROOT).replace(Regex("[^a-z0-9]"), "").ifBlank { "bin" }
        val hash = sha256Hex(bytes)
        val shardDir = File(casDir, hash.take(2)).apply { mkdirs() }
        val target = File(shardDir, "$hash.$cleanExt")
        val existed = target.exists() && target.length() == bytes.size.toLong()
        if (!existed) {
            target.writeBytes(bytes)
        }
        return MediaCasEntry(
            sha256 = hash,
            file = target,
            virtualPath = paths.toVirtualPath(target) ?: target.absolutePath,
            sizeBytes = target.length(),
            deduplicated = existed
        )
    }

    fun putFile(sourceFile: File, extension: String? = null): MediaCasEntry? {
        if (!sourceFile.exists() || !sourceFile.isFile) return null
        val ext = extension ?: sourceFile.extension.ifBlank { "bin" }
        return putBytes(sourceFile.readBytes(), ext)
    }

    fun findByHash(sha256: String): File? {
        val clean = sha256.lowercase(Locale.ROOT).trim()
        if (clean.length < 8) return null
        val shardDir = File(casDir, clean.take(2))
        if (!shardDir.exists() || !shardDir.isDirectory) return null
        return shardDir.listFiles()?.firstOrNull { it.isFile && it.name.startsWith(clean) }
    }

    fun totalSizeBytes(): Long {
        if (!casDir.exists()) return 0L
        return casDir.walkTopDown().filter { it.isFile }.sumOf { it.length() }
    }

    fun pruneToMaxBytes(maxBytes: Long = DEFAULT_MAX_CAS_BYTES): Int {
        if (!casDir.exists()) return 0
        val files = casDir.walkTopDown().filter { it.isFile }.sortedBy { it.lastModified() }.toList()
        var total = files.sumOf { it.length() }
        var removed = 0
        for (file in files) {
            if (total <= maxBytes) break
            val len = file.length()
            if (file.delete()) {
                total -= len
                removed++
            }
        }
        return removed
    }

    companion object {
        const val DEFAULT_MAX_CAS_BYTES = 128L * 1024L * 1024L

        fun sha256Hex(bytes: ByteArray): String {
            val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
            return digest.joinToString("") { "%02x".format(it) }
        }
    }
}

// =================================================================================================
// 3. Local Crash Log Store (mirrors .gemini/antigravity/crashes/)
// =================================================================================================

class CrashLogStore(val paths: PocketPaths) {
    fun recordCrash(throwable: Throwable, threadName: String = Thread.currentThread().name, tag: String = "runtime"): File? {
        return runCatching {
            paths.crashesDir.mkdirs()
            val id = UUID.randomUUID().toString().take(8)
            val file = File(paths.crashesDir, "crash_${System.currentTimeMillis()}_$id.log")
            val body = buildString {
                appendLine("timestamp_ms=${System.currentTimeMillis()}")
                appendLine("tag=$tag")
                appendLine("thread=$threadName")
                appendLine("exception=${throwable::class.java.name}: ${throwable.message}")
                appendLine("---")
                appendLine(throwable.stackTraceToString())
            }
            file.writeText(body, Charsets.UTF_8)
            pruneOldCrashes()
            file
        }.getOrNull()
    }

    fun listCrashes(): List<File> =
        paths.crashesDir.listFiles { f -> f.isFile && f.extension.equals("log", ignoreCase = true) }
            ?.sortedByDescending { it.lastModified() }
            .orEmpty()

    private fun pruneOldCrashes(keepLatest: Int = 20) {
        val all = listCrashes()
        if (all.size <= keepLatest) return
        all.drop(keepLatest).forEach { runCatching { it.delete() } }
    }
}

// =================================================================================================
// 4. Per-Conversation Annotations Store (mirrors .gemini/antigravity/annotations/)
// =================================================================================================

@Serializable
data class ConversationAnnotation(
    val id: String = UUID.randomUUID().toString().take(8),
    val threadId: String,
    val messageId: String = "",
    val label: String = "bookmark",
    val note: String = "",
    val snippet: String = "",
    val createdAtMs: Long = System.currentTimeMillis()
)

@Serializable
private data class ConversationAnnotationFile(
    val threadId: String,
    val updatedAtMs: Long = System.currentTimeMillis(),
    val annotations: List<ConversationAnnotation> = emptyList()
)

class AnnotationStore(val paths: PocketPaths) {
    private val json = Json { ignoreUnknownKeys = true; prettyPrint = true; encodeDefaults = true }

    @Synchronized
    fun listForThread(threadId: String): List<ConversationAnnotation> {
        val file = paths.annotationFile(threadId)
        if (!file.exists() || !file.isFile) return emptyList()
        return runCatching {
            json.decodeFromString<ConversationAnnotationFile>(file.readText(Charsets.UTF_8)).annotations
        }.getOrDefault(emptyList())
    }

    @Synchronized
    fun saveForThread(threadId: String, annotations: List<ConversationAnnotation>) {
        val file = paths.annotationFile(threadId)
        file.parentFile?.mkdirs()
        runCatching {
            file.writeText(
                json.encodeToString(
                    ConversationAnnotationFile(
                        threadId = threadId,
                        updatedAtMs = System.currentTimeMillis(),
                        annotations = annotations
                    )
                ),
                Charsets.UTF_8
            )
        }
    }

    @Synchronized
    fun upsertAnnotation(annotation: ConversationAnnotation) {
        val existing = listForThread(annotation.threadId).filterNot { it.id == annotation.id }
        saveForThread(annotation.threadId, existing + annotation)
    }

    @Synchronized
    fun deleteForThread(threadId: String) {
        runCatching { paths.annotationFile(threadId).delete() }
    }
}

// =================================================================================================
// 5. Versioned Built-In Manifest Manager (mirrors .gemini/antigravity/builtin/{.manifest,.checksum})
// =================================================================================================

@Serializable
data class BuiltinManifest(
    val version: Int = 1,
    val syncedAtMs: Long = System.currentTimeMillis(),
    val skillFiles: List<String> = emptyList(),
    val pluginDirs: List<String> = emptyList()
)

class BuiltinManifestManager(val paths: PocketPaths) {
    private val json = Json { ignoreUnknownKeys = true; prettyPrint = true; encodeDefaults = true }

    /**
     * Seeds built-in skills into `.pocket/pocket/builtin/skills/<slug>/SKILL.md` whenever the
     * computed SHA-256 checksum differs from `.pocket/pocket/builtin/.checksum`.
     */
    @Synchronized
    fun syncBuiltInSkills(seeds: List<Pair<String, String>>): Boolean {
        val combined = seeds.sortedBy { it.first }.joinToString("\n===\n") { "${it.first}\n${it.second}" }
        val expectedChecksum = MediaCasStore.sha256Hex(combined.toByteArray(Charsets.UTF_8))
        val currentChecksum = runCatching {
            paths.builtinChecksumFile.takeIf { it.exists() }?.readText(Charsets.UTF_8)?.trim()
        }.getOrNull()
        if (currentChecksum == expectedChecksum && paths.builtinManifestFile.exists()) {
            return false
        }

        paths.builtinSkillsDir.mkdirs()
        val written = mutableListOf<String>()
        seeds.forEach { (filename, content) ->
            val slug = PocketPaths.safeSlug(filename.substringBeforeLast('.'), fallback = "skill")
            val dir = File(paths.builtinSkillsDir, slug).apply { mkdirs() }
            val skillFile = File(dir, "SKILL.md")
            skillFile.writeText(content.trimIndent() + "\n", Charsets.UTF_8)
            written += "skills/$slug/SKILL.md"
        }

        val manifest = BuiltinManifest(
            version = 1,
            syncedAtMs = System.currentTimeMillis(),
            skillFiles = written.sorted()
        )
        paths.builtinManifestFile.writeText(json.encodeToString(manifest), Charsets.UTF_8)
        paths.builtinChecksumFile.writeText(expectedChecksum, Charsets.UTF_8)
        return true
    }
}

// =================================================================================================
// 6. Persistent Terminal Session Store (mirrors .gemini/antigravity/persistent_terminals/)
// =================================================================================================

@Serializable
data class PersistentTerminalSnapshot(
    val sessionId: String,
    val cwd: String,
    val updatedAtMs: Long = System.currentTimeMillis(),
    val scrollbackLines: List<String> = emptyList()
)

class PersistentTerminalStore(val paths: PocketPaths) {
    private val json = Json { ignoreUnknownKeys = true; prettyPrint = true; encodeDefaults = true }

    @Synchronized
    fun saveSnapshot(sessionId: String, cwd: String, lines: List<String>) {
        val file = paths.persistentTerminalFile(sessionId)
        file.parentFile?.mkdirs()
        runCatching {
            val trimmed = lines.takeLast(MAX_SAVED_LINES)
            file.writeText(
                json.encodeToString(
                    PersistentTerminalSnapshot(
                        sessionId = sessionId,
                        cwd = cwd,
                        updatedAtMs = System.currentTimeMillis(),
                        scrollbackLines = trimmed
                    )
                ),
                Charsets.UTF_8
            )
        }
    }

    @Synchronized
    fun loadSnapshot(sessionId: String): PersistentTerminalSnapshot? {
        val file = paths.persistentTerminalFile(sessionId)
        if (!file.exists() || !file.isFile) return null
        return runCatching {
            json.decodeFromString<PersistentTerminalSnapshot>(file.readText(Charsets.UTF_8))
        }.getOrNull()
    }

    @Synchronized
    fun listSessions(): List<PersistentTerminalSnapshot> {
        return paths.persistentTerminalsDir
            .listFiles { f -> f.isFile && f.extension.equals("json", ignoreCase = true) }
            ?.mapNotNull { file ->
                runCatching { json.decodeFromString<PersistentTerminalSnapshot>(file.readText(Charsets.UTF_8)) }.getOrNull()
            }
            ?.sortedByDescending { it.updatedAtMs }
            .orEmpty()
    }

    companion object {
        private const val MAX_SAVED_LINES = 200
    }
}
