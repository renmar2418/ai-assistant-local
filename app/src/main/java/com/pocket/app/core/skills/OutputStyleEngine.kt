package com.pocket.app.core.skills

import com.pocket.app.core.storage.PocketPaths
import java.io.File

data class OutputStylePreset(
    val id: String,
    val name: String,
    val description: String,
    val systemDirective: String,
    val isBuiltIn: Boolean = true
)

/**
 * v1.4.14 Pillar 2 — Claude Code Output Styles (`/output-style`):
 * Orthogonal to Studio Personas (which define domain expertise), Output Styles control
 * explanation depth, proactivity, and formatting (`Default`, `Explanatory`, `Learning`,
 * `Concise`, `Proactive`, plus custom `.harness/output-styles/<name>.md` files).
 */
class OutputStyleEngine(
    private val workspaceDir: File? = null,
    private val pocketPaths: PocketPaths? = workspaceDir?.let { PocketPaths.forWorkspace(it) }
) {

    fun listStyles(): List<OutputStylePreset> {
        val byId = LinkedHashMap<String, OutputStylePreset>()
        BUILT_IN_STYLES.forEach { byId[it.id] = it }

        val customDirs = listOfNotNull(
            pocketPaths?.outputStylesDir?.let { it to ".pocket/config/output-styles" },
            workspaceDir?.let { File(it, ".harness/output-styles") to ".harness/output-styles" }
        )
        customDirs.forEach { (customDir, relPrefix) ->
            customDir.takeIf { it.exists() && it.isDirectory }
                ?.listFiles { f -> f.isFile && f.extension.equals("md", ignoreCase = true) }
                ?.sortedBy { it.name.lowercase() }
                ?.forEach { file ->
                    val raw = runCatching { file.readText(Charsets.UTF_8).trim() }.getOrDefault("")
                    if (raw.isNotEmpty()) {
                        val slug = file.nameWithoutExtension.lowercase().replace(Regex("[^a-z0-9_-]"), "-")
                        var displayName = slug.split('-', '_').joinToString(" ") { w -> w.replaceFirstChar { it.uppercase() } }
                        var desc = "Custom output style ($relPrefix/${file.name})"
                        var body = raw
                        if (body.startsWith("---")) {
                            val end = body.indexOf("\n---", startIndex = 3)
                            if (end > 0) {
                                for (line in body.substring(3, end).lines()) {
                                    val k = line.substringBefore(':').trim().lowercase()
                                    val v = line.substringAfter(':', "").trim().removeSurrounding("\"")
                                    when (k) {
                                        "name", "title" -> if (v.isNotBlank()) displayName = v
                                        "description" -> if (v.isNotBlank()) desc = v
                                    }
                                }
                                body = body.substring(end + 4).trim()
                            }
                        }
                        byId[slug] = OutputStylePreset(
                            id = slug,
                            name = displayName,
                            description = desc,
                            systemDirective = "Output Style ($displayName):\n$body",
                            isBuiltIn = false
                        )
                    }
                }
        }
        return byId.values.toList()
    }

    fun findById(id: String?): OutputStylePreset {
        val norm = id?.trim()?.lowercase().orEmpty()
        val all = listStyles()
        if (norm.isBlank() || norm == DEFAULT_STYLE_ID) return all.first()
        return all.firstOrNull {
            it.id.equals(norm, ignoreCase = true) || it.name.equals(norm, ignoreCase = true)
        } ?: all.first()
    }

    companion object {
        const val DEFAULT_STYLE_ID = "default"

        val BUILT_IN_STYLES: List<OutputStylePreset> = listOf(
            OutputStylePreset(
                id = "default",
                name = "Default",
                description = "Standard balanced engineering & assistant responses",
                systemDirective = ""
            ),
            OutputStylePreset(
                id = "explanatory",
                name = "Explanatory",
                description = "Includes brief `★ Insight` architectural notes explaining why changes work",
                systemDirective = """
                    Output Style (Explanatory):
                    - Before or after non-trivial code edits or architectural answers, include a short `> [!TIP] ★ Insight` callout (2-3 sentences max) explaining *why* the design decision or mechanism works in this codebase.
                    - Keep insights concrete and grounded in actual files rather than generic textbook prose.
                """.trimIndent()
            ),
            OutputStylePreset(
                id = "learning",
                name = "Learning",
                description = "Collaborative mentor mode that explains trade-offs and guides implementation step-by-step",
                systemDirective = """
                    Output Style (Learning / Coaching):
                    - Act as a collaborative engineering mentor: break down mental models, highlight key trade-offs, and leave clear guided checkpoints or small `TODO(human)` exercises when the user is learning a new concept.
                    - Still complete requested boilerplate and scaffolding cleanly so the user never gets stuck.
                """.trimIndent()
            ),
            OutputStylePreset(
                id = "concise",
                name = "Concise",
                description = "Zero preamble or recaps — leads immediately with code, commands, or bullet answers",
                systemDirective = """
                    Output Style (Concise):
                    - Strip all narrative preamble, recaps, and sign-offs.
                    - Lead directly with the result, diff, command, or tight bullet list in the fewest words possible.
                """.trimIndent()
            ),
            OutputStylePreset(
                id = "proactive",
                name = "Proactive",
                description = "Makes sensible engineering assumptions and verifies immediately instead of pausing on minor details",
                systemDirective = """
                    Output Style (Proactive):
                    - Start inspecting and executing immediately using sensible, reversible defaults rather than pausing to ask routine questions (only pause for destructive or genuinely ambiguous product decisions).
                    - Anticipate immediate follow-up verification (tests, edge cases) and include the verified outcome.
                """.trimIndent()
            )
        )
    }
}
