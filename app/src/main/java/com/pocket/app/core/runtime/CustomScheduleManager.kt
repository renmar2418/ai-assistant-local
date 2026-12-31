package com.pocket.app.core.runtime

import com.pocket.app.core.model.PermissionMode
import com.pocket.app.core.model.PermissionPolicy
import com.pocket.app.core.storage.PocketPaths
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.util.UUID

@Serializable
data class CustomPromptSchedule(
    val id: String,
    val title: String,
    val prompt: String,
    val scheduleSpec: String, // e.g. "Timer 300s" or "Every 60m" or "0 9 * * *"
    val durationSeconds: Long = 0L,
    val intervalMinutes: Long = 0L,
    val cronExpression: String = "",
    val sandboxedReadOnly: Boolean = true,
    val createdAtMs: Long = System.currentTimeMillis(),
    val nextTriggerAtMs: Long = 0L
)

/**
 * v1.4.14 Pillar 5 — Antigravity `/schedule` Timers & Prompt Crons Manager:
 * Persists user/agent-defined one-shot countdown timers and recurring cron/interval prompts
 * in `<workspace>/.harness/schedules.json`, strictly enforcing `SANDBOXED` read-only background policy.
 */
class CustomScheduleManager(
    private val workspaceDir: File,
    private val pocketPaths: PocketPaths = PocketPaths.forWorkspace(workspaceDir)
) {
    private val json = Json { ignoreUnknownKeys = true; prettyPrint = true; encodeDefaults = true }
    val schedulesFile: File = pocketPaths.schedulesJsonFile
    private val legacySchedulesFile: File = File(workspaceDir, ".harness/schedules.json")

    @Synchronized
    fun listSchedules(): List<CustomPromptSchedule> {
        val src = when {
            schedulesFile.exists() && schedulesFile.isFile -> schedulesFile
            legacySchedulesFile.exists() && legacySchedulesFile.isFile -> legacySchedulesFile
            else -> return emptyList()
        }
        return runCatching {
            json.decodeFromString<List<CustomPromptSchedule>>(src.readText(Charsets.UTF_8))
                .sortedByDescending { it.createdAtMs }
        }.getOrDefault(emptyList())
    }

    @Synchronized
    fun addSchedule(
        prompt: String,
        title: String = "",
        durationSeconds: Long = 0L,
        intervalMinutes: Long = 0L,
        cronExpression: String = ""
    ): CustomPromptSchedule {
        val cleanPrompt = prompt.trim()
        require(cleanPrompt.isNotEmpty()) { "Schedule prompt cannot be empty" }
        val now = System.currentTimeMillis()
        val spec = when {
            cronExpression.isNotBlank() -> "Cron `${cronExpression.trim()}`"
            intervalMinutes > 0L -> "Every ${intervalMinutes}m"
            durationSeconds > 0L -> "Timer ${durationSeconds}s"
            else -> "Timer 300s"
        }
        val effectiveDelayMs = when {
            durationSeconds > 0L -> durationSeconds * 1000L
            intervalMinutes > 0L -> intervalMinutes * 60_000L
            else -> 300_000L
        }
        val entry = CustomPromptSchedule(
            id = "sch-${UUID.randomUUID().toString().take(8)}",
            title = title.trim().ifBlank { cleanPrompt.take(44) },
            prompt = cleanPrompt,
            scheduleSpec = spec,
            durationSeconds = if (durationSeconds > 0L) durationSeconds else if (intervalMinutes == 0L && cronExpression.isBlank()) 300L else 0L,
            intervalMinutes = intervalMinutes.coerceAtLeast(0L),
            cronExpression = cronExpression.trim(),
            sandboxedReadOnly = true,
            createdAtMs = now,
            nextTriggerAtMs = now + effectiveDelayMs
        )
        val updated = listOf(entry) + listSchedules().take(39)
        schedulesFile.parentFile?.mkdirs()
        schedulesFile.writeText(json.encodeToString(updated) + "\n", Charsets.UTF_8)
        return entry
    }

    @Synchronized
    fun removeSchedule(scheduleId: String): Boolean {
        val cur = listSchedules()
        val next = cur.filterNot { it.id == scheduleId }
        if (next.size == cur.size) return false
        schedulesFile.parentFile?.mkdirs()
        schedulesFile.writeText(json.encodeToString(next) + "\n", Charsets.UTF_8)
        return true
    }

    /**
     * Parses `/schedule <duration|interval|cron> <prompt>` CLI syntax, e.g.:
     * - `/schedule 5m Check build output`
     * - `/schedule every 30m Summarize repo issues`
     * - `/schedule 120s Remind me to review PR`
     */
    fun parseSlashCommandAndAdd(rawArg: String): Result<CustomPromptSchedule> = runCatching {
        val trimmed = rawArg.trim()
        require(trimmed.isNotEmpty()) { "Usage: /schedule <5m | 30s | every 1h> <prompt>" }

        val everyMatch = Regex("""^every\s+(\d+)\s*([smhd])\s+(.+)$""", RegexOption.IGNORE_CASE).matchEntire(trimmed)
        if (everyMatch != null) {
            val amount = everyMatch.groupValues[1].toLong()
            val unit = everyMatch.groupValues[2].lowercase()
            val prompt = everyMatch.groupValues[3].trim()
            val mins = when (unit) {
                "s" -> (amount / 60L).coerceAtLeast(1L)
                "m" -> amount
                "h" -> amount * 60L
                "d" -> amount * 1440L
                else -> amount
            }
            return@runCatching addSchedule(prompt = prompt, intervalMinutes = mins)
        }

        val timerMatch = Regex("""^(\d+)\s*([smhd])\s+(.+)$""", RegexOption.IGNORE_CASE).matchEntire(trimmed)
        if (timerMatch != null) {
            val amount = timerMatch.groupValues[1].toLong()
            val unit = timerMatch.groupValues[2].lowercase()
            val prompt = timerMatch.groupValues[3].trim()
            val secs = when (unit) {
                "s" -> amount
                "m" -> amount * 60L
                "h" -> amount * 3600L
                "d" -> amount * 86400L
                else -> amount * 60L
            }
            return@runCatching addSchedule(prompt = prompt, durationSeconds = secs)
        }

        // Default to 5-minute one-shot timer if only prompt text was supplied
        addSchedule(prompt = trimmed, durationSeconds = 300L)
    }

    companion object {
        fun enforcedBackgroundPolicy(): PermissionPolicy =
            PermissionPolicy(mode = PermissionMode.SANDBOXED)
    }
}
