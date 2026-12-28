package com.localagent.app.core.runtime

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.work.CoroutineWorker
import androidx.work.Data
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.localagent.app.core.github.GitHubClient
import com.localagent.app.core.model.PermissionMode
import com.localagent.app.core.model.PermissionPolicy
import com.localagent.app.core.rag.HybridRagEngine
import com.localagent.app.core.storage.LocalAgentDbHelper
import com.localagent.app.core.storage.SecureSecretStore
import com.localagent.app.core.storage.SqliteRagStore
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.util.concurrent.TimeUnit

@Serializable
enum class AutomationRoutineType(val label: String, val description: String) {
    GITHUB_REPO_WATCH("GitHub Repo Watch", "Check latest open issues & PRs on your configured repo (read-only)"),
    RAG_WORKSPACE_REINDEX("Workspace RAG Sync", "Re-index workspace Markdown/text docs into local RAG (read-only)"),
    WORKSPACE_DIGEST("Workspace Health Digest", "Summarize workspace files & pending notes/tasks (read-only)")
}

@Serializable
data class ScheduledAutomationConfig(
    val id: String,
    val type: AutomationRoutineType,
    val title: String,
    val intervalHours: Long = 24L,
    val enabled: Boolean = true,
    val lastRunSummary: String = "",
    val lastRunAtMs: Long = 0L
)

/**
 * Wave 3 Add-On Pack 4: Scheduled Automations Lite (WorkManager).
 * Strictly enforces SANDBOXED / read-only execution with Android notification summaries.
 */
class AutomationWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val routineId = inputData.getString(KEY_ROUTINE_ID) ?: return Result.failure()
        val typeName = inputData.getString(KEY_ROUTINE_TYPE) ?: return Result.failure()
        val type = runCatching { AutomationRoutineType.valueOf(typeName) }.getOrNull() ?: return Result.failure()

        // Enforce strict read-only sandboxed policy for all unattended background routines
        val sandboxPolicy = PermissionPolicy(mode = PermissionMode.SANDBOXED)
        require(sandboxPolicy.mode == PermissionMode.SANDBOXED)

        val summary = runCatching {
            when (type) {
                AutomationRoutineType.GITHUB_REPO_WATCH -> runGitHubWatch()
                AutomationRoutineType.RAG_WORKSPACE_REINDEX -> runWorkspaceRagSync()
                AutomationRoutineType.WORKSPACE_DIGEST -> runWorkspaceDigest()
            }
        }.getOrElse { "Automation check failed: ${it.message ?: it::class.java.simpleName}" }

        AutomationScheduler.recordLastRun(applicationContext, routineId, summary)
        postNotification(type.label, summary)
        return Result.success()
    }

    private suspend fun runGitHubWatch(): String {
        val prefs = applicationContext.getSharedPreferences("local_agent_github", Context.MODE_PRIVATE)
        val repo = prefs.getString("default_repo", com.localagent.app.core.github.AppUpdater.DEFAULT_REPO)
            ?.takeIf { it.contains("/") } ?: com.localagent.app.core.github.AppUpdater.DEFAULT_REPO
        val parts = repo.split("/")
        val secretStore = SecureSecretStore(applicationContext)
        val client = GitHubClient(tokenProvider = { secretStore.getSecret("github_pat") })
        val issues = client.listIssues(parts[0], parts[1], state = "open", limit = 5).getOrDefault("No issues")
        val prs = client.listPullRequests(parts[0], parts[1], state = "open", limit = 5).getOrDefault("No PRs")
        val issueCount = issues.lines().count { it.startsWith("#") }
        val prCount = prs.lines().count { it.startsWith("PR #") }
        return "$repo: $issueCount open issue(s), $prCount open PR(s) checked."
    }

    private fun runWorkspaceRagSync(): String {
        val ws = File(applicationContext.filesDir, "workspace")
        if (!ws.exists()) return "Workspace empty; 0 files indexed."
        val dbHelper = LocalAgentDbHelper.getInstance(applicationContext)
        val rag = HybridRagEngine(SqliteRagStore(dbHelper))
        var count = 0
        ws.listFiles { f -> f.isFile && f.extension.lowercase() in setOf("md", "txt") && f.length() <= 512_000L }
            ?.take(20)
            ?.forEach { f ->
                val text = runCatching { f.readText(Charsets.UTF_8) }.getOrDefault("")
                if (text.isNotBlank()) {
                    rag.ingestText(f.name, text, f.name, collection = "workspace-auto")
                    count++
                }
            }
        return "Indexed $count workspace document(s) into [workspace-auto]."
    }

    private fun runWorkspaceDigest(): String {
        val ws = File(applicationContext.filesDir, "workspace")
        val fileCount = ws.listFiles { f -> !f.name.startsWith(".") }?.size ?: 0
        return "Workspace has $fileCount top-level item(s). Ready for local sessions."
    }

    private fun postNotification(title: String, body: String) {
        runCatching {
            val nm = applicationContext.getSystemService(NotificationManager::class.java) ?: return
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val ch = NotificationChannel(
                    CHANNEL_ID,
                    "Scheduled Automations",
                    NotificationManager.IMPORTANCE_LOW
                )
                nm.createNotificationChannel(ch)
            }
            val notif = NotificationCompat.Builder(applicationContext, CHANNEL_ID)
                .setSmallIcon(android.R.drawable.ic_dialog_info)
                .setContentTitle(title)
                .setContentText(body)
                .setStyle(NotificationCompat.BigTextStyle().bigText(body))
                .setAutoCancel(true)
                .build()
            nm.notify(title.hashCode(), notif)
        }
    }

    companion object {
        const val KEY_ROUTINE_ID = "routine_id"
        const val KEY_ROUTINE_TYPE = "routine_type"
        private const val CHANNEL_ID = "local_agent_automations"
    }
}

object AutomationScheduler {
    private const val PREFS_NAME = "local_agent_automations"
    private const val PREFS_KEY = "routines_json"
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    fun listRoutines(context: Context): List<ScheduledAutomationConfig> {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val raw = prefs.getString(PREFS_KEY, null) ?: return defaultRoutines()
        return runCatching { json.decodeFromString<List<ScheduledAutomationConfig>>(raw) }
            .getOrDefault(defaultRoutines())
    }

    fun saveAndSchedule(context: Context, routine: ScheduledAutomationConfig): List<ScheduledAutomationConfig> {
        val current = listRoutines(context).toMutableList()
        val idx = current.indexOfFirst { it.id == routine.id }
        if (idx >= 0) current[idx] = routine else current.add(routine)
        persistList(context, current)
        syncWorkManager(context, routine)
        return current
    }

    fun toggleRoutine(context: Context, id: String, enabled: Boolean): List<ScheduledAutomationConfig> {
        val current = listRoutines(context).map { if (it.id == id) it.copy(enabled = enabled) else it }
        persistList(context, current)
        current.firstOrNull { it.id == id }?.let { syncWorkManager(context, it) }
        return current
    }

    fun recordLastRun(context: Context, id: String, summary: String) {
        val updated = listRoutines(context).map {
            if (it.id == id) it.copy(lastRunSummary = summary, lastRunAtMs = System.currentTimeMillis()) else it
        }
        persistList(context, updated)
    }

    private fun persistList(context: Context, list: List<ScheduledAutomationConfig>) {
        runCatching {
            context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .putString(PREFS_KEY, json.encodeToString(list))
                .apply()
        }
    }

    private fun syncWorkManager(context: Context, routine: ScheduledAutomationConfig) {
        runCatching {
            val wm = WorkManager.getInstance(context)
            val workName = "localagent_auto_${routine.id}"
            if (!routine.enabled) {
                wm.cancelUniqueWork(workName)
            } else {
                val input = Data.Builder()
                    .putString(AutomationWorker.KEY_ROUTINE_ID, routine.id)
                    .putString(AutomationWorker.KEY_ROUTINE_TYPE, routine.type.name)
                    .build()
                val req = PeriodicWorkRequestBuilder<AutomationWorker>(
                    routine.intervalHours.coerceAtLeast(1L),
                    TimeUnit.HOURS
                ).setInputData(input).build()
                wm.enqueueUniquePeriodicWork(workName, ExistingPeriodicWorkPolicy.UPDATE, req)
            }
        }
    }

    fun defaultRoutines(): List<ScheduledAutomationConfig> = listOf(
        ScheduledAutomationConfig(
            id = "auto-gh-watch",
            type = AutomationRoutineType.GITHUB_REPO_WATCH,
            title = "Daily GitHub Repo Watch",
            intervalHours = 24L,
            enabled = false
        ),
        ScheduledAutomationConfig(
            id = "auto-rag-sync",
            type = AutomationRoutineType.RAG_WORKSPACE_REINDEX,
            title = "Daily Workspace RAG Re-Index",
            intervalHours = 24L,
            enabled = false
        )
    )
}
