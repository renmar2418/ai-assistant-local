package com.localagent.app.ui.components

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import com.localagent.app.core.model.ChatRole
import com.localagent.app.core.voice.NativeVoiceAudioEngine
import com.localagent.app.ui.MainUiState
import com.localagent.app.ui.designsystem.StudioBadge
import com.localagent.app.ui.designsystem.StudioBorders
import com.localagent.app.ui.designsystem.StudioRadii
import com.localagent.app.ui.designsystem.StudioSheetHeader
import com.localagent.app.ui.theme.LocalAgentColors
import java.util.Locale

private fun stripMarkdownForLiveSpeech(markdown: String): String = markdown
    .replace(Regex("```[\\s\\S]*?```"), " code snippet ")
    .replace(Regex("`([^`]+)`"), "$1")
    .replace(Regex("\\[([^\\]]+)]\\([^)]+\\)"), "$1")
    .replace(Regex("[#*_~>]+"), " ")
    .replace(Regex("\\s+"), " ")
    .trim()

/**
 * Interactive Full-Duplex Live Voice Mode Sheet:
 * - Powered by [NativeVoiceAudioEngine] (`MODE_IN_COMMUNICATION`, hardware AEC & NoiseSuppressor)
 * - Hands-free continuous Listen -> Send -> Speak Reply cycle with live transcript preview
 * - Smart Speaker / Headset routing, Mute toggle, and instant Barge-In / Stop
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LiveVoiceOverlaySheet(
    state: MainUiState,
    locale: Locale,
    onSendSpokenPrompt: (String) -> Unit,
    onStopAgent: () -> Unit,
    onDismiss: () -> Unit
) {
    val cs = MaterialTheme.colorScheme
    val ext = LocalAgentColors
    val ctx = LocalContext.current
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    val audioEngine = remember(ctx) { NativeVoiceAudioEngine(ctx) }
    val telemetry by audioEngine.telemetry.collectAsState()

    var hasAudioPerm by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(ctx, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        )
    }
    var isListening by remember { mutableStateOf(false) }
    var isSpeakingReply by remember { mutableStateOf(false) }
    var livePartialTranscript by remember { mutableStateOf("") }
    var statusLabel by remember { mutableStateOf("Tap the mic to speak") }
    var lastSpokenAssistantId by remember {
        mutableStateOf(state.messages.lastOrNull { it.role == ChatRole.ASSISTANT }?.id)
    }

    val ttsHolder = remember { arrayOfNulls<TextToSpeech>(1) }
    var ttsReady by remember { mutableStateOf(false) }
    val speechRecognizer = remember(ctx) {
        if (SpeechRecognizer.isRecognitionAvailable(ctx)) {
            runCatching { SpeechRecognizer.createSpeechRecognizer(ctx) }.getOrNull()
        } else null
    }

    val permLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        hasAudioPerm = granted
        if (granted) {
            audioEngine.startSession(preferSpeaker = true)
            statusLabel = "Live Voice ready (AEC active)"
        } else {
            statusLabel = "Microphone permission required for Live Voice"
        }
    }

    LaunchedEffect(hasAudioPerm) {
        if (hasAudioPerm) {
            audioEngine.startSession(preferSpeaker = true)
            statusLabel = "Live Voice ready"
        } else {
            permLauncher.launch(Manifest.permission.RECORD_AUDIO)
        }
    }

    // Initialize communication-routed TTS
    DisposableEffect(ctx, locale) {
        val engine = runCatching {
            val t = TextToSpeech(ctx) { status ->
                if (status == TextToSpeech.SUCCESS) {
                    runCatching {
                        ttsHolder[0]?.language = locale
                        ttsHolder[0]?.setAudioAttributes(audioEngine.createVoicePlaybackAttributes())
                    }
                    ttsReady = true
                }
            }
            t.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                override fun onStart(utteranceId: String?) {
                    isSpeakingReply = true
                }
                override fun onDone(utteranceId: String?) {
                    isSpeakingReply = false
                }
                @Deprecated("Deprecated in Java")
                override fun onError(utteranceId: String?) {
                    isSpeakingReply = false
                }
            })
            ttsHolder[0] = t
            t
        }.getOrNull()

        onDispose {
            runCatching { speechRecognizer?.destroy() }
            runCatching {
                engine?.stop()
                engine?.shutdown()
            }
            ttsHolder[0] = null
            audioEngine.stopSession()
        }
    }

    val startListening: () -> Unit = {
        if (!hasAudioPerm) {
            permLauncher.launch(Manifest.permission.RECORD_AUDIO)
        } else if (speechRecognizer == null) {
            statusLabel = "Speech recognition service unavailable on this device"
        } else {
            runCatching { ttsHolder[0]?.stop() }
            isSpeakingReply = false
            livePartialTranscript = ""
            speechRecognizer.setRecognitionListener(object : RecognitionListener {
                override fun onReadyForSpeech(params: Bundle?) {
                    isListening = true
                    statusLabel = "Listening..."
                }
                override fun onBeginningOfSpeech() {
                    statusLabel = "Hearing you..."
                }
                override fun onRmsChanged(rmsdB: Float) = Unit
                override fun onBufferReceived(buffer: ByteArray?) = Unit
                override fun onEndOfSpeech() {
                    isListening = false
                    statusLabel = "Processing speech..."
                }
                override fun onError(error: Int) {
                    isListening = false
                    statusLabel = "Tap mic to speak again"
                }
                override fun onResults(results: Bundle?) {
                    isListening = false
                    val final = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                        ?.firstOrNull()?.trim().orEmpty()
                    if (final.isNotBlank()) {
                        livePartialTranscript = final
                        statusLabel = "Thinking..."
                        onSendSpokenPrompt(final)
                    } else {
                        statusLabel = "Didn't catch that — tap mic"
                    }
                }
                override fun onPartialResults(partialResults: Bundle?) {
                    val partial = partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                        ?.firstOrNull()?.trim().orEmpty()
                    if (partial.isNotBlank()) livePartialTranscript = partial
                }
                override fun onEvent(eventType: Int, params: Bundle?) = Unit
            })
            val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                putExtra(RecognizerIntent.EXTRA_LANGUAGE, locale.toLanguageTag())
                putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            }
            runCatching { speechRecognizer.startListening(intent) }
                .onFailure { statusLabel = "Could not start speech recognizer" }
        }
    }

    // Automatically speak newly completed assistant replies while the sheet is open
    val latestAssistant = state.messages.lastOrNull { it.role == ChatRole.ASSISTANT }
    LaunchedEffect(latestAssistant?.id, state.isRunning, ttsReady) {
        if (!state.isRunning && latestAssistant != null && latestAssistant.id != lastSpokenAssistantId) {
            lastSpokenAssistantId = latestAssistant.id
            val clean = stripMarkdownForLiveSpeech(latestAssistant.content)
            if (clean.isNotBlank() && ttsReady) {
                statusLabel = "Speaking reply..."
                runCatching {
                    ttsHolder[0]?.stop()
                    ttsHolder[0]?.speak(clean, TextToSpeech.QUEUE_FLUSH, null, latestAssistant.id)
                }
            }
        }
    }

    val pulseScale by animateFloatAsState(
        targetValue = 1f + (if (isListening || telemetry.inputLevel > 0.04f) telemetry.inputLevel * 0.35f else 0f),
        animationSpec = tween(durationMillis = 120),
        label = "voice_pulse"
    )

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = cs.surface,
        dragHandle = null
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .fillMaxHeight(0.82f)
                .navigationBarsPadding()
        ) {
            StudioSheetHeader(
                title = "Live Voice Mode",
                subtitle = "Full-duplex communication audio with hardware echo cancellation",
                icon = Icons.Default.GraphicEq,
                onDismiss = onDismiss
            )

            // Hardware audio diagnostics row
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                StudioBadge(
                    label = telemetry.audioRouteLabel,
                    color = cs.primary,
                    leadingDot = true
                )
                if (telemetry.hardwareAecAttached) {
                    StudioBadge(label = "HW AEC", color = ext.success)
                }
                if (telemetry.hardwareNsAttached) {
                    StudioBadge(label = "HW NS", color = ext.success)
                }
                if (state.isRunning) {
                    StudioBadge(label = state.activeNodeLabel, color = ext.warning, leadingDot = true)
                }
            }

            // Recent live transcript list
            LazyColumn(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
                contentPadding = PaddingValues(vertical = 8.dp)
            ) {
                val recent = state.messages.takeLast(6)
                items(recent, key = { it.id }) { msg ->
                    val isUser = msg.role == ChatRole.USER
                    Surface(
                        color = if (isUser) ext.userBubbleBg else cs.surfaceVariant.copy(alpha = 0.6f),
                        shape = RoundedCornerShape(StudioRadii.md),
                        modifier = Modifier
                            .fillMaxWidth()
                            .border(StudioBorders.hairline, ext.hairline, RoundedCornerShape(StudioRadii.md))
                    ) {
                        Column(modifier = Modifier.padding(10.dp)) {
                            Text(
                                if (isUser) "You" else "Assistant",
                                fontSize = 10.5.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = if (isUser) cs.primary else ext.success
                            )
                            Spacer(Modifier.height(2.dp))
                            Text(
                                msg.content.take(400),
                                fontSize = 13.sp,
                                color = cs.onSurface,
                                maxLines = 6,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }
                if (livePartialTranscript.isNotBlank()) {
                    item {
                        Surface(
                            color = cs.primary.copy(alpha = 0.10f),
                            shape = RoundedCornerShape(StudioRadii.md),
                            modifier = Modifier
                                .fillMaxWidth()
                                .border(StudioBorders.hairline, cs.primary.copy(alpha = 0.35f), RoundedCornerShape(StudioRadii.md))
                        ) {
                            Text(
                                "“$livePartialTranscript”",
                                fontSize = 13.sp,
                                color = cs.primary,
                                modifier = Modifier.padding(10.dp)
                            )
                        }
                    }
                }
            }

            // Live Audio Orb + Controls
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 14.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text(statusLabel, fontSize = 12.5.sp, color = cs.onSurfaceVariant)

                Box(contentAlignment = Alignment.Center) {
                    Box(
                        modifier = Modifier
                            .size(92.dp)
                            .scale(pulseScale)
                            .clip(CircleShape)
                            .background(
                                when {
                                    isListening -> cs.primary.copy(alpha = 0.20f)
                                    isSpeakingReply -> ext.success.copy(alpha = 0.20f)
                                    else -> cs.surfaceVariant
                                }
                            )
                    )
                    FilledIconButton(
                        onClick = {
                            when {
                                isListening -> {
                                    runCatching { speechRecognizer?.stopListening() }
                                    isListening = false
                                    statusLabel = "Stopped listening"
                                }
                                state.isRunning -> {
                                    onStopAgent()
                                    statusLabel = "Stopped agent run"
                                }
                                isSpeakingReply -> {
                                    runCatching { ttsHolder[0]?.stop() }
                                    isSpeakingReply = false
                                    startListening()
                                }
                                else -> startListening()
                            }
                        },
                        modifier = Modifier.size(68.dp),
                        colors = IconButtonDefaults.filledIconButtonColors(
                            containerColor = when {
                                isListening -> ext.danger
                                state.isRunning -> ext.warning
                                else -> cs.primary
                            },
                            contentColor = cs.onPrimary
                        )
                    ) {
                        Icon(
                            when {
                                isListening -> Icons.Default.Stop
                                state.isRunning -> Icons.Default.Stop
                                isSpeakingReply -> Icons.Default.RecordVoiceOver
                                else -> Icons.Default.Mic
                            },
                            contentDescription = "Voice action",
                            modifier = Modifier.size(30.dp)
                        )
                    }
                }

                Row(
                    horizontalArrangement = Arrangement.spacedBy(14.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    FilledTonalIconButton(
                        onClick = { audioEngine.setMuted(!telemetry.muted) }
                    ) {
                        Icon(
                            if (telemetry.muted) Icons.Default.MicOff else Icons.Default.Mic,
                            contentDescription = "Mute",
                            tint = if (telemetry.muted) ext.danger else cs.onSurface
                        )
                    }
                    FilledTonalIconButton(
                        onClick = { audioEngine.setSpeakerEnabled(!telemetry.speakerOn) }
                    ) {
                        Icon(
                            if (telemetry.speakerOn) Icons.AutoMirrored.Filled.VolumeUp else Icons.Default.Hearing,
                            contentDescription = "Speaker route",
                            tint = if (telemetry.speakerOn) cs.primary else cs.onSurface
                        )
                    }
                    FilledTonalButton(
                        onClick = onDismiss,
                        colors = ButtonDefaults.filledTonalButtonColors(
                            containerColor = ext.danger.copy(alpha = 0.14f),
                            contentColor = ext.danger
                        )
                    ) {
                        Icon(Icons.Default.CallEnd, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("End", fontSize = 12.5.sp)
                    }
                }
            }
        }
    }
}
