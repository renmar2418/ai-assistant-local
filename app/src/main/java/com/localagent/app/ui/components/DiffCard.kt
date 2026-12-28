package com.localagent.app.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.DisableSelection
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.localagent.app.ui.designsystem.StudioBorders
import com.localagent.app.ui.designsystem.StudioRadii
import com.localagent.app.ui.theme.LocalAgentColors

/**
 * Renders a unified diff (`---`, `+++`, `@@`, `+added`, `-removed`) with semantic green/red highlights,
 * Studio tokens, and virtualized LazyColumn rendering for long diffs.
 */
@Composable
fun UnifiedDiffCard(
    diffText: String,
    title: String = "Diff Preview",
    onCopy: ((String) -> Unit)? = null,
    onExpand: ((CodeArtifactPreview) -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    val cs = MaterialTheme.colorScheme
    val ext = LocalAgentColors
    val lines = remember(diffText) { diffText.lines() }
    val hScroll = rememberScrollState()

    Surface(
        color = ext.codeBg,
        shape = RoundedCornerShape(StudioRadii.md),
        modifier = modifier
            .fillMaxWidth()
            .border(StudioBorders.hairline, ext.hairline, RoundedCornerShape(StudioRadii.md))
    ) {
        Column {
            DisableSelection {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(cs.surfaceVariant.copy(alpha = 0.55f))
                        .padding(horizontal = 10.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        title,
                        fontSize = 10.5.sp,
                        fontFamily = FontFamily.Monospace,
                        fontWeight = FontWeight.SemiBold,
                        color = cs.onSurfaceVariant,
                        modifier = Modifier.weight(1f)
                    )
                    if (onExpand != null) {
                        Text(
                            "Expand",
                            fontSize = 10.5.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = ext.linkAccent,
                            modifier = Modifier
                                .padding(end = 12.dp)
                                .clickable {
                                    onExpand(CodeArtifactPreview(title = title, language = "diff", content = diffText, isDiff = true))
                                }
                        )
                    }
                    if (onCopy != null) {
                        Text(
                            "Copy",
                            fontSize = 10.5.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = cs.primary,
                            modifier = Modifier.clickable { onCopy(diffText) }
                        )
                    }
                }
            }
            if (lines.size > 40) {
                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 320.dp),
                    contentPadding = PaddingValues(vertical = 6.dp)
                ) {
                    itemsIndexed(lines, key = { idx, _ -> idx }) { _, line ->
                        DiffLineRow(line = line, hScroll = hScroll)
                    }
                }
            } else {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(hScroll)
                        .padding(vertical = 6.dp)
                ) {
                    lines.forEach { line ->
                        DiffLineRow(line = line, hScroll = null)
                    }
                }
            }
        }
    }
}

@Composable
private fun DiffLineRow(
    line: String,
    hScroll: androidx.compose.foundation.ScrollState?
) {
    val cs = MaterialTheme.colorScheme
    val ext = LocalAgentColors
    val (bg, fg) = when {
        line.startsWith("+++") || line.startsWith("---") ->
            Color.Transparent to cs.onSurfaceVariant
        line.startsWith("@@") ->
            cs.primary.copy(alpha = 0.12f) to cs.primary
        line.startsWith("+") ->
            ext.success.copy(alpha = 0.16f) to ext.success
        line.startsWith("-") ->
            ext.danger.copy(alpha = 0.16f) to ext.danger
        else ->
            Color.Transparent to cs.onSurface.copy(alpha = 0.85f)
    }
    val mod = if (hScroll != null) {
        Modifier
            .fillMaxWidth()
            .background(bg)
            .horizontalScroll(hScroll)
            .padding(horizontal = 10.dp, vertical = 0.5.dp)
    } else {
        Modifier
            .fillMaxWidth()
            .background(bg)
            .padding(horizontal = 10.dp, vertical = 0.5.dp)
    }
    Text(
        text = line.ifEmpty { " " },
        fontFamily = FontFamily.Monospace,
        fontSize = 11.5.sp,
        lineHeight = 16.5.sp,
        color = fg,
        modifier = mod
    )
}
