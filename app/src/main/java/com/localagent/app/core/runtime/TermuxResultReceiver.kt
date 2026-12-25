package com.localagent.app.core.runtime

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import kotlinx.coroutines.CompletableDeferred
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

data class TermuxCommandResult(
    val stdout: String,
    val stderr: String,
    val exitCode: Int,
    val errorMessage: String? = null
)

/**
 * Receives Termux RUN_COMMAND PendingIntent results (`stdout`, `stderr`, `exitCode`)
 * so the agent's `termux_exec` tool gets full bidirectional command output.
 */
class TermuxResultReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context?, intent: Intent?) {
        if (intent == null) return
        val execId = intent.getIntExtra(EXTRA_EXEC_ID, -1)
        val resultBundle = intent.getBundleExtra("result")
        val stdout = resultBundle?.getString("stdout").orEmpty()
        val stderr = resultBundle?.getString("stderr").orEmpty()
        val exitCode = resultBundle?.getInt("exitCode", -1) ?: -1
        val errCode = resultBundle?.getInt("err", 0) ?: 0
        val errMsg = resultBundle?.getString("errmsg")?.takeIf { it.isNotBlank() }
            ?: if (errCode != 0) "Termux error code $errCode" else null

        val deferred = pending.remove(execId)
        deferred?.complete(
            TermuxCommandResult(
                stdout = stdout,
                stderr = stderr,
                exitCode = exitCode,
                errorMessage = errMsg
            )
        )
    }

    companion object {
        const val EXTRA_EXEC_ID = "local_agent_termux_exec_id"
        private val seq = AtomicInteger(5000)
        private val pending = ConcurrentHashMap<Int, CompletableDeferred<TermuxCommandResult>>()

        fun registerPending(): Pair<Int, CompletableDeferred<TermuxCommandResult>> {
            val id = seq.incrementAndGet()
            val deferred = CompletableDeferred<TermuxCommandResult>()
            pending[id] = deferred
            return id to deferred
        }

        fun cancelPending(id: Int) {
            pending.remove(id)?.cancel()
        }
    }
}
