package com.localagent.app.ui.screens

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.speech.RecognizerIntent
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import android.content.res.Configuration
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.localagent.app.core.i18n.LocalAppLanguage
import com.localagent.app.core.llm.ComposerContextPin
import com.localagent.app.core.llm.SelectableModelTarget
import com.localagent.app.core.model.*
import com.localagent.app.core.skills.HarnessSkill
import com.localagent.app.ui.AppTab
import com.localagent.app.ui.MainUiState
import com.localagent.app.ui.MainViewModel
import com.localagent.app.ui.components.*
import com.localagent.app.ui.designsystem.StudioAdaptiveLayout
import com.localagent.app.ui.designsystem.StudioBorders
import com.localagent.app.ui.designsystem.StudioPulsingDot
import com.localagent.app.ui.designsystem.StudioRadii
import com.localagent.app.ui.screens.chat.*
import com.localagent.app.ui.theme.LocalAgentColors
import com.localagent.app.ui.theme.LocalStudioAdaptiveLayout
import kotlinx.coroutines.launch
import java.util.Locale

/**
 * Editorial Minimalist Studio Chat Coordinator (v1.4.5):
 * Refactored from a 2,053-line monolith into modular Studio components with
 * Voice Dictation, Read-Aloud TTS, Floating Scroll-to-Bottom Pill, and Full-Screen Code/Diff Reader.
 */
const val SPLIT_DIVIDER_WIDTH_DP = 8
const val MIN_CHAT_PANE_WIDTH_DP = 280
const val MIN_INSPECTOR_PANE_WIDTH_DP = 260

/**
 * Pure layout policy for side-by-side two-pane inspector view (P1-05 + v1.4.16 min-width floor).
 * Only enabled when an overlay tool is active AND either the device is in landscape with at least
 * 560dp width or has at least 840dp width (tablets/desktop). Portrait 600dp and compact landscape
 * multi-window (<560dp) fall back to the modal overlay sheet so neither pane crushes.
 */
fun shouldShowTwoPaneInspector(
    widthDp: Int,
    isLandscape: Boolean,
    hasActiveOverlay: Boolean
): Boolean = hasActiveOverlay && ((isLandscape && widthDp >= 560) || widthDp >= 840)

/**
 * Clamps the Chat/Inspector split weight so the Chat pane stays >= [MIN_CHAT_PANE_WIDTH_DP]
 * and the Inspector pane stays >= [MIN_INSPECTOR_PANE_WIDTH_DP] while honoring 0.35..0.72 bounds.
 */
fun clampSplitWeight(
    requestedWeight: Float,
    totalWidthDp: Int
): Float {
    val availableDp = (totalWidthDp - SPLIT_DIVIDER_WIDTH_DP).coerceAtLeast(1).toFloat()
    val minWeight = maxOf(0.35f, MIN_CHAT_PANE_WIDTH_DP / availableDp)
    val maxWeight = minOf(0.72f, (availableDp - MIN_INSPECTOR_PANE_WIDTH_DP) / availableDp)
    if (minWeight >= maxWeight) {
        return MIN_CHAT_PANE_WIDTH_DP.toFloat() / (MIN_CHAT_PANE_WIDTH_DP + MIN_INSPECTOR_PANE_WIDTH_DP)
    }
    return requestedWeight.coerceIn(minWeight, maxWeight)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ChatScreen(
    state: MainUiState,
    vm: MainViewModel,
    onNavigateTab: (AppTab) -> Unit = {},
    onOpenPermissionsSettings: () -> Unit = {},
    openFileSnapshotsToken: Int = 0,
    dismissOverlayToken: Int = 0,
    onOverlayOpenChanged: (Boolean) -> Unit = {}
) {
    val cs = MaterialTheme.colorScheme
    val ext = LocalAgentColors
    val ctx = LocalContext.current
    val haptics = LocalHapticFeedback.current
    val scope = rememberCoroutineScope()

    // Isolated hot-path streaming state & hoisted composer draft (survives tab switches!)
    val streaming by vm.streamingState.collectAsState()
    val draft by vm.composerDraft.collectAsState()
    val inputText = draft.text
    val composerSkills = remember(draft.skills, state.availableSkills) {
        draft.skills.mapNotNull { cmd -> state.availableSkills.firstOrNull { it.command == cmd } }
    }
    val composerModels = draft.models
    val composerPins = draft.pins

    val copyFormattedToClipboard: (String) -> Unit = { markdown ->
        ClipboardFormatter.copyFormattedMarkdown(ctx, "AI Assistant Local", markdown)
    }
    val copyCodeToClipboard: (String) -> Unit = { rawCode ->
        ClipboardFormatter.copyRawCode(ctx, "Code Snippet", rawCode)
    }

    var planExpanded by remember { mutableStateOf(false) }

    var showPlusSheet by remember { mutableStateOf(false) }
    var showModeSheet by remember { mutableStateOf(false) }
    var showModelSheet by remember { mutableStateOf(false) }
    var showLiveVoiceSheet by remember { mutableStateOf(false) }
    var showLocalhostPreviewSheet by remember { mutableStateOf(false) }
    var showSlashPaletteManual by remember { mutableStateOf(false) }
    var showMentionPaletteManual by remember { mutableStateOf(false) }
    var activeOverlayTool by remember { mutableStateOf<InChatOverlayTool?>(null) }
    var isInspectorExpanded by remember { mutableStateOf(false) }
    var activeCodeArtifact by remember { mutableStateOf<CodeArtifactPreview?>(null) }

    val isOverlayOpen = activeOverlayTool != null || activeCodeArtifact != null
    var lastHandledDismissToken by remember { mutableIntStateOf(dismissOverlayToken) }
    LaunchedEffect(isOverlayOpen) {
        onOverlayOpenChanged(isOverlayOpen)
    }
    LaunchedEffect(dismissOverlayToken) {
        if (dismissOverlayToken > lastHandledDismissToken) {
            lastHandledDismissToken = dismissOverlayToken
            when {
                activeCodeArtifact != null -> activeCodeArtifact = null
                activeOverlayTool != null -> {
                    isInspectorExpanded = false
                    activeOverlayTool = null
                }
            }
        }
    }
    DisposableEffect(Unit) {
        onDispose { onOverlayOpenChanged(false) }
    }

    var expandedUserMsgId by remember { mutableStateOf<String?>(null) }
    var rewindDialogMsgId by remember { mutableStateOf<String?>(null) }
    var rewindDialogFiles by remember { mutableStateOf<List<String>>(emptyList()) }
    var rewindDialogEditPrefill by remember { mutableStateOf(false) }
    var showFileSnapshotsSheet by remember { mutableStateOf(false) }

    LaunchedEffect(openFileSnapshotsToken) {
        if (openFileSnapshotsToken > 0) {
            vm.refreshThreadSnapshots()
            showFileSnapshotsSheet = true
        }
    }

    // Read-Aloud TextToSpeech engine with thread-safe init + UtteranceProgressListener reset!
    var speakingMessageId by remember { mutableStateOf<String?>(null) }
    var ttsReady by remember { mutableStateOf(false) }
    val mainHandler = remember { Handler(Looper.getMainLooper()) }
    val ttsHolder = remember { arrayOfNulls<TextToSpeech>(1) }
    val tts = remember(ctx) {
        runCatching {
            val engine = TextToSpeech(ctx) { status ->
                if (status == TextToSpeech.SUCCESS) {
                    mainHandler.post {
                        runCatching { ttsHolder[0]?.language = Locale.getDefault() }
                        ttsReady = true
                    }
                }
            }
            engine.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                override fun onStart(utteranceId: String?) = Unit
                override fun onDone(utteranceId: String?) {
                    mainHandler.post { if (speakingMessageId == utteranceId) speakingMessageId = null }
                }
                @Deprecated("Deprecated in Java")
                override fun onError(utteranceId: String?) {
                    mainHandler.post { if (speakingMessageId == utteranceId) speakingMessageId = null }
                }
                override fun onError(utteranceId: String?, errorCode: Int) {
                    mainHandler.post { if (speakingMessageId == utteranceId) speakingMessageId = null }
                }
            })
            ttsHolder[0] = engine
            engine
        }.getOrNull()
    }
    DisposableEffect(tts) {
        onDispose {
            runCatching {
                tts?.stop()
                tts?.shutdown()
            }
            ttsHolder[0] = null
        }
    }
    val toggleSpeakMessage: (String, String) -> Unit = { msgId, markdown ->
        if (speakingMessageId == msgId) {
            runCatching { tts?.stop() }
            speakingMessageId = null
        } else if (tts == null || !ttsReady) {
            Toast.makeText(ctx, "Text-to-Speech is not ready on this device.", Toast.LENGTH_SHORT).show()
        } else {
            val clean = stripMarkdownForSpeech(markdown)
            if (clean.isNotBlank()) {
                runCatching {
                    tts.stop()
                    tts.speak(clean, TextToSpeech.QUEUE_FLUSH, null, msgId)
                    speakingMessageId = msgId
                }.onFailure {
                    speakingMessageId = null
                    Toast.makeText(ctx, "Read-Aloud failed: ${it.message}", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    // Native Android Voice Dictation launcher with clean fallback feedback
    val voiceLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { res ->
        if (res.resultCode == Activity.RESULT_OK) {
            val spoken = res.data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)?.firstOrNull()?.trim()
            if (!spoken.isNullOrBlank()) {
                val next = if (inputText.isBlank()) spoken else "${inputText.trimEnd()} $spoken"
                vm.updateDraftText(next)
            }
        }
    }
    val launchVoiceDictation: () -> Unit = {
        runCatching {
            val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                putExtra(RecognizerIntent.EXTRA_PROMPT, "Speak to AI Assistant Local")
            }
            voiceLauncher.launch(intent)
        }.onFailure {
            Toast.makeText(ctx, "Voice dictation is unavailable on this device.", Toast.LENGTH_SHORT).show()
        }
    }

    val openOverlay: (InChatOverlayTool, String?) -> Unit = { tool, url ->
        if (tool == InChatOverlayTool.BROWSER && !url.isNullOrBlank()) {
            vm.openBrowserUrl(url)
        }
        activeOverlayTool = tool
    }

    // Handle Android App Shortcuts (Voice Ask, Quick Terminal)
    LaunchedEffect(state.pendingShortcutAction) {
        when (state.pendingShortcutAction) {
            MainViewModel.SHORTCUT_VOICE_ASK -> {
                vm.consumeShortcutAction()
                launchVoiceDictation()
            }
            MainViewModel.SHORTCUT_QUICK_TERMINAL -> {
                vm.consumeShortcutAction()
                openOverlay(InChatOverlayTool.TERMINAL, null)
            }
        }
    }

    val requestRewind: (String, Boolean) -> Unit = { msgId, prefillEdit ->
        val files = vm.getRollbackFilesForMessage(msgId)
        if (files.isNotEmpty()) {
            rewindDialogMsgId = msgId
            rewindDialogFiles = files
            rewindDialogEditPrefill = prefillEdit
        } else {
            vm.rewindToMessage(msgId, restoreFiles = false) { removed ->
                if (prefillEdit) vm.updateDraftText(removed)
            }
        }
    }

    val selectFolderLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) {
            vm.addSafFolder(uri)
            Toast.makeText(ctx, "Folder authorized for this workspace", Toast.LENGTH_SHORT).show()
        }
    }

    val attachFileLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            vm.attachDocumentUri(uri) { relPath ->
                val cur = vm.composerDraft.value.text
                vm.updateDraftText(if (cur.isBlank()) "Inspect $relPath " else "$cur @$relPath ")
            }
        }
    }

    val attachPhotoLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            vm.attachImageUri(uri)
        }
    }

    var pendingCameraUri by remember { mutableStateOf<android.net.Uri?>(null) }
    val takePhotoLauncher = rememberLauncherForActivityResult(ActivityResultContracts.TakePicture()) { success ->
        val captured = pendingCameraUri
        pendingCameraUri = null
        if (success && captured != null) {
            vm.onCameraPhotoCaptured(captured)
        }
    }

    val timeline = remember(state.messages) { TurnTimelineGrouper.group(state.messages) }
    val bookmarkedSet = remember(state.bookmarks, state.threadId) {
        state.bookmarks.filter { it.threadId == state.threadId }.map { it.messageId }.toSet()
    }
    val listState = rememberLazyListState()

    val isScrolledUp by remember {
        derivedStateOf {
            val total = listState.layoutInfo.totalItemsCount
            val lastVisible = listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0
            total > 2 && lastVisible < total - 2
        }
    }

    val trailingSlashMatch = remember(inputText) { Regex("(?:^|\\s)/([a-zA-Z0-9_-]*)$").find(inputText) }
    val trailingMentionMatch = remember(inputText) { Regex("(?:^|\\s)@([^\\s]*)$").find(inputText) }
    val slashFilterQuery = remember(trailingSlashMatch, showSlashPaletteManual, showMentionPaletteManual) {
        when {
            showMentionPaletteManual -> null
            trailingSlashMatch != null -> trailingSlashMatch.groupValues[1]
            showSlashPaletteManual -> ""
            else -> null
        }
    }
    val mentionFilterQuery = remember(trailingMentionMatch, showMentionPaletteManual, slashFilterQuery) {
        when {
            slashFilterQuery != null -> null
            trailingMentionMatch != null -> trailingMentionMatch.groupValues[1]
            showMentionPaletteManual -> ""
            else -> null
        }
    }
    val matchingSkills = remember(slashFilterQuery, state.availableSkills) {
        if (slashFilterQuery == null) emptyList()
        else {
            val q = slashFilterQuery.lowercase()
            if (q.isEmpty()) state.availableSkills
            else state.availableSkills.filter {
                it.command.contains(q) || it.title.lowercase().contains(q) || it.description.lowercase().contains(q)
            }
        }
    }

    val stripTrailingSlashToken: () -> Unit = {
        trailingSlashMatch?.let { m ->
            val stripped = inputText.removeRange(m.range).trimEnd()
            vm.updateDraftText(if (stripped.isNotEmpty()) "$stripped " else "")
        }
    }
    val stripTrailingMentionToken: () -> Unit = {
        trailingMentionMatch?.let { m ->
            val stripped = inputText.removeRange(m.range).trimEnd()
            vm.updateDraftText(if (stripped.isNotEmpty()) "$stripped " else "")
        }
    }

    // Track bottom of tall streaming replies (fixes jumping back to top of long bubbles!)
    LaunchedEffect(
        timeline.size,
        streaming.streamingText.length,
        streaming.streamingThinking.length,
        streaming.draftingToolName,
        state.pendingApproval,
        state.pendingQuestion
    ) {
        val total = timeline.size + (if (streaming.isRunning) 1 else 0) + (if (state.pendingApproval != null) 1 else 0)
        if (total > 0 && !isScrolledUp) {
            listState.scrollToItem(index = (total - 1).coerceAtLeast(0), scrollOffset = 100_000)
        }
    }

    val activeModelShort = remember(state.llmConfig, state.loadedGgufPath) {
        when (state.llmConfig.providerType) {
            ModelProviderType.LOCAL_GGUF -> state.llmConfig.modelName.take(18).ifBlank { "GGUF" }
            ModelProviderType.OPENAI_COMPATIBLE -> {
                val raw = state.llmConfig.modelName.trim()
                val tail = raw.substringAfterLast('/')
                val friendly = if (tail.equals("free", ignoreCase = true) || tail.equals("auto", ignoreCase = true)) raw else tail
                friendly.take(19).ifBlank { "Cloud API" }
            }
            ModelProviderType.MOCK -> "Mock"
        }
    }

    val modeAccent = when (state.policy.mode) {
        PermissionMode.SANDBOXED -> ext.success
        PermissionMode.BALANCED -> ext.warning
        PermissionMode.UNRESTRICTED -> ext.danger
    }

    val configuration = LocalConfiguration.current
    val density = LocalDensity.current
    val isLandscape = configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
    var splitWeight by remember { mutableFloatStateOf(0.54f) }
    val bgModifier = if (ext.wallpaperStart != null && ext.wallpaperEnd != null) {
        Modifier.background(androidx.compose.ui.graphics.Brush.verticalGradient(listOf(ext.wallpaperStart, ext.wallpaperEnd)))
    } else {
        Modifier.background(cs.background)
    }

    BoxWithConstraints(
        modifier = Modifier
            .fillMaxSize()
            .then(bgModifier)
            .imePadding()
    ) {
        val containerWidthDp = maxWidth.value.toInt().coerceAtLeast(1)
        val showTwoPaneInspector = shouldShowTwoPaneInspector(
            widthDp = containerWidthDp,
            isLandscape = isLandscape,
            hasActiveOverlay = activeOverlayTool != null
        )
        LaunchedEffect(activeOverlayTool, showTwoPaneInspector) {
            if (activeOverlayTool == null || !showTwoPaneInspector) {
                isInspectorExpanded = false
            }
        }
        val effectiveSplitWeight = remember(splitWeight, containerWidthDp) {
            clampSplitWeight(splitWeight, containerWidthDp)
        }
        val availableWidthPx = with(density) {
            (maxWidth - SPLIT_DIVIDER_WIDTH_DP.dp).toPx().coerceAtLeast(1f)
        }

        Row(modifier = Modifier.fillMaxSize()) {
            if (!showTwoPaneInspector || !isInspectorExpanded) {
                BoxWithConstraints(
                    modifier = Modifier
                        .weight(if (showTwoPaneInspector) effectiveSplitWeight else 1f)
                        .fillMaxHeight()
                ) {
                    val paneWidthDp = maxWidth.value.toInt().coerceAtLeast(1)
                    val paneAdaptive = remember(paneWidthDp) {
                        StudioAdaptiveLayout.fromScreenWidthDp(paneWidthDp)
                    }
                    CompositionLocalProvider(LocalStudioAdaptiveLayout provides paneAdaptive) {
                        Column(modifier = Modifier.fillMaxSize()) {
        // Resumable checkpoint banner
        val waitingCp = state.resumableThreads.firstOrNull { it.threadId != state.threadId }
        if (waitingCp != null) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(ext.warning.copy(alpha = 0.12f))
                    .padding(horizontal = 16.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(Icons.Default.Restore, contentDescription = null, tint = ext.warning, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(8.dp))
                Text(
                    "Interrupted run saved (${waitingCp.status.name})",
                    color = ext.warning,
                    fontSize = 12.sp,
                    modifier = Modifier.weight(1f)
                )
                TextButton(onClick = { vm.resumeThread(waitingCp) }) {
                    Text("Resume", color = ext.warning, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                }
            }
        }

        // Main Chat Canvas + Floating Scroll-to-Bottom Pill
        Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
            LazyColumn(
                state = listState,
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(horizontal = paneAdaptive.horizontalPadding, vertical = 14.dp),
                verticalArrangement = Arrangement.spacedBy(18.dp)
            ) {
                if (timeline.isEmpty() && !streaming.isRunning) {
                    item {
                        ChatEmptyState(
                            activeModelLabel = activeModelShort,
                            modeLabel = state.policy.mode.label,
                            availableSkills = state.availableSkills,
                            selectableModels = state.selectableModels,
                            availablePersonas = state.availablePersonas,
                            activePersonaId = state.activePersonaId,
                            onSelectPersona = { vm.selectPersona(it) },
                            onPromptPick = { vm.updateDraftText(it) },
                            onInsertSkill = { sk ->
                                if (sk.command == "compact") vm.compactCurrentThread()
                                else vm.setDraftSkills((draft.skills + sk.command).distinct())
                            },
                            onInsertModel = { m ->
                                vm.setDraftModels((draft.models + m).distinctBy { it.targetId })
                            },
                            onInsertPin = { pin ->
                                vm.setDraftPins((draft.pins + pin).distinctBy { it.id })
                            },
                            onOpenToolOverlay = { openOverlay(it, null) }
                        )
                    }
                }

                itemsIndexed(state.guardrailWarnings, key = { idx, w -> "warn-$idx-${w.hashCode()}" }) { _, warning ->
                    Surface(
                        color = ext.danger.copy(alpha = 0.09f),
                        shape = RoundedCornerShape(StudioRadii.md),
                        modifier = Modifier
                            .fillMaxWidth()
                            .border(StudioBorders.hairline, ext.danger.copy(alpha = 0.35f), RoundedCornerShape(StudioRadii.md))
                    ) {
                        Row(modifier = Modifier.padding(10.dp), verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Default.Security, contentDescription = null, tint = ext.danger, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(8.dp))
                            Text(warning, color = ext.danger, fontSize = 12.sp)
                        }
                    }
                }

                if (state.multiAgentStatus.isNotEmpty()) {
                    item {
                        Surface(
                            color = cs.surface,
                            shape = RoundedCornerShape(StudioRadii.card),
                            modifier = Modifier
                                .fillMaxWidth()
                                .border(StudioBorders.hairline, cs.tertiary.copy(alpha = 0.4f), RoundedCornerShape(StudioRadii.card))
                        ) {
                            Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    if (state.isRunning) StudioPulsingDot(color = cs.tertiary, size = 6.dp)
                                    Text("Multi-Agent Team", fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = cs.tertiary)
                                }
                                state.multiAgentStatus.forEach { (role, msg) ->
                                    Text("• ${role.label}: $msg", fontSize = 11.5.sp, color = cs.onSurfaceVariant)
                                }
                            }
                        }
                    }
                }

                state.currentPlan?.let { plan ->
                    item {
                        PlanChecklistCard(
                            plan = plan,
                            expanded = planExpanded || plan.awaitingApproval,
                            isRunning = streaming.isRunning,
                            onToggle = { planExpanded = !planExpanded },
                            onProceed = { vm.proceedWithCurrentPlan() },
                            onAdjust = { vm.updateDraftText("Adjust the plan: ") }
                        )
                    }
                }

                items(timeline, key = { it.key }) { entry ->
                    when (entry) {
                        is TimelineEntry.UserBubble -> {
                            val msg = entry.message
                            val actionsOpen = expandedUserMsgId == msg.id
                            val isSaved = msg.id in bookmarkedSet
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .pointerInput(msg.id) {
                                        var totalDrag = 0f
                                        detectHorizontalDragGestures(
                                            onDragEnd = {
                                                if (totalDrag < -90f) {
                                                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                                    vm.quoteMessage(msg)
                                                }
                                                totalDrag = 0f
                                            },
                                            onDragCancel = { totalDrag = 0f },
                                            onHorizontalDrag = { _, dragAmount -> totalDrag += dragAmount }
                                        )
                                    },
                                horizontalAlignment = Alignment.End
                            ) {
                                if (msg.attachedChips.isNotEmpty() || msg.attachments.isNotEmpty()) {
                                    Row(
                                        modifier = Modifier
                                            .padding(bottom = 4.dp)
                                            .horizontalScroll(rememberScrollState()),
                                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                                    ) {
                                        msg.attachedChips.forEach { chip ->
                                            Surface(
                                                color = cs.primaryContainer.copy(alpha = 0.5f),
                                                shape = RoundedCornerShape(StudioRadii.sm)
                                            ) {
                                                Text(
                                                    chip,
                                                    fontSize = 10.sp,
                                                    fontWeight = FontWeight.SemiBold,
                                                    color = cs.onPrimaryContainer,
                                                    modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp)
                                                )
                                            }
                                        }
                                        msg.attachments.forEach { att ->
                                            Surface(
                                                color = cs.secondaryContainer.copy(alpha = 0.65f),
                                                shape = RoundedCornerShape(StudioRadii.sm)
                                            ) {
                                                Row(
                                                    modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp),
                                                    verticalAlignment = Alignment.CenterVertically,
                                                    horizontalArrangement = Arrangement.spacedBy(3.dp)
                                                ) {
                                                    Icon(Icons.Default.Image, contentDescription = null, tint = cs.onSecondaryContainer, modifier = Modifier.size(11.dp))
                                                    Text(
                                                        att.displayName.take(18).ifBlank { "Image" },
                                                        fontSize = 10.sp,
                                                        fontWeight = FontWeight.SemiBold,
                                                        color = cs.onSecondaryContainer
                                                    )
                                                }
                                            }
                                        }
                                    }
                                }
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                                ) {
                                    if (!streaming.isRunning) {
                                        IconButton(
                                            onClick = { expandedUserMsgId = if (actionsOpen) null else msg.id },
                                            modifier = Modifier.size(36.dp)
                                        ) {
                                            Icon(
                                                Icons.Default.MoreHoriz,
                                                contentDescription = "Message options",
                                                tint = cs.onSurfaceVariant.copy(alpha = 0.7f),
                                                modifier = Modifier.size(18.dp)
                                            )
                                        }
                                    }
                                    Surface(
                                        color = ext.userBubbleBg,
                                        shape = RoundedCornerShape(StudioRadii.bubble, StudioRadii.bubble, 6.dp, StudioRadii.bubble),
                                        modifier = Modifier
                                            .widthIn(max = 300.dp)
                                            .border(StudioBorders.hairline, ext.hairline, RoundedCornerShape(StudioRadii.bubble, StudioRadii.bubble, 6.dp, StudioRadii.bubble))
                                    ) {
                                        SelectionContainer {
                                            Text(
                                                msg.content,
                                                color = cs.onSurface,
                                                fontSize = 14.5.sp,
                                                lineHeight = 21.5.sp,
                                                modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp)
                                            )
                                        }
                                    }
                                }
                                AnimatedVisibility(visible = actionsOpen && !streaming.isRunning) {
                                    Row(
                                        modifier = Modifier.padding(top = 5.dp),
                                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Text(
                                            "Copy",
                                            fontSize = 11.5.sp,
                                            color = cs.onSurfaceVariant,
                                            modifier = Modifier.clickable {
                                                copyFormattedToClipboard(msg.content)
                                                expandedUserMsgId = null
                                            }
                                        )
                                        Text(
                                            "Quote",
                                            fontSize = 11.5.sp,
                                            color = cs.onSurfaceVariant,
                                            modifier = Modifier.clickable {
                                                vm.quoteMessage(msg)
                                                expandedUserMsgId = null
                                            }
                                        )
                                        Text(
                                            if (isSaved) "Saved" else "Star",
                                            fontSize = 11.5.sp,
                                            color = if (isSaved) ext.warning else cs.onSurfaceVariant,
                                            modifier = Modifier.clickable {
                                                vm.toggleMessageBookmark(msg)
                                                expandedUserMsgId = null
                                            }
                                        )
                                        Text(
                                            "Edit & Re-run",
                                            fontSize = 11.5.sp,
                                            color = cs.primary,
                                            fontWeight = FontWeight.Medium,
                                            modifier = Modifier.clickable {
                                                expandedUserMsgId = null
                                                requestRewind(msg.id, true)
                                            }
                                        )
                                        Text(
                                            "Rewind",
                                            fontSize = 11.5.sp,
                                            color = ext.warning,
                                            fontWeight = FontWeight.Medium,
                                            modifier = Modifier.clickable {
                                                expandedUserMsgId = null
                                                requestRewind(msg.id, false)
                                            }
                                        )
                                    }
                                }
                            }
                        }

                        is TimelineEntry.ActivityGroup -> {
                            TurnActivityGroupCard(
                                group = entry,
                                onCopy = copyCodeToClipboard,
                                onExpandCode = { activeCodeArtifact = it },
                                onOpenOverlay = openOverlay
                            )
                        }

                        is TimelineEntry.AssistantReply -> {
                            val msg = entry.message
                            if (msg.modelVariants.size >= 2) {
                                MultiModelComparisonCard(
                                    message = msg,
                                    onSelectVariant = { idx -> vm.selectComparisonVariant(msg.id, idx) },
                                    onCopy = copyFormattedToClipboard,
                                    onCopyCode = copyCodeToClipboard,
                                    onOpenUrl = { url -> openOverlay(InChatOverlayTool.BROWSER, url) },
                                    onExpandCode = { activeCodeArtifact = it },
                                    isSpeaking = speakingMessageId == msg.id,
                                    onToggleSpeak = if (tts != null) {
                                        { body -> toggleSpeakMessage(msg.id, body) }
                                    } else null
                                )
                            } else {
                                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                    if (msg.thinking.isNotBlank() || msg.perfSummary.isNotBlank() || msg.durationMs > 0L) {
                                        ThoughtAccordionCard(
                                            thinking = msg.thinking,
                                            durationMs = msg.durationMs,
                                            perfSummary = msg.perfSummary,
                                            live = false
                                        )
                                    }
                                    if (msg.content.isNotBlank()) {
                                        EditorialAssistantMessage(
                                            content = msg.content,
                                            label = msg.specialistRole?.label ?: msg.modelLabel.ifBlank { activeModelShort },
                                            isStreaming = false,
                                            isSpeaking = speakingMessageId == msg.id,
                                            isBookmarked = msg.id in bookmarkedSet,
                                            clickToLoadExternalImages = state.studioPrefs.externalMarkdownImagesClickToLoad,
                                            sources = entry.sources,
                                            onCopy = copyFormattedToClipboard,
                                            onCopyCode = copyCodeToClipboard,
                                            onOpenUrl = { url -> openOverlay(InChatOverlayTool.BROWSER, url) },
                                            onExpandCode = { activeCodeArtifact = it },
                                            onToggleSpeak = if (tts != null) {
                                                { toggleSpeakMessage(msg.id, msg.content) }
                                            } else null,
                                            onToggleBookmark = { vm.toggleMessageBookmark(msg) },
                                            onQuote = { vm.quoteMessage(msg) },
                                            onRetry = if (!streaming.isRunning) {
                                                { vm.retryFromMessage(msg.id) }
                                            } else null,
                                            onRewind = if (!streaming.isRunning) {
                                                { requestRewind(msg.id, false) }
                                            } else null,
                                            onFork = if (!streaming.isRunning) {
                                                { vm.forkConversation(upToMessageId = msg.id) }
                                            } else null,
                                            onToggleAutomation = { id, en -> vm.toggleAutomationById(id, en) },
                                            onRunAutomationNow = { id -> vm.runAutomationNowById(id) }
                                        )
                                    }
                                }
                            }
                        }
                    }
                }

                // Live Streaming Turn powered by isolated StreamingUiState (zero root recomposition!)
                if (streaming.isRunning) {
                    item {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            if (streaming.activeFocus.isNotBlank()) {
                                LiveFocusStatusPill(focus = streaming.activeFocus)
                            }
                            if (streaming.streamingThinking.isNotBlank()) {
                                ThoughtAccordionCard(
                                    thinking = streaming.streamingThinking,
                                    durationMs = 0L,
                                    perfSummary = state.activeSkillBadge.orEmpty(),
                                    live = true
                                )
                            }
                            streaming.draftingToolName?.let { toolName ->
                                val liveOverlay = overlayForToolName(toolName)
                                Surface(
                                    color = cs.surface,
                                    shape = RoundedCornerShape(StudioRadii.md),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .border(StudioBorders.hairline, cs.primary.copy(alpha = 0.45f), RoundedCornerShape(StudioRadii.md))
                                        .clickable(enabled = liveOverlay != null) { liveOverlay?.let { openOverlay(it, null) } }
                                ) {
                                    Row(
                                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 9.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                                    ) {
                                        StudioPulsingDot(color = cs.primary, size = 7.dp)
                                        Text(
                                            "Running `$toolName`…",
                                            fontFamily = FontFamily.Monospace,
                                            fontSize = 12.sp,
                                            color = cs.onSurface,
                                            fontWeight = FontWeight.Medium,
                                            modifier = Modifier.weight(1f)
                                        )
                                        if (liveOverlay != null) {
                                            Text(
                                                "Open ${liveOverlay.label.substringBefore(' ')}",
                                                fontSize = 11.sp,
                                                fontWeight = FontWeight.SemiBold,
                                                color = cs.primary
                                            )
                                        }
                                    }
                                }
                            }
                            if (streaming.streamingText.isNotEmpty() || (streaming.streamingThinking.isBlank() && streaming.draftingToolName == null)) {
                                EditorialAssistantMessage(
                                    content = if (streaming.streamingText.isEmpty()) "Thinking..." else streaming.streamingText + "▍",
                                    label = streaming.activeTurnModelLabel ?: state.activeTurnModelLabel ?: activeModelShort,
                                    isStreaming = true,
                                    onCopy = {},
                                    onOpenUrl = { url -> openOverlay(InChatOverlayTool.BROWSER, url) }
                                )
                            }
                        }
                    }
                }

                state.pendingQuestion?.let { q ->
                    item {
                        PendingQuestionCard(question = q, onPickOption = { chosen -> vm.sendMessage(chosen) })
                    }
                }

                state.pendingApproval?.let { approval ->
                    item {
                        SmartApprovalCard(
                            approval = approval,
                            onCopy = copyCodeToClipboard,
                            onExpandCode = { activeCodeArtifact = it },
                            onApprove = { editedArgs, allowForSession ->
                                vm.submitApproval(
                                    ApprovalDecision(
                                        approvalId = approval.approvalId,
                                        approved = true,
                                        editedArgumentsJson = editedArgs,
                                        actorId = state.policy.ownerActorId,
                                        allowForSession = allowForSession
                                    )
                                )
                            },
                            onReject = { reason ->
                                vm.submitApproval(
                                    ApprovalDecision(
                                        approvalId = approval.approvalId,
                                        approved = false,
                                        rejectionReason = reason.ifBlank { "User declined in chatbox" },
                                        actorId = state.policy.ownerActorId
                                    )
                                )
                            }
                        )
                    }
                }
            }

            // Floating Scroll-to-Bottom Pill (v1.4.5 Tactile Polish Pack)
            androidx.compose.animation.AnimatedVisibility(
                visible = isScrolledUp,
                enter = fadeIn(),
                exit = fadeOut(),
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(bottom = 10.dp)
            ) {
                Surface(
                    color = cs.surface,
                    shape = CircleShape,
                    shadowElevation = 4.dp,
                    modifier = Modifier
                        .size(36.dp)
                        .border(StudioBorders.hairline, ext.hairline, CircleShape)
                        .clickable {
                            scope.launch {
                                val lastIdx = (listState.layoutInfo.totalItemsCount - 1).coerceAtLeast(0)
                                listState.animateScrollToItem(lastIdx)
                            }
                        }
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(Icons.Default.KeyboardArrowDown, contentDescription = "Scroll to bottom", tint = cs.onSurface, modifier = Modifier.size(20.dp))
                    }
                }
            }
        }

        AnimatedVisibility(visible = matchingSkills.isNotEmpty()) {
            SlashCommandPalette(
                skills = matchingSkills,
                onPickSkill = { skill ->
                    showSlashPaletteManual = false
                    stripTrailingSlashToken()
                    when (skill.command) {
                        "compact" -> vm.compactCurrentThread()
                        "clear" -> vm.sendMessage("/clear")
                        "doctor" -> vm.sendMessage("/doctor")
                        "cost", "usage" -> vm.sendMessage("/cost")
                        "init" -> vm.sendMessage("/init")
                        else -> vm.setDraftSkills((draft.skills + skill.command).distinct())
                    }
                },
                onDismiss = { showSlashPaletteManual = false }
            )
        }

        AnimatedVisibility(visible = mentionFilterQuery != null) {
            MentionAutocompletePalette(
                query = mentionFilterQuery.orEmpty(),
                models = state.selectableModels,
                files = state.workspaceEntries,
                ragDocs = state.ragDocs,
                onPickModel = { target ->
                    showMentionPaletteManual = false
                    stripTrailingMentionToken()
                    vm.setDraftModels((draft.models + target).distinctBy { it.targetId })
                },
                onPickContextPin = { pin ->
                    showMentionPaletteManual = false
                    stripTrailingMentionToken()
                    vm.setDraftPins((draft.pins + pin).distinctBy { it.id })
                },
                onDismiss = { showMentionPaletteManual = false }
            )
        }

        val activeProjectName = remember(state.activeProjectId, state.projects) {
            state.activeProjectId?.let { pid -> state.projects.firstOrNull { it.id == pid }?.name }
        }

        // Antigravity v2.43.0 Ephemeral `/btw` Side Question Card above composer
        state.activeSideQuestion?.let { side ->
            Box(modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp)) {
                EphemeralSideQuestionCard(
                    sideQuestion = side,
                    onPromoteToChat = { vm.promoteSideQuestionToChat() },
                    onCopy = copyFormattedToClipboard,
                    onDismiss = { vm.dismissSideQuestion() }
                )
            }
        }

        StudioComposerDock(
            inputText = inputText,
            onInputChange = {
                vm.updateDraftText(it)
                if (!it.contains('/')) showSlashPaletteManual = false
                if (!it.contains('@')) showMentionPaletteManual = false
            },
            composerSkills = composerSkills,
            composerModels = composerModels,
            composerPins = composerPins,
            composerAttachments = draft.attachments,
            quotedMessage = draft.quoted,
            activeProjectName = activeProjectName,
            onClearQuote = { vm.clearQuote() },
            onRemoveSkill = { sk -> vm.setDraftSkills(draft.skills.filterNot { it == sk.command }) },
            onRemoveModel = { m -> vm.setDraftModels(draft.models.filterNot { it.targetId == m.targetId }) },
            onRemovePin = { p -> vm.setDraftPins(draft.pins.filterNot { it.id == p.id }) },
            onRemoveAttachment = { att -> vm.removeDraftAttachment(att.id) },
            permissionMode = state.policy.mode,
            executionStyle = state.policy.executionStyle,
            onSelectExecutionStyle = { vm.setExecutionStyle(it) },
            modeAccent = modeAccent,
            activeModelShort = activeModelShort,
            isRunning = streaming.isRunning,
            showPermissionsSelector = state.studioPrefs.inputBar.showPermissionsSelector,
            showVoiceButton = state.studioPrefs.inputBar.showVoiceButton,
            onOpenPlusSheet = { showPlusSheet = true },
            onOpenModeSheet = { showModeSheet = true },
            onOpenModelSheet = { showModelSheet = true },
            onVoiceDictate = launchVoiceDictation,
            onOpenLiveVoice = { showLiveVoiceSheet = true },
            onStop = { vm.stopRun() },
            onSend = {
                showSlashPaletteManual = false
                showMentionPaletteManual = false
                val textToSend = draft.text
                val skillsToSend = draft.skills
                val modelsToSend = draft.models
                val pinsToSend = draft.pins
                val mediaToSend = draft.attachments
                vm.sendMessage(
                    prompt = textToSend,
                    attachedSkillCommands = skillsToSend,
                    attachedModelTargets = modelsToSend,
                    attachedContextPins = pinsToSend,
                    attachedMedia = mediaToSend
                )
                vm.clearDraft()
            }
        )
                        }
                    }
                }
            }

            if (showTwoPaneInspector && !isInspectorExpanded) {
                Box(
                    modifier = Modifier
                        .fillMaxHeight()
                        .width(SPLIT_DIVIDER_WIDTH_DP.dp)
                        .background(ext.hairline.copy(alpha = 0.6f))
                        .pointerInput(containerWidthDp, availableWidthPx) {
                            detectHorizontalDragGestures { _, dragAmount ->
                                splitWeight = clampSplitWeight(
                                    requestedWeight = splitWeight + (dragAmount / availableWidthPx),
                                    totalWidthDp = containerWidthDp
                                )
                            }
                        },
                    contentAlignment = Alignment.Center
                ) {
                    Box(
                        modifier = Modifier
                            .width(3.dp)
                            .height(36.dp)
                            .clip(RoundedCornerShape(2.dp))
                            .background(cs.onSurfaceVariant.copy(alpha = 0.5f))
                    )
                }
            }

            // Stable positional Inspector slot so Expand/Collapse preserves live WebView state without detach/reattach
            if (showTwoPaneInspector) {
                val tool = activeOverlayTool!!
                Column(
                    modifier = Modifier
                        .weight(if (isInspectorExpanded) 1f else 1f - effectiveSplitWeight)
                        .fillMaxHeight()
                        .background(cs.surface)
                        .testTag("split_inspector_container")
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(cs.surfaceVariant.copy(alpha = 0.5f))
                            .padding(horizontal = 12.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Text(
                            tool.label,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = cs.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f)
                        )
                        IconButton(
                            onClick = { isInspectorExpanded = !isInspectorExpanded },
                            modifier = Modifier
                                .size(36.dp)
                                .testTag("split_inspector_expand_button")
                        ) {
                            Icon(
                                imageVector = if (isInspectorExpanded) Icons.Default.CloseFullscreen else Icons.Default.OpenInFull,
                                contentDescription = if (isInspectorExpanded) "Collapse to split view" else "Expand to full screen",
                                tint = cs.onSurfaceVariant,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                        IconButton(
                            onClick = {
                                isInspectorExpanded = false
                                activeOverlayTool = null
                            },
                            modifier = Modifier
                                .size(36.dp)
                                .then(
                                    if (tool == InChatOverlayTool.BROWSER) Modifier.testTag("browser_close_button")
                                    else Modifier
                                )
                        ) {
                            Icon(Icons.Default.Close, contentDescription = "Close inspector", modifier = Modifier.size(18.dp))
                        }
                    }
                    Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
                        when (tool) {
                            InChatOverlayTool.AUXILIARY -> AuxiliaryReviewPane(state = state, vm = vm, onSendToChat = { p -> vm.sendMessage(p) })
                            InChatOverlayTool.TERMINAL -> TerminalScreen(vm)
                            InChatOverlayTool.BROWSER -> BrowserScreen(vm = vm, onAskAgentAboutPage = { p -> vm.sendMessage(p) })
                            InChatOverlayTool.FILES -> FilesRagScreen(state = state, vm = vm)
                        }
                    }
                }
            }
        }

        if (!showTwoPaneInspector) {
            activeOverlayTool?.let { tool ->
                InChatToolOverlaySheet(
                    tool = tool,
                    state = state,
                    vm = vm,
                    onDismiss = {
                        isInspectorExpanded = false
                        activeOverlayTool = null
                    },
                    onSendToChat = { prompt -> vm.sendMessage(prompt) }
                )
            }
        }
    }

    activeCodeArtifact?.let { artifact ->
        CodeArtifactReaderSheet(
            artifact = artifact,
            onCopy = copyCodeToClipboard,
            onSaveToWorkspace = { path, body -> vm.saveWorkspaceSnippet(path, body) },
            onDismiss = { activeCodeArtifact = null }
        )
    }

    if (showPlusSheet) {
        ToolsAndContextSheet(
            state = state,
            vm = vm,
            onAttachFile = { attachFileLauncher.launch(arrayOf("*/*")) },
            onAttachPhoto = { attachPhotoLauncher.launch(arrayOf("image/*")) },
            onTakePhoto = {
                val uri = vm.createCameraCaptureUri()
                if (uri != null) {
                    pendingCameraUri = uri
                    runCatching { takePhotoLauncher.launch(uri) }
                        .onFailure { Toast.makeText(ctx, "Camera unavailable on this device.", Toast.LENGTH_SHORT).show() }
                }
            },
            onSelectFolder = { selectFolderLauncher.launch(null) },
            onOpenMentions = {
                showSlashPaletteManual = false
                showMentionPaletteManual = true
            },
            onOpenSkills = {
                showMentionPaletteManual = false
                showSlashPaletteManual = true
            },
            onOpenLiveVoice = { showLiveVoiceSheet = true },
            onOpenLocalhostPreview = { showLocalhostPreviewSheet = true },
            onOpenOverlay = { openOverlay(it, null) },
            onNavigateTab = onNavigateTab,
            onOpenPermissionsSettings = onOpenPermissionsSettings,
            onDismiss = { showPlusSheet = false }
        )
    }

    if (showModeSheet) {
        PermissionModeSheet(
            currentMode = state.policy.mode,
            onSelectMode = { vm.setPermissionMode(it) },
            onOpenSettingsPermissions = onOpenPermissionsSettings,
            onDismiss = { showModeSheet = false }
        )
    }

    if (showModelSheet) {
        AntigravityModelRosterSheet(
            state = state,
            vm = vm,
            onDismiss = { showModelSheet = false },
            onInsertModelChip = { target ->
                vm.setDraftModels((draft.models + target).distinctBy { it.targetId })
            },
            onOpenKeyUrlInBrowser = { url -> vm.openExternalUrl(url) },
            onNavigateTab = onNavigateTab
        )
    }

    rewindDialogMsgId?.let { targetId ->
        RewindRollbackDialog(
            modifiedFiles = rewindDialogFiles,
            onRewindWithFiles = {
                val prefill = rewindDialogEditPrefill
                rewindDialogMsgId = null
                vm.rewindToMessage(targetId, restoreFiles = true) { removed -> if (prefill) vm.updateDraftText(removed) }
            },
            onRewindChatOnly = {
                val prefill = rewindDialogEditPrefill
                rewindDialogMsgId = null
                vm.rewindToMessage(targetId, restoreFiles = false) { removed -> if (prefill) vm.updateDraftText(removed) }
            },
            onInspectSnapshots = {
                rewindDialogMsgId = null
                vm.refreshThreadSnapshots()
                showFileSnapshotsSheet = true
            },
            onDismiss = { rewindDialogMsgId = null }
        )
    }

    if (showFileSnapshotsSheet) {
        FileSnapshotsSheet(
            snapshots = state.threadSnapshots,
            isRunning = state.isRunning,
            onLoadDiffPreview = { snapId -> vm.getSnapshotDiffPreview(snapId) },
            onRestoreSnapshot = { snapId -> vm.restoreSingleSnapshot(snapId) },
            onRefresh = { vm.refreshThreadSnapshots() },
            onDismiss = { showFileSnapshotsSheet = false }
        )
    }

    if (showLiveVoiceSheet) {
        val activeLang = LocalAppLanguage.current
        LiveVoiceOverlaySheet(
            state = state,
            locale = activeLang.toLocale(),
            onSendSpokenPrompt = { spoken -> vm.sendMessage(spoken) },
            onStopAgent = { vm.stopRun() },
            onDismiss = { showLiveVoiceSheet = false }
        )
    }

    if (showLocalhostPreviewSheet) {
        LocalhostPreviewSheet(
            desktopMode = state.studioPrefs.browserDesktopMode,
            onToggleDesktopMode = { enabled ->
                vm.updateStudioPrefs { it.copy(browserDesktopMode = enabled) }
            },
            onDismiss = { showLocalhostPreviewSheet = false }
        )
    }
}
