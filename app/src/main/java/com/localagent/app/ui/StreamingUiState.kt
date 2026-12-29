package com.localagent.app.ui

import com.localagent.app.core.llm.ComposerContextPin
import com.localagent.app.core.llm.SelectableModelTarget
import com.localagent.app.core.model.MediaAttachment

/**
 * Isolated hot-path streaming state (Wave 2 v1.4.7):
 * Updated on every streamed token/thinking delta WITHOUT copying the 70+ field root MainUiState,
 * eliminating full-tree recomposition of LocalAgentApp, NavigationDrawer, and TopAppBar during streaming.
 */
data class StreamingUiState(
    val isRunning: Boolean = false,
    val activeNodeLabel: String = "IDLE",
    val streamingText: String = "",
    val streamingThinking: String = "",
    val draftingToolName: String? = null,
    val thoughtDurationMs: Long = 0L,
    val lastPerfSummary: String = "",
    val activeTurnModelLabel: String? = null,
    val activeFocus: String = ""
)

data class QuotedMessageRef(
    val messageId: String,
    val roleLabel: String,
    val preview: String
)

/**
 * Hoisted composer draft state (Wave 2 v1.4.7 + Wave 3 Multimodal Attachments):
 * Survives tab switches (`Crossfade`) between Chat, Models, and Lab without discarding unsent text or chips.
 */
data class ComposerDraftState(
    val text: String = "",
    val skills: List<String> = emptyList(),
    val models: List<SelectableModelTarget> = emptyList(),
    val pins: List<ComposerContextPin> = emptyList(),
    val attachments: List<MediaAttachment> = emptyList(),
    val quoted: QuotedMessageRef? = null
)
