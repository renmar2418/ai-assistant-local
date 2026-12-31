package com.pocket.app.core.skills

import com.pocket.app.core.llm.LocalEmbedder
import com.pocket.app.core.llm.TokenBudgetManager
import com.pocket.app.core.storage.PocketPaths
import com.pocket.app.core.tools.UnifiedDiffGenerator
import java.io.File

enum class RuleTriggerMode {
    ALWAYS_ON,
    GLOB,
    MODEL_DECISION,
    SUBDIRECTORY
}

data class DiscoveredRuleInfo(
    val id: String,
    val name: String,
    val relativePath: String,
    val trigger: RuleTriggerMode,
    val globs: List<String> = emptyList(),
    val description: String = "",
    val estimatedTokens: Int = 0,
    val lineCount: Int = 0,
    val content: String = "",
    val demotedByBudget: Boolean = false
)

data class LoadedRulesBundle(
    val injectedBlock: String,
    val progressiveIndexBlock: String,
    val activeRules: List<DiscoveredRuleInfo>,
    val demotedRules: List<DiscoveredRuleInfo>
)

sealed class InstantComposerPrefix {
    data class ShellCommand(val command: String) : InstantComposerPrefix()
    data class MemoryNote(
        val entry: String,
        val target: String = "memory", // "memory" | "claude" | "agents"
        val topic: String = ""
    ) : InstantComposerPrefix()
}

data class InitFileDraft(
    val fileName: String,
    val existedBefore: Boolean,
    val proposedContent: String,
    val unifiedDiff: String
)

data class InitBlueprintProposal(
    val projectName: String,
    val detectedStack: List<String>,
    val drafts: List<InitFileDraft>
)

/**
 * v1.4.14 Pillar 1 — Unified Claude Code + Google Antigravity Rules, Auto-Memory & Prefix Engine:
 * - Hierarchical root rules: `AGENTS.md`, `GEMINI.md`, `CLAUDE.md`, `CLAUDE.local.md`
 * - Workspace-bounded `@relative/path.md` import expansion with cycle & sensitive-file protection
 * - Modular scoped rules: `.claude/rules/` (`paths:`/`globs:`) and `.agents/rules/` (`trigger: always_on | model_decision | glob`)
 * - On-demand subdirectory `CLAUDE.md` / `AGENTS.md` / `GEMINI.md` when touching files in subfolders
 * - Token-budget enforcement with automatic progressive demotion (20k cloud token ceiling / compact local GGUF budget)
 * - Cross-worktree & cross-fork Structured Auto-Memory (`.harness/memory.md` + `.harness/memory/<topic>.md` + `MEMORY.md`)
 * - Zero-LLM `!<cmd>` shell prefix & `#<note>` instant memory prefix + diff-gated `/init` blueprint generator
 */
object UnifiedRulesAndMemoryEngine {

    private const val MAX_IMPORT_DEPTH = 3
    const val CLOUD_RULES_TOKEN_BUDGET = 20_000
    private val ROOT_RULE_FILES = listOf("AGENTS.md", "GEMINI.md", "CLAUDE.md", "CLAUDE.local.md")
    private val IMPORT_LINE_REGEX = Regex("""(?:^|\s)@([a-zA-Z0-9._/-]+\.(?:md|txt|json|yaml|yml))(?=\s|$)""")
    private val BLOCKED_PIN_PREFIXES = setOf(
        "file", "folder", "browser", "terminal", "url", "rag", "memory", "conversation", "rule", "mcp"
    )

    /**
     * Resolves the shared Auto-Memory root `.pocket/config` directory so isolated subagent worktrees
     * (`<filesDir>/.pocket/sandbox/worktrees/<id>` or legacy `<repo>/.harness/worktrees/<id>`)
     * share persistent memory with the parent harness.
     */
    fun resolveSharedHarnessDir(workspaceDir: File): File {
        val norm = workspaceDir.absolutePath.replace('\\', '/')
        val pocketWtMarker = "/.pocket/sandbox/worktrees/"
        val pocketIdx = norm.indexOf(pocketWtMarker)
        if (pocketIdx > 0) {
            val filesRoot = File(norm.substring(0, pocketIdx))
            if (filesRoot.exists() && filesRoot.isDirectory) {
                return PocketPaths(filesRoot).configDir.apply { mkdirs() }
            }
        }
        val legacyWtMarker = "/.harness/worktrees/"
        val legacyIdx = norm.indexOf(legacyWtMarker)
        if (legacyIdx > 0) {
            val parentRoot = File(norm.substring(0, legacyIdx))
            if (parentRoot.exists() && parentRoot.isDirectory) {
                return PocketPaths.forWorkspace(parentRoot).configDir.apply { mkdirs() }
            }
        }
        return PocketPaths.forWorkspace(workspaceDir).configDir.apply { mkdirs() }
    }

    fun isSensitiveRuleTarget(nameOrRelPath: String): Boolean {
        val lower = nameOrRelPath.replace('\\', '/').lowercase()
        val base = lower.substringAfterLast('/')
        return base.startsWith(".env") ||
            base.contains("secret") ||
            base.contains("keystore") ||
            base.contains("credential") ||
            base.endsWith(".jks") ||
            base.endsWith(".keystore") ||
            base.endsWith(".db") ||
            base.endsWith(".sqlite")
    }

    fun parseInstantPrefix(rawInput: String): InstantComposerPrefix? {
        val trimmed = rawInput.trim()
        if (trimmed.isEmpty()) return null

        // 1) Claude Code `!<cmd>` instant shell shortcut (exclude Markdown images `![alt](url)` and `!=`)
        if (trimmed.startsWith("!") && !trimmed.startsWith("![") && !trimmed.startsWith("!=")) {
            val cmd = trimmed.removePrefix("!").trim()
            if (cmd.isNotEmpty() && !cmd.contains('\n')) {
                return InstantComposerPrefix.ShellCommand(cmd)
            }
        }

        // 2) Claude Code `#<note>` instant memory shortcut (single-line only so multi-line `# Heading\n...` stays normal chat)
        if (trimmed.startsWith("#") && !trimmed.startsWith("##") && !trimmed.contains('\n')) {
            val body = trimmed.removePrefix("#").trim()
            if (body.length >= 3) {
                val lower = body.lowercase()
                return when {
                    lower.startsWith("claude:") || lower.startsWith("claude ") -> {
                        val clean = body.substringAfter(':', body.drop(6)).trim()
                        if (clean.isNotEmpty()) InstantComposerPrefix.MemoryNote(clean, target = "claude") else null
                    }
                    lower.startsWith("agents:") || lower.startsWith("agents ") -> {
                        val clean = body.substringAfter(':', body.drop(6)).trim()
                        if (clean.isNotEmpty()) InstantComposerPrefix.MemoryNote(clean, target = "agents") else null
                    }
                    lower.startsWith("topic:") -> {
                        val after = body.removePrefix("topic:").removePrefix("TOPIC:")
                        val topic = after.substringBefore(' ').trim().lowercase().replace(Regex("[^a-z0-9_-]"), "")
                        val clean = after.substringAfter(' ', "").trim()
                        if (topic.isNotEmpty() && clean.isNotEmpty()) {
                            InstantComposerPrefix.MemoryNote(clean, target = "memory", topic = topic)
                        } else null
                    }
                    else -> InstantComposerPrefix.MemoryNote(body, target = "memory")
                }
            }
        }
        return null
    }

    fun listDiscoveredRules(
        workspaceDir: File?,
        activePaths: Set<String> = emptySet()
    ): List<DiscoveredRuleInfo> {
        if (workspaceDir == null || !workspaceDir.exists() || !workspaceDir.isDirectory) return emptyList()
        val wsCanon = runCatching { workspaceDir.canonicalFile }.getOrNull() ?: return emptyList()
        val seenCanonical = LinkedHashSet<String>()
        val results = mutableListOf<DiscoveredRuleInfo>()

        // 1) Root always-on instruction files (`AGENTS.md`, `GEMINI.md`, `CLAUDE.md`, `CLAUDE.local.md`)
        for (rootName in ROOT_RULE_FILES) {
            val f = File(wsCanon, rootName)
            if (!f.exists() || !f.isFile) continue
            val canon = runCatching { f.canonicalPath }.getOrNull() ?: continue
            if (!canon.startsWith(wsCanon.path) || !seenCanonical.add(canon)) continue
            val expanded = expandFileWithImports(f, wsCanon, mutableSetOf(canon), depth = 0).trim()
            if (expanded.isEmpty()) continue
            results.add(
                DiscoveredRuleInfo(
                    id = rootName.lowercase().removeSuffix(".md"),
                    name = rootName,
                    relativePath = rootName,
                    trigger = RuleTriggerMode.ALWAYS_ON,
                    description = "Root workspace instructions ($rootName)",
                    estimatedTokens = TokenBudgetManager.estimateTokens(expanded),
                    lineCount = expanded.lines().size,
                    content = expanded
                )
            )
        }

        // 2) Modular `.agents/rules/` & `.agent/rules/` & `.claude/rules/`
        val ruleDirs = listOf(
            File(wsCanon, ".agents/rules") to ".agents/rules",
            File(wsCanon, ".agent/rules") to ".agent/rules",
            File(wsCanon, ".claude/rules") to ".claude/rules"
        )
        for ((dir, prefix) in ruleDirs) {
            if (!dir.exists() || !dir.isDirectory) continue
            dir.walkTopDown()
                .maxDepth(3)
                .filter { it.isFile && it.extension.equals("md", ignoreCase = true) }
                .sortedBy { it.relativeTo(dir).path.replace('\\', '/').lowercase() }
                .forEach { file ->
                    val canon = runCatching { file.canonicalPath }.getOrNull() ?: return@forEach
                    if (!canon.startsWith(wsCanon.path) || !seenCanonical.add(canon)) return@forEach
                    val rel = "$prefix/${file.relativeTo(dir).path.replace('\\', '/')}"
                    val parsed = parseModularRuleFile(file, rel, wsCanon, canon) ?: return@forEach
                    results.add(parsed)
                }
        }

        // 3) Subdirectory `AGENTS.md` / `GEMINI.md` / `CLAUDE.md` when activePaths touch subfolders
        val candidateSubdirs = LinkedHashSet<String>()
        for (rawPath in activePaths) {
            val clean = rawPath.replace('\\', '/').trim().trimStart('/')
            if (clean.isEmpty() || clean.startsWith(".")) continue
            val parts = clean.split('/').dropLast(1)
            var accum = ""
            for (seg in parts) {
                if (seg.isBlank() || seg == "." || seg == "..") break
                accum = if (accum.isEmpty()) seg else "$accum/$seg"
                candidateSubdirs.add(accum)
            }
        }
        for (sub in candidateSubdirs) {
            val subDir = File(wsCanon, sub)
            if (!subDir.exists() || !subDir.isDirectory) continue
            for (name in listOf("AGENTS.md", "GEMINI.md", "CLAUDE.md")) {
                val f = File(subDir, name)
                if (!f.exists() || !f.isFile) continue
                val canon = runCatching { f.canonicalPath }.getOrNull() ?: continue
                if (!canon.startsWith(wsCanon.path) || !seenCanonical.add(canon)) continue
                val rel = "$sub/$name"
                val expanded = expandFileWithImports(f, wsCanon, mutableSetOf(canon), depth = 0).trim()
                if (expanded.isEmpty()) continue
                results.add(
                    DiscoveredRuleInfo(
                        id = rel.lowercase().removeSuffix(".md").replace('/', '-'),
                        name = rel,
                        relativePath = rel,
                        trigger = RuleTriggerMode.SUBDIRECTORY,
                        globs = listOf("$sub/**"),
                        description = "Subdirectory instructions for $sub/",
                        estimatedTokens = TokenBudgetManager.estimateTokens(expanded),
                        lineCount = expanded.lines().size,
                        content = expanded
                    )
                )
            }
        }

        return results
    }

    fun loadRulesBundle(
        workspaceDir: File?,
        userQuery: String = "",
        touchedPaths: Set<String> = emptySet(),
        maxChars: Int = 16_000,
        maxTokensBudget: Int = CLOUD_RULES_TOKEN_BUDGET
    ): LoadedRulesBundle {
        val inferredPaths = extractReferencedPaths(userQuery) + touchedPaths
        val all = listDiscoveredRules(workspaceDir, inferredPaths)
        if (all.isEmpty()) {
            return LoadedRulesBundle("", "", emptyList(), emptyList())
        }

        val active = mutableListOf<DiscoveredRuleInfo>()
        val demoted = mutableListOf<DiscoveredRuleInfo>()
        var charsUsed = 0
        var tokensUsed = 0

        for (rule in all) {
            val shouldInjectFull = when (rule.trigger) {
                RuleTriggerMode.ALWAYS_ON, RuleTriggerMode.SUBDIRECTORY -> true
                RuleTriggerMode.GLOB -> rule.globs.isEmpty() || matchesAnyGlob(inferredPaths, rule.globs)
                RuleTriggerMode.MODEL_DECISION -> false
            }
            if (!shouldInjectFull) {
                demoted.add(rule)
                continue
            }

            val nextTokens = tokensUsed + rule.estimatedTokens
            val nextChars = charsUsed + rule.content.length
            if ((nextTokens > maxTokensBudget || nextChars > maxChars) && active.isNotEmpty()) {
                // Demote oversized rule to progressive reference rather than overflowing prompt budget
                demoted.add(rule.copy(demotedByBudget = true))
                continue
            }

            val clippedContent = if (rule.content.length > maxChars - charsUsed) {
                rule.content.take((maxChars - charsUsed).coerceAtLeast(240))
            } else {
                rule.content
            }
            val effectiveRule = if (clippedContent.length < rule.content.length) {
                rule.copy(content = clippedContent, estimatedTokens = TokenBudgetManager.estimateTokens(clippedContent))
            } else {
                rule
            }
            active.add(effectiveRule)
            charsUsed += effectiveRule.content.length
            tokensUsed += effectiveRule.estimatedTokens
        }

        val injectedBlock = if (active.isEmpty()) {
            ""
        } else {
            active.joinToString("\n\n") { r ->
                "Workspace Instructions ([${r.relativePath}]):\n${r.content}"
            }
        }

        val progressiveRules = demoted.filter {
            it.trigger == RuleTriggerMode.MODEL_DECISION ||
                it.demotedByBudget ||
                (it.trigger == RuleTriggerMode.GLOB && it.globs.isNotEmpty())
        }
        val progressiveIndexBlock = if (progressiveRules.isEmpty()) {
            ""
        } else {
            buildString {
                appendLine("Scoped & On-Demand Rules (inspect via `file_read` when relevant):")
                progressiveRules.take(12).forEach { r ->
                    val tag = when {
                        r.demotedByBudget -> "demoted:budget"
                        r.trigger == RuleTriggerMode.GLOB -> "globs:${r.globs.joinToString(",")}"
                        else -> "on-demand"
                    }
                    val desc = r.description.ifBlank { "Rule file" }
                    appendLine("- `${r.relativePath}` [$tag]: $desc")
                }
            }.trimEnd()
        }

        return LoadedRulesBundle(
            injectedBlock = injectedBlock,
            progressiveIndexBlock = progressiveIndexBlock,
            activeRules = active,
            demotedRules = demoted
        )
    }

    private fun expandFileWithImports(
        file: File,
        wsCanon: File,
        visited: MutableSet<String>,
        depth: Int
    ): String {
        val raw = runCatching { file.readText(Charsets.UTF_8) }.getOrDefault("")
        if (raw.isBlank() || depth >= MAX_IMPORT_DEPTH) return raw

        val sb = StringBuilder()
        var inCodeFence = false
        for (line in raw.lines()) {
            val trimmed = line.trim()
            if (trimmed.startsWith("```")) {
                inCodeFence = !inCodeFence
                sb.appendLine(line)
                continue
            }
            if (inCodeFence || !line.contains('@')) {
                sb.appendLine(line)
                continue
            }
            sb.appendLine(line)
            for (m in IMPORT_LINE_REGEX.findAll(line)) {
                val relTarget = m.groupValues[1].trim()
                val prefixBeforeSlash = relTarget.substringBefore('/').substringBefore(':').lowercase()
                if (prefixBeforeSlash in BLOCKED_PIN_PREFIXES || isSensitiveRuleTarget(relTarget)) continue
                val candidate = File(file.parentFile ?: wsCanon, relTarget)
                    .takeIf { it.exists() && it.isFile }
                    ?: File(wsCanon, relTarget).takeIf { it.exists() && it.isFile }
                    ?: continue
                val targetCanon = runCatching { candidate.canonicalFile }.getOrNull() ?: continue
                if (!targetCanon.path.startsWith(wsCanon.path)) continue
                if (isSensitiveRuleTarget(targetCanon.name) || targetCanon.length() > 128_000L) continue
                if (!visited.add(targetCanon.path)) continue
                val importedText = expandFileWithImports(targetCanon, wsCanon, visited, depth + 1).trim()
                if (importedText.isNotEmpty()) {
                    val relDisplay = targetCanon.relativeTo(wsCanon).path.replace('\\', '/')
                    sb.appendLine("<!-- Imported @$relDisplay -->")
                    sb.appendLine(importedText)
                    sb.appendLine("<!-- End @$relDisplay -->")
                }
            }
        }
        return sb.toString().trimEnd()
    }

    private fun parseModularRuleFile(
        file: File,
        relPath: String,
        wsCanon: File,
        canonPath: String
    ): DiscoveredRuleInfo? {
        val expanded = expandFileWithImports(file, wsCanon, mutableSetOf(canonPath), depth = 0).trim()
        if (expanded.isEmpty()) return null

        var name = file.nameWithoutExtension
        var description = ""
        var triggerRaw = ""
        val globs = mutableListOf<String>()
        var body = expanded.replace("\r\n", "\n")

        if (body.startsWith("---")) {
            val endIdx = body.indexOf("\n---", startIndex = 3)
            if (endIdx > 0) {
                val fmLines = body.substring(3, endIdx).lines()
                var collectingListKey: String? = null
                for (line in fmLines) {
                    val trim = line.trim()
                    if (trim.startsWith("- ") && (collectingListKey == "paths" || collectingListKey == "globs")) {
                        val item = trim.removePrefix("- ").trim().removeSurrounding("\"").removeSurrounding("'")
                        if (item.isNotEmpty()) globs.add(item)
                        continue
                    }
                    if (trim.contains(':')) {
                        val key = trim.substringBefore(':').trim().lowercase()
                        val value = trim.substringAfter(':', "").trim()
                        collectingListKey = null
                        when (key) {
                            "name", "title" -> value.removeSurrounding("\"").takeIf { it.isNotBlank() }?.let { name = it }
                            "description" -> description = value.removeSurrounding("\"").removeSurrounding("'")
                            "trigger" -> triggerRaw = value.removeSurrounding("\"").lowercase()
                            "alwaysapply", "always_apply" -> {
                                if (value.equals("true", ignoreCase = true)) triggerRaw = "always_on"
                            }
                            "paths", "globs", "glob" -> {
                                if (value.isEmpty()) {
                                    collectingListKey = key
                                } else {
                                    value.removeSurrounding("[", "]")
                                        .split(',')
                                        .map { it.trim().removeSurrounding("\"").removeSurrounding("'") }
                                        .filter { it.isNotBlank() }
                                        .forEach { globs.add(it) }
                                }
                            }
                        }
                    }
                }
                body = body.substring(endIdx + 4).trim()
            }
        }
        if (body.isEmpty()) return null

        val trigger = when {
            triggerRaw == "always_on" || triggerRaw == "always" -> RuleTriggerMode.ALWAYS_ON
            triggerRaw == "model_decision" || triggerRaw == "on_demand" || triggerRaw == "manual" -> RuleTriggerMode.MODEL_DECISION
            triggerRaw == "glob" || globs.isNotEmpty() -> RuleTriggerMode.GLOB
            else -> RuleTriggerMode.ALWAYS_ON
        }

        return DiscoveredRuleInfo(
            id = name.lowercase().replace(Regex("[^a-z0-9_-]"), "-"),
            name = name,
            relativePath = relPath,
            trigger = trigger,
            globs = globs.distinct(),
            description = description.ifBlank { body.lines().firstOrNull { !it.startsWith("#") }?.take(90).orEmpty() },
            estimatedTokens = TokenBudgetManager.estimateTokens(body),
            lineCount = body.lines().size,
            content = body
        )
    }

    fun extractReferencedPaths(text: String): Set<String> {
        if (text.isBlank()) return emptySet()
        val out = LinkedHashSet<String>()
        val pathRegex = Regex("""(?:@file:|@folder:|`|(?<=\s|^))([a-zA-Z0-9._-]+(?:/[a-zA-Z0-9._-]+)+/?)""")
        pathRegex.findAll(text).forEach { m ->
            val p = m.groupValues[1].trim().trim('`', '"', '\'')
            if (!p.startsWith("http") && !p.startsWith("//")) out.add(p)
        }
        val extRegex = Regex("""(?:^|\s|`)([a-zA-Z0-9._-]+\.(?:kt|java|py|ts|tsx|js|jsx|md|json|xml|gradle|kts|toml|yaml|yml|rs|go|cpp|c|h))(?=\s|`|$)""")
        extRegex.findAll(text).forEach { m ->
            out.add(m.groupValues[1].trim())
        }
        return out
    }

    fun matchesAnyGlob(candidatePaths: Set<String>, globs: List<String>): Boolean {
        if (candidatePaths.isEmpty() || globs.isEmpty()) return false
        val compiled = globs.mapNotNull { globToRegex(it) }
        return candidatePaths.any { path ->
            val norm = path.replace('\\', '/').trimStart('/')
            compiled.any { rx -> rx.matches(norm) || rx.matches(norm.substringAfterLast('/')) }
        }
    }

    private fun globToRegex(glob: String): Regex? = runCatching {
        val norm = glob.trim().replace('\\', '/').trimStart('/')
        val sb = StringBuilder("^")
        var i = 0
        while (i < norm.length) {
            when (val ch = norm[i]) {
                '*' -> {
                    if (i + 1 < norm.length && norm[i + 1] == '*') {
                        if (i + 2 < norm.length && norm[i + 2] == '/') {
                            sb.append("(?:.*/)?")
                            i += 3
                            continue
                        } else {
                            sb.append(".*")
                            i += 2
                            continue
                        }
                    } else {
                        sb.append("[^/]*")
                    }
                }
                '?' -> sb.append("[^/]")
                '.', '+', '(', ')', '[', ']', '{', '}', '^', '$', '|' -> sb.append('\\').append(ch)
                else -> sb.append(ch)
            }
            i++
        }
        sb.append("$")
        Regex(sb.toString(), RegexOption.IGNORE_CASE)
    }.getOrNull()

    // --- Structured Cross-Worktree Auto-Memory ---

    fun saveAutoMemoryNote(
        workspaceDir: File,
        entry: String,
        target: String = "memory",
        topic: String = "",
        category: String = ""
    ): Pair<File, String> {
        val stripped = entry.trim().removePrefix("- ").trim()
        require(stripped.isNotEmpty()) { "Memory note cannot be blank" }
        val cleanCat = category.trim().lowercase().replace(Regex("[^a-z0-9_-]"), "")
        val cleanTopic = topic.trim().lowercase().replace(Regex("[^a-z0-9_-]"), "")
        val tagged = when {
            cleanTopic.isNotBlank() && !stripped.startsWith("[$cleanTopic]") -> "[$cleanTopic] $stripped"
            cleanCat.isNotBlank() && !stripped.startsWith("[$cleanCat]") -> "[$cleanCat] $stripped"
            else -> stripped
        }
        val bullet = "- $tagged"

        val harnessDir = resolveSharedHarnessDir(workspaceDir)
        val targetFile = when (target.lowercase()) {
            "claude" -> File(workspaceDir, "CLAUDE.local.md")
            "agents" -> File(workspaceDir, "AGENTS.md")
            else -> if (cleanTopic.isNotBlank()) {
                File(harnessDir, "memory/$cleanTopic.md").apply { parentFile?.mkdirs() }
            } else {
                File(harnessDir, "memory.md").apply { parentFile?.mkdirs() }
            }
        }

        val before = if (targetFile.exists()) targetFile.readText(Charsets.UTF_8) else ""
        val newVec = LocalEmbedder.embed(stripped)
        val duplicate = before.lines().any { line ->
            val norm = line.trim().removePrefix("- ").trim()
            norm.isNotEmpty() && !norm.startsWith("#") && (
                norm.equals(tagged, ignoreCase = true) ||
                    norm.equals(stripped, ignoreCase = true) ||
                    LocalEmbedder.cosineSimilarity(newVec, LocalEmbedder.embed(norm)) >= 0.88
                )
        }
        if (duplicate) {
            return targetFile to "Already saved in ${targetFile.name} (skipped duplicate): $bullet"
        }

        val heading = when {
            target.equals("claude", ignoreCase = true) -> "# Local Claude Instructions (CLAUDE.local.md)"
            target.equals("agents", ignoreCase = true) -> "# Workspace Agent Instructions (AGENTS.md)"
            cleanTopic.isNotBlank() -> "# Auto-Memory Topic: $cleanTopic"
            else -> "# Harness Auto-Memory"
        }
        val after = if (before.isBlank()) "$heading\n\n$bullet\n" else "${before.trimEnd()}\n$bullet\n"
        targetFile.writeText(after, Charsets.UTF_8)

        if (target.lowercase() !in setOf("claude", "agents")) {
            syncAutoMemoryIndex(harnessDir)
        }
        return targetFile to "Saved to ${targetFile.name}: $bullet"
    }

    private fun syncAutoMemoryIndex(harnessDir: File) {
        runCatching {
            val memDir = File(harnessDir, "memory").apply { mkdirs() }
            val topicFiles = memDir.listFiles { f ->
                f.isFile && f.extension.equals("md", ignoreCase = true) && !f.name.equals("MEMORY.md", ignoreCase = true)
            }?.sortedBy { it.name.lowercase() }.orEmpty()
            val rootFile = File(harnessDir, "memory.md")
            val indexMd = buildString {
                appendLine("# Auto-Memory Index (MEMORY.md)")
                appendLine()
                if (rootFile.exists()) {
                    val count = rootFile.readLines(Charsets.UTF_8).count { it.trim().startsWith("- ") }
                    appendLine("- [../memory.md](../memory.md): $count general workspace notes")
                }
                topicFiles.forEach { tf ->
                    val count = tf.readLines(Charsets.UTF_8).count { it.trim().startsWith("- ") }
                    appendLine("- [${tf.name}](${tf.name}): $count notes on `${tf.nameWithoutExtension}`")
                }
            }
            File(memDir, "MEMORY.md").writeText(indexMd, Charsets.UTF_8)
        }
    }

    fun loadAllMemoryBullets(workspaceDir: File?): List<Pair<String, String>> {
        if (workspaceDir == null || !workspaceDir.exists()) return emptyList()
        val primaryDir = resolveSharedHarnessDir(workspaceDir)
        val legacyDir = File(workspaceDir, ".harness")
        val candidateDirs = listOfNotNull(
            primaryDir,
            legacyDir.takeIf { it.exists() && it.canonicalPath != primaryDir.canonicalPath }
        )
        val out = mutableListOf<Pair<String, String>>()
        val seenBullets = HashSet<String>()
        for (harnessDir in candidateDirs) {
            val rootMem = File(harnessDir, "memory.md")
            if (rootMem.exists() && rootMem.isFile) {
                runCatching { rootMem.readLines(Charsets.UTF_8) }.getOrDefault(emptyList())
                    .map { it.trim() }
                    .filter { it.isNotEmpty() && !it.startsWith("#") }
                    .forEach { bullet ->
                        if (seenBullets.add(bullet.lowercase())) out.add("memory.md" to bullet)
                    }
            }
            val topicDir = File(harnessDir, "memory")
            if (topicDir.exists() && topicDir.isDirectory) {
                topicDir.listFiles { f ->
                    f.isFile && f.extension.equals("md", ignoreCase = true) && !f.name.equals("MEMORY.md", ignoreCase = true)
                }?.sortedBy { it.name.lowercase() }?.forEach { tf ->
                    runCatching { tf.readLines(Charsets.UTF_8) }.getOrDefault(emptyList())
                        .map { it.trim() }
                        .filter { it.isNotEmpty() && !it.startsWith("#") }
                        .forEach { bullet ->
                            if (seenBullets.add(bullet.lowercase())) out.add("memory/${tf.name}" to bullet)
                        }
                }
            }
        }
        return out
    }

    // --- Diff-Gated `/init` Blueprint Generator ---

    fun buildInitProposal(projectDir: File): InitBlueprintProposal {
        val dir = if (projectDir.exists() && projectDir.isDirectory) projectDir else projectDir.apply { mkdirs() }
        val projectName = dir.name.ifBlank { "workspace" }
        val stack = mutableListOf<String>()
        val commands = mutableListOf<String>()

        if (File(dir, "build.gradle.kts").exists() || File(dir, "build.gradle").exists() || File(dir, "settings.gradle.kts").exists()) {
            stack.add("Kotlin / Gradle")
            if (File(dir, "app/build.gradle.kts").exists() || File(dir, "app/src/main/AndroidManifest.xml").exists()) {
                stack.add("Android Jetpack Compose")
                commands.add("- Unit tests: `./gradlew testDebugUnitTest`")
                commands.add("- Debug APK: `./gradlew assembleDebug`")
            } else {
                commands.add("- Build & test: `./gradlew test`")
            }
        }
        if (File(dir, "package.json").exists()) {
            stack.add("Node.js / TypeScript")
            commands.add("- Install & test: `npm test` / `npm run build`")
        }
        if (File(dir, "pyproject.toml").exists() || File(dir, "requirements.txt").exists()) {
            stack.add("Python")
            commands.add("- Run tests: `pytest`")
        }
        if (File(dir, "Cargo.toml").exists()) {
            stack.add("Rust (Cargo)")
            commands.add("- Check & test: `cargo test`")
        }
        if (File(dir, "go.mod").exists()) {
            stack.add("Go")
            commands.add("- Test: `go test ./...`")
        }
        if (stack.isEmpty()) {
            stack.add("General Workspace")
            commands.add("- Inspect files before editing and verify outputs with sandboxed tools.")
        }

        val topDirs = dir.listFiles()
            ?.filter { it.isDirectory && !it.name.startsWith(".") }
            ?.sortedBy { it.name.lowercase() }
            ?.take(12)
            ?.map { "`${it.name}/`" }
            .orEmpty()

        val claudeMd = buildString {
            appendLine("# CLAUDE.md — $projectName")
            appendLine()
            appendLine("## Stack & Overview")
            appendLine("- Detected stack: ${stack.joinToString(", ")}")
            if (topDirs.isNotEmpty()) {
                appendLine("- Key directories: ${topDirs.joinToString(", ")}")
            }
            appendLine()
            appendLine("## Commands & Verification")
            commands.forEach { appendLine(it) }
            appendLine()
            appendLine("## Conventions")
            appendLine("- Keep edits surgical; read target files before modifying them.")
            appendLine("- Prefer modular scoped rules in `.claude/rules/` or `.agents/rules/` and reusable workflows in `.harness/skills/`.")
        }.trimEnd() + "\n"

        val agentsMd = buildString {
            appendLine("# AGENTS.md — $projectName")
            appendLine()
            appendLine("- Stack: ${stack.joinToString(", ")}")
            commands.forEach { appendLine(it) }
            appendLine("- Ground every factual or file claim in verified tool outputs.")
            appendLine("- Use `/plan` for multi-file refactors, `/grill-me` to clarify requirements, and `/doctor` to audit prompt/skill token budgets.")
        }.trimEnd() + "\n"

        val drafts = listOf("CLAUDE.md" to claudeMd, "AGENTS.md" to agentsMd).map { (fileName, proposed) ->
            val f = File(dir, fileName)
            val existed = f.exists() && f.isFile
            val before = if (existed) runCatching { f.readText(Charsets.UTF_8) }.getOrDefault("") else ""
            InitFileDraft(
                fileName = fileName,
                existedBefore = existed,
                proposedContent = proposed,
                unifiedDiff = UnifiedDiffGenerator.diff(fileName, before, proposed)
            )
        }

        return InitBlueprintProposal(
            projectName = projectName,
            detectedStack = stack,
            drafts = drafts
        )
    }

    fun applyInitProposal(projectDir: File, overwriteExisting: Boolean = false): List<String> {
        val proposal = buildInitProposal(projectDir)
        val written = mutableListOf<String>()
        for (draft in proposal.drafts) {
            val target = File(projectDir, draft.fileName)
            if (!draft.existedBefore || overwriteExisting) {
                target.writeText(draft.proposedContent, Charsets.UTF_8)
                written.add(draft.fileName)
            }
        }
        return written
    }
}
