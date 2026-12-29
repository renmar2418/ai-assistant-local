package com.localagent.app.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.localagent.app.ui.designsystem.StudioBorders
import com.localagent.app.ui.designsystem.StudioRadii
import com.localagent.app.ui.theme.LocalAgentColors
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * 3-state sticky modifier matching Termux & Antigravity Terminal Extra-Keys:
 * - [OFF]: inactive
 * - [ARMED]: single-shot — automatically resets to [OFF] after next key press
 * - [LOCKED]: stays active until tapped again (double-tap or tap while armed)
 */
enum class StickyModifierState {
    OFF,
    ARMED,
    LOCKED;

    fun nextTap(): StickyModifierState = when (this) {
        OFF -> ARMED
        ARMED -> LOCKED
        LOCKED -> OFF
    }

    fun consumeOneShot(): StickyModifierState = when (this) {
        ARMED -> OFF
        else -> this
    }

    val isActive: Boolean get() = this != OFF
}

enum class ExtraKeyAction(
    val label: String,
    val altLabel: String? = null,
    val supportsAutoRepeat: Boolean = false
) {
    ESC("ESC"),
    SLASH("/", "\\"),
    DASH("-", "|"),
    HOME("HOME", "~"),
    UP("↑", supportsAutoRepeat = true),
    END("END", "$"),
    PGUP("PGUP", supportsAutoRepeat = true),
    TAB("TAB"),
    CTRL("CTRL"),
    ALT("ALT"),
    LEFT("←", supportsAutoRepeat = true),
    DOWN("↓", supportsAutoRepeat = true),
    RIGHT("→", supportsAutoRepeat = true),
    PGDN("PGDN", supportsAutoRepeat = true)
}

/**
 * Pure-Kotlin editor state reducer for Terminal Extra-Keys so every key, sticky CTRL/ALT
 * shortcut, word jump, and history traversal is 100% deterministic and unit-testable.
 */
object TerminalExtraKeyReducer {

    fun applyTextInput(
        current: TextFieldValue,
        insertedText: String,
        ctrlState: StickyModifierState,
        altState: StickyModifierState,
        onClearTerminal: () -> Unit = {},
        onCancelInput: () -> Unit = {}
    ): Pair<TextFieldValue, Boolean> {
        if (ctrlState.isActive && insertedText.length == 1) {
            return when (insertedText.lowercase()) {
                "c" -> {
                    onCancelInput()
                    TextFieldValue("", TextRange(0)) to true
                }
                "l" -> {
                    onClearTerminal()
                    current to true
                }
                "a" -> current.copy(selection = TextRange(0)) to true
                "e" -> current.copy(selection = TextRange(current.text.length)) to true
                "u" -> {
                    val pos = current.selection.start.coerceIn(0, current.text.length)
                    val remaining = current.text.substring(pos)
                    TextFieldValue(remaining, TextRange(0)) to true
                }
                "k" -> {
                    val pos = current.selection.start.coerceIn(0, current.text.length)
                    val remaining = current.text.substring(0, pos)
                    TextFieldValue(remaining, TextRange(pos)) to true
                }
                "w" -> deletePreviousWord(current) to true
                else -> insertAtCursor(current, insertedText) to false
            }
        }
        if (altState.isActive && insertedText.length == 1) {
            return when (insertedText.lowercase()) {
                "b" -> moveWordLeft(current) to true
                "f" -> moveWordRight(current) to true
                else -> insertAtCursor(current, insertedText) to false
            }
        }
        return insertAtCursor(current, insertedText) to false
    }

    fun insertAtCursor(current: TextFieldValue, snippet: String): TextFieldValue {
        val start = current.selection.min.coerceIn(0, current.text.length)
        val end = current.selection.max.coerceIn(0, current.text.length)
        val nextText = current.text.substring(0, start) + snippet + current.text.substring(end)
        val nextPos = start + snippet.length
        return TextFieldValue(nextText, TextRange(nextPos))
    }

    fun moveCursorLeft(current: TextFieldValue, byWord: Boolean = false): TextFieldValue {
        if (byWord) return moveWordLeft(current)
        val pos = (current.selection.start - 1).coerceAtLeast(0)
        return current.copy(selection = TextRange(pos))
    }

    fun moveCursorRight(current: TextFieldValue, byWord: Boolean = false): TextFieldValue {
        if (byWord) return moveWordRight(current)
        val pos = (current.selection.end + 1).coerceAtMost(current.text.length)
        return current.copy(selection = TextRange(pos))
    }

    fun moveWordLeft(current: TextFieldValue): TextFieldValue {
        val text = current.text
        var pos = current.selection.start.coerceIn(0, text.length)
        while (pos > 0 && text[pos - 1].isWhitespace()) pos--
        while (pos > 0 && !text[pos - 1].isWhitespace()) pos--
        return current.copy(selection = TextRange(pos))
    }

    fun moveWordRight(current: TextFieldValue): TextFieldValue {
        val text = current.text
        var pos = current.selection.end.coerceIn(0, text.length)
        while (pos < text.length && !text[pos].isWhitespace()) pos++
        while (pos < text.length && text[pos].isWhitespace()) pos++
        return current.copy(selection = TextRange(pos))
    }

    fun deletePreviousWord(current: TextFieldValue): TextFieldValue {
        val text = current.text
        val end = current.selection.start.coerceIn(0, text.length)
        var start = end
        while (start > 0 && text[start - 1].isWhitespace()) start--
        while (start > 0 && !text[start - 1].isWhitespace()) start--
        val next = text.substring(0, start) + text.substring(end)
        return TextFieldValue(next, TextRange(start))
    }

    fun autocompleteToken(current: TextFieldValue, candidates: List<String>): TextFieldValue {
        val pos = current.selection.start.coerceIn(0, current.text.length)
        val before = current.text.substring(0, pos)
        val after = current.text.substring(pos)
        val tokenStart = before.lastIndexOfAny(charArrayOf(' ', '\t')) + 1
        val prefix = before.substring(tokenStart)
        if (prefix.isBlank()) return insertAtCursor(current, "  ")
        val match = candidates.firstOrNull { it.startsWith(prefix, ignoreCase = true) && it.length > prefix.length }
            ?: return current
        val nextBefore = before.substring(0, tokenStart) + match
        return TextFieldValue(nextBefore + after, TextRange(nextBefore.length))
    }
}

/**
 * Termux-style 2-row Terminal Extra-Keys Bar matching Antigravity for Android:
 * - Row 1: `ESC`, `/`, `-`, `HOME`, `↑`, `END`, `PGUP`
 * - Row 2: `TAB`, `CTRL`, `ALT`, `←`, `↓`, `→`, `PGDN`
 * - Sticky 1-shot / Locked `CTRL` and `ALT` modifiers
 * - Long-press alternate symbols (`/ -> \`, `- -> |`, `HOME -> ~`, `END -> $`)
 * - Auto-repeat on hold for arrows (`↑`, `↓`, `←`, `→`) and `PGUP`/`PGDN`
 */
@Composable
fun TerminalExtraKeysBar(
    ctrlState: StickyModifierState,
    altState: StickyModifierState,
    onToggleCtrl: () -> Unit,
    onToggleAlt: () -> Unit,
    onKeyPress: (ExtraKeyAction, Boolean) -> Unit,
    modifier: Modifier = Modifier
) {
    val cs = MaterialTheme.colorScheme
    val ext = LocalAgentColors
    val row1 = remember {
        listOf(
            ExtraKeyAction.ESC,
            ExtraKeyAction.SLASH,
            ExtraKeyAction.DASH,
            ExtraKeyAction.HOME,
            ExtraKeyAction.UP,
            ExtraKeyAction.END,
            ExtraKeyAction.PGUP
        )
    }
    val row2 = remember {
        listOf(
            ExtraKeyAction.TAB,
            ExtraKeyAction.CTRL,
            ExtraKeyAction.ALT,
            ExtraKeyAction.LEFT,
            ExtraKeyAction.DOWN,
            ExtraKeyAction.RIGHT,
            ExtraKeyAction.PGDN
        )
    }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .background(cs.surface)
            .border(StudioBorders.hairline, ext.hairline)
            .padding(horizontal = 6.dp, vertical = 5.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        listOf(row1, row2).forEach { row ->
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                row.forEach { key ->
                    val modState = when (key) {
                        ExtraKeyAction.CTRL -> ctrlState
                        ExtraKeyAction.ALT -> altState
                        else -> StickyModifierState.OFF
                    }
                    ExtraKeyCell(
                        key = key,
                        modifierState = modState,
                        onTap = {
                            when (key) {
                                ExtraKeyAction.CTRL -> onToggleCtrl()
                                ExtraKeyAction.ALT -> onToggleAlt()
                                else -> onKeyPress(key, false)
                            }
                        },
                        onAltLongPress = {
                            if (key.altLabel != null) {
                                onKeyPress(key, true)
                            }
                        },
                        modifier = Modifier.weight(1f)
                    )
                }
            }
        }
    }
}

@Composable
private fun ExtraKeyCell(
    key: ExtraKeyAction,
    modifierState: StickyModifierState,
    onTap: () -> Unit,
    onAltLongPress: () -> Unit,
    modifier: Modifier = Modifier
) {
    val cs = MaterialTheme.colorScheme
    val ext = LocalAgentColors
    val haptics = LocalHapticFeedback.current
    val scope = rememberCoroutineScope()
    val currentOnTap by rememberUpdatedState(onTap)
    val currentOnAlt by rememberUpdatedState(onAltLongPress)
    var pressed by remember { mutableStateOf(false) }

    val bg = when {
        modifierState == StickyModifierState.LOCKED -> cs.primary
        modifierState == StickyModifierState.ARMED -> cs.primary.copy(alpha = 0.25f)
        pressed -> cs.primary.copy(alpha = 0.16f)
        else -> cs.surfaceVariant.copy(alpha = 0.85f)
    }
    val fg = when {
        modifierState == StickyModifierState.LOCKED -> cs.onPrimary
        modifierState == StickyModifierState.ARMED -> cs.primary
        else -> cs.onSurface
    }
    val borderColor = when {
        modifierState != StickyModifierState.OFF -> cs.primary
        else -> ext.hairline
    }

    Box(
        modifier = modifier
            .height(34.dp)
            .clip(RoundedCornerShape(StudioRadii.sm))
            .background(bg)
            .border(StudioBorders.hairline, borderColor, RoundedCornerShape(StudioRadii.sm))
            .pointerInput(key) {
                detectTapGestures(
                    onPress = {
                        pressed = true
                        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        if (key.supportsAutoRepeat) {
                            currentOnTap()
                            val repeatJob = scope.launch {
                                delay(360L)
                                while (isActive) {
                                    currentOnTap()
                                    delay(75L)
                                }
                            }
                            tryAwaitRelease()
                            repeatJob.cancel()
                        } else {
                            var longPressTriggered = false
                            val altJob = if (key.altLabel != null) {
                                scope.launch {
                                    delay(420L)
                                    longPressTriggered = true
                                    haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                                    currentOnAlt()
                                }
                            } else null
                            val released = tryAwaitRelease()
                            altJob?.cancel()
                            if (released && !longPressTriggered) {
                                currentOnTap()
                            }
                        }
                        pressed = false
                    }
                )
            },
        contentAlignment = Alignment.Center
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(
                text = when (modifierState) {
                    StickyModifierState.LOCKED -> "${key.label}●"
                    StickyModifierState.ARMED -> "${key.label}·"
                    StickyModifierState.OFF -> key.label
                },
                fontFamily = FontFamily.Monospace,
                fontSize = 10.5.sp,
                fontWeight = if (modifierState.isActive) FontWeight.Bold else FontWeight.SemiBold,
                color = fg,
                maxLines = 1
            )
            if (key.altLabel != null) {
                Text(
                    text = key.altLabel,
                    fontFamily = FontFamily.Monospace,
                    fontSize = 8.sp,
                    color = fg.copy(alpha = 0.55f),
                    lineHeight = 8.sp
                )
            }
        }
    }
}
