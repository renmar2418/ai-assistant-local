package com.localagent.app.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.localagent.app.ui.theme.LocalAgentColors

/**
 * Renders a unified diff (`---`, `+++`, `@@`, `+added`, `-removed`) with semantic green/red highlights.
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
    val lines = diffText.lines()

    Surface(
        color = ext.codeBg,
        shape = RoundedCornerShape(12.dp),
        modifier = modifier
            .fillMaxWidth()
            .border(0.75.dp, ext.hairline, RoundedCornerShape(12.dp))
    ) {
        Column {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(cs.surfaceVariant.copy(alpha = 0.55f))
                    .padding(horizontal = 10.dp, vertical = 5.dp),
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
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(vertical = 6.dp)
            ) {
                lines.forEach { line ->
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
                    Text(
                        text = line.ifEmpty { " " },
                        fontFamily = FontFamily.Monospace,
                        fontSize = 11.5.sp,
                        lineHeight = 16.5.sp,
                        color = fg,
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(bg)
                            .padding(horizontal = 10.dp, vertical = 0.5.dp)
                    )
                }
            }
        }
    }
}
