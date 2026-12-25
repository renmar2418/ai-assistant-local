package com.localagent.app.ui.components

import com.localagent.app.core.model.ChatMessage
import com.localagent.app.core.model.ChatRole
import com.localagent.app.core.model.ExecutionPlan

/**
 * Miller's Law & Law of Proximity timeline grouper:
 * Collapses consecutive intermediate Thought + Tool steps inside a turn into ONE sleek
 * expandable Activity Group card so 10 stacked bars never push the actual reply off-screen,
 * while keeping inline diffs and plan updates surfaced cleanly.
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
        val totalDurationMs: Long,
        val lastPerfSummary: String,
        val anyError: Boolean,
        val diffs: List<Pair<String, String>>,
        val latestPlan: ExecutionPlan?
    ) : TimelineEntry()

    data class AssistantReply(val message: ChatMessage) : TimelineEntry() {
        override val key: String get() = "a_${message.id}"
    }
}

object TurnTimelineGrouper {

    fun group(messages: List<ChatMessage>): List<TimelineEntry> {
        val visible = messages.filter { it.role != ChatRole.SYSTEM }
        val result = mutableListOf<TimelineEntry>()
        val pendingActivity = mutableListOf<ChatMessage>()

        fun flushActivity() {
            if (pendingActivity.isEmpty()) return
            val steps = pendingActivity.toList()
            val toolSteps = steps.filter { it.role == ChatRole.TOOL }
            val totalMs = steps.sumOf { it.durationMs }
            val lastPerf = steps.lastOrNull { it.perfSummary.isNotBlank() }?.perfSummary.orEmpty()
            val anyErr = toolSteps.any { !it.toolSuccess }
            val diffs = toolSteps.mapNotNull { m ->
                m.diffPreview?.takeIf { it.isNotBlank() }?.let { (m.toolName ?: "diff") to it }
            }
            val latestPlan = toolSteps.lastOrNull { it.planSnapshot != null }?.planSnapshot
            result.add(
                TimelineEntry.ActivityGroup(
                    key = "act_${steps.first().id}_${steps.size}",
                    steps = steps,
                    toolCount = toolSteps.size,
                    totalDurationMs = totalMs,
                    lastPerfSummary = lastPerf,
                    anyError = anyErr,
                    diffs = diffs,
                    latestPlan = latestPlan
                )
            )
            pendingActivity.clear()
        }

        for (i in visible.indices) {
            val msg = visible[i]
            when (msg.role) {
                ChatRole.USER -> {
                    flushActivity()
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
                        flushActivity()
                        result.add(TimelineEntry.AssistantReply(msg))
                    }
                }
                ChatRole.SYSTEM -> Unit
            }
        }
        flushActivity()
        return result
    }
}
