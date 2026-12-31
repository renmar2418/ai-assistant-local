package com.pocket.app.core.skills

import com.pocket.app.core.storage.PocketPaths
import java.io.File

data class StudioPersona(
    val id: String,
    val name: String,
    val tagline: String,
    val filePath: String,
    val instructions: String,
    val isBuiltInDefault: Boolean = false
)

/**
 * Wave 2 Add-On: File-backed switchable Studio Personas in `.pocket/config/personas/`
 * (with workspace `.harness/personas/` override support).
 * Uses directory mtime signature caching so repeated lookups during hot turns avoid disk I/O.
 */
class PersonaEngine(
    private val workspaceDir: File,
    private val pocketPaths: PocketPaths = PocketPaths.forWorkspace(workspaceDir)
) {
    val personasDir: File = pocketPaths.personasDir
    val legacyPersonasDir: File = File(workspaceDir, ".harness/personas")

    @Volatile
    private var cachedSignature: String? = null

    @Volatile
    private var cachedPersonas: List<StudioPersona> = emptyList()

    init {
        seedStarterPersonasIfMissing()
    }

    fun seedStarterPersonasIfMissing() {
        runCatching {
            personasDir.mkdirs()
            starterSeeds.forEach { (filename, content) ->
                val file = File(personasDir, filename)
                if (!file.exists()) {
                    file.writeText(content.trimIndent() + "\n", Charsets.UTF_8)
                }
            }
        }
    }

    fun invalidateCache() {
        cachedSignature = null
    }

    fun listPersonas(): List<StudioPersona> {
        val sig = computeDirSignature(personasDir, legacyPersonasDir)
        if (cachedSignature == sig && cachedPersonas.isNotEmpty()) {
            return cachedPersonas
        }
        val byId = LinkedHashMap<String, StudioPersona>()
        byId[DEFAULT_PERSONA_ID] = StudioPersona(
            id = DEFAULT_PERSONA_ID,
            name = "Studio Default",
            tagline = "Balanced on-device agentic assistant",
            filePath = "(built-in)",
            instructions = "",
            isBuiltInDefault = true
        )

        listOf(
            personasDir to ".pocket/config/personas",
            legacyPersonasDir to ".harness/personas"
        ).forEach { (dir, relPrefix) ->
            dir.takeIf { it.exists() && it.isDirectory }
                ?.listFiles { f -> f.isFile && f.extension.equals("md", ignoreCase = true) }
                ?.sortedBy { it.name.lowercase() }
                ?.forEach { file ->
                    parsePersonaFile(file, "$relPrefix/${file.name}")?.let { persona ->
                        byId[persona.id.lowercase()] = persona
                    }
                }
        }

        val order = listOf(DEFAULT_PERSONA_ID, "coding-partner", "concise-assistant", "deep-researcher")
        val sorted = byId.values.sortedWith(
            compareBy<StudioPersona>(
                { val idx = order.indexOf(it.id); if (idx >= 0) idx else 100 },
                { it.name.lowercase() }
            )
        )
        cachedSignature = sig
        cachedPersonas = sorted
        return sorted
    }

    fun findById(id: String?): StudioPersona {
        val norm = id?.trim()?.lowercase().orEmpty()
        val all = listPersonas()
        if (norm.isBlank()) return all.first()
        return all.firstOrNull { it.id.equals(norm, ignoreCase = true) } ?: all.first()
    }

    private fun parsePersonaFile(file: File, relPath: String): StudioPersona? {
        val text = runCatching { file.readText(Charsets.UTF_8) }.getOrNull() ?: return null
        var id = file.nameWithoutExtension.lowercase().replace(Regex("[^a-z0-9_-]"), "-")
        var name = file.nameWithoutExtension.replace('-', ' ').replaceFirstChar { it.uppercase() }
        var tagline = "Custom persona ($relPath)"
        var body = text.replace("\r\n", "\n").trim()

        if (body.startsWith("---")) {
            val endIdx = body.indexOf("\n---", startIndex = 3)
            if (endIdx > 0) {
                for (line in body.substring(3, endIdx).lines()) {
                    val key = line.substringBefore(':').trim().lowercase()
                    val value = line.substringAfter(':', "").trim().removeSurrounding("\"")
                    when (key) {
                        "id" -> if (value.isNotBlank()) id = value.lowercase().replace(Regex("[^a-z0-9_-]"), "-")
                        "name" -> if (value.isNotBlank()) name = value
                        "tagline", "description" -> if (value.isNotBlank()) tagline = value
                    }
                }
                body = body.substring(endIdx + 4).trim()
            }
        }
        return StudioPersona(
            id = id,
            name = name,
            tagline = tagline,
            filePath = relPath,
            instructions = body
        )
    }

    companion object {
        const val DEFAULT_PERSONA_ID = "default"

        internal fun computeDirSignature(vararg dirs: File): String {
            val sb = StringBuilder()
            for (dir in dirs) {
                if (!dir.exists() || !dir.isDirectory) {
                    sb.append(dir.name).append(":missing;")
                    continue
                }
                sb.append(dir.name).append(':').append(dir.lastModified()).append('[')
                dir.listFiles()?.sortedBy { it.name }?.forEach { entry ->
                    if (entry.isDirectory) {
                        val nested = File(entry, "SKILL.md")
                        sb.append(entry.name).append('/').append(entry.lastModified())
                        if (nested.exists()) sb.append(':').append(nested.lastModified()).append(':').append(nested.length())
                        sb.append(',')
                    } else if (entry.extension.equals("md", ignoreCase = true)) {
                        sb.append(entry.name).append(':').append(entry.lastModified()).append(':').append(entry.length()).append(',')
                    }
                }
                sb.append("];")
            }
            return sb.toString()
        }

        private val starterSeeds: Map<String, String> = mapOf(
            "coding-partner.md" to """
                ---
                id: coding-partner
                name: Coding Partner
                tagline: Surgical engineering, diffs & verification-first workflows
                ---
                Active Persona: **Coding Partner**
                - Prioritize crisp, production-grade code, minimal surgical diffs, edge-case coverage, and direct test verification.
                - Always cite exact file paths and symbol names in backticks; skip motivational filler.
                - When diagnosing a bug, inspect the failing code path first before proposing a fix.
            """,
            "concise-assistant.md" to """
                ---
                id: concise-assistant
                name: Concise
                tagline: Short, scannable bullets with zero fluff
                ---
                Active Persona: **Concise Assistant**
                - Answer in the fewest words possible while remaining completely accurate.
                - Default to tight bullet lists or a 1-3 sentence direct answer unless the user asks for depth.
                - Never repeat the user's question or add sign-off pleasantries.
            """,
            "deep-researcher.md" to """
                ---
                id: deep-researcher
                name: Deep Researcher
                tagline: Multi-source cited synthesis & structured comparisons
                ---
                Active Persona: **Deep Researcher**
                - Cross-check claims across multiple primary sources using `deep_research`, `web_search`, `web_fetch`, and `rag_search`.
                - Structure outputs with an executive takeaway, comparison table when applicable, caveats/uncertainty, and clickable `[Source](https://...)` citations.
                - Distinguish clearly between verified facts and inferred conclusions.
            """
        )
    }
}
