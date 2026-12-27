package com.localagent.app.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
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
import com.localagent.app.ui.theme.LocalAgentColors

private sealed class MdBlock {
    data class Heading(val level: Int, val text: String) : MdBlock()
    data class Paragraph(val text: String) : MdBlock()
    data class BulletItem(val bullet: String, val text: String) : MdBlock()
    data class BlockQuote(val text: String) : MdBlock()
    data class CodeBlock(val lang: String, val code: String) : MdBlock()
    data class Table(val headers: List<String>, val rows: List<List<String>>) : MdBlock()
    data object Rule : MdBlock()
}

/**
 * Zero-dependency Jetpack Compose Markdown Renderer with:
 * - Native text highlight-to-copy (`SelectionContainer`)
 * - Clickable `[Title](https://...)` and bare `https://...` links routing into the in-chat Browser overlay
 * - Wide non-clipping GFM pipe tables, headings, lists, blockquotes, unified diffs, and copyable code fences
 */
@Composable
fun MarkdownRenderer(
    markdown: String,
    onCopy: (String) -> Unit,
    onOpenUrl: ((String) -> Unit)? = null,
    onExpandCode: ((CodeArtifactPreview) -> Unit)? = null,
    textColor: Color = MaterialTheme.colorScheme.onBackground,
    modifier: Modifier = Modifier
) {
    val cs = MaterialTheme.colorScheme
    val ext = LocalAgentColors
    val blocks = remember(markdown) { parseMarkdownBlocks(markdown) }

    SelectionContainer {
        Column(
            modifier = modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(7.dp)
        ) {
            blocks.forEach { block ->
                when (block) {
                    is MdBlock.Heading -> {
                        val fontSize = when (block.level) {
                            1 -> 20.sp
                            2 -> 17.5.sp
                            3 -> 16.sp
                            else -> 15.sp
                        }
                        Text(
                            text = parseInlineSpans(block.text, ext.linkAccent, ext.codeBg, onOpenUrl),
                            fontSize = fontSize,
                            fontWeight = FontWeight.SemiBold,
                            letterSpacing = (-0.2).sp,
                            color = textColor,
                            lineHeight = (fontSize.value + 6f).sp,
                            modifier = Modifier.padding(top = 6.dp)
                        )
                    }

                    is MdBlock.Paragraph -> {
                        Text(
                            text = parseInlineSpans(block.text, ext.linkAccent, ext.codeBg, onOpenUrl),
                            fontSize = 15.sp,
                            lineHeight = 23.sp,
                            color = textColor
                        )
                    }

                    is MdBlock.BulletItem -> {
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(start = 6.dp),
                            verticalAlignment = Alignment.Top
                        ) {
                            Text(
                                text = block.bullet,
                                fontSize = 14.5.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = cs.primary,
                                modifier = Modifier.widthIn(min = 18.dp)
                            )
                            Text(
                                text = parseInlineSpans(block.text, ext.linkAccent, ext.codeBg, onOpenUrl),
                                fontSize = 15.sp,
                                lineHeight = 22.5.sp,
                                color = textColor,
                                modifier = Modifier.weight(1f)
                            )
                        }
                    }

                    is MdBlock.BlockQuote -> {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .background(cs.surfaceVariant.copy(alpha = 0.4f), RoundedCornerShape(10.dp))
                                .padding(vertical = 8.dp, horizontal = 12.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .width(3.dp)
                                    .heightIn(min = 20.dp)
                                    .background(cs.primary, RoundedCornerShape(2.dp))
                            )
                            Spacer(Modifier.width(10.dp))
                            Text(
                                text = parseInlineSpans(block.text, ext.linkAccent, ext.codeBg, onOpenUrl),
                                fontSize = 14.sp,
                                lineHeight = 21.sp,
                                color = cs.onSurfaceVariant,
                                fontStyle = FontStyle.Italic
                            )
                        }
                    }

                    is MdBlock.CodeBlock -> {
                        if (block.lang.equals("diff", ignoreCase = true)) {
                            UnifiedDiffCard(diffText = block.code, title = "diff", onCopy = onCopy, onExpand = onExpandCode)
                        } else {
                            Surface(
                                color = ext.codeBg,
                                shape = RoundedCornerShape(12.dp),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .border(0.75.dp, ext.hairline, RoundedCornerShape(12.dp))
                            ) {
                                Column {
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
                        Surface(
                            color = cs.surfaceVariant.copy(alpha = 0.28f),
                            shape = RoundedCornerShape(10.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .border(0.75.dp, ext.hairline, RoundedCornerShape(10.dp))
                        ) {
                            Column(modifier = Modifier.horizontalScroll(rememberScrollState())) {
                                Row(
                                    modifier = Modifier
                                        .background(cs.surfaceVariant.copy(alpha = 0.65f))
                                        .padding(horizontal = 12.dp, vertical = 7.dp),
                                    horizontalArrangement = Arrangement.spacedBy(16.dp)
                                ) {
                                    block.headers.forEach { h ->
                                        Text(
                                            text = parseInlineSpans(h, cs.primary, ext.codeBg, onOpenUrl),
                                            fontSize = 12.sp,
                                            fontWeight = FontWeight.Bold,
                                            color = cs.onSurface,
                                            modifier = Modifier.widthIn(min = 120.dp, max = 280.dp)
                                        )
                                    }
                                }
                                HorizontalDivider(color = ext.hairline, thickness = 0.75.dp)
                                block.rows.forEachIndexed { idx, row ->
                                    Row(
                                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                                        horizontalArrangement = Arrangement.spacedBy(16.dp)
                                    ) {
                                        row.forEach { cell ->
                                            Text(
                                                text = parseInlineSpans(cell, cs.primary, ext.codeBg, onOpenUrl),
                                                fontSize = 12.sp,
                                                lineHeight = 17.5.sp,
                                                color = cs.onSurface,
                                                modifier = Modifier.widthIn(min = 120.dp, max = 280.dp)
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

                    MdBlock.Rule -> {
                        HorizontalDivider(color = ext.hairline, modifier = Modifier.padding(vertical = 4.dp))
                    }
                }
            }
        }
    }
}

private fun parseMarkdownBlocks(raw: String): List<MdBlock> {
    val lines = raw.lines()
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
            blocks.add(MdBlock.CodeBlock(lang, codeLines.joinToString("\n").trimEnd()))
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

        if (trimmed.startsWith("> ")) {
            flushPara()
            val qLines = mutableListOf<String>()
            while (i < lines.size && lines[i].trim().startsWith(">")) {
                qLines.add(lines[i].trim().removePrefix(">").trim())
                i++
            }
            blocks.add(MdBlock.BlockQuote(qLines.joinToString("\n")))
            continue
        }

        val bulletMatch = Regex("^[-*•]\\s+(.+)$").find(trimmed)
        if (bulletMatch != null) {
            flushPara()
            blocks.add(MdBlock.BulletItem("•", bulletMatch.groupValues[1]))
            i++
            continue
        }
        val numMatch = Regex("^(\\d+\\.)\\s+(.+)$").find(trimmed)
        if (numMatch != null) {
            flushPara()
            blocks.add(MdBlock.BulletItem(numMatch.groupValues[1], numMatch.groupValues[2]))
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

private fun splitTableRow(line: String): List<String> =
    line.trim().removePrefix("|").removeSuffix("|").split("|").map { it.trim() }

private fun parseInlineSpans(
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
