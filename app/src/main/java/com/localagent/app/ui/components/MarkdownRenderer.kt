package com.localagent.app.ui.components

import android.annotation.SuppressLint
import android.graphics.BitmapFactory
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.DisableSelection
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.withLink
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import com.localagent.app.core.guardrails.GuardrailsEngine
import com.localagent.app.ui.designsystem.StudioBorders
import com.localagent.app.ui.designsystem.StudioRadii
import com.localagent.app.ui.designsystem.StudioSpacing
import com.localagent.app.ui.theme.LocalAgentColors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayInputStream
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

sealed class MdBlock {
    data class Heading(val level: Int, val text: String) : MdBlock()
    data class Paragraph(val text: String) : MdBlock()
    data class BulletItem(
        val bullet: String,
        val text: String,
        val checked: Boolean? = null,
        val indentLevel: Int = 0
    ) : MdBlock()
    data class BlockQuote(val text: String) : MdBlock()
    data class AlertBlock(val kind: String, val body: String) : MdBlock()
    data class CarouselBlock(val slides: List<String>) : MdBlock()
    data class MathBlock(val latex: String) : MdBlock()
    data class CodeBlock(val lang: String, val code: String) : MdBlock()
    data class Table(val headers: List<String>, val rows: List<List<String>>) : MdBlock()
    data class ImageBlock(val alt: String, val url: String, val externalHost: String?) : MdBlock()
    data class AgentEmbed(val title: String, val html: String) : MdBlock()
    data class AutomationCard(
        val routineId: String,
        val title: String,
        val schedule: String,
        val model: String,
        val enabled: Boolean
    ) : MdBlock()
    data object Rule : MdBlock()
}

private sealed class RenderSegment {
    data class TextFlow(val blocks: List<MdBlock>) : RenderSegment()
    data class CardBlock(val block: MdBlock) : RenderSegment()
}

private fun segmentBlocksForSelection(blocks: List<MdBlock>): List<RenderSegment> {
    val out = mutableListOf<RenderSegment>()
    val buf = mutableListOf<MdBlock>()
    fun flush() {
        if (buf.isNotEmpty()) {
            out.add(RenderSegment.TextFlow(buf.toList()))
            buf.clear()
        }
    }
    for (b in blocks) {
        when (b) {
            is MdBlock.Heading, is MdBlock.Paragraph, is MdBlock.BulletItem -> buf.add(b)
            else -> {
                flush()
                out.add(RenderSegment.CardBlock(b))
            }
        }
    }
    flush()
    return out
}

private fun buildSelectableFlowString(
    flowBlocks: List<MdBlock>,
    textColor: Color,
    mutedColor: Color,
    primaryColor: Color,
    successColor: Color,
    linkAccent: Color,
    codeBg: Color,
    onOpenUrl: ((String) -> Unit)?
): AnnotatedString = buildAnnotatedString {
    var prevWasBullet = false
    flowBlocks.forEachIndexed { idx, block ->
        val isBullet = block is MdBlock.BulletItem
        if (idx > 0) {
            if (isBullet && prevWasBullet) append("\n") else append("\n\n")
        }
        when (block) {
            is MdBlock.Heading -> {
                val size = when (block.level) {
                    1 -> 20.sp
                    2 -> 17.5.sp
                    3 -> 16.sp
                    else -> 15.sp
                }
                withStyle(SpanStyle(fontSize = size, fontWeight = FontWeight.SemiBold, color = textColor, letterSpacing = (-0.2).sp)) {
                    append(parseInlineSpans(block.text, linkAccent, codeBg, onOpenUrl))
                }
            }
            is MdBlock.Paragraph -> {
                withStyle(SpanStyle(fontSize = 15.sp, color = textColor)) {
                    append(parseInlineSpans(block.text, linkAccent, codeBg, onOpenUrl))
                }
            }
            is MdBlock.BulletItem -> {
                val indent = "  ".repeat(block.indentLevel.coerceIn(0, 6))
                val marker = when (block.checked) {
                    true -> "☑"
                    false -> "☐"
                    null -> block.bullet
                }
                withStyle(
                    SpanStyle(
                        fontSize = 14.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = if (block.checked == true) successColor else primaryColor
                    )
                ) {
                    append("$indent$marker ")
                }
                withStyle(
                    SpanStyle(
                        fontSize = 15.sp,
                        color = if (block.checked == true) mutedColor else textColor,
                        textDecoration = if (block.checked == true) TextDecoration.LineThrough else TextDecoration.None
                    )
                ) {
                    append(parseInlineSpans(block.text, linkAccent, codeBg, onOpenUrl))
                }
            }
            else -> Unit
        }
        prevWasBullet = isBullet
    }
}

/**
 * Zero-dependency Jetpack Compose Markdown Renderer (Wave 2 v1.4.7 Studio Polish):
 * - Memoized block & inline-span parsing (avoids O(N^2) re-parsing on streaming deltas)
 * - Native text highlight-to-copy (`SelectionContainer`)
 * - Clickable `[Title](https://...)` and bare URLs routing into the in-chat Browser overlay
 * - Vertically aligned GFM pipe tables, task lists (`- [x]` / `- [ ]`), strikethrough (`~~text~~`),
 *   headings, lists, blockquotes, unified diffs, and copyable/expandable code fences
 */
@Composable
fun MarkdownRenderer(
    markdown: String,
    onCopy: (String) -> Unit,
    onCopyTable: ((String) -> Unit)? = null,
    onOpenUrl: ((String) -> Unit)? = null,
    onExpandCode: ((CodeArtifactPreview) -> Unit)? = null,
    clickToLoadExternalImages: Boolean = true,
    onToggleAutomation: ((routineId: String, enabled: Boolean) -> Unit)? = null,
    onRunAutomationNow: ((routineId: String) -> Unit)? = null,
    textColor: Color = MaterialTheme.colorScheme.onBackground,
    modifier: Modifier = Modifier
) {
    val cs = MaterialTheme.colorScheme
    val ext = LocalAgentColors
    val blocks = remember(markdown) { parseMarkdownBlocks(markdown) }
    val segments = remember(blocks) { segmentBlocksForSelection(blocks) }
    var expandedTable by remember { mutableStateOf<MdBlock.Table?>(null) }

    expandedTable?.let { tbl ->
        ExpandableMarkdownTableModal(
            headers = tbl.headers,
            rows = tbl.rows,
            onCopyMarkdown = { md -> if (onCopyTable != null) onCopyTable(md) else onCopy(md) },
            onCopyCsv = { csv -> onCopy(csv) },
            onDismiss = { expandedTable = null }
        )
    }

    SelectionContainer {
        Column(
            modifier = modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(StudioSpacing.sm)
        ) {
            segments.forEachIndexed { segIdx, seg ->
                if (segIdx > 0) {
                    // Preserves clean newline separation when drag-selecting across prose, code, quote, or table blocks
                    Text(
                        text = "\n",
                        fontSize = 1.sp,
                        lineHeight = 1.sp,
                        color = Color.Transparent,
                        modifier = Modifier.height(1.dp)
                    )
                }
                when (seg) {
                    is RenderSegment.TextFlow -> {
                        val flowAnnotated = remember(
                            seg.blocks, textColor, cs.onSurfaceVariant, cs.primary,
                            ext.success, ext.linkAccent, ext.codeBg, onOpenUrl != null
                        ) {
                            buildSelectableFlowString(
                                flowBlocks = seg.blocks,
                                textColor = textColor,
                                mutedColor = cs.onSurfaceVariant,
                                primaryColor = cs.primary,
                                successColor = ext.success,
                                linkAccent = ext.linkAccent,
                                codeBg = ext.codeBg,
                                onOpenUrl = onOpenUrl
                            )
                        }
                        Text(
                            text = flowAnnotated,
                            fontSize = 15.sp,
                            lineHeight = 23.sp,
                            color = textColor,
                            modifier = Modifier.fillMaxWidth()
                        )
                    }

                    is RenderSegment.CardBlock -> when (val block = seg.block) {
                        is MdBlock.BlockQuote -> {
                        val annotated = remember(block.text, ext.linkAccent, ext.codeBg, onOpenUrl != null) {
                            parseInlineSpans(block.text, ext.linkAccent, ext.codeBg, onOpenUrl)
                        }
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .background(cs.surfaceVariant.copy(alpha = 0.4f), RoundedCornerShape(StudioRadii.sm))
                                .padding(vertical = StudioSpacing.sm, horizontal = StudioSpacing.md)
                        ) {
                            Box(
                                modifier = Modifier
                                    .width(3.dp)
                                    .heightIn(min = 20.dp)
                                    .background(cs.primary, RoundedCornerShape(2.dp))
                            )
                            Spacer(Modifier.width(10.dp))
                            Text(
                                text = annotated,
                                fontSize = 14.sp,
                                lineHeight = 21.sp,
                                color = cs.onSurfaceVariant,
                                fontStyle = FontStyle.Italic
                            )
                        }
                    }

                    is MdBlock.AlertBlock -> {
                        val upper = block.kind.uppercase()
                        val accent = when (upper) {
                            "TIP" -> ext.success
                            "IMPORTANT" -> cs.tertiary
                            "WARNING" -> ext.warning
                            "CAUTION" -> ext.danger
                            else -> cs.primary
                        }
                        val annotated = remember(block.body, ext.linkAccent, ext.codeBg, onOpenUrl != null) {
                            parseInlineSpans(block.body, ext.linkAccent, ext.codeBg, onOpenUrl)
                        }
                        Surface(
                            color = accent.copy(alpha = 0.09f),
                            shape = RoundedCornerShape(StudioRadii.md),
                            modifier = Modifier
                                .fillMaxWidth()
                                .border(StudioBorders.hairline, accent.copy(alpha = 0.45f), RoundedCornerShape(StudioRadii.md))
                        ) {
                            Row(modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp)) {
                                Box(
                                    modifier = Modifier
                                        .width(3.dp)
                                        .heightIn(min = 24.dp)
                                        .background(accent, RoundedCornerShape(2.dp))
                                )
                                Spacer(Modifier.width(10.dp))
                                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                    Text(
                                        text = upper,
                                        fontSize = 11.sp,
                                        fontWeight = FontWeight.Bold,
                                        color = accent
                                    )
                                    if (block.body.isNotBlank()) {
                                        Text(
                                            text = annotated,
                                            fontSize = 14.sp,
                                            lineHeight = 20.5.sp,
                                            color = cs.onSurface
                                        )
                                    }
                                }
                            }
                        }
                    }

                    is MdBlock.CarouselBlock -> {
                        var slideIdx by remember(block.slides) { mutableStateOf(0) }
                        val safeIdx = slideIdx.coerceIn(0, (block.slides.size - 1).coerceAtLeast(0))
                        Surface(
                            color = cs.surfaceVariant.copy(alpha = 0.28f),
                            shape = RoundedCornerShape(StudioRadii.md),
                            modifier = Modifier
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
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                                    ) {
                                        Text(
                                            "Carousel · Slide ${safeIdx + 1}/${block.slides.size}",
                                            fontSize = 11.sp,
                                            fontWeight = FontWeight.SemiBold,
                                            color = cs.onSurfaceVariant,
                                            modifier = Modifier.weight(1f)
                                        )
                                        Text(
                                            "← Prev",
                                            fontSize = 11.sp,
                                            fontWeight = FontWeight.SemiBold,
                                            color = if (safeIdx > 0) cs.primary else cs.onSurfaceVariant.copy(alpha = 0.4f),
                                            modifier = Modifier.clickable(enabled = safeIdx > 0) { slideIdx = safeIdx - 1 }
                                        )
                                        Text(
                                            "Next →",
                                            fontSize = 11.sp,
                                            fontWeight = FontWeight.SemiBold,
                                            color = if (safeIdx < block.slides.lastIndex) cs.primary else cs.onSurfaceVariant.copy(alpha = 0.4f),
                                            modifier = Modifier.clickable(enabled = safeIdx < block.slides.lastIndex) { slideIdx = safeIdx + 1 }
                                        )
                                    }
                                }
                                Box(modifier = Modifier.padding(12.dp)) {
                                    MarkdownRenderer(
                                        markdown = block.slides.getOrElse(safeIdx) { "" },
                                        onCopy = onCopy,
                                        onCopyTable = onCopyTable,
                                        onOpenUrl = onOpenUrl,
                                        onExpandCode = onExpandCode,
                                        clickToLoadExternalImages = clickToLoadExternalImages,
                                        onToggleAutomation = onToggleAutomation,
                                        onRunAutomationNow = onRunAutomationNow,
                                        textColor = textColor
                                    )
                                }
                            }
                        }
                    }

                    is MdBlock.MathBlock -> {
                        OfflineMathDisplayCard(latex = block.latex, onCopy = onCopy)
                    }

                    is MdBlock.CodeBlock -> {
                        if (block.lang.equals("diff", ignoreCase = true)) {
                            UnifiedDiffCard(diffText = block.code, title = "diff", onCopy = onCopy, onExpand = onExpandCode)
                        } else if (block.lang.equals("mermaid", ignoreCase = true)) {
                            OfflineMermaidDiagramCard(code = block.code, onCopy = onCopy)
                        } else if (block.lang.equals("math", ignoreCase = true) || block.lang.equals("latex", ignoreCase = true)) {
                            OfflineMathDisplayCard(latex = block.code, onCopy = onCopy)
                        } else {
                            Surface(
                                color = ext.codeBg,
                                shape = RoundedCornerShape(StudioRadii.md),
                                modifier = Modifier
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
                                                block.lang.ifBlank { "code" },
                                                fontSize = 10.5.sp,
                                                fontFamily = FontFamily.Monospace,
                                                color = cs.onSurfaceVariant,
                                                modifier = Modifier.weight(1f)
                                            )
                                            if (onExpandCode != null) {
                                                Text(
                                                    "Expand",
                                                    fontSize = 10.5.sp,
                                                    fontWeight = FontWeight.SemiBold,
                                                    color = ext.linkAccent,
                                                    modifier = Modifier
                                                        .padding(end = 12.dp)
                                                        .clickable {
                                                            onExpandCode(
                                                                CodeArtifactPreview(
                                                                    title = block.lang.ifBlank { "snippet" },
                                                                    language = block.lang.ifBlank { "text" },
                                                                    content = block.code,
                                                                    isDiff = false
                                                                )
                                                            )
                                                        }
                                                )
                                            }
                                            Text(
                                                "Copy",
                                                fontSize = 10.5.sp,
                                                fontWeight = FontWeight.SemiBold,
                                                color = cs.primary,
                                                modifier = Modifier.clickable { onCopy(block.code) }
                                            )
                                        }
                                    }
                                    Text(
                                        block.code,
                                        fontFamily = FontFamily.Monospace,
                                        fontSize = 12.sp,
                                        lineHeight = 17.sp,
                                        color = cs.onSurface,
                                        modifier = Modifier
                                            .horizontalScroll(rememberScrollState())
                                            .padding(10.dp)
                                    )
                                }
                            }
                        }
                    }

                    is MdBlock.Table -> {
                        val colWidths = remember(block.headers, block.rows) {
                            val colCount = maxOf(block.headers.size, block.rows.maxOfOrNull { it.size } ?: 0)
                            List(colCount) { col ->
                                val maxChars = maxOf(
                                    block.headers.getOrNull(col)?.length ?: 0,
                                    block.rows.maxOfOrNull { it.getOrNull(col)?.length ?: 0 } ?: 0
                                )
                                (maxChars * 7.5f + 24f).coerceIn(110f, 240f).dp
                            }
                        }
                        Surface(
                            color = cs.surfaceVariant.copy(alpha = 0.28f),
                            shape = RoundedCornerShape(StudioRadii.sm),
                            modifier = Modifier
                                .fillMaxWidth()
                                .border(StudioBorders.hairline, ext.hairline, RoundedCornerShape(StudioRadii.sm))
                        ) {
                            Column {
                                DisableSelection {
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .background(cs.surfaceVariant.copy(alpha = 0.45f))
                                            .padding(horizontal = 10.dp, vertical = 4.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Text(
                                            "Table · ${block.rows.size} row${if (block.rows.size == 1) "" else "s"}",
                                            fontSize = 10.5.sp,
                                            color = cs.onSurfaceVariant,
                                            modifier = Modifier.weight(1f)
                                        )
                                        Text(
                                            "Expand",
                                            fontSize = 10.5.sp,
                                            fontWeight = FontWeight.SemiBold,
                                            color = ext.linkAccent,
                                            modifier = Modifier
                                                .padding(end = 12.dp)
                                                .clickable { expandedTable = block }
                                        )
                                        Text(
                                            "Copy",
                                            fontSize = 10.5.sp,
                                            fontWeight = FontWeight.SemiBold,
                                            color = cs.primary,
                                            modifier = Modifier.clickable {
                                                val escapeCell = { s: String -> s.replace("|", "\\|") }
                                                val mdTable = buildString {
                                                    appendLine("| ${block.headers.joinToString(" | ") { escapeCell(it) }} |")
                                                    appendLine("| ${block.headers.joinToString(" | ") { "---" }} |")
                                                    block.rows.forEach { r -> appendLine("| ${r.joinToString(" | ") { escapeCell(it) }} |") }
                                                }.trimEnd()
                                                if (onCopyTable != null) onCopyTable(mdTable)
                                                else onCopy(ClipboardFormatter.formatTablePlainText(block))
                                            }
                                        )
                                    }
                                }
                                HorizontalDivider(color = ext.hairline, thickness = StudioBorders.hairline)
                                Column(modifier = Modifier.horizontalScroll(rememberScrollState())) {
                                    Row(
                                        modifier = Modifier
                                            .background(cs.surfaceVariant.copy(alpha = 0.65f))
                                            .padding(horizontal = StudioSpacing.md, vertical = 7.dp),
                                        horizontalArrangement = Arrangement.spacedBy(StudioSpacing.md)
                                    ) {
                                        colWidths.forEachIndexed { colIdx, colWidth ->
                                            val h = block.headers.getOrNull(colIdx).orEmpty()
                                            val hSpan = remember(h, ext.linkAccent, ext.codeBg, onOpenUrl != null) {
                                                parseInlineSpans(h, ext.linkAccent, ext.codeBg, onOpenUrl)
                                            }
                                            Text(
                                                text = hSpan,
                                                fontSize = 12.sp,
                                                fontWeight = FontWeight.Bold,
                                                color = cs.onSurface,
                                                modifier = Modifier.width(colWidth)
                                            )
                                        }
                                    }
                                    HorizontalDivider(color = ext.hairline, thickness = StudioBorders.hairline)
                                    block.rows.forEachIndexed { idx, row ->
                                        Row(
                                            modifier = Modifier.padding(horizontal = StudioSpacing.md, vertical = 6.dp),
                                            horizontalArrangement = Arrangement.spacedBy(StudioSpacing.md)
                                        ) {
                                            colWidths.forEachIndexed { colIdx, colWidth ->
                                                val cell = row.getOrNull(colIdx).orEmpty()
                                                val cellSpan = remember(cell, ext.linkAccent, ext.codeBg, onOpenUrl != null) {
                                                    parseInlineSpans(cell, ext.linkAccent, ext.codeBg, onOpenUrl)
                                                }
                                                Text(
                                                    text = cellSpan,
                                                    fontSize = 12.sp,
                                                    lineHeight = 17.5.sp,
                                                    color = cs.onSurface,
                                                    modifier = Modifier.width(colWidth)
                                                )
                                            }
                                        }
                                        if (idx < block.rows.lastIndex) {
                                            HorizontalDivider(color = ext.hairline.copy(alpha = 0.45f), thickness = 0.5.dp)
                                        }
                                    }
                                }
                            }
                        }
                    }

                    is MdBlock.ImageBlock -> {
                        MarkdownImagePrivacyCard(
                            block = block,
                            clickToLoadExternalImages = clickToLoadExternalImages,
                            onOpenUrl = onOpenUrl
                        )
                    }

                    is MdBlock.AgentEmbed -> {
                        InlineAgentEmbedCard(
                            block = block,
                            onCopy = onCopy,
                            onExpandCode = onExpandCode
                        )
                    }

                    is MdBlock.AutomationCard -> {
                        InlineAutomationActionCard(
                            block = block,
                            onToggle = onToggleAutomation,
                            onRunNow = onRunAutomationNow
                        )
                    }

                    MdBlock.Rule -> {
                        HorizontalDivider(color = ext.hairline, modifier = Modifier.padding(vertical = StudioSpacing.xs))
                    }

                    else -> Unit
                }
                }
            }
        }
    }
}

@Composable
private fun MarkdownImagePrivacyCard(
    block: MdBlock.ImageBlock,
    clickToLoadExternalImages: Boolean,
    onOpenUrl: ((String) -> Unit)?
) {
    val cs = MaterialTheme.colorScheme
    val ext = LocalAgentColors
    val isExternal = block.externalHost != null
    var allowLoad by remember(block.url, clickToLoadExternalImages) {
        mutableStateOf(!isExternal || !clickToLoadExternalImages)
    }
    var loadedBitmap by remember(block.url) { mutableStateOf<android.graphics.Bitmap?>(null) }
    var loadError by remember(block.url) { mutableStateOf<String?>(null) }

    LaunchedEffect(block.url, allowLoad) {
        if (!allowLoad) return@LaunchedEffect
        val res = withContext(Dispatchers.IO) {
            runCatching {
                if (!isExternal) {
                    val file = File(block.url.removePrefix("file://"))
                    if (file.exists() && file.isFile) BitmapFactory.decodeFile(file.absolutePath) else null
                } else {
                    val conn = (URL(block.url).openConnection() as HttpURLConnection).apply {
                        connectTimeout = 8_000
                        readTimeout = 10_000
                        instanceFollowRedirects = false
                    }
                    conn.inputStream.use { stream ->
                        val bytes = stream.readBytes()
                        if (bytes.size <= 4 * 1024 * 1024) BitmapFactory.decodeByteArray(bytes, 0, bytes.size) else null
                    }
                }
            }
        }
        loadedBitmap = res.getOrNull()
        loadError = if (loadedBitmap == null) res.exceptionOrNull()?.message ?: "Image unavailable" else null
    }

    DisableSelection {
        Surface(
            color = cs.surfaceVariant.copy(alpha = 0.4f),
            shape = RoundedCornerShape(StudioRadii.md),
            modifier = Modifier
                .fillMaxWidth()
                .border(StudioBorders.hairline, ext.hairline, RoundedCornerShape(StudioRadii.md))
        ) {
            if (!allowLoad && isExternal) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            block.alt.ifBlank { "External image" },
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = cs.onSurface
                        )
                        Text(
                            "Host: ${block.externalHost} · Tap Load to fetch",
                            fontSize = 10.5.sp,
                            color = cs.onSurfaceVariant
                        )
                    }
                    OutlinedButton(
                        onClick = { allowLoad = true },
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)
                    ) {
                        Text("Load", fontSize = 11.sp)
                    }
                    if (onOpenUrl != null) {
                        Text(
                            "Open",
                            fontSize = 11.sp,
                            color = ext.linkAccent,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.clickable { onOpenUrl(block.url) }
                        )
                    }
                }
            } else if (loadedBitmap != null) {
                Column(modifier = Modifier.padding(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Image(
                        bitmap = loadedBitmap!!.asImageBitmap(),
                        contentDescription = block.alt.ifBlank { "Image" },
                        contentScale = ContentScale.Fit,
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 80.dp, max = 260.dp)
                    )
                    if (block.alt.isNotBlank()) {
                        Text(block.alt, fontSize = 10.5.sp, color = cs.onSurfaceVariant)
                    }
                }
            } else {
                Text(
                    loadError ?: "Loading image…",
                    fontSize = 11.sp,
                    color = cs.onSurfaceVariant,
                    modifier = Modifier.padding(10.dp)
                )
            }
        }
    }
}

@SuppressLint("SetJavaScriptEnabled")
@Composable
private fun InlineAgentEmbedCard(
    block: MdBlock.AgentEmbed,
    onCopy: (String) -> Unit,
    onExpandCode: ((CodeArtifactPreview) -> Unit)?
) {
    val cs = MaterialTheme.colorScheme
    val ext = LocalAgentColors
    var showCode by remember(block.html) { mutableStateOf(false) }

    val cspWrappedHtml = remember(block.html) {
        val csp = "<meta http-equiv=\"Content-Security-Policy\" content=\"default-src 'none'; style-src 'unsafe-inline'; script-src 'unsafe-inline'; img-src data:;\">"
        if (block.html.contains("<head", ignoreCase = true)) {
            block.html.replaceFirst(Regex("<head[^>]*>", RegexOption.IGNORE_CASE), "$0$csp")
        } else {
            "<!doctype html><html><head><meta charset=\"utf-8\"><meta name=\"viewport\" content=\"width=device-width,initial-scale=1\">$csp<style>body{margin:8px;font-family:system-ui,sans-serif;}</style></head><body>${block.html}</body></html>"
        }
    }

    DisableSelection {
        Surface(
            color = cs.surface,
            shape = RoundedCornerShape(StudioRadii.md),
            modifier = Modifier
                .fillMaxWidth()
                .border(StudioBorders.hairline, cs.primary.copy(alpha = 0.4f), RoundedCornerShape(StudioRadii.md))
        ) {
            Column {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(cs.primaryContainer.copy(alpha = 0.28f))
                        .padding(horizontal = 10.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        block.title.ifBlank { "Interactive Widget" },
                        fontSize = 11.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = cs.onSurface,
                        modifier = Modifier.weight(1f)
                    )
                    Text(
                        if (showCode) "Preview" else "Code",
                        fontSize = 11.sp,
                        color = cs.primary,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.clickable { showCode = !showCode }
                    )
                    if (onExpandCode != null) {
                        Text(
                            "Expand",
                            fontSize = 11.sp,
                            color = ext.linkAccent,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.clickable {
                                onExpandCode(
                                    CodeArtifactPreview(
                                        title = block.title.ifBlank { "widget.html" },
                                        language = "html",
                                        content = block.html,
                                        isDiff = false
                                    )
                                )
                            }
                        )
                    }
                    Text(
                        "Copy",
                        fontSize = 11.sp,
                        color = cs.onSurfaceVariant,
                        modifier = Modifier.clickable { onCopy(block.html) }
                    )
                }
                if (showCode) {
                    Text(
                        block.html,
                        fontFamily = FontFamily.Monospace,
                        fontSize = 11.sp,
                        lineHeight = 16.sp,
                        color = cs.onSurface,
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(ext.codeBg)
                            .horizontalScroll(rememberScrollState())
                            .padding(10.dp)
                    )
                } else {
                    AndroidView(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(220.dp),
                        factory = { ctx ->
                            WebView(ctx).apply {
                                settings.javaScriptEnabled = true
                                settings.allowFileAccess = false
                                settings.allowContentAccess = false
                                settings.domStorageEnabled = false
                                webViewClient = object : WebViewClient() {
                                    override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean = true
                                    override fun shouldInterceptRequest(view: WebView?, request: WebResourceRequest?): WebResourceResponse? {
                                        val scheme = request?.url?.scheme?.lowercase().orEmpty()
                                        if (scheme == "about" || scheme == "data") return null
                                        return WebResourceResponse("text/plain", "utf-8", 403, "Blocked", emptyMap(), ByteArrayInputStream(ByteArray(0)))
                                    }
                                }
                                loadDataWithBaseURL("about:blank", cspWrappedHtml, "text/html", "utf-8", null)
                            }
                        }
                    )
                }
            }
        }
    }
}

@Composable
private fun InlineAutomationActionCard(
    block: MdBlock.AutomationCard,
    onToggle: ((routineId: String, enabled: Boolean) -> Unit)?,
    onRunNow: ((routineId: String) -> Unit)?
) {
    val cs = MaterialTheme.colorScheme
    val ext = LocalAgentColors
    var enabledState by remember(block.routineId, block.enabled) { mutableStateOf(block.enabled) }

    DisableSelection {
        Surface(
            color = cs.surfaceVariant.copy(alpha = 0.45f),
            shape = RoundedCornerShape(StudioRadii.md),
            modifier = Modifier
                .fillMaxWidth()
                .border(StudioBorders.hairline, ext.hairline, RoundedCornerShape(StudioRadii.md))
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(block.title, fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold, color = cs.onSurface)
                    Text(
                        "${block.schedule} · ${block.model.ifBlank { "Active model" }}",
                        fontSize = 11.sp,
                        color = cs.onSurfaceVariant
                    )
                }
                OutlinedButton(
                    onClick = {
                        enabledState = !enabledState
                        onToggle?.invoke(block.routineId, enabledState)
                    },
                    colors = ButtonDefaults.outlinedButtonColors(
                        contentColor = if (enabledState) ext.success else cs.onSurfaceVariant
                    ),
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)
                ) {
                    Text(if (enabledState) "Enabled" else "Enable", fontSize = 11.sp)
                }
                if (onRunNow != null) {
                    OutlinedButton(
                        onClick = { onRunNow(block.routineId) },
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)
                    ) {
                        Text("Run", fontSize = 11.sp)
                    }
                }
            }
        }
    }
}

fun parseMarkdownBlocks(raw: String): List<MdBlock> {
    val lines = raw.replace("\r\n", "\n").lines()
    val blocks = mutableListOf<MdBlock>()
    val paraBuf = mutableListOf<String>()
    var i = 0

    fun flushPara() {
        if (paraBuf.isNotEmpty()) {
            val joined = paraBuf.joinToString("\n").trim()
            if (joined.isNotEmpty()) blocks.add(MdBlock.Paragraph(joined))
            paraBuf.clear()
        }
    }

    while (i < lines.size) {
        val line = lines[i]
        val trimmed = line.trim()

        if (trimmed.startsWith("<agent-embed", ignoreCase = true)) {
            flushPara()
            val titleMatch = Regex("title\\s*=\\s*\"([^\"]+)\"", RegexOption.IGNORE_CASE).find(trimmed)
            val embedTitle = titleMatch?.groupValues?.get(1).orEmpty().ifBlank { "Interactive Widget" }
            val afterOpen = trimmed.substringAfter(">", "")
            val embedLines = mutableListOf<String>()
            if (afterOpen.contains("</agent-embed>", ignoreCase = true)) {
                embedLines.add(afterOpen.substringBefore("</agent-embed>"))
                i++
            } else {
                if (afterOpen.isNotBlank()) embedLines.add(afterOpen)
                i++
                while (i < lines.size && !lines[i].contains("</agent-embed>", ignoreCase = true)) {
                    embedLines.add(lines[i])
                    i++
                }
                if (i < lines.size) {
                    val beforeClose = lines[i].substringBefore("</agent-embed>")
                    if (beforeClose.isNotBlank()) embedLines.add(beforeClose)
                    i++
                }
            }
            blocks.add(MdBlock.AgentEmbed(embedTitle, embedLines.joinToString("\n").trim()))
            continue
        }

        if (trimmed.startsWith("[automation-card", ignoreCase = true) && trimmed.endsWith("]")) {
            flushPara()
            fun attr(key: String): String =
                Regex("$key\\s*=\\s*\"([^\"]+)\"", RegexOption.IGNORE_CASE).find(trimmed)?.groupValues?.get(1).orEmpty()
            val id = attr("id").ifBlank { "WORKSPACE_DIGEST" }
            val title = attr("title").ifBlank { id }
            val schedule = attr("schedule").ifBlank { "Every 6h" }
            val model = attr("model")
            val enabled = attr("enabled").equals("true", ignoreCase = true)
            blocks.add(MdBlock.AutomationCard(id, title, schedule, model, enabled))
            i++
            continue
        }

        val standaloneImageMatch = Regex("^!\\[([^\\]]*)\\]\\(([^)\\s]+)\\)$").matchEntire(trimmed)
        if (standaloneImageMatch != null) {
            flushPara()
            val alt = standaloneImageMatch.groupValues[1]
            val url = standaloneImageMatch.groupValues[2]
            if (!GuardrailsEngine.isLikelyTrackingPixelUrl(url)) {
                val host = GuardrailsEngine.extractExternalImageHost(url)
                blocks.add(MdBlock.ImageBlock(alt = alt, url = url, externalHost = host))
            }
            i++
            continue
        }

        // 4-backtick Antigravity Carousel: ````carousel ... <!-- slide --> ... ````
        if (trimmed.startsWith("````carousel", ignoreCase = true)) {
            flushPara()
            val slideBuf = mutableListOf<String>()
            i++
            while (i < lines.size && !lines[i].trim().startsWith("````")) {
                slideBuf.add(lines[i])
                i++
            }
            if (i < lines.size) i++
            val slides = slideBuf.joinToString("\n")
                .split(Regex("<!--\\s*slide\\s*-->", RegexOption.IGNORE_CASE))
                .map { it.trim() }
                .filter { it.isNotEmpty() }
            if (slides.isNotEmpty()) {
                blocks.add(MdBlock.CarouselBlock(slides))
            }
            continue
        }

        // Display LaTeX math: $$ ... $$ or \[ ... \]
        if (trimmed.startsWith("$$") || trimmed.startsWith("\\[")) {
            flushPara()
            val isDollar = trimmed.startsWith("$$")
            val openTok = if (isDollar) "$$" else "\\["
            val closeTok = if (isDollar) "$$" else "\\]"
            val afterOpen = trimmed.removePrefix(openTok)
            if (afterOpen.isNotBlank() && afterOpen.trimEnd().endsWith(closeTok) && (!isDollar || afterOpen.trim() != "$$")) {
                val inner = afterOpen.trimEnd().removeSuffix(closeTok).trim()
                if (inner.isNotEmpty()) blocks.add(MdBlock.MathBlock(inner))
                i++
                continue
            }
            val mathLines = mutableListOf<String>()
            if (afterOpen.isNotBlank()) mathLines.add(afterOpen)
            i++
            while (i < lines.size) {
                val cur = lines[i].trim()
                if (cur.endsWith(closeTok)) {
                    val before = cur.removeSuffix(closeTok).trim()
                    if (before.isNotEmpty()) mathLines.add(before)
                    i++
                    break
                }
                mathLines.add(lines[i])
                i++
            }
            val joinedMath = mathLines.joinToString("\n").trim()
            if (joinedMath.isNotEmpty()) blocks.add(MdBlock.MathBlock(joinedMath))
            continue
        }

        if (trimmed.startsWith("```")) {
            flushPara()
            val lang = trimmed.removePrefix("```").trim()
            val codeLines = mutableListOf<String>()
            i++
            while (i < lines.size && !lines[i].trim().startsWith("```")) {
                codeLines.add(lines[i])
                i++
            }
            if (i < lines.size) i++
            val codeBody = codeLines.joinToString("\n").trimEnd()
            if (lang.equals("agent-embed", ignoreCase = true) || lang.equals("html preview", ignoreCase = true)) {
                blocks.add(MdBlock.AgentEmbed("Interactive Preview", codeBody))
            } else {
                blocks.add(MdBlock.CodeBlock(lang, codeBody))
            }
            continue
        }

        if (trimmed.isEmpty()) {
            flushPara()
            i++
            continue
        }

        if (trimmed == "---" || trimmed == "***" || trimmed == "___") {
            flushPara()
            blocks.add(MdBlock.Rule)
            i++
            continue
        }

        val headingMatch = Regex("^(#{1,4})\\s+(.+)$").find(trimmed)
        if (headingMatch != null) {
            flushPara()
            blocks.add(MdBlock.Heading(headingMatch.groupValues[1].length, headingMatch.groupValues[2].trim()))
            i++
            continue
        }

        if (trimmed.startsWith("|") && trimmed.endsWith("|") && i + 1 < lines.size && isTableSeparator(lines[i + 1].trim())) {
            flushPara()
            val headers = splitTableRow(trimmed)
            i += 2
            val rows = mutableListOf<List<String>>()
            while (i < lines.size && lines[i].trim().startsWith("|") && lines[i].trim().contains("|")) {
                rows.add(splitTableRow(lines[i].trim()))
                i++
            }
            blocks.add(MdBlock.Table(headers, rows))
            continue
        }

        if (trimmed.startsWith("> ") || trimmed == ">") {
            flushPara()
            val qLines = mutableListOf<String>()
            while (i < lines.size && lines[i].trim().startsWith(">")) {
                qLines.add(lines[i].trim().removePrefix(">").trim())
                i++
            }
            val firstLine = qLines.firstOrNull().orEmpty()
            val alertMatch = Regex("^\\[!(NOTE|TIP|IMPORTANT|WARNING|CAUTION)]\\s*(.*)$", RegexOption.IGNORE_CASE).matchEntire(firstLine)
            if (alertMatch != null) {
                val kind = alertMatch.groupValues[1].uppercase()
                val firstRemainder = alertMatch.groupValues[2].trim()
                val bodyLines = buildList {
                    if (firstRemainder.isNotEmpty()) add(firstRemainder)
                    addAll(qLines.drop(1))
                }
                blocks.add(MdBlock.AlertBlock(kind = kind, body = bodyLines.joinToString("\n").trim()))
            } else {
                blocks.add(MdBlock.BlockQuote(qLines.joinToString("\n")))
            }
            continue
        }

        val leadingSpaces = line.takeWhile { it == ' ' || it == '\t' }.sumOf { if (it == '\t') 2 else 1 }
        val indentLevel = (leadingSpaces / 2).coerceIn(0, 6)

        val taskMatch = Regex("^[-*]\\s+\\[([ xX])]\\s+(.+)$").find(trimmed)
        if (taskMatch != null) {
            flushPara()
            val isChecked = taskMatch.groupValues[1].equals("x", ignoreCase = true)
            blocks.add(MdBlock.BulletItem("•", taskMatch.groupValues[2], checked = isChecked, indentLevel = indentLevel))
            i++
            continue
        }

        val bulletMatch = Regex("^[-*•]\\s+(.+)$").find(trimmed)
        if (bulletMatch != null) {
            flushPara()
            blocks.add(MdBlock.BulletItem("•", bulletMatch.groupValues[1], indentLevel = indentLevel))
            i++
            continue
        }
        val numMatch = Regex("^(\\d+\\.)\\s+(.+)$").find(trimmed)
        if (numMatch != null) {
            flushPara()
            blocks.add(MdBlock.BulletItem(numMatch.groupValues[1], numMatch.groupValues[2], indentLevel = indentLevel))
            i++
            continue
        }

        paraBuf.add(line)
        i++
    }
    flushPara()
    return blocks
}

private fun isTableSeparator(line: String): Boolean {
    if (!line.startsWith("|") || !line.contains("-")) return false
    val stripped = line.replace("|", "").replace("-", "").replace(":", "").replace(" ", "")
    return stripped.isEmpty()
}

internal fun splitTableRow(line: String): List<String> {
    val trimmed = line.trim().removePrefix("|")
    val inner = if (trimmed.endsWith("|") && !trimmed.endsWith("\\|")) trimmed.dropLast(1) else trimmed
    val cells = mutableListOf<String>()
    val current = StringBuilder()
    var i = 0
    while (i < inner.length) {
        val ch = inner[i]
        if (ch == '\\' && i + 1 < inner.length && inner[i + 1] == '|') {
            current.append('|')
            i += 2
        } else if (ch == '|') {
            cells.add(current.toString().trim())
            current.clear()
            i++
        } else {
            current.append(ch)
            i++
        }
    }
    cells.add(current.toString().trim())
    return cells
}

fun parseInlineSpans(
    text: String,
    accentColor: Color,
    codeBg: Color,
    onOpenUrl: ((String) -> Unit)?
): AnnotatedString = buildAnnotatedString {
    val linkStyle = TextLinkStyles(
        style = SpanStyle(
            color = accentColor,
            textDecoration = TextDecoration.Underline,
            fontWeight = FontWeight.Medium
        )
    )
    var i = 0
    while (i < text.length) {
        // Escaped literal dollar: \$ -> $
        if (text.startsWith("\\$", i)) {
            append('$')
            i += 2
            continue
        }
        // Inline LaTeX math: \( ... \)
        if (text.startsWith("\\(", i)) {
            val close = text.indexOf("\\)", i + 2)
            if (close > i + 2) {
                val formatted = OfflineLatexFormatter.formatLatexToUnicode(text.substring(i + 2, close))
                withStyle(
                    SpanStyle(
                        fontFamily = FontFamily.Serif,
                        fontStyle = FontStyle.Italic,
                        background = codeBg.copy(alpha = 0.55f),
                        color = accentColor
                    )
                ) {
                    append(" $formatted ")
                }
                i = close + 2
                continue
            }
        }
        // Inline LaTeX math: $ ... $ (guarded against currency like $100)
        if (text[i] == '$') {
            val mathMatch = OfflineLatexFormatter.tryMatchInlineDollarMath(text, i)
            if (mathMatch != null) {
                val (endExclusive, inner) = mathMatch
                val formatted = OfflineLatexFormatter.formatLatexToUnicode(inner)
                withStyle(
                    SpanStyle(
                        fontFamily = FontFamily.Serif,
                        fontStyle = FontStyle.Italic,
                        background = codeBg.copy(alpha = 0.55f),
                        color = accentColor
                    )
                ) {
                    append(" $formatted ")
                }
                i = endExclusive
                continue
            }
        }
        // Inline code: `code`
        if (text[i] == '`') {
            val end = text.indexOf('`', i + 1)
            if (end > i + 1) {
                withStyle(
                    SpanStyle(
                        fontFamily = FontFamily.Monospace,
                        background = codeBg,
                        color = accentColor,
                        fontSize = 13.sp
                    )
                ) {
                    append(" ${text.substring(i + 1, end)} ")
                }
                i = end + 1
                continue
            }
        }
        // Strikethrough: ~~text~~
        if (text.startsWith("~~", i)) {
            val end = text.indexOf("~~", i + 2)
            if (end > i + 2) {
                withStyle(SpanStyle(textDecoration = TextDecoration.LineThrough)) {
                    append(text.substring(i + 2, end))
                }
                i = end + 2
                continue
            }
        }
        // Bold: **text**
        if (text.startsWith("**", i)) {
            val end = text.indexOf("**", i + 2)
            if (end > i + 2) {
                withStyle(SpanStyle(fontWeight = FontWeight.Bold)) {
                    append(text.substring(i + 2, end))
                }
                i = end + 2
                continue
            }
        }
        // Italic: *text*
        if (text[i] == '*' && !text.startsWith("**", i)) {
            val end = text.indexOf('*', i + 1)
            if (end > i + 1) {
                withStyle(SpanStyle(fontStyle = FontStyle.Italic)) {
                    append(text.substring(i + 1, end))
                }
                i = end + 1
                continue
            }
        }
        // Markdown link: [label](url)
        if (text[i] == '[') {
            val closeBracket = text.indexOf("](", i + 1)
            val closeParen = if (closeBracket > 0) text.indexOf(')', closeBracket + 2) else -1
            if (closeBracket > i + 1 && closeParen > closeBracket + 2) {
                val label = text.substring(i + 1, closeBracket)
                val url = text.substring(closeBracket + 2, closeParen).trim()
                if (onOpenUrl != null && (url.startsWith("http://") || url.startsWith("https://"))) {
                    withLink(LinkAnnotation.Clickable(tag = "url", styles = linkStyle) { onOpenUrl(url) }) {
                        append(label)
                    }
                } else {
                    withStyle(SpanStyle(color = accentColor, textDecoration = TextDecoration.Underline, fontWeight = FontWeight.Medium)) {
                        append(label)
                    }
                }
                i = closeParen + 1
                continue
            }
        }
        // Bare URL: https://... or http://...
        if (text.startsWith("https://", i) || text.startsWith("http://", i)) {
            var end = i
            while (end < text.length && !text[end].isWhitespace() && text[end] !in ")]>,") {
                end++
            }
            val url = text.substring(i, end).trimEnd('.', ';', ':')
            if (onOpenUrl != null && url.length > 10) {
                withLink(LinkAnnotation.Clickable(tag = "url", styles = linkStyle) { onOpenUrl(url) }) {
                    append(url)
                }
                i += url.length
                continue
            }
        }
        append(text[i])
        i++
    }
}

/**
 * Strips Markdown formatting (fenced code blocks, links, headers, inline backticks, emphasis)
 * so Android TextToSpeech reads assistant replies cleanly without spelling out punctuation.
 */
fun stripMarkdownForSpeech(markdown: String): String {
    if (markdown.isBlank()) return ""
    return markdown
        .replace(Regex("```[\\s\\S]*?```"), " Code snippet omitted. ")
        .replace(Regex("!\\[[^\\]]*\\]\\([^)]*\\)"), "")
        .replace(Regex("\\[([^\\]]+)\\]\\([^)]*\\)"), "$1")
        .replace(Regex("`([^`]+)`"), "$1")
        .replace(Regex("(?m)^#{1,6}\\s+"), "")
        .replace(Regex("(?m)^\\s*>\\s?"), "")
        .replace(Regex("[*~]+"), "")
        .replace(Regex("(?<![A-Za-z0-9])_+|_+(?![A-Za-z0-9])"), "")
        .replace(Regex("\\s+"), " ")
        .trim()
        .take(3_600)
}
