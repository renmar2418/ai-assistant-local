package com.localagent.app.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.DisableSelection
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.localagent.app.ui.designsystem.StudioBorders
import com.localagent.app.ui.designsystem.StudioRadii
import com.localagent.app.ui.theme.LocalAgentColors
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.sin

/**
 * v1.4.14 Pillar 4 — 100% Offline LaTeX Math & Mermaid Vector Diagram Engine (Zero external CDN calls!).
 */
object OfflineLatexFormatter {

    private val SYMBOL_MAP = linkedMapOf(
        "\\alpha" to "α", "\\beta" to "β", "\\gamma" to "γ", "\\delta" to "δ",
        "\\epsilon" to "ε", "\\varepsilon" to "ε", "\\zeta" to "ζ", "\\eta" to "η",
        "\\theta" to "θ", "\\iota" to "ι", "\\kappa" to "κ", "\\lambda" to "λ",
        "\\mu" to "μ", "\\nu" to "ν", "\\xi" to "ξ", "\\pi" to "π",
        "\\rho" to "ρ", "\\sigma" to "σ", "\\tau" to "τ", "\\upsilon" to "υ",
        "\\phi" to "φ", "\\varphi" to "φ", "\\chi" to "χ", "\\psi" to "ψ", "\\omega" to "ω",
        "\\Gamma" to "Γ", "\\Delta" to "Δ", "\\Theta" to "Θ", "\\Lambda" to "Λ",
        "\\Xi" to "Ξ", "\\Pi" to "Π", "\\Sigma" to "Σ", "\\Phi" to "Φ", "\\Psi" to "Ψ", "\\Omega" to "Ω",
        "\\infty" to "∞", "\\partial" to "∂", "\\nabla" to "∇",
        "\\sum" to "∑", "\\prod" to "∏", "\\int" to "∫",
        "\\leq" to "≤", "\\le" to "≤", "\\geq" to "≥", "\\ge" to "≥",
        "\\neq" to "≠", "\\ne" to "≠", "\\approx" to "≈", "\\equiv" to "≡", "\\sim" to "∼",
        "\\pm" to "±", "\\mp" to "∓", "\\times" to "×", "\\div" to "÷", "\\cdot" to "·",
        "\\rightarrow" to "→", "\\to" to "→", "\\leftarrow" to "←", "\\leftrightarrow" to "↔",
        "\\Rightarrow" to "⇒", "\\Leftarrow" to "⇐", "\\Leftrightarrow" to "⇔", "\\mapsto" to "↦",
        "\\in" to "∈", "\\notin" to "∉", "\\subset" to "⊂", "\\subseteq" to "⊆",
        "\\cup" to "∪", "\\cap" to "∩", "\\emptyset" to "∅",
        "\\forall" to "∀", "\\exists" to "∃", "\\neg" to "¬", "\\land" to "∧", "\\lor" to "∨",
        "\\ldots" to "…", "\\cdots" to "⋯", "\\dots" to "…",
        "\\quad" to "  ", "\\qquad" to "    ", "\\," to " ", "\\;" to " ", "\\!" to ""
    )

    private val SUPERSCRIPTS = mapOf(
        '0' to '⁰', '1' to '¹', '2' to '²', '3' to '³', '4' to '⁴',
        '5' to '⁵', '6' to '⁶', '7' to '⁷', '8' to '⁸', '9' to '⁹',
        '+' to '⁺', '-' to '⁻', '=' to '⁼', '(' to '⁽', ')' to '⁾',
        'n' to 'ⁿ', 'i' to 'ⁱ', 'T' to 'ᵀ', 'x' to 'ˣ', 'y' to 'ʸ'
    )

    private val SUBSCRIPTS = mapOf(
        '0' to '₀', '1' to '₁', '2' to '₂', '3' to '₃', '4' to '₄',
        '5' to '₅', '6' to '₆', '7' to '₇', '8' to '₈', '9' to '₉',
        '+' to '₊', '-' to '₋', '=' to '₌', '(' to '₍', ')' to '₎',
        'a' to 'ₐ', 'e' to 'ₑ', 'i' to 'ᵢ', 'j' to 'ⱼ', 'k' to 'ₖ',
        'm' to 'ₘ', 'n' to 'ₙ', 'o' to 'ₒ', 'p' to 'ₚ', 'r' to 'ᵣ',
        's' to 'ₛ', 't' to 'ₜ', 'u' to 'ᵤ', 'v' to 'ᵥ', 'x' to 'ₓ'
    )

    fun formatLatexToUnicode(rawLatex: String): String {
        var s = rawLatex.trim()
        if (s.isEmpty()) return ""
        s = s.replace("\\left", "").replace("\\right", "")
        // \text{...}, \mathrm{...}, \mathbf{...}
        val textWrap = Regex("""\\(?:text|mathrm|mathbf|mathit|operatorname)\{([^{}]*)\}""")
        repeat(3) { s = textWrap.replace(s) { it.groupValues[1] } }
        // \sqrt{...} -> √(...)
        val sqrtRx = Regex("""\\sqrt\{([^{}]*)\}""")
        repeat(3) {
            s = sqrtRx.replace(s) { m ->
                val inner = m.groupValues[1].trim()
                if (inner.length <= 2) "√$inner" else "√($inner)"
            }
        }
        // \frac{a}{b} -> (a)/(b)
        val fracRx = Regex("""\\frac\{([^{}]*)\}\{([^{}]*)\}""")
        repeat(3) {
            s = fracRx.replace(s) { m ->
                val num = m.groupValues[1].trim()
                val den = m.groupValues[2].trim()
                val numStr = if (num.length <= 3 && !num.contains(' ')) num else "($num)"
                val denStr = if (den.length <= 3 && !den.contains(' ')) den else "($den)"
                "$numStr/$denStr"
            }
        }
        // Longer symbol names first so \varepsilon beats \epsilon and \subseteq beats \subset
        for ((k, v) in SYMBOL_MAP.entries.sortedByDescending { it.key.length }) {
            s = s.replace(k, v)
        }
        // Superscripts ^{...} or ^x
        s = Regex("""\^\{([^{}]+)\}""").replace(s) { m ->
            val inner = m.groupValues[1]
            if (inner.all { it in SUPERSCRIPTS }) inner.map { SUPERSCRIPTS[it]!! }.joinToString("")
            else "^($inner)"
        }
        s = Regex("""\^([0-9niTxy+-])""").replace(s) { m ->
            val ch = m.groupValues[1][0]
            SUPERSCRIPTS[ch]?.toString() ?: "^$ch"
        }
        // Subscripts _{...} or _x
        s = Regex("""_\{([^{}]+)\}""").replace(s) { m ->
            val inner = m.groupValues[1]
            if (inner.all { it in SUBSCRIPTS }) inner.map { SUBSCRIPTS[it]!! }.joinToString("")
            else "_($inner)"
        }
        s = Regex("""_([0-9aeijkmnoprstuvx+-])""").replace(s) { m ->
            val ch = m.groupValues[1][0]
            SUBSCRIPTS[ch]?.toString() ?: "_$ch"
        }
        s = s.replace("\\{", "{").replace("\\}", "}")
        return s.replace(Regex("\\s{2,}"), " ").trim()
    }

    /**
     * Checks whether `$` at [startIdx] opens a genuine inline math formula (`$E = mc^2$`),
     * returning `(endExclusive, innerLatex)` or null if it's a currency price (`$100`) or unclosed `$`.
     */
    fun tryMatchInlineDollarMath(text: String, startIdx: Int): Pair<Int, String>? {
        if (startIdx >= text.length || text[startIdx] != '$') return null
        if (startIdx + 1 < text.length && text[startIdx + 1] == '$') return null
        // Currency heuristic: `$100` followed by space/punctuation/end with no closing `$`, or `$ ` with leading space
        val afterOpen = startIdx + 1
        if (afterOpen >= text.length || text[afterOpen].isWhitespace()) return null

        var cursor = afterOpen
        while (cursor < text.length) {
            val ch = text[cursor]
            if (ch == '\n') return null
            if (ch == '\\' && cursor + 1 < text.length) {
                cursor += 2
                continue
            }
            if (ch == '$') {
                // Closing `$` must not be preceded by whitespace and must not be followed immediately by a digit (`$10 and $20`)
                if (text[cursor - 1].isWhitespace()) return null
                if (cursor + 1 < text.length && text[cursor + 1].isDigit()) return null
                val inner = text.substring(afterOpen, cursor)
                // If inner is purely digits/commas/periods (e.g. `100`), treat as currency if ambiguous, unless math symbols exist
                if (inner.isNotBlank()) {
                    return (cursor + 1) to inner
                }
                return null
            }
            cursor++
        }
        return null
    }
}

enum class MermaidKind(val badge: String) {
    FLOWCHART("Flowchart"),
    SEQUENCE("Sequence Diagram"),
    STATE("State Diagram"),
    CLASS_ER("Class / ER Diagram"),
    XY_CHART("XY Chart")
}

data class MermaidNode(
    val id: String,
    val label: String,
    val isDecision: Boolean = false
)

data class MermaidEdge(
    val from: String,
    val to: String,
    val label: String = "",
    val dashed: Boolean = false
)

data class MermaidXyChartData(
    val title: String,
    val xLabels: List<String>,
    val bars: List<Float>,
    val lines: List<Float>
)

data class ParsedMermaidDiagram(
    val kind: MermaidKind,
    val horizontal: Boolean = false,
    val nodes: List<MermaidNode> = emptyList(),
    val edges: List<MermaidEdge> = emptyList(),
    val sequenceParticipants: List<String> = emptyList(),
    val sequenceMessages: List<MermaidEdge> = emptyList(),
    val xyChart: MermaidXyChartData? = null
)

object OfflineMermaidParser {

    fun parse(code: String): ParsedMermaidDiagram {
        val cleanLines = code.lines()
            .map { it.trim() }
            .filter { it.isNotEmpty() && !it.startsWith("%%") }
        val header = cleanLines.firstOrNull().orEmpty().lowercase()

        return when {
            header.startsWith("sequencediagram") -> parseSequence(cleanLines.drop(1))
            header.startsWith("xychart") -> parseXyChart(cleanLines.drop(1))
            header.startsWith("statediagram") -> parseGraph(cleanLines.drop(1), MermaidKind.STATE, horizontal = false)
            header.startsWith("classdiagram") || header.startsWith("erdiagram") ->
                parseClassOrEr(cleanLines.drop(1))
            else -> {
                val horiz = header.contains(" lr") || header.endsWith("lr") || header.contains(" rl")
                val body = if (header.startsWith("flowchart") || header.startsWith("graph")) cleanLines.drop(1) else cleanLines
                parseGraph(body, MermaidKind.FLOWCHART, horiz)
            }
        }
    }

    private fun parseSequence(lines: List<String>): ParsedMermaidDiagram {
        val participants = LinkedHashMap<String, String>()
        val msgs = mutableListOf<MermaidEdge>()
        val partRx = Regex("""^(?:participant|actor)\s+([A-Za-z0-9_-]+)(?:\s+as\s+(.+))?$""", RegexOption.IGNORE_CASE)
        val msgRx = Regex("""^([A-Za-z0-9_-]+)\s*(--?>>|--?>|<<--?)\s*([A-Za-z0-9_-]+)\s*(?::\s*(.*))?$""")

        for (line in lines) {
            partRx.matchEntire(line)?.let { m ->
                val id = m.groupValues[1]
                val label = m.groupValues[2].trim().removeSurrounding("\"").ifBlank { id }
                participants[id] = label
                continue
            }
            msgRx.matchEntire(line)?.let { m ->
                val from = m.groupValues[1]
                val arrow = m.groupValues[2]
                val to = m.groupValues[3]
                val label = m.groupValues[4].trim()
                participants.putIfAbsent(from, from)
                participants.putIfAbsent(to, to)
                msgs.add(
                    MermaidEdge(
                        from = participants[from] ?: from,
                        to = participants[to] ?: to,
                        label = label,
                        dashed = arrow.startsWith("--")
                    )
                )
            }
        }
        return ParsedMermaidDiagram(
            kind = MermaidKind.SEQUENCE,
            sequenceParticipants = participants.values.toList(),
            sequenceMessages = msgs
        )
    }

    private fun parseXyChart(lines: List<String>): ParsedMermaidDiagram {
        var title = "XY Chart"
        var xLabels = emptyList<String>()
        var bars = emptyList<Float>()
        var lineVals = emptyList<Float>()

        for (l in lines) {
            val lower = l.lowercase()
            when {
                lower.startsWith("title") -> title = l.substringAfter("title", "").trim().removeSurrounding("\"")
                lower.startsWith("x-axis") -> {
                    val bracket = l.substringAfter('[', "").substringBeforeLast(']', "")
                    if (bracket.isNotBlank()) {
                        xLabels = bracket.split(',').map { it.trim().removeSurrounding("\"") }
                    }
                }
                lower.startsWith("bar") -> {
                    val bracket = l.substringAfter('[', "").substringBeforeLast(']', "")
                    bars = bracket.split(',').mapNotNull { it.trim().toFloatOrNull() }
                }
                lower.startsWith("line") -> {
                    val bracket = l.substringAfter('[', "").substringBeforeLast(']', "")
                    lineVals = bracket.split(',').mapNotNull { it.trim().toFloatOrNull() }
                }
            }
        }
        return ParsedMermaidDiagram(
            kind = MermaidKind.XY_CHART,
            xyChart = MermaidXyChartData(title, xLabels, bars, lineVals)
        )
    }

    private fun parseClassOrEr(lines: List<String>): ParsedMermaidDiagram {
        val nodes = LinkedHashMap<String, MermaidNode>()
        val edges = mutableListOf<MermaidEdge>()
        val relRx = Regex("""^([A-Za-z0-9_"-]+)\s+([|<o*}{.-]+)\s+([A-Za-z0-9_"-]+)(?:\s*:\s*(.+))?$""")
        val classRx = Regex("""^class\s+([A-Za-z0-9_-]+)""")

        for (line in lines) {
            if (line == "{" || line == "}") continue
            classRx.find(line)?.let { m ->
                val id = m.groupValues[1]
                nodes.putIfAbsent(id, MermaidNode(id, id))
                continue
            }
            relRx.matchEntire(line)?.let { m ->
                val a = m.groupValues[1].removeSurrounding("\"")
                val rel = m.groupValues[2]
                val b = m.groupValues[3].removeSurrounding("\"")
                val lbl = m.groupValues[4].trim().removeSurrounding("\"")
                nodes.putIfAbsent(a, MermaidNode(a, a))
                nodes.putIfAbsent(b, MermaidNode(b, b))
                edges.add(MermaidEdge(a, b, label = lbl, dashed = rel.contains("..")))
            }
        }
        return ParsedMermaidDiagram(
            kind = MermaidKind.CLASS_ER,
            nodes = nodes.values.toList(),
            edges = edges
        )
    }

    private fun parseGraph(lines: List<String>, kind: MermaidKind, horizontal: Boolean): ParsedMermaidDiagram {
        val nodes = LinkedHashMap<String, MermaidNode>()
        val edges = mutableListOf<MermaidEdge>()

        fun registerToken(rawToken: String): String {
            val t = rawToken.trim().trimEnd(';')
            if (t == "[*]") {
                nodes.putIfAbsent("__start_end__", MermaidNode("__start_end__", "●"))
                return "__start_end__"
            }
            val match = Regex("""^([A-Za-z0-9_.-]+)\s*(?:\[\s*"?([^"\]]+)"?\s*]|\(\s*"?([^")]+)"?\s*\)|\{\s*"?([^"}]+)"?\s*})?$""").matchEntire(t)
            if (match != null) {
                val id = match.groupValues[1]
                val sq = match.groupValues[2]
                val rnd = match.groupValues[3]
                val dia = match.groupValues[4]
                val label = listOf(sq, rnd, dia).firstOrNull { it.isNotBlank() } ?: id
                val isDecision = dia.isNotBlank()
                val existing = nodes[id]
                if (existing == null || (existing.label == existing.id && label != id)) {
                    nodes[id] = MermaidNode(id, label.trim(), isDecision || existing?.isDecision == true)
                }
                return id
            }
            val fallbackId = t.substringBefore('[').substringBefore('(').substringBefore('{').trim().ifBlank { t }
            val fallbackLabel = t.substringAfter('[', t).substringBeforeLast(']')
                .removeSurrounding("\"").trim().ifBlank { fallbackId }
            nodes.putIfAbsent(fallbackId, MermaidNode(fallbackId, fallbackLabel))
            return fallbackId
        }

        val edgeRx = Regex("""^(.+?)\s*(-->|-.->|==>|---)\s*(?:\|([^|]+)\|\s*)?(.+?)(?:\s*:\s*(.+))?$""")
        for (rawLine in lines) {
            val line = rawLine.trim().trimEnd(';')
            if (line.startsWith("subgraph", ignoreCase = true) || line.equals("end", ignoreCase = true) ||
                line.startsWith("style ", ignoreCase = true) || line.startsWith("classDef ", ignoreCase = true)
            ) continue

            val m = edgeRx.matchEntire(line)
            if (m != null) {
                val fromId = registerToken(m.groupValues[1])
                val arrow = m.groupValues[2]
                val pipeLabel = m.groupValues[3].trim()
                val toId = registerToken(m.groupValues[4])
                val colonLabel = m.groupValues[5].trim()
                val lbl = pipeLabel.ifBlank { colonLabel }
                edges.add(MermaidEdge(fromId, toId, label = lbl, dashed = arrow.contains(".")))
            } else if (!line.contains(" ")) {
                registerToken(line)
            }
        }
        return ParsedMermaidDiagram(
            kind = kind,
            horizontal = horizontal,
            nodes = nodes.values.toList(),
            edges = edges
        )
    }
}

@Composable
fun OfflineMathDisplayCard(
    latex: String,
    onCopy: (String) -> Unit
) {
    val cs = MaterialTheme.colorScheme
    val ext = LocalAgentColors
    val formatted = remember(latex) { OfflineLatexFormatter.formatLatexToUnicode(latex) }

    Surface(
        color = cs.surfaceVariant.copy(alpha = 0.36f),
        shape = RoundedCornerShape(StudioRadii.md),
        modifier = Modifier
            .fillMaxWidth()
            .border(StudioBorders.hairline, ext.hairline, RoundedCornerShape(StudioRadii.md))
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = formatted,
                fontSize = 16.sp,
                fontStyle = FontStyle.Italic,
                fontFamily = FontFamily.Serif,
                color = cs.onSurface,
                modifier = Modifier
                    .weight(1f)
                    .horizontalScroll(rememberScrollState())
            )
            DisableSelection {
                Text(
                    text = "LaTeX",
                    fontSize = 10.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = cs.primary,
                    modifier = Modifier
                        .padding(start = 10.dp)
                        .clickable { onCopy(latex) }
                )
            }
        }
    }
}

@Composable
fun OfflineMermaidDiagramCard(
    code: String,
    onCopy: (String) -> Unit
) {
    val cs = MaterialTheme.colorScheme
    val ext = LocalAgentColors
    val diagram = remember(code) { OfflineMermaidParser.parse(code) }
    var showSource by remember(code) { mutableStateOf(false) }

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
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Text(
                        "Mermaid · ${diagram.kind.badge}",
                        fontSize = 10.5.sp,
                        fontFamily = FontFamily.Monospace,
                        color = cs.onSurfaceVariant,
                        modifier = Modifier.weight(1f)
                    )
                    Text(
                        if (showSource) "Diagram" else "Source",
                        fontSize = 10.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = ext.linkAccent,
                        modifier = Modifier.clickable { showSource = !showSource }
                    )
                    Text(
                        "Copy",
                        fontSize = 10.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = cs.primary,
                        modifier = Modifier.clickable { onCopy(code) }
                    )
                }
            }

            if (showSource || (diagram.nodes.isEmpty() && diagram.sequenceParticipants.isEmpty() && diagram.xyChart == null)) {
                Text(
                    code,
                    fontFamily = FontFamily.Monospace,
                    fontSize = 12.sp,
                    lineHeight = 17.sp,
                    color = cs.onSurface,
                    modifier = Modifier
                        .horizontalScroll(rememberScrollState())
                        .padding(10.dp)
                )
            } else {
                when (diagram.kind) {
                    MermaidKind.SEQUENCE -> SequenceCanvas(diagram)
                    MermaidKind.XY_CHART -> diagram.xyChart?.let { XyChartCanvas(it) }
                    else -> LayeredGraphCanvas(diagram)
                }
            }
        }
    }
}

@Composable
private fun LayeredGraphCanvas(diagram: ParsedMermaidDiagram) {
    val cs = MaterialTheme.colorScheme
    val ext = LocalAgentColors
    val textMeasurer = rememberTextMeasurer()

    // Assign topological layers for clean offline layout
    val layers = remember(diagram) {
        val nodeMap = diagram.nodes.associateBy { it.id }
        val inDegree = diagram.nodes.associate { it.id to 0 }.toMutableMap()
        diagram.edges.forEach { e ->
            if (e.to != e.from) inDegree[e.to] = (inDegree[e.to] ?: 0) + 1
        }
        val rank = mutableMapOf<String, Int>()
        val queue = ArrayDeque<String>()
        diagram.nodes.forEach { if ((inDegree[it.id] ?: 0) == 0) queue.add(it.id) }
        if (queue.isEmpty() && diagram.nodes.isNotEmpty()) queue.add(diagram.nodes.first().id)
        while (queue.isNotEmpty()) {
            val cur = queue.removeFirst()
            val r = rank[cur] ?: 0
            rank[cur] = r
            diagram.edges.filter { it.from == cur }.forEach { e ->
                val nextRank = (r + 1).coerceAtMost(diagram.nodes.size)
                if ((rank[e.to] ?: -1) < nextRank && e.to != cur) {
                    rank[e.to] = nextRank
                    if (!queue.contains(e.to)) queue.add(e.to)
                }
            }
        }
        diagram.nodes.forEach { rank.putIfAbsent(it.id, 0) }
        rank.entries.groupBy({ it.value }, { nodeMap[it.key]!! })
            .toSortedMap()
            .values
            .toList()
    }

    val maxBreadth = (layers.maxOfOrNull { it.size } ?: 1).coerceAtLeast(1)
    val layerCount = layers.size.coerceAtLeast(1)
    val canvasW = if (diagram.horizontal) (layerCount * 175 + 40).dp else (maxBreadth * 165 + 40).dp
    val canvasH = if (diagram.horizontal) (maxBreadth * 86 + 36).dp else (layerCount * 88 + 36).dp

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState())
            .padding(10.dp)
    ) {
        Canvas(modifier = Modifier.size(width = maxOf(canvasW, 280.dp), height = maxOf(canvasH, 130.dp))) {
            val nodeW = 136.dp.toPx()
            val nodeH = 44.dp.toPx()
            val centers = mutableMapOf<String, Offset>()

            layers.forEachIndexed { layerIdx, group ->
                group.forEachIndexed { itemIdx, node ->
                    val cx: Float
                    val cy: Float
                    if (diagram.horizontal) {
                        cx = 20.dp.toPx() + layerIdx * 172.dp.toPx() + nodeW / 2f
                        val span = size.height / (group.size + 1)
                        cy = span * (itemIdx + 1)
                    } else {
                        val span = size.width / (group.size + 1)
                        cx = span * (itemIdx + 1)
                        cy = 18.dp.toPx() + layerIdx * 84.dp.toPx() + nodeH / 2f
                    }
                    centers[node.id] = Offset(cx, cy)
                }
            }

            // Draw directed edges + arrowheads
            diagram.edges.forEach { edge ->
                val start = centers[edge.from] ?: return@forEach
                val end = centers[edge.to] ?: return@forEach
                val angle = atan2(end.y - start.y, end.x - start.x)
                val p1 = Offset(start.x + cos(angle) * (nodeW * 0.36f), start.y + sin(angle) * (nodeH * 0.52f))
                val p2 = Offset(end.x - cos(angle) * (nodeW * 0.38f), end.y - sin(angle) * (nodeH * 0.55f))
                drawLine(
                    color = cs.primary.copy(alpha = 0.78f),
                    start = p1,
                    end = p2,
                    strokeWidth = 2.dp.toPx(),
                    pathEffect = if (edge.dashed) PathEffect.dashPathEffect(floatArrayOf(10f, 8f)) else null
                )
                val arrowLen = 8.dp.toPx()
                val head = Path().apply {
                    moveTo(p2.x, p2.y)
                    lineTo(p2.x - arrowLen * cos(angle - 0.45f), p2.y - arrowLen * sin(angle - 0.45f))
                    lineTo(p2.x - arrowLen * cos(angle + 0.45f), p2.y - arrowLen * sin(angle + 0.45f))
                    close()
                }
                drawPath(head, cs.primary)

                if (edge.label.isNotBlank()) {
                    val mid = Offset((p1.x + p2.x) / 2f, (p1.y + p2.y) / 2f - 8.dp.toPx())
                    val layout = textMeasurer.measure(
                        edge.label.take(22),
                        style = TextStyle(fontSize = 10.sp, color = cs.onSurfaceVariant, fontWeight = FontWeight.Medium)
                    )
                    drawText(layout, topLeft = Offset(mid.x - layout.size.width / 2f, mid.y))
                }
            }

            // Draw nodes
            diagram.nodes.forEach { node ->
                val c = centers[node.id] ?: return@forEach
                val topLeft = Offset(c.x - nodeW / 2f, c.y - nodeH / 2f)
                drawRoundRect(
                    color = cs.surface,
                    topLeft = topLeft,
                    size = Size(nodeW, nodeH),
                    cornerRadius = CornerRadius(if (node.isDecision) 18.dp.toPx() else 10.dp.toPx())
                )
                drawRoundRect(
                    color = if (node.isDecision) ext.warning else cs.primary.copy(alpha = 0.7f),
                    topLeft = topLeft,
                    size = Size(nodeW, nodeH),
                    cornerRadius = CornerRadius(if (node.isDecision) 18.dp.toPx() else 10.dp.toPx()),
                    style = Stroke(width = 1.5.dp.toPx())
                )
                val measured = textMeasurer.measure(
                    text = node.label.take(22),
                    style = TextStyle(fontSize = 11.5.sp, fontWeight = FontWeight.SemiBold, color = cs.onSurface),
                    overflow = TextOverflow.Ellipsis,
                    maxLines = 1
                )
                drawText(
                    measured,
                    topLeft = Offset(c.x - measured.size.width / 2f, c.y - measured.size.height / 2f)
                )
            }
        }
    }
}

@Composable
private fun SequenceCanvas(diagram: ParsedMermaidDiagram) {
    val cs = MaterialTheme.colorScheme
    val parts = diagram.sequenceParticipants
    val msgs = diagram.sequenceMessages
    val textMeasurer = rememberTextMeasurer()
    val w = (parts.size.coerceAtLeast(2) * 145 + 30).dp
    val h = (msgs.size * 44 + 86).dp

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState())
            .padding(10.dp)
    ) {
        Canvas(modifier = Modifier.size(width = maxOf(w, 280.dp), height = maxOf(h, 140.dp))) {
            val colSpan = size.width / (parts.size.coerceAtLeast(1))
            val xs = parts.mapIndexed { i, p -> p to (colSpan * i + colSpan / 2f) }.toMap()
            val headerH = 32.dp.toPx()
            val boxW = 112.dp.toPx()

            parts.forEach { p ->
                val cx = xs[p] ?: return@forEach
                drawLine(
                    color = cs.onSurfaceVariant.copy(alpha = 0.35f),
                    start = Offset(cx, headerH + 8.dp.toPx()),
                    end = Offset(cx, size.height - 10.dp.toPx()),
                    strokeWidth = 1.2.dp.toPx(),
                    pathEffect = PathEffect.dashPathEffect(floatArrayOf(8f, 6f))
                )
                val tl = Offset(cx - boxW / 2f, 6.dp.toPx())
                drawRoundRect(cs.surface, tl, Size(boxW, headerH), CornerRadius(8.dp.toPx()))
                drawRoundRect(cs.primary, tl, Size(boxW, headerH), CornerRadius(8.dp.toPx()), style = Stroke(1.4.dp.toPx()))
                val m = textMeasurer.measure(p.take(16), TextStyle(fontSize = 11.sp, fontWeight = FontWeight.SemiBold, color = cs.onSurface))
                drawText(m, topLeft = Offset(cx - m.size.width / 2f, 6.dp.toPx() + (headerH - m.size.height) / 2f))
            }

            msgs.forEachIndexed { idx, msg ->
                val x1 = xs[msg.from] ?: return@forEachIndexed
                val x2 = xs[msg.to] ?: return@forEachIndexed
                val y = headerH + 34.dp.toPx() + idx * 42.dp.toPx()
                drawLine(
                    color = cs.primary,
                    start = Offset(x1, y),
                    end = Offset(x2, y),
                    strokeWidth = 1.8.dp.toPx(),
                    pathEffect = if (msg.dashed) PathEffect.dashPathEffect(floatArrayOf(9f, 7f)) else null
                )
                val dir = if (x2 >= x1) 1f else -1f
                val arrow = Path().apply {
                    moveTo(x2, y)
                    lineTo(x2 - dir * 7.dp.toPx(), y - 4.dp.toPx())
                    lineTo(x2 - dir * 7.dp.toPx(), y + 4.dp.toPx())
                    close()
                }
                drawPath(arrow, cs.primary)
                if (msg.label.isNotBlank()) {
                    val m = textMeasurer.measure(msg.label.take(28), TextStyle(fontSize = 10.5.sp, color = cs.onSurface))
                    drawText(m, topLeft = Offset((x1 + x2) / 2f - m.size.width / 2f, y - m.size.height - 3.dp.toPx()))
                }
            }
        }
    }
}

@Composable
private fun XyChartCanvas(chart: MermaidXyChartData) {
    val cs = MaterialTheme.colorScheme
    val ext = LocalAgentColors
    val textMeasurer = rememberTextMeasurer()
    val count = max(chart.xLabels.size, max(chart.bars.size, chart.lines.size)).coerceAtLeast(1)
    val maxVal = (chart.bars + chart.lines).maxOrNull()?.takeIf { it > 0f } ?: 1f

    Column(modifier = Modifier.fillMaxWidth().padding(12.dp)) {
        if (chart.title.isNotBlank()) {
            Text(chart.title, fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold, color = cs.onSurface)
            Spacer(Modifier.height(8.dp))
        }
        Canvas(modifier = Modifier.fillMaxWidth().height(150.dp)) {
            val chartBottom = size.height - 24.dp.toPx()
            val chartTop = 10.dp.toPx()
            val usableH = (chartBottom - chartTop).coerceAtLeast(10f)
            val slotW = size.width / count

            chart.bars.forEachIndexed { idx, v ->
                val barH = (v / maxVal) * usableH
                val barW = (slotW * 0.48f).coerceAtMost(36.dp.toPx())
                val x = slotW * idx + (slotW - barW) / 2f
                drawRoundRect(
                    color = cs.primary.copy(alpha = 0.55f),
                    topLeft = Offset(x, chartBottom - barH),
                    size = Size(barW, barH),
                    cornerRadius = CornerRadius(4.dp.toPx())
                )
            }

            if (chart.lines.size >= 2) {
                for (i in 0 until chart.lines.lastIndex) {
                    val x1 = slotW * i + slotW / 2f
                    val y1 = chartBottom - (chart.lines[i] / maxVal) * usableH
                    val x2 = slotW * (i + 1) + slotW / 2f
                    val y2 = chartBottom - (chart.lines[i + 1] / maxVal) * usableH
                    drawLine(ext.success, Offset(x1, y1), Offset(x2, y2), strokeWidth = 2.4.dp.toPx())
                }
            }

            chart.xLabels.forEachIndexed { idx, lbl ->
                val cx = slotW * idx + slotW / 2f
                val m = textMeasurer.measure(lbl.take(8), TextStyle(fontSize = 9.5.sp, color = cs.onSurfaceVariant))
                drawText(m, topLeft = Offset(cx - m.size.width / 2f, chartBottom + 4.dp.toPx()))
            }
        }
    }
}
