package com.localagent.app.ui.components

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context

/**
 * Formats Markdown responses for Android clipboard copy/paste so both:
 * 1) Plain-text targets (Notepad, SMS, plain editors) preserve clear paragraph spacing,
 *    headings, bullet/numbered list hierarchy, readable tables, and code indentation.
 * 2) Rich-text targets (Microsoft Word, Google Docs, Gmail, email clients) receive clean
 *    semantic HTML via [ClipData.newHtmlText].
 */
object ClipboardFormatter {

    fun copyFormattedMarkdown(context: Context, label: String, markdown: String) {
        val cm = context.getSystemService(ClipboardManager::class.java) ?: return
        val plain = formatPlainText(markdown)
        val html = formatHtml(markdown)
        cm.setPrimaryClip(ClipData.newHtmlText(label, plain, html))
    }

    fun copyRawCode(context: Context, label: String, code: String) {
        val cm = context.getSystemService(ClipboardManager::class.java) ?: return
        cm.setPrimaryClip(ClipData.newPlainText(label, code))
    }

    /**
     * Converts Markdown to well-structured plain text with reliable blank-line separation
     * between headings, paragraphs, list groups, blockquotes, tables, and code blocks.
     */
    fun formatPlainText(markdown: String): String {
        val normalized = markdown.replace("\r\n", "\n").replace("\r", "\n").trim()
        if (normalized.isEmpty()) return ""
        val blocks = parseMarkdownBlocks(normalized)
        if (blocks.isEmpty()) return normalized

        val sb = StringBuilder()
        var prevWasBullet = false

        blocks.forEachIndexed { idx, block ->
            val isBullet = block is MdBlock.BulletItem
            if (idx > 0) {
                if (isBullet && prevWasBullet) {
                    sb.append('\n')
                } else {
                    sb.append("\n\n")
                }
            }

            when (block) {
                is MdBlock.Heading -> {
                    sb.append(stripInlineMarkdownForPlainText(block.text))
                }
                is MdBlock.Paragraph -> {
                    val lines = block.text.lines().map { stripInlineMarkdownForPlainText(it) }
                    sb.append(lines.joinToString("\n"))
                }
                is MdBlock.BulletItem -> {
                    val indent = "  ".repeat(block.indentLevel.coerceIn(0, 6))
                    val marker = when (block.checked) {
                        true -> "[x]"
                        false -> "[ ]"
                        null -> block.bullet
                    }
                    sb.append(indent).append(marker).append(' ')
                    sb.append(stripInlineMarkdownForPlainText(block.text))
                }
                is MdBlock.BlockQuote -> {
                    val qLines = block.text.lines().map { "> ${stripInlineMarkdownForPlainText(it)}" }
                    sb.append(qLines.joinToString("\n"))
                }
                is MdBlock.AlertBlock -> {
                    sb.append("[${block.kind}] ").append(stripInlineMarkdownForPlainText(block.body))
                }
                is MdBlock.CarouselBlock -> {
                    val slideTexts = block.slides.mapIndexed { sIdx, sl ->
                        "--- Slide ${sIdx + 1}/${block.slides.size} ---\n${formatPlainText(sl)}"
                    }
                    sb.append(slideTexts.joinToString("\n\n"))
                }
                is MdBlock.MathBlock -> {
                    sb.append(OfflineLatexFormatter.formatLatexToUnicode(block.latex))
                }
                is MdBlock.CodeBlock -> {
                    val header = block.lang.trim()
                    if (header.isNotEmpty()) {
                        sb.append("```").append(header).append('\n')
                    } else {
                        sb.append("```\n")
                    }
                    sb.append(block.code)
                    sb.append("\n```")
                }
                is MdBlock.Table -> {
                    sb.append(formatTablePlainText(block))
                }
                is MdBlock.ImageBlock -> {
                    sb.append("[Image: ${block.alt.ifBlank { block.url }}] (${block.url})")
                }
                is MdBlock.AgentEmbed -> {
                    sb.append("[Interactive Widget: ${block.title}]")
                }
                is MdBlock.AutomationCard -> {
                    sb.append("[Automation: ${block.title} · ${block.schedule} · ${if (block.enabled) "Enabled" else "Paused"}]")
                }
                MdBlock.Rule -> {
                    sb.append("---")
                }
            }
            prevWasBullet = isBullet
        }
        return sb.toString().trimEnd()
    }

    /**
     * Converts Markdown into clean semantic HTML suitable for [ClipData.newHtmlText]
     * (pasting into Microsoft Word, Google Docs, Gmail, and rich-text editors).
     */
    fun formatHtml(markdown: String): String {
        val normalized = markdown.replace("\r\n", "\n").replace("\r", "\n").trim()
        if (normalized.isEmpty()) return ""
        val blocks = parseMarkdownBlocks(normalized)
        if (blocks.isEmpty()) return "<p>${escapeHtml(normalized).replace("\n", "<br/>")}</p>"

        val sb = StringBuilder()
        var i = 0
        while (i < blocks.size) {
            when (val block = blocks[i]) {
                is MdBlock.Heading -> {
                    val level = block.level.coerceIn(1, 4)
                    sb.append("<h").append(level).append('>')
                    sb.append(formatInlineHtml(block.text))
                    sb.append("</h").append(level).append(">\n")
                    i++
                }
                is MdBlock.Paragraph -> {
                    sb.append("<p>")
                    sb.append(block.text.lines().joinToString("<br/>") { formatInlineHtml(it) })
                    sb.append("</p>\n")
                    i++
                }
                is MdBlock.BulletItem -> {
                    val isOrdered = block.checked == null && block.bullet.endsWith(".")
                    val tag = if (isOrdered) "ol" else "ul"
                    sb.append('<').append(tag).append(">\n")
                    while (i < blocks.size) {
                        val next = blocks[i] as? MdBlock.BulletItem ?: break
                        val nextOrdered = next.checked == null && next.bullet.endsWith(".")
                        if (nextOrdered != isOrdered) break
                        val checkPrefix = when (next.checked) {
                            true -> "&#9745; "
                            false -> "&#9744; "
                            null -> ""
                        }
                        val marginAttr = if (next.indentLevel > 0) {
                            " style=\"margin-left:${next.indentLevel * 18}px\""
                        } else ""
                        sb.append("<li").append(marginAttr).append('>')
                        sb.append(checkPrefix).append(formatInlineHtml(next.text))
                        sb.append("</li>\n")
                        i++
                    }
                    sb.append("</").append(tag).append(">\n")
                }
                is MdBlock.BlockQuote -> {
                    sb.append("<blockquote><p>")
                    sb.append(block.text.lines().joinToString("<br/>") { formatInlineHtml(it) })
                    sb.append("</p></blockquote>\n")
                    i++
                }
                is MdBlock.AlertBlock -> {
                    sb.append("<blockquote><p><strong>[").append(escapeHtml(block.kind)).append("]</strong> ")
                    sb.append(block.body.lines().joinToString("<br/>") { formatInlineHtml(it) })
                    sb.append("</p></blockquote>\n")
                    i++
                }
                is MdBlock.CarouselBlock -> {
                    block.slides.forEachIndexed { sIdx, sl ->
                        sb.append("<div><p><strong>Slide ${sIdx + 1}/${block.slides.size}</strong></p>")
                        sb.append(formatHtml(sl))
                        sb.append("</div>\n")
                    }
                    i++
                }
                is MdBlock.MathBlock -> {
                    sb.append("<pre><code>").append(escapeHtml(OfflineLatexFormatter.formatLatexToUnicode(block.latex))).append("</code></pre>\n")
                    i++
                }
                is MdBlock.CodeBlock -> {
                    sb.append("<pre><code>")
                    sb.append(escapeHtml(block.code))
                    sb.append("</code></pre>\n")
                    i++
                }
                is MdBlock.Table -> {
                    sb.append("<table><thead><tr>")
                    block.headers.forEach { h ->
                        sb.append("<th>").append(formatInlineHtml(h)).append("</th>")
                    }
                    sb.append("</tr></thead><tbody>")
                    block.rows.forEach { row ->
                        sb.append("<tr>")
                        val colCount = maxOf(block.headers.size, row.size)
                        for (c in 0 until colCount) {
                            sb.append("<td>").append(formatInlineHtml(row.getOrNull(c).orEmpty())).append("</td>")
                        }
                        sb.append("</tr>")
                    }
                    sb.append("</tbody></table>\n")
                    i++
                }
                is MdBlock.ImageBlock -> {
                    sb.append("<p><em>Image: ").append(escapeHtml(block.alt.ifBlank { block.url }))
                        .append("</em> (").append(escapeHtml(block.url)).append(")</p>\n")
                    i++
                }
                is MdBlock.AgentEmbed -> {
                    sb.append("<p><strong>Interactive Widget: ")
                        .append(escapeHtml(block.title)).append("</strong></p>\n")
                    i++
                }
                is MdBlock.AutomationCard -> {
                    sb.append("<p><strong>Automation: ")
                        .append(escapeHtml(block.title)).append("</strong> (")
                        .append(escapeHtml(block.schedule)).append(")</p>\n")
                    i++
                }
                MdBlock.Rule -> {
                    sb.append("<hr/>\n")
                    i++
                }
            }
        }
        return sb.toString().trimEnd()
    }

    internal fun formatTablePlainText(table: MdBlock.Table): String {
        val cleanHeaders = table.headers.map { stripInlineMarkdownForPlainText(it) }
        val cleanRows = table.rows.map { r -> r.map { stripInlineMarkdownForPlainText(it) } }
        val colCount = maxOf(cleanHeaders.size, cleanRows.maxOfOrNull { it.size } ?: 0)
        if (colCount == 0) return ""
        val widths = List(colCount) { col ->
            maxOf(
                cleanHeaders.getOrNull(col)?.length ?: 0,
                cleanRows.maxOfOrNull { it.getOrNull(col)?.length ?: 0 } ?: 0,
                3
            )
        }
        val sb = StringBuilder()
        if (cleanHeaders.isNotEmpty()) {
            sb.appendLine(formatTableRowPlain(cleanHeaders, widths))
            sb.appendLine(widths.joinToString(" | ") { "-".repeat(it) })
        }
        cleanRows.forEachIndexed { idx, row ->
            sb.append(formatTableRowPlain(row, widths))
            if (idx < cleanRows.lastIndex) sb.append('\n')
        }
        return sb.toString().trimEnd()
    }

    private fun formatTableRowPlain(cells: List<String>, widths: List<Int>): String =
        widths.indices.joinToString(" | ") { col ->
            cells.getOrNull(col).orEmpty().padEnd(widths[col])
        }.trimEnd()

    private fun stripInlineMarkdownForPlainText(text: String): String {
        val sb = StringBuilder()
        var i = 0
        while (i < text.length) {
            if (text[i] == '`') {
                val end = text.indexOf('`', i + 1)
                if (end > i + 1) {
                    sb.append(text.substring(i + 1, end))
                    i = end + 1
                    continue
                }
            }
            if (text.startsWith("~~", i)) {
                val end = text.indexOf("~~", i + 2)
                if (end > i + 2) {
                    sb.append(text.substring(i + 2, end))
                    i = end + 2
                    continue
                }
            }
            if (text.startsWith("**", i)) {
                val end = text.indexOf("**", i + 2)
                if (end > i + 2) {
                    sb.append(stripInlineMarkdownForPlainText(text.substring(i + 2, end)))
                    i = end + 2
                    continue
                }
            }
            if (text[i] == '*' && !text.startsWith("**", i)) {
                val end = text.indexOf('*', i + 1)
                if (end > i + 1) {
                    sb.append(stripInlineMarkdownForPlainText(text.substring(i + 1, end)))
                    i = end + 1
                    continue
                }
            }
            if (text[i] == '[') {
                val closeBracket = text.indexOf("](", i + 1)
                val closeParen = if (closeBracket > 0) text.indexOf(')', closeBracket + 2) else -1
                if (closeBracket > i + 1 && closeParen > closeBracket + 2) {
                    val label = text.substring(i + 1, closeBracket)
                    val url = text.substring(closeBracket + 2, closeParen).trim()
                    if (url.startsWith("http://") || url.startsWith("https://")) {
                        sb.append(label).append(" (").append(url).append(')')
                    } else {
                        sb.append(label)
                    }
                    i = closeParen + 1
                    continue
                }
            }
            sb.append(text[i])
            i++
        }
        return sb.toString()
    }

    private fun formatInlineHtml(text: String): String {
        val sb = StringBuilder()
        var i = 0
        while (i < text.length) {
            if (text[i] == '`') {
                val end = text.indexOf('`', i + 1)
                if (end > i + 1) {
                    sb.append("<code>").append(escapeHtml(text.substring(i + 1, end))).append("</code>")
                    i = end + 1
                    continue
                }
            }
            if (text.startsWith("~~", i)) {
                val end = text.indexOf("~~", i + 2)
                if (end > i + 2) {
                    sb.append("<s>").append(formatInlineHtml(text.substring(i + 2, end))).append("</s>")
                    i = end + 2
                    continue
                }
            }
            if (text.startsWith("**", i)) {
                val end = text.indexOf("**", i + 2)
                if (end > i + 2) {
                    sb.append("<strong>").append(formatInlineHtml(text.substring(i + 2, end))).append("</strong>")
                    i = end + 2
                    continue
                }
            }
            if (text[i] == '*' && !text.startsWith("**", i)) {
                val end = text.indexOf('*', i + 1)
                if (end > i + 1) {
                    sb.append("<em>").append(formatInlineHtml(text.substring(i + 1, end))).append("</em>")
                    i = end + 1
                    continue
                }
            }
            if (text[i] == '[') {
                val closeBracket = text.indexOf("](", i + 1)
                val closeParen = if (closeBracket > 0) text.indexOf(')', closeBracket + 2) else -1
                if (closeBracket > i + 1 && closeParen > closeBracket + 2) {
                    val label = text.substring(i + 1, closeBracket)
                    val url = text.substring(closeBracket + 2, closeParen).trim()
                    if (url.startsWith("http://") || url.startsWith("https://")) {
                        sb.append("<a href=\"").append(escapeHtml(url)).append("\">")
                            .append(formatInlineHtml(label)).append("</a>")
                    } else {
                        sb.append(formatInlineHtml(label))
                    }
                    i = closeParen + 1
                    continue
                }
            }
            sb.append(escapeHtmlChar(text[i]))
            i++
        }
        return sb.toString()
    }

    private fun escapeHtml(raw: String): String {
        val sb = StringBuilder(raw.length + 16)
        for (ch in raw) sb.append(escapeHtmlChar(ch))
        return sb.toString()
    }

    private fun escapeHtmlChar(ch: Char): String = when (ch) {
        '&' -> "&amp;"
        '<' -> "&lt;"
        '>' -> "&gt;"
        '"' -> "&quot;"
        else -> ch.toString()
    }
}
