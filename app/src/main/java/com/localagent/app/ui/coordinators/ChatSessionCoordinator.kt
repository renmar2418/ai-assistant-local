package com.localagent.app.ui.coordinators

import com.localagent.app.core.llm.ComposerContextPin
import com.localagent.app.core.llm.ContextEngineer
import com.localagent.app.core.llm.ContextTokenBreakdown
import com.localagent.app.core.llm.HarnessPromptBuilder
import com.localagent.app.core.llm.LlmConfig
import com.localagent.app.core.llm.SelectableModelTarget
import com.localagent.app.core.model.ChatMessage
import com.localagent.app.core.model.ChatRole
import com.localagent.app.core.model.MediaAttachment
import com.localagent.app.core.model.PermissionPolicy
import com.localagent.app.ui.AppContainer
import com.localagent.app.ui.BookmarkedMessage
import com.localagent.app.ui.ComposerDraftState
import com.localagent.app.ui.QuotedMessageRef
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/**
 * Focused coordinator extracted from MainViewModel (Wave 2 v1.4.7):
 * Manages hoisted composer drafts, quote-reply, message bookmarks, Studio Personas,
 * token breakdown analytics, and stale tool-output pruning.
 */
class ChatSessionCoordinator(
    private val container: AppContainer
) {
    private val _draft = MutableStateFlow(ComposerDraftState())
    val draft: StateFlow<ComposerDraftState> = _draft.asStateFlow()

    fun updateDraftText(text: String) {
        _draft.update { it.copy(text = text) }
    }

    fun appendDraftText(addition: String) {
        val clean = addition.trim()
        if (clean.isEmpty()) return
        _draft.update { cur ->
            val next = if (cur.text.isBlank()) clean else "${cur.text.trimEnd()}\n$clean"
            cur.copy(text = next)
        }
    }

    fun setDraftSkills(skills: List<String>) {
        _draft.update { it.copy(skills = skills.distinct()) }
    }

    fun addDraftSkill(command: String) {
        _draft.update { cur ->
            if (command in cur.skills) cur else cur.copy(skills = cur.skills + command)
        }
    }

    fun removeDraftSkill(command: String) {
        _draft.update { cur -> cur.copy(skills = cur.skills.filterNot { it == command }) }
    }

    fun setDraftModels(models: List<SelectableModelTarget>) {
        _draft.update { it.copy(models = models.distinctBy { m -> m.targetId }) }
    }

    fun addDraftModel(target: SelectableModelTarget) {
        _draft.update { cur ->
            if (cur.models.any { it.targetId == target.targetId }) cur else cur.copy(models = cur.models + target)
        }
    }

    fun removeDraftModel(targetId: String) {
        _draft.update { cur -> cur.copy(models = cur.models.filterNot { it.targetId == targetId }) }
    }

    fun setDraftPins(pins: List<ComposerContextPin>) {
        _draft.update { it.copy(pins = pins.distinctBy { p -> p.id }) }
    }

    fun addDraftPin(pin: ComposerContextPin) {
        _draft.update { cur ->
            if (cur.pins.any { it.id == pin.id }) cur else cur.copy(pins = cur.pins + pin)
        }
    }

    fun removeDraftPin(pinId: String) {
        _draft.update { cur -> cur.copy(pins = cur.pins.filterNot { it.id == pinId }) }
    }

    fun addDraftAttachment(attachment: MediaAttachment) {
        _draft.update { cur ->
            if (cur.attachments.any { it.id == attachment.id }) cur
            else cur.copy(attachments = (cur.attachments + attachment).take(6))
        }
    }

    fun removeDraftAttachment(attachmentId: String) {
        _draft.update { cur -> cur.copy(attachments = cur.attachments.filterNot { it.id == attachmentId }) }
    }

    fun setQuotedMessage(msg: ChatMessage?) {
        _draft.update { cur ->
            if (msg == null) cur.copy(quoted = null)
            else cur.copy(
                quoted = QuotedMessageRef(
                    messageId = msg.id,
                    roleLabel = if (msg.role == ChatRole.USER) "You" else "Assistant",
                    preview = msg.content.replace("\n", " ").trim().take(140)
                )
            )
        }
    }

    fun clearDraft() {
        _draft.value = ComposerDraftState()
    }

    fun composePromptWithQuote(rawPrompt: String): String {
        val q = _draft.value.quoted
        val trimmed = rawPrompt.trim()
        if (q == null) return trimmed
        return if (trimmed.isBlank()) {
            "> ${q.roleLabel}: ${q.preview}"
        } else {
            "> Replying to ${q.roleLabel}: \"${q.preview}\"\n\n$trimmed"
        }
    }

    fun toggleBookmark(threadId: String, message: ChatMessage): List<BookmarkedMessage> =
        container.toggleBookmark(threadId, message)

    fun selectPersona(personaId: String) {
        container.saveActivePersonaId(personaId)
    }

    fun computeTokenBreakdown(
        messages: List<ChatMessage>,
        policy: PermissionPolicy,
        config: LlmConfig,
        ragDocCount: Int
    ): ContextTokenBreakdown {
        val enabledToolCount = container.toolRegistry.listDefinitions(policy).size
        val personaPrompt = container.personaEngine.findById(container.getActivePersonaId()).instructions
        return HarnessPromptBuilder.estimateTokenBreakdown(
            messages = messages,
            enabledToolCount = enabledToolCount,
            ragChunkCount = ragDocCount,
            config = config,
            personaPrompt = personaPrompt
        )
    }

    fun pruneStaleToolOutputsInThread(threadId: String): Pair<List<ChatMessage>, Int>? {
        val latest = container.checkpointStore.getLatestCheckpoint(threadId) ?: return null
        val beforeChars = latest.state.messages.filter { it.role == ChatRole.TOOL }.sumOf { it.content.length }
        val masked = ContextEngineer.maskStaleToolObservations(latest.state.messages)
        val afterChars = masked.filter { it.role == ChatRole.TOOL }.sumOf { it.content.length }
        val savedChars = (beforeChars - afterChars).coerceAtLeast(0)
        if (savedChars > 0) {
            container.graphEngine.saveExternalState(
                latest.state.copy(messages = masked, updatedAtMs = System.currentTimeMillis())
            )
        }
        return masked.filter { it.role != ChatRole.SYSTEM } to savedChars
    }
}
