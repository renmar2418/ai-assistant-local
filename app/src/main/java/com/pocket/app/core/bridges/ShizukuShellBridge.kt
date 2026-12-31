package com.pocket.app.core.bridges

import android.content.Context
import android.net.Uri
import android.os.Bundle
import com.pocket.app.core.model.ToolCategory
import com.pocket.app.core.model.ToolRiskLevel
import com.pocket.app.core.tools.AgentTool
import com.pocket.app.core.tools.ToolDefinition
import com.pocket.app.core.tools.ToolExecutionContext
import com.pocket.app.core.tools.ToolResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonPrimitive
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.concurrent.TimeUnit

@Serializable
data class ShizukuStatus(
    val installed: Boolean = false,
    val providerPackage: String? = null,
    val binderAlive: Boolean = false,
    val rishBinaryPath: String? = null,
    val diagnostic: String = "Shizuku not detected"
)

data class ShizukuExecResult(
    val exitCode: Int,
    val stdout: String,
    val stderr: String,
    val timedOut: Boolean = false
)

/**
 * Universal Shizuku / Sui / Shizuku-fork detection & non-interactive `rish` command bridge.
 * - Detects official Shizuku, Sui, and community forks without requiring root
 * - Probes Shizuku's Binder ContentProvider (`moe.shizuku.privileged.api.shizuku`) cleanly
 * - Executes non-interactive commands with stdin closed and strict timeout caps
 * - Provides optional silent APK installation helper (`pm install -r`) with safe fallback
 */
class ShizukuShellBridge(
    private val context: Context?,
    private val workspaceDir: File
) {
    fun inspectStatus(): ShizukuStatus {
        val ctx = context ?: return ShizukuStatus(diagnostic = "Android Context unavailable (JVM mode)")
        val pm = ctx.packageManager
        val matchedPkg = KNOWN_SHIZUKU_PACKAGES.firstOrNull { pkg ->
            runCatching { pm.getPackageInfo(pkg, 0); true }.getOrDefault(false)
        }
        val rishPath = locateRishBinary()
        if (matchedPkg == null && rishPath == null) {
            return ShizukuStatus(
                installed = false,
                diagnostic = "Install Shizuku or Sui to enable rootless ADB shell automation."
            )
        }
        val binderAlive = probeShizukuBinder(ctx, matchedPkg)
        val diag = when {
            binderAlive && rishPath != null -> "Shizuku Binder active (${matchedPkg ?: "system"}) · rish ready"
            binderAlive -> "Shizuku Binder active (${matchedPkg ?: "system"}) · configure rish in .pocket/pocket/bin/rish for direct shell"
            rishPath != null -> "Shizuku installed (${matchedPkg ?: "rish"}) · start Shizuku service to connect"
            else -> "Shizuku installed ($matchedPkg) · start Shizuku service and grant permission"
        }
        return ShizukuStatus(
            installed = true,
            providerPackage = matchedPkg,
            binderAlive = binderAlive,
            rishBinaryPath = rishPath,
            diagnostic = diag
        )
    }

    fun locateRishBinary(): String? {
        val pocketBinRish = com.pocket.app.core.storage.PocketPaths.forWorkspace(workspaceDir)
            .let { File(it.binDir, "rish") }
        val candidates = listOf(
            pocketBinRish,
            File(workspaceDir, ".harness/bin/rish"),
            File("/data/local/tmp/rish"),
            File("/data/data/com.termux/files/usr/bin/rish")
        )
        return candidates.firstOrNull { it.exists() && it.canExecute() }?.absolutePath
    }

    private fun probeShizukuBinder(ctx: Context, pkg: String?): Boolean {
        val authorities = listOfNotNull(
            pkg?.let { "$it.shizuku" },
            "moe.shizuku.privileged.api.shizuku",
            "moe.shizuku.manager.shizuku"
        ).distinct()
        for (authority in authorities) {
            val alive = runCatching {
                val uri = Uri.parse("content://$authority")
                val reply: Bundle? = ctx.contentResolver.call(uri, "sendBinder", null, Bundle())
                reply != null
            }.getOrDefault(false)
            if (alive) return true
        }
        return false
    }

    suspend fun runCommand(
        command: String,
        timeoutSec: Long = DEFAULT_TIMEOUT_SEC
    ): Result<ShizukuExecResult> = withContext(Dispatchers.IO) {
        val cleanCmd = command.trim()
        if (cleanCmd.isEmpty()) {
            return@withContext Result.failure(IllegalArgumentException("Command cannot be empty"))
        }
        val status = inspectStatus()
        val rish = status.rishBinaryPath
        if (rish == null) {
            return@withContext Result.failure(
                IllegalStateException(
                    "Shizuku rish bridge binary not found. Place Shizuku's exported `rish` script at " +
                        "${File(com.pocket.app.core.storage.PocketPaths.forWorkspace(workspaceDir).binDir, "rish").absolutePath} (status: ${status.diagnostic})."
                )
            )
        }
        runCatching {
            val boundedTimeout = timeoutSec.coerceIn(2L, MAX_TIMEOUT_SEC)
            val pb = ProcessBuilder("/system/bin/sh", rish, "-c", cleanCmd).apply {
                directory(workspaceDir)
                environment()["RISH_APPLICATION_ID"] = context?.packageName ?: "com.pocket.app"
                environment()["RISH_TIMEOUT"] = boundedTimeout.toString()
            }
            val proc = pb.start()
            // Close stdin immediately for non-interactive safety
            runCatching { proc.outputStream.close() }

            val stdoutBuf = ByteArrayOutputStream()
            val stderrBuf = ByteArrayOutputStream()
            val outThread = Thread {
                runCatching { proc.inputStream.copyTo(stdoutBuf) }
            }.apply { isDaemon = true; start() }
            val errThread = Thread {
                runCatching { proc.errorStream.copyTo(stderrBuf) }
            }.apply { isDaemon = true; start() }

            val finished = proc.waitFor(boundedTimeout, TimeUnit.SECONDS)
            if (!finished) {
                proc.destroyForcibly()
            }
            outThread.join(1_000L)
            errThread.join(1_000L)

            val stdout = stdoutBuf.toString(Charsets.UTF_8.name()).take(MAX_OUTPUT_CHARS)
            val stderr = stderrBuf.toString(Charsets.UTF_8.name()).take(MAX_OUTPUT_CHARS)
            ShizukuExecResult(
                exitCode = if (finished) proc.exitValue() else 124,
                stdout = stdout,
                stderr = if (!finished) "$stderr\n[Timed out after ${boundedTimeout}s]".trim() else stderr,
                timedOut = !finished
            )
        }
    }

    suspend fun trySilentInstallApk(apkFile: File): Result<String> {
        if (!apkFile.exists()) return Result.failure(IllegalArgumentException("APK not found: ${apkFile.absolutePath}"))
        val escapedPath = apkFile.absolutePath.replace("'", "'\\''")
        val res = runCommand("pm install -r '$escapedPath'", timeoutSec = 45L)
        return res.mapCatching { out ->
            val combined = (out.stdout + "\n" + out.stderr).trim()
            if (out.exitCode == 0 && combined.contains("Success", ignoreCase = true)) {
                "Installed silently via Shizuku: $combined"
            } else {
                error("Shizuku install failed (exit ${out.exitCode}): $combined")
            }
        }
    }

    companion object {
        const val DEFAULT_TIMEOUT_SEC = 20L
        const val MAX_TIMEOUT_SEC = 60L
        const val MAX_OUTPUT_CHARS = 16_000

        val KNOWN_SHIZUKU_PACKAGES = listOf(
            "moe.shizuku.privileged.api",
            "moe.shizuku.manager",
            "io.github.vvb2060.shizuku",
            "rikka.sui"
        )
    }
}

fun createShizukuTools(bridge: ShizukuShellBridge): List<AgentTool> = listOf(
    object : AgentTool {
        override val definition = ToolDefinition(
            name = "shizuku_status",
            description = "Inspect Shizuku / Sui installation, Binder readiness, and rish bridge status.",
            category = ToolCategory.TERMINAL,
            riskLevel = ToolRiskLevel.READ_ONLY,
            parametersSchemaJson = """{"type":"object","properties":{}}"""
        )

        override suspend fun execute(argumentsJson: String, context: ToolExecutionContext): ToolResult {
            val st = bridge.inspectStatus()
            val summary = buildString {
                appendLine("installed=${st.installed}")
                appendLine("providerPackage=${st.providerPackage ?: "none"}")
                appendLine("binderAlive=${st.binderAlive}")
                appendLine("rishBinaryPath=${st.rishBinaryPath ?: "not_configured"}")
                appendLine("diagnostic=${st.diagnostic}")
            }.trim()
            return ToolResult(success = true, output = summary)
        }
    },
    object : AgentTool {
        private val json = Json { ignoreUnknownKeys = true }

        override val definition = ToolDefinition(
            name = "shizuku_exec",
            description = "Run a non-interactive ADB-privileged shell command through Shizuku (rish). Requires explicit user approval.",
            category = ToolCategory.TERMINAL,
            riskLevel = ToolRiskLevel.EXECUTE_COMMAND,
            parametersSchemaJson = """{"type":"object","properties":{"command":{"type":"string","description":"Shell command to execute via Shizuku rish"},"timeoutSec":{"type":"integer","description":"Optional timeout in seconds (2..60)"}},"required":["command"]}"""
        )

        override suspend fun execute(argumentsJson: String, context: ToolExecutionContext): ToolResult {
            val args = runCatching { json.parseToJsonElement(argumentsJson) as? JsonObject }.getOrNull()
            val cmd = args?.get("command")?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
            val timeout = args?.get("timeoutSec")?.jsonPrimitive?.intOrNull?.toLong()
                ?: ShizukuShellBridge.DEFAULT_TIMEOUT_SEC
            if (cmd.isEmpty()) {
                return ToolResult(success = false, output = "", errorMessage = "Missing required 'command' argument.")
            }
            return bridge.runCommand(cmd, timeout).fold(
                onSuccess = { res ->
                    val out = buildString {
                        appendLine("exitCode=${res.exitCode}${if (res.timedOut) " (timedOut)" else ""}")
                        if (res.stdout.isNotBlank()) appendLine(res.stdout.trimEnd())
                        if (res.stderr.isNotBlank()) appendLine("stderr:\n${res.stderr.trimEnd()}")
                    }.trim()
                    ToolResult(success = res.exitCode == 0, output = out)
                },
                onFailure = { err ->
                    ToolResult(success = false, output = "", errorMessage = err.message ?: "Shizuku execution failed")
                }
            )
        }
    }
)
