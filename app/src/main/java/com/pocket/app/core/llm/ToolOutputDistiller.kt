package com.pocket.app.core.llm

import java.io.File

/**
 * Codex-Style Log-Aware Tool Output Distiller (v1.4.16):
 * For long shell / script execution outputs (`terminal_exec`, `code_exec`, `shizuku_exec`),
 * naive head/tail slicing often drops middle compiler errors, failing assertions, or stack traces.
 *
 * When output exceeds [maxChars] and contains error/test diagnostic markers, this distiller:
 * 1) Spills the full raw output to `.harness/scratch/tool_<id>.txt` with exact line numbers,
 * 2) Extracts focused contextual hunks (±2 lines) around distinct error/failure sites,
 * 3) Preserves summary tail lines (build status, test counts, exit codes),
 * 4) Falls back to [TokenBudgetManager.truncateToolOutputWithSpill] when no diagnostic markers appear.
 */
object ToolOutputDistiller {

    private val shellToolNames = setOf("terminal_exec", "code_exec", "shizuku_exec")

    private val diagnosticLineRegex = Regex(
        pattern = """(?i)(\berror\b|\bfailed\b|\bfailure\b|\bexception\b|\btraceback\b|assertionerror|nullpointerexception|syntaxerror|typeerror|referenceerror|unresolved reference|build failed|^\s*e:\s|^\s*✗|^\s*x\s+.*failed|exit\s*code[:=\s]+[1-9]|command failed)""",
        option = RegexOption.IGNORE_CASE
    )

    private val summaryLineRegex = Regex(
        pattern = """(?i)(\bpassed\b.*\bfailed\b|\d+\s+tests?\b|\bbuild\s+(successful|failed)\b|\btotal\s+time\b|exit\s*code|summary:)"""
    )

    fun isDistillableTool(toolName: String): Boolean = toolName in shellToolNames

    fun distillWithSpill(
        toolName: String,
        output: String,
        toolCallId: String,
        maxChars: Int,
        scratchDir: File? = null
    ): String {
        val safeMax = maxChars.coerceAtLeast(300)
        if (output.length <= safeMax || !isDistillableTool(toolName)) {
            return TokenBudgetManager.truncateToolOutputWithSpill(output, toolCallId, safeMax, scratchDir)
        }

        val lines = output.lines()
        if (lines.size < 12) {
            return TokenBudgetManager.truncateToolOutputWithSpill(output, toolCallId, safeMax, scratchDir)
        }

        val hitIndices = lines.indices.filter { idx -> diagnosticLineRegex.containsMatchIn(lines[idx]) }
        if (hitIndices.isEmpty()) {
            return TokenBudgetManager.truncateToolOutputWithSpill(output, toolCallId, safeMax, scratchDir)
        }

        // Spill full raw output to scratch file first so the agent can inspect exact line ranges on demand
        var spillRef = ""
        if (scratchDir != null) {
            runCatching {
                scratchDir.mkdirs()
                val safeId = toolCallId.replace(Regex("[^a-zA-Z0-9_-]"), "_").take(32).ifBlank { "out" }
                val file = File(scratchDir, "tool_$safeId.txt")
                file.writeText(output, Charsets.UTF_8)
                TokenBudgetManager.pruneScratchDir(scratchDir)
                val displaySpillPath = TokenBudgetManager.formatSpillPath(file)
                spillRef = " Full raw log saved to $displaySpillPath — use file_read(path, startLine, endLine) to inspect."
            }
        }

        // Merge hit indices into contiguous ±2 line hunks (at most 6 hunks to stay tight and high-signal)
        val mergedRanges = mutableListOf<IntRange>()
        for (hit in hitIndices) {
            val start = (hit - 2).coerceAtLeast(0)
            val end = (hit + 2).coerceAtMost(lines.lastIndex)
            val last = mergedRanges.lastOrNull()
            if (last != null && start <= last.last + 1) {
                mergedRanges[mergedRanges.lastIndex] = last.first..maxOf(last.last, end)
            } else {
                mergedRanges.add(start..end)
            }
            if (mergedRanges.size >= 6) break
        }

        val summaryLines = lines.indices
            .filter { idx -> summaryLineRegex.containsMatchIn(lines[idx]) && mergedRanges.none { idx in it } }
            .takeLast(4)

        val headerLines = (0..minOf(2, lines.lastIndex)).filter { idx -> mergedRanges.none { idx in it } }
        val tailLines = ((lines.lastIndex - 2).coerceAtLeast(0)..lines.lastIndex)
            .filter { idx -> mergedRanges.none { idx in it } && idx !in summaryLines && idx !in headerLines }

        val sb = StringBuilder()
        sb.appendLine("[Log-Distilled $toolName output: ${lines.size} lines, ${output.length} chars, ${hitIndices.size} diagnostic line(s).$spillRef]")

        fun appendLineWithBudget(prefix: String, line: String): Boolean {
            val entry = "$prefix${line.take(240)}\n"
            if (sb.length + entry.length > safeMax) return false
            sb.append(entry)
            return true
        }

        if (headerLines.isNotEmpty()) {
            sb.appendLine("--- Head ---")
            for (idx in headerLines) {
                if (!appendLineWithBudget("L${idx + 1}: ", lines[idx])) break
            }
        }

        for ((hunkIdx, range) in mergedRanges.withIndex()) {
            val header = "--- Diagnostic Hunk ${hunkIdx + 1} (L${range.first + 1}-L${range.last + 1}) ---\n"
            if (sb.length + header.length >= safeMax - 60) break
            sb.append(header)
            for (idx in range) {
                if (!appendLineWithBudget("L${idx + 1}: ", lines[idx])) break
            }
        }

        if (summaryLines.isNotEmpty() && sb.length < safeMax - 60) {
            sb.appendLine("--- Summary ---")
            for (idx in summaryLines) {
                if (!appendLineWithBudget("L${idx + 1}: ", lines[idx])) break
            }
        }

        if (tailLines.isNotEmpty() && sb.length < safeMax - 60) {
            sb.appendLine("--- Tail ---")
            for (idx in tailLines) {
                if (!appendLineWithBudget("L${idx + 1}: ", lines[idx])) break
            }
        }

        return sb.toString().trimEnd()
    }
}
