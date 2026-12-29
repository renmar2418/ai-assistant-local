package com.localagent.app.ui.components

import com.localagent.app.core.model.ChatMessage
import com.localagent.app.core.model.ChatRole
import com.localagent.app.core.model.ExecutionPlan
import java.net.URI

data class SourceCitation(
    val domain: String,
    val url: String
)

/**
 * Miller's Law & Law of Proximity timeline grouper:
 * - Collapses consecutive intermediate Thought + Tool steps inside a turn into ONE sleek Activity card.
 * - Keeps the Activity card CALM & COLLAPSED when intermediate tool errors (e.g. HTTP 418) self-recover,
 *   marking `unresolvedError = true` ONLY when the turn actually ends in an unrecovered failure!
 * - Extracts unique web source citations per turn so research replies display clickable source pills.
 */
sealed class TimelineEntry {
    abstract val key: String

    data class UserBubble(val message: ChatMessage) : TimelineEntry() {
        override val key: String get() = "u_${message.id}"
    }

    data class ActivityGroup(
        override val key: String,
        val steps: List<ChatMessage>,
        val toolCount: Int,
        val subagentCount: Int = 0,
        val totalDurationMs: Long,
        val lastPerfSummary: String,
        val unresolvedError: Boolean,
        val recoveredErrorCount: Int,
        val diffs: List<Pair<String, String>>,
        val latestPlan: ExecutionPlan?
    ) : TimelineEntry()

    data class AssistantReply(
        val message: ChatMessage,
        val sources: List<SourceCitation> = emptyList()
    ) : TimelineEntry() {
        override val key: String get() = "a_${message.id}"
    }
}

object TurnTimelineGrouper {
    private val urlRegex = Regex("""https?://[^\s\)\]>,"']+""")

    fun group(messages: List<ChatMessage>): List<TimelineEntry> {
        val visible = messages.filter { it.role != ChatRole.SYSTEM }
        val result = mutableListOf<TimelineEntry>()
        val pendingActivity = mutableListOf<ChatMessage>()
        var lastTurnSources = emptyList<SourceCitation>()

        fun flushActivity(followedBySuccessfulReply: Boolean) {
            if (pendingActivity.isEmpty()) return
            val steps = pendingActivity.toList()
            pendingActivity.clear()
            if (steps.none { it.role == ChatRole.TOOL || it.thinking.isNotBlank() }) return
            val toolSteps = steps.filter { it.role == ChatRole.TOOL }
            val totalMs = steps.sumOf { it.durationMs }
            val lastPerf = steps.lastOrNull { it.perfSummary.isNotBlank() }?.perfSummary.orEmpty()
            val failedCount = toolSteps.count { !it.toolSuccess }
            val lastToolFailed = toolSteps.lastOrNull()?.let { !it.toolSuccess } ?: false
            val unresolved = !followedBySuccessfulReply && lastToolFailed
            val recoveredCount = if (unresolved) (failedCount - 1).coerceAtLeast(0) else failedCount

            val diffs = toolSteps.mapNotNull { m ->
                m.diffPreview?.takeIf { it.isNotBlank() }?.let { (m.toolName ?: "diff") to it }
            }
            val latestPlan = toolSteps.lastOrNull { it.planSnapshot != null }?.planSnapshot
            lastTurnSources = extractCitationsFromToolSteps(toolSteps)

            val subagentCount = toolSteps.count {
                it.toolName == "delegate_subagent" || it.toolName == "run_workflow" || it.toolName == "swarm_post"
            }

            result.add(
                TimelineEntry.ActivityGroup(
                    key = "act_${steps.first().id}_${steps.size}",
                    steps = steps,
                    toolCount = toolSteps.size,
                    subagentCount = subagentCount,
                    totalDurationMs = totalMs,
                    lastPerfSummary = lastPerf,
                    unresolvedError = unresolved,
                    recoveredErrorCount = recoveredCount,
                    diffs = diffs,
                    latestPlan = latestPlan
                )
            )
        }

        for (i in visible.indices) {
            val msg = visible[i]
            when (msg.role) {
                ChatRole.USER -> {
                    flushActivity(followedBySuccessfulReply = false)
                    lastTurnSources = emptyList()
                    result.add(TimelineEntry.UserBubble(msg))
                }
                ChatRole.TOOL -> {
                    pendingActivity.add(msg)
                }
                ChatRole.ASSISTANT -> {
                    val isIntermediateToolTurn = msg.toolCalls.isNotEmpty() && msg.content.isBlank()
                    val followedByTool = i + 1 < visible.size && visible[i + 1].role == ChatRole.TOOL
                    if (isIntermediateToolTurn || (followedByTool && msg.content.isBlank())) {
                        pendingActivity.add(msg)
                    } else {
                        val isErrorStop = msg.content.startsWith("Run stopped:")
                        flushActivity(followedBySuccessfulReply = !isErrorStop)
                        val replyCitations = (lastTurnSources + extractCitationsFromText(msg.content))
                            .distinctBy { it.url }
                            .take(6)
                        lastTurnSources = emptyList()
                        result.add(TimelineEntry.AssistantReply(msg, sources = if (isErrorStop) emptyList() else replyCitations))
                    }
                }
                ChatRole.SYSTEM -> Unit
            }
        }
        flushActivity(followedBySuccessfulReply = false)
        return result
    }

    private fun extractCitationsFromToolSteps(toolSteps: List<ChatMessage>): List<SourceCitation> {
        val webSteps = toolSteps.filter {
            val tn = it.toolName.orEmpty()
            it.toolSuccess && (tn.startsWith("web_") || tn == "deep_research" || tn.startsWith("browser_"))
        }
        if (webSteps.isEmpty()) return emptyList()
        return webSteps.flatMap { extractCitationsFromText(it.content) }.distinctBy { it.url }.take(6)
    }

    fun extractCitationsFromText(text: String): List<SourceCitation> {
        val out = mutableListOf<SourceCitation>()
        for (m in urlRegex.findAll(text)) {
            val raw = m.value.trimEnd('.', ';', ':', ',')
            val cleaned = if (raw.startsWith("https://r.jina.ai/http")) raw.removePrefix("https://r.jina.ai/") else raw
            val host = runCatching { URI(cleaned).host?.lowercase()?.removePrefix("www.") }.getOrNull().orEmpty()
            if (host.isBlank() || host.contains("duckduckgo.com") || host == "r.jina.ai") continue
            out.add(SourceCitation(domain = host, url = cleaned))
        }
        return out.distinctBy { it.url }
    }
}
