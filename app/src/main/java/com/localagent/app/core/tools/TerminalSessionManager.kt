package com.localagent.app.core.tools

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import com.localagent.app.core.model.ToolCategory
import com.localagent.app.core.model.ToolRiskLevel
import com.localagent.app.core.runtime.TermuxCommandResult
import com.localagent.app.core.runtime.TermuxResultReceiver
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.util.concurrent.TimeUnit
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

data class TerminalLine(
    val id: Long,
    val text: String,
    val isError: Boolean = false,
    val isCommand: Boolean = false,
    val source: String = "user"
)

/**
 * Built-in on-device Terminal shared between the Terminal UI tab and the agent's `terminal_exec` tool.
 * Combines pure-Kotlin desktop utility commands (work identically on Android & JVM tests)
 * with real OS shell execution (/system/bin/sh on Android).
 */
class TerminalSessionManager(
    private val context: Context?,
    private val workspaceDir: File
) {
    private val _lines = MutableStateFlow<List<TerminalLine>>(
        listOf(TerminalLine(1L, "AI Assistant Local Terminal ready. Type 'help' for built-in utilities."))
    )
    val lines: StateFlow<List<TerminalLine>> = _lines.asStateFlow()

    private var currentDir: File = workspaceDir
    private var seq = 2L

    init {
        if (!workspaceDir.exists()) workspaceDir.mkdirs()
        currentDir = workspaceDir
    }

    fun cwd(): String = currentDir.absolutePath

    fun clear() {
        _lines.value = emptyList()
    }

    fun isTermuxInstalled(): Boolean {
        val ctx = context ?: return false
        return runCatching {
            ctx.packageManager.getPackageInfo("com.termux", 0)
            true
        }.getOrDefault(false)
    }

    fun launchTermuxCommand(command: String): Result<String> = runCatching {
        val ctx = context ?: error("Android Context required for Termux bridge")
        if (!isTermuxInstalled()) error("Termux is not installed on this device.")
        val intent = Intent("com.termux.RUN_COMMAND").apply {
            setClassName("com.termux", "com.termux.app.RunCommandService")
            putExtra("com.termux.RUN_COMMAND_PATH", "/data/data/com.termux/files/usr/bin/bash")
            putExtra("com.termux.RUN_COMMAND_ARGUMENTS", arrayOf("-lc", command))
            putExtra("com.termux.RUN_COMMAND_BACKGROUND", false)
        }
        ctx.startService(intent)
        "Dispatched command to Termux: $command"
    }

    /**
     * Bidirectional Termux execution: dispatches background command with RUN_COMMAND_PENDING_INTENT
     * and awaits stdout/stderr/exitCode from [TermuxResultReceiver].
     */
    suspend fun runTermuxCommandAndCapture(
        command: String,
        timeoutSec: Long = 30
    ): Result<TermuxCommandResult> = withContext(Dispatchers.IO) {
        val ctx = context ?: return@withContext Result.failure(IllegalStateException("Android Context required for Termux bridge"))
        if (!isTermuxInstalled()) {
            return@withContext Result.failure(IllegalStateException("Termux is not installed on this device."))
        }
        appendLine("$ [termux] $command", isCommand = true, source = "agent")
        val (execId, deferred) = TermuxResultReceiver.registerPending()
        val resultIntent = Intent(ctx, TermuxResultReceiver::class.java).apply {
            putExtra(TermuxResultReceiver.EXTRA_EXEC_ID, execId)
        }
        val flags = PendingIntent.FLAG_ONE_SHOT or PendingIntent.FLAG_UPDATE_CURRENT or
            (if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) PendingIntent.FLAG_MUTABLE else 0)
        val pendingIntent = PendingIntent.getBroadcast(ctx, execId, resultIntent, flags)

        val runIntent = Intent("com.termux.RUN_COMMAND").apply {
            setClassName("com.termux", "com.termux.app.RunCommandService")
            putExtra("com.termux.RUN_COMMAND_PATH", "/data/data/com.termux/files/usr/bin/bash")
            putExtra("com.termux.RUN_COMMAND_ARGUMENTS", arrayOf("-lc", command))
            putExtra("com.termux.RUN_COMMAND_BACKGROUND", true)
            putExtra("com.termux.RUN_COMMAND_PENDING_INTENT", pendingIntent)
        }

        val dispatch = runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                ctx.startForegroundService(runIntent)
            } else {
                ctx.startService(runIntent)
            }
        }
        if (dispatch.isFailure) {
            TermuxResultReceiver.cancelPending(execId)
            return@withContext Result.failure(
                IllegalStateException("Failed to start Termux RunCommandService (enable 'allow-external-apps=true' in ~/.termux/termux.properties): ${dispatch.exceptionOrNull()?.message}")
            )
        }

        val res = withTimeoutOrNull(timeoutSec * 1000L) { deferred.await() }
        if (res == null) {
            TermuxResultReceiver.cancelPending(execId)
            val msg = "Termux command timed out after ${timeoutSec}s (ensure allow-external-apps=true in ~/.termux/termux.properties)."
            appendLine(msg, isError = true, source = "agent")
            return@withContext Result.failure(IllegalStateException(msg))
        }
        val combined = listOf(res.stdout.trimEnd(), res.stderr.trimEnd()).filter { it.isNotEmpty() }.joinToString("\n")
        if (combined.isNotEmpty()) appendLine(combined, isError = res.exitCode != 0, source = "agent")
        Result.success(res)
    }

    suspend fun runCommand(
        command: String,
        source: String = "user",
        timeoutSec: Long = 20,
        allowOutsideWorkspace: Boolean = false
    ): Pair<Boolean, String> =
        withContext(Dispatchers.IO) {
            val trimmed = command.trim()
            if (trimmed.isEmpty()) return@withContext true to ""
            appendLine("$ $trimmed", isCommand = true, source = source)

            val builtIn = tryBuiltInCommand(trimmed, allowOutsideWorkspace)
            if (builtIn != null) {
                val (ok, out) = builtIn
                if (out.isNotEmpty()) appendLine(out, isError = !ok, source = source)
                return@withContext ok to out
            }

            // Fallback to OS shell (/system/bin/sh on Android; cmd on Windows JVM tests)
            val isWindows = System.getProperty("os.name").orEmpty().lowercase().contains("win")
            val procCmd = if (isWindows) listOf("cmd", "/c", trimmed) else listOf("/system/bin/sh", "-c", trimmed)

            runCatching {
                val pb = ProcessBuilder(procCmd)
                    .directory(currentDir)
                    .redirectErrorStream(true)
                // Scrub sensitive credentials from child shell environment
                val env = pb.environment()
                val sensitiveKeys = env.keys.filter { k ->
                    val u = k.uppercase()
                    u.contains("API_KEY") || u.contains("SECRET") || u.contains("TOKEN") || u.contains("PASSWORD")
                }
                sensitiveKeys.forEach { env.remove(it) }
                val proc = pb.start()
                val finished = proc.waitFor(timeoutSec, TimeUnit.SECONDS)
                if (!finished) {
                    proc.destroyForcibly()
                    val msg = "Command timed out after ${timeoutSec}s"
                    appendLine(msg, isError = true, source = source)
                    return@withContext false to msg
                }
                val out = proc.inputStream.bufferedReader().readText().trimEnd().take(12_000)
                val ok = proc.exitValue() == 0
                if (out.isNotEmpty()) appendLine(out, isError = !ok, source = source)
                ok to out
            }.getOrElse { err ->
                val msg = "Shell error: ${err.message}"
                appendLine(msg, isError = true, source = source)
                false to msg
            }
        }

    private fun tryBuiltInCommand(raw: String, allowOutsideWorkspace: Boolean = false): Pair<Boolean, String>? {
        // Never treat commands containing shell metacharacters as pure built-ins
        if (containsShellMetacharacters(raw)) return null
        val parts = raw.split(Regex("\\s+"))
        val cmd = parts[0].lowercase()
        val rest = raw.substringAfter(parts[0], "").trim()

        return runCatching {
            when (cmd) {
                "help" -> true to listOf(
                    "Built-in utilities: help, pwd, ls, cd <dir>, cat <file>, head <file>, tail <file>,",
                    "wc <file>, tree, find <name>, grep <text> [path], calc <expr>, zip <out.zip> <src>,",
                    "unzip <file.zip> [dest], clear. Other commands run via device shell."
                ).joinToString("\n")
                "clear" -> { clear(); true to "" }
                "pwd" -> true to currentDir.absolutePath
                "ls" -> {
                    val target = if (rest.isBlank()) currentDir else resolveChild(rest, allowOutsideWorkspace)
                    if (!target.exists()) false to "ls: not found: $rest"
                    else if (target.isFile) true to "${target.name} (${target.length()}B)"
                    else {
                        val items = target.listFiles().orEmpty().sortedBy { it.name.lowercase() }
                        true to if (items.isEmpty()) "(empty)" else items.joinToString("\n") {
                            if (it.isDirectory) "${it.name}/" else "${it.name}  (${it.length()}B)"
                        }
                    }
                }
                "cd" -> {
                    val target = if (rest.isBlank() || rest == "~") workspaceDir.canonicalFile else resolveChild(rest, allowOutsideWorkspace)
                    if (target.exists() && target.isDirectory) {
                        currentDir = target.canonicalFile
                        true to currentDir.absolutePath
                    } else false to "cd: directory not found: $rest"
                }
                "cat" -> {
                    if (rest.isBlank()) return false to "Usage: cat <file>"
                    val f = resolveChild(rest, allowOutsideWorkspace)
                    if (!f.exists() || f.isDirectory) false to "cat: file not found: $rest"
                    else true to f.readText(Charsets.UTF_8).take(12_000)
                }
                "head" -> {
                    if (rest.isBlank()) return false to "Usage: head <file>"
                    val f = resolveChild(rest, allowOutsideWorkspace)
                    if (!f.exists() || f.isDirectory) false to "head: file not found: $rest"
                    else true to f.readLines().take(20).joinToString("\n")
                }
                "tail" -> {
                    if (rest.isBlank()) return false to "Usage: tail <file>"
                    val f = resolveChild(rest, allowOutsideWorkspace)
                    if (!f.exists() || f.isDirectory) false to "tail: file not found: $rest"
                    else true to f.readLines().takeLast(20).joinToString("\n")
                }
                "wc" -> {
                    if (rest.isBlank()) return false to "Usage: wc <file>"
                    val f = resolveChild(rest, allowOutsideWorkspace)
                    if (!f.exists() || f.isDirectory) false to "wc: file not found: $rest"
                    else {
                        val text = f.readText(Charsets.UTF_8)
                        val lines = if (text.isEmpty()) 0 else text.lines().size
                        val words = text.trim().split(Regex("\\s+")).count { it.isNotEmpty() }
                        true to "$lines lines, $words words, ${text.toByteArray().size} bytes"
                    }
                }
                "tree" -> {
                    val sb = StringBuilder()
                    fun walk(dir: File, prefix: String, depth: Int) {
                        if (depth > 4) return
                        val children = dir.listFiles().orEmpty().sortedBy { it.name.lowercase() }
                        children.forEachIndexed { idx, f ->
                            val last = idx == children.lastIndex
                            sb.append(prefix).append(if (last) "└── " else "├── ").append(f.name)
                                .append(if (f.isDirectory) "/" else "").append('\n')
                            if (f.isDirectory) walk(f, prefix + if (last) "    " else "│   ", depth + 1)
                        }
                    }
                    sb.append(currentDir.name).append("/\n")
                    walk(currentDir, "", 0)
                    true to sb.toString().trimEnd()
                }
                "find" -> {
                    val needle = rest.lowercase()
                    val matches = currentDir.walkTopDown().maxDepth(5)
                        .filter { it != currentDir && (needle.isEmpty() || it.name.lowercase().contains(needle)) }
                        .take(80)
                        .map { it.relativeTo(currentDir).path }
                        .toList()
                    true to if (matches.isEmpty()) "(no matches)" else matches.joinToString("\n")
                }
                "grep" -> {
                    if (parts.size < 2) return false to "Usage: grep <pattern> [path]"
                    val pattern = parts[1]
                    val target = if (parts.size >= 3) resolveChild(parts[2], allowOutsideWorkspace) else currentDir
                    val out = mutableListOf<String>()
                    target.walkTopDown().maxDepth(4).filter { it.isFile && it.length() < 512_000 }.forEach { f ->
                        runCatching {
                            f.readLines().forEachIndexed { idx, line ->
                                if (line.contains(pattern, ignoreCase = true) && out.size < 50) {
                                    out.add("${f.relativeToOrSelf(currentDir).path}:${idx + 1}: ${line.trim()}")
                                }
                            }
                        }
                    }
                    true to if (out.isEmpty()) "(no matches)" else out.joinToString("\n")
                }
                "calc" -> {
                    if (rest.isBlank()) return false to "Usage: calc <expression>"
                    evalSimpleMath(rest)
                }
                "zip" -> {
                    if (parts.size < 3) return false to "Usage: zip <archive.zip> <source>"
                    zipPath(resolveChild(parts[1], allowOutsideWorkspace), resolveChild(parts[2], allowOutsideWorkspace))
                }
                "unzip" -> {
                    if (parts.size < 2) return false to "Usage: unzip <archive.zip> [dest]"
                    unzipPath(resolveChild(parts[1], allowOutsideWorkspace), if (parts.size >= 3) resolveChild(parts[2], allowOutsideWorkspace) else currentDir)
                }
                else -> null
            }
        }.getOrElse { err ->
            false to (err.message ?: "Terminal sandbox error")
        }
    }

    private fun resolveChild(path: String, allowOutsideWorkspace: Boolean = false): File {
        val f = File(path)
        val candidate = if (f.isAbsolute) f.canonicalFile else File(currentDir, path).canonicalFile
        if (!allowOutsideWorkspace) {
            val ws = workspaceDir.canonicalFile
            val inside = candidate.path == ws.path || candidate.path.startsWith(ws.path + File.separator)
            if (!inside) {
                throw SecurityException("Blocked terminal path escape outside workspace: '$path'")
            }
        }
        return candidate
    }

    private fun evalSimpleMath(expr: String): Pair<Boolean, String> = runCatching {
        val clean = expr.replace(" ", "")
        if (!clean.matches(Regex("[0-9.+\\-*/()]+"))) error("Only basic numeric expressions supported")
        val parser = object {
            var pos = 0
            fun parseExpr(): Double {
                var x = parseTerm()
                while (pos < clean.length && (clean[pos] == '+' || clean[pos] == '-')) {
                    val op = clean[pos++]
                    val rhs = parseTerm()
                    x = if (op == '+') x + rhs else x - rhs
                }
                return x
            }
            fun parseTerm(): Double {
                var x = parseFactor()
                while (pos < clean.length && (clean[pos] == '*' || clean[pos] == '/')) {
                    val op = clean[pos++]
                    val rhs = parseFactor()
                    x = if (op == '*') x * rhs else x / rhs
                }
                return x
            }
            fun parseFactor(): Double {
                if (pos < clean.length && clean[pos] == '(') {
                    pos++
                    val v = parseExpr()
                    if (pos < clean.length && clean[pos] == ')') pos++
                    return v
                }
                val start = pos
                if (pos < clean.length && (clean[pos] == '-' || clean[pos] == '+')) pos++
                while (pos < clean.length && (clean[pos].isDigit() || clean[pos] == '.')) pos++
                return clean.substring(start, pos).toDouble()
            }
        }
        val result = parser.parseExpr()
        val formatted = if (result % 1.0 == 0.0) result.toLong().toString() else result.toString()
        true to formatted
    }.getOrElse { false to "calc error: ${it.message}" }

    private fun zipPath(outZip: File, src: File): Pair<Boolean, String> = runCatching {
        if (!src.exists()) error("Source not found: ${src.path}")
        ZipOutputStream(outZip.outputStream()).use { zos ->
            src.walkTopDown().filter { it.isFile }.forEach { f ->
                val name = if (src.isFile) f.name else f.relativeTo(src).path
                zos.putNextEntry(ZipEntry(name))
                f.inputStream().use { it.copyTo(zos) }
                zos.closeEntry()
            }
        }
        true to "Created ${outZip.name} (${outZip.length()}B)"
    }.getOrElse { false to "zip error: ${it.message}" }

    private fun unzipPath(zipFile: File, destDir: File): Pair<Boolean, String> = runCatching {
        if (!zipFile.exists()) error("Zip not found: ${zipFile.path}")
        destDir.mkdirs()
        var count = 0
        val canonicalDest = destDir.canonicalPath
        ZipInputStream(zipFile.inputStream()).use { zis ->
            var entry = zis.nextEntry
            while (entry != null) {
                val outFile = File(destDir, entry.name).canonicalFile
                if (!outFile.path.startsWith(canonicalDest + File.separator)) {
                    throw SecurityException("Blocked Zip-Slip entry: ${entry.name}")
                }
                if (entry.isDirectory) outFile.mkdirs()
                else {
                    outFile.parentFile?.mkdirs()
                    outFile.outputStream().use { zis.copyTo(it) }
                    count++
                }
                zis.closeEntry()
                entry = zis.nextEntry
            }
        }
        true to "Extracted $count files to ${destDir.name}"
    }.getOrElse { false to "unzip error: ${it.message}" }

    private fun appendLine(text: String, isError: Boolean = false, isCommand: Boolean = false, source: String = "user") {
        val current = _lines.value.toMutableList()
        current.add(TerminalLine(seq++, text, isError, isCommand, source))
        if (current.size > 500) {
            _lines.value = current.takeLast(500)
        } else {
            _lines.value = current
        }
    }

    companion object {
        private val SHELL_METACHAR_REGEX = Regex("[;&|`><\\n\\r]|\\$\\(")
        private val SAFE_UTILITIES = setOf("help", "pwd", "ls", "cat", "head", "tail", "wc", "tree", "find", "grep", "calc")

        fun containsShellMetacharacters(command: String): Boolean =
            SHELL_METACHAR_REGEX.containsMatchIn(command)

        fun isSafeUtilityCommand(command: String): Boolean {
            val trimmed = command.trim()
            if (trimmed.isEmpty()) return false
            if (containsShellMetacharacters(trimmed)) return false
            val parts = trimmed.split(Regex("\\s+"))
            val first = parts.firstOrNull()?.lowercase().orEmpty()
            if (first !in SAFE_UTILITIES) return false
            // Block absolute paths or parent-directory traversal from bypassing Balanced-mode approval
            if (first != "calc" && parts.drop(1).any { arg ->
                    arg.startsWith("/") || arg.startsWith("\\") || arg.startsWith("~") || arg.contains("..")
                }
            ) {
                return false
            }
            return true
        }
    }
}

fun createTerminalTools(terminal: TerminalSessionManager): List<AgentTool> = listOf(
    object : AgentTool {
        override val definition = ToolDefinition(
            name = "terminal_exec",
            description = "Execute a command in the built-in mobile terminal (supports utilities like ls, tree, find, grep, cat, calc, zip/unzip, and shell commands).",
            category = ToolCategory.TERMINAL,
            riskLevel = ToolRiskLevel.EXECUTE_COMMAND,
            parametersSchemaJson = """{"type":"object","properties":{"command":{"type":"string"}},"required":["command"]}"""
        )
        override suspend fun execute(argumentsJson: String, context: ToolExecutionContext): ToolResult {
            val cmd = parseArgs(argumentsJson)["command"].orEmpty()
            if (cmd.isBlank()) return ToolResult(false, "", "Missing 'command' argument")
            val (ok, output) = terminal.runCommand(
                command = cmd,
                source = "agent",
                allowOutsideWorkspace = context.policy.allFilesAccessEnabled
            )
            return ToolResult(success = ok, output = output, errorMessage = if (ok) null else output)
        }
    },
    object : AgentTool {
        override val definition = ToolDefinition(
            name = "terminal_cwd",
            description = "Return the current working directory of the built-in terminal.",
            category = ToolCategory.TERMINAL,
            riskLevel = ToolRiskLevel.READ_ONLY,
            parametersSchemaJson = """{"type":"object","properties":{}}"""
        )
        override suspend fun execute(argumentsJson: String, context: ToolExecutionContext): ToolResult {
            return ToolResult(true, terminal.cwd())
        }
    },
    object : AgentTool {
        override val definition = ToolDefinition(
            name = "termux_exec",
            description = "Run a Linux/bash command inside Termux and capture its stdout, stderr, and exit code.",
            category = ToolCategory.TERMINAL,
            riskLevel = ToolRiskLevel.EXECUTE_COMMAND,
            parametersSchemaJson = """{"type":"object","properties":{"command":{"type":"string"},"timeoutSec":{"type":"integer"}},"required":["command"]}"""
        )
        override suspend fun execute(argumentsJson: String, context: ToolExecutionContext): ToolResult {
            val args = parseArgs(argumentsJson)
            val cmd = args["command"].orEmpty().trim()
            if (cmd.isBlank()) return ToolResult(false, "", "Missing 'command' argument")
            val timeout = args["timeoutSec"]?.toLongOrNull()?.coerceIn(5L, 120L) ?: 30L
            return terminal.runTermuxCommandAndCapture(cmd, timeoutSec = timeout).fold(
                onSuccess = { res ->
                    val ok = res.exitCode == 0 && res.errorMessage == null
                    val body = buildString {
                        appendLine("exitCode=${res.exitCode}")
                        if (res.stdout.isNotBlank()) appendLine(res.stdout.trimEnd())
                        if (res.stderr.isNotBlank()) appendLine("[stderr]\n${res.stderr.trimEnd()}")
                        if (!res.errorMessage.isNullOrBlank()) appendLine("[error] ${res.errorMessage}")
                    }.trim()
                    ToolResult(
                        success = ok,
                        output = body,
                        errorMessage = if (ok) null else (res.errorMessage ?: res.stderr.ifBlank { "Termux exited with code ${res.exitCode}" })
                    )
                },
                onFailure = { err ->
                    ToolResult(false, "", err.message ?: "Termux execution failed")
                }
            )
        }
    }
)
