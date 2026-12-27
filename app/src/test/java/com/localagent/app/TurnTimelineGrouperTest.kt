package com.localagent.app

import com.localagent.app.core.model.ChatMessage
import com.localagent.app.core.model.ChatRole
import com.localagent.app.core.model.ToolCallRequest
import com.localagent.app.ui.components.TimelineEntry
import com.localagent.app.ui.components.TurnTimelineGrouper
import org.junit.Assert.*
import org.junit.Test

class TurnTimelineGrouperTest {

    @Test
    fun groupsMultiStepActivityAndExtractsSourcesCalmlyOnRecovery() {
        val msgs = listOf(
            ChatMessage(id = "u1", role = ChatRole.USER, content = "Compare phone specs"),
            ChatMessage(
                id = "a1",
                role = ChatRole.ASSISTANT,
                content = "",
                toolCalls = listOf(ToolCallRequest("tc1", "web_search", """{"query":"specs"}"""))
            ),
            ChatMessage(
                id = "t1",
                role = ChatRole.TOOL,
                toolCallId = "tc1",
                toolName = "web_fetch",
                toolSuccess = false,
                content = "HTTP 418 blocked"
            ),
            ChatMessage(
                id = "t2",
                role = ChatRole.TOOL,
                toolCallId = "tc2",
                toolName = "web_fetch",
                toolSuccess = true,
                content = "Loaded https://docs.example.org/specs successfully"
            ),
            ChatMessage(
                id = "a2",
                role = ChatRole.ASSISTANT,
                content = "Here are the verified specs from [Example Docs](https://docs.example.org/specs)."
            )
        )

        val entries = TurnTimelineGrouper.group(msgs)
        assertEquals(3, entries.size)
        assertTrue(entries[0] is TimelineEntry.UserBubble)
        val activity = entries[1] as TimelineEntry.ActivityGroup
        assertEquals(2, activity.toolCount)
        assertEquals(1, activity.recoveredErrorCount)
        assertFalse(activity.unresolvedError)
        val reply = entries[2] as TimelineEntry.AssistantReply
        assertTrue(reply.sources.any { it.domain.contains("example.org") })
    }

    @Test
    fun hidesPendingToolCallOnlyAssistantUntilResultsArrive() {
        val msgs = listOf(
            ChatMessage(id = "u1", role = ChatRole.USER, content = "Check file"),
            ChatMessage(
                id = "a1",
                role = ChatRole.ASSISTANT,
                content = "",
                toolCalls = listOf(ToolCallRequest("tc1", "file_read", """{"path":"a.txt"}"""))
            )
        )
        val entries = TurnTimelineGrouper.group(msgs)
        assertEquals(1, entries.size)
        assertTrue(entries[0] is TimelineEntry.UserBubble)
    }
}
