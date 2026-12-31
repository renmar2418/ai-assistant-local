package com.pocket.app.core.marketplace

import com.pocket.app.core.model.McpServerConfig
import com.pocket.app.core.storage.McpServerConfigStore
import com.pocket.app.core.storage.PocketPaths
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.util.concurrent.TimeUnit

@Serializable
enum class MarketplaceItemKind {
    BUILT_IN_ANDROID,
    MCP_SERVER,
    SKILL
}

@Serializable
data class MarketplaceItem(
    val id: String,
    val name: String,
    val shelf: String,
    val kind: MarketplaceItemKind,
    val description: String,
    val version: String = "1.0.0",
    val badge: String = "Android",
    val mcpEndpointUrl: String = "",
    val skillCommand: String = "",
    val skillPromptBody: String = "",
    val customSourceUrl: String = ""
)

@Serializable
data class CustomMarketplaceManifest(
    val name: String = "Custom Marketplace",
    val items: List<MarketplaceItem> = emptyList()
)

@Serializable
data class PocketPluginManifest(
    val id: String,
    val name: String,
    val version: String = "1.0.0",
    val kind: String = "SKILL",
    val description: String = "",
    val enabled: Boolean = true,
    val skillsDir: String = "",
    val mcpConfigFile: String = "",
    val installedAtMs: Long = System.currentTimeMillis()
)

@Serializable
data class PluginMcpEntry(
    val id: String,
    val name: String,
    val endpointUrl: String,
    val enabled: Boolean = true
)

/**
 * Smart Android Plugin & Customizations Marketplace Repository:
 * - Curated `Built for Android`, `Developer & Web MCPs`, and `Skills & Workflows` shelves
 * - Supports importing external JSON marketplace catalogs over HTTPS with disk caching in
 *   `.pocket/pocket/cache/marketplaces/`
 * - 1-tap install/remove creates real `.gemini`-style plugin bundles under
 *   `.pocket/config/plugins/<id>/` (`plugin.json`, `README.md`, `skills/<slug>/SKILL.md`,
 *   `mcp_config.json`) + isolated runtime state dir `.pocket/pocket/plugin_data/<id>/`
 */
class PluginMarketplaceRepository(
    private val workspaceDir: File,
    private val mcpServerConfigStore: McpServerConfigStore,
    private val pocketPaths: PocketPaths = PocketPaths.forWorkspace(workspaceDir)
) {
    private val json = Json { ignoreUnknownKeys = true; prettyPrint = true; encodeDefaults = true }
    private val httpClient = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .build()

    private val customItems = mutableListOf<MarketplaceItem>()

    init {
        loadCachedCustomCatalogs()
    }

    fun catalogItems(): List<MarketplaceItem> = BUILTIN_CATALOG + customItems

    fun listInstalledPluginManifests(): List<PocketPluginManifest> {
        return pocketPaths.pluginsDir
            .takeIf { it.exists() && it.isDirectory }
            ?.listFiles { f -> f.isDirectory }
            ?.sortedBy { it.name.lowercase() }
            ?.mapNotNull { dir ->
                val mf = File(dir, "plugin.json")
                if (!mf.exists() || !mf.isFile) return@mapNotNull null
                runCatching { json.decodeFromString<PocketPluginManifest>(mf.readText(Charsets.UTF_8)) }.getOrNull()
            }
            .orEmpty()
    }

    fun isInstalled(item: MarketplaceItem): Boolean = when (item.kind) {
        MarketplaceItemKind.BUILT_IN_ANDROID -> true
        MarketplaceItemKind.MCP_SERVER -> mcpServerConfigStore.listServers().any {
            it.id == "mkt_${item.id}" || it.endpointUrl.equals(item.mcpEndpointUrl, ignoreCase = true)
        } || File(pluginDirFor(item), "plugin.json").exists()
        MarketplaceItemKind.SKILL -> {
            File(pluginDirFor(item), "plugin.json").exists() ||
                globalSkillFileFor(item).exists() ||
                legacySkillFileFor(item).exists()
        }
    }

    fun installItem(item: MarketplaceItem): Result<String> = runCatching {
        when (item.kind) {
            MarketplaceItemKind.BUILT_IN_ANDROID -> "${item.name} is built into Pocket and active."
            MarketplaceItemKind.MCP_SERVER -> {
                require(item.mcpEndpointUrl.isNotBlank()) { "Missing MCP endpoint URL" }
                mcpServerConfigStore.upsertServer(
                    McpServerConfig(
                        id = "mkt_${item.id}",
                        name = item.name,
                        endpointUrl = item.mcpEndpointUrl,
                        enabled = true
                    )
                )
                val pDir = pluginDirFor(item).apply { mkdirs() }
                pocketPaths.pluginDataDirFor(item.id)
                File(pDir, "mcp_config.json").writeText(
                    json.encodeToString(
                        listOf(
                            PluginMcpEntry(
                                id = "mkt_${item.id}",
                                name = item.name,
                                endpointUrl = item.mcpEndpointUrl,
                                enabled = true
                            )
                        )
                    ),
                    Charsets.UTF_8
                )
                File(pDir, "README.md").writeText("# ${item.name}\n\n${item.description}\n", Charsets.UTF_8)
                File(pDir, "plugin.json").writeText(
                    json.encodeToString(
                        PocketPluginManifest(
                            id = item.id,
                            name = item.name,
                            version = item.version,
                            kind = item.kind.name,
                            description = item.description,
                            mcpConfigFile = "mcp_config.json"
                        )
                    ),
                    Charsets.UTF_8
                )
                "Installed MCP plugin '${item.name}' in .pocket/config/plugins/${pDir.name}/. Refresh MCP tools to connect."
            }
            MarketplaceItemKind.SKILL -> {
                val pDir = pluginDirFor(item).apply { mkdirs() }
                pocketPaths.pluginDataDirFor(item.id)
                val slug = PocketPaths.safeSlug(item.skillCommand.ifBlank { item.id }, fallback = "skill")
                val skillFile = File(File(File(pDir, "skills"), slug).apply { mkdirs() }, "SKILL.md")
                skillFile.writeText(item.skillPromptBody.ifBlank {
                    """
                    ---
                    name: ${item.name}
                    command: $slug
                    description: ${item.description}
                    ---
                    # ${item.name}
                    ${item.description}
                    """.trimIndent()
                }, Charsets.UTF_8)
                File(pDir, "README.md").writeText("# ${item.name}\n\n${item.description}\n", Charsets.UTF_8)
                File(pDir, "plugin.json").writeText(
                    json.encodeToString(
                        PocketPluginManifest(
                            id = item.id,
                            name = item.name,
                            version = item.version,
                            kind = item.kind.name,
                            description = item.description,
                            skillsDir = "skills"
                        )
                    ),
                    Charsets.UTF_8
                )
                "Installed skill plugin '/$slug' in .pocket/config/plugins/${pDir.name}/."
            }
        }
    }

    fun uninstallItem(item: MarketplaceItem): Result<String> = runCatching {
        when (item.kind) {
            MarketplaceItemKind.BUILT_IN_ANDROID -> "Built-in Android capabilities can be toggled in Settings -> Permissions."
            MarketplaceItemKind.MCP_SERVER -> {
                val target = mcpServerConfigStore.listServers().firstOrNull {
                    it.id == "mkt_${item.id}" || it.endpointUrl.equals(item.mcpEndpointUrl, ignoreCase = true)
                }
                val pDir = pluginDirFor(item)
                val removedDir = pDir.exists() && pDir.deleteRecursively()
                if (target != null) {
                    mcpServerConfigStore.deleteServer(target.id)
                    "Removed MCP plugin '${item.name}'."
                } else if (removedDir) {
                    "Removed MCP plugin bundle '${item.name}'."
                } else {
                    "MCP server '${item.name}' was not installed."
                }
            }
            MarketplaceItemKind.SKILL -> {
                val pDir = pluginDirFor(item)
                if (pDir.exists()) pDir.deleteRecursively()
                val gFile = globalSkillFileFor(item)
                if (gFile.exists()) gFile.delete()
                val legacyFile = legacySkillFileFor(item)
                if (legacyFile.exists()) legacyFile.delete()
                "Removed skill plugin '${item.name}'."
            }
        }
    }

    suspend fun importCustomMarketplaceUrl(url: String): Result<Int> = withContext(Dispatchers.IO) {
        runCatching {
            val trimmed = url.trim()
            require(trimmed.startsWith("https://")) { "Custom marketplace URLs must use HTTPS." }
            val req = Request.Builder().url(trimmed).header("Accept", "application/json").build()
            httpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) error("HTTP ${resp.code} fetching custom marketplace")
                val body = resp.body?.string().orEmpty().take(512_000)
                val manifest = json.decodeFromString<CustomMarketplaceManifest>(body)
                val tagged = manifest.items.map { it.copy(customSourceUrl = trimmed) }
                customItems.removeAll { it.customSourceUrl == trimmed }
                customItems.addAll(tagged)
                cacheCustomMarketplace(trimmed, manifest.copy(items = tagged))
                tagged.size
            }
        }
    }

    private fun cacheCustomMarketplace(url: String, manifest: CustomMarketplaceManifest) {
        runCatching {
            pocketPaths.marketplaceCacheDir.mkdirs()
            val slug = PocketPaths.safeSlug(url.removePrefix("https://"), fallback = "custom")
            File(pocketPaths.marketplaceCacheDir, "$slug.json").writeText(
                json.encodeToString(manifest),
                Charsets.UTF_8
            )
        }
    }

    private fun loadCachedCustomCatalogs() {
        runCatching {
            pocketPaths.marketplaceCacheDir
                .takeIf { it.exists() && it.isDirectory }
                ?.listFiles { f -> f.isFile && f.extension.equals("json", ignoreCase = true) }
                ?.sortedBy { it.name.lowercase() }
                ?.forEach { file ->
                    runCatching {
                        val manifest = json.decodeFromString<CustomMarketplaceManifest>(file.readText(Charsets.UTF_8))
                        manifest.items.forEach { item ->
                            if (customItems.none { it.id == item.id }) {
                                customItems.add(item)
                            }
                        }
                    }
                }
        }
    }

    private fun pluginDirFor(item: MarketplaceItem): File = pocketPaths.pluginDir(item.id)

    private fun globalSkillFileFor(item: MarketplaceItem): File {
        val slug = PocketPaths.safeSlug(item.skillCommand.ifBlank { item.id }, fallback = "skill")
        return File(File(pocketPaths.skillsDir, slug), "SKILL.md")
    }

    private fun legacySkillFileFor(item: MarketplaceItem): File {
        val slug = item.skillCommand.ifBlank { item.id }.replace(Regex("[^a-zA-Z0-9_-]"), "-")
        return File(workspaceDir, ".harness/skills/$slug.md")
    }

    companion object {
        const val SHELF_ANDROID = "Built for Android"
        const val SHELF_MCP = "Developer & Web MCPs"
        const val SHELF_SKILLS = "Skills & Workflows"

        val BUILTIN_CATALOG: List<MarketplaceItem> = listOf(
            MarketplaceItem(
                id = "android-saf-documents",
                name = "Workspace SAF DocumentsProvider",
                shelf = SHELF_ANDROID,
                kind = MarketplaceItemKind.BUILT_IN_ANDROID,
                description = "Rootlessly browse and edit your agent workspace from Android's system Files app with secret-path exclusions.",
                version = "1.4.11",
                badge = "Active"
            ),
            MarketplaceItem(
                id = "android-shizuku-bridge",
                name = "Shizuku (Rish) Shell Bridge",
                shelf = SHELF_ANDROID,
                kind = MarketplaceItemKind.BUILT_IN_ANDROID,
                description = "Optional rootless ADB-level shell automation & silent APK installation via Shizuku/Sui.",
                version = "1.4.11",
                badge = "Bridge"
            ),
            MarketplaceItem(
                id = "android-usb-otg-bridge",
                name = "USB-C OTG Loopback Bridge",
                shelf = SHELF_ANDROID,
                kind = MarketplaceItemKind.BUILT_IN_ANDROID,
                description = "Local 127.0.0.1:45159 Bearer-authenticated bridge wrapping Android UsbManager for ADB, Fastboot & UART.",
                version = "1.4.11",
                badge = "OTG"
            ),
            MarketplaceItem(
                id = "android-live-voice",
                name = "Full-Duplex Live Voice (HW AEC)",
                shelf = SHELF_ANDROID,
                kind = MarketplaceItemKind.BUILT_IN_ANDROID,
                description = "MODE_IN_COMMUNICATION voice loop with hardware AcousticEchoCanceler, NoiseSuppressor & headset routing.",
                version = "1.4.11",
                badge = "Voice"
            ),
            MarketplaceItem(
                id = "mcp-context7",
                name = "Context7 Documentation MCP",
                shelf = SHELF_MCP,
                kind = MarketplaceItemKind.MCP_SERVER,
                description = "Up-to-date library and framework documentation search over Streamable HTTP MCP.",
                version = "2025-03",
                badge = "MCP",
                mcpEndpointUrl = "https://mcp.context7.com/mcp"
            ),
            MarketplaceItem(
                id = "mcp-local-dev",
                name = "Localhost MCP Server (:8080)",
                shelf = SHELF_MCP,
                kind = MarketplaceItemKind.MCP_SERVER,
                description = "Connect to a local Termux or LAN Streamable HTTP MCP server running on 127.0.0.1:8080/mcp.",
                version = "1.0.0",
                badge = "Local",
                mcpEndpointUrl = "http://127.0.0.1:8080/mcp"
            ),
            MarketplaceItem(
                id = "mcp-github-copilot",
                name = "GitHub Remote MCP",
                shelf = SHELF_MCP,
                kind = MarketplaceItemKind.MCP_SERVER,
                description = "Official GitHub Streamable HTTP MCP endpoint for repository, issue, and PR workflows.",
                version = "1.0.0",
                badge = "MCP",
                mcpEndpointUrl = "https://api.githubcopilot.com/mcp/"
            ),
            MarketplaceItem(
                id = "skill-code-review",
                name = "Senior Code Review",
                shelf = SHELF_SKILLS,
                kind = MarketplaceItemKind.SKILL,
                description = "Structured security, performance, and regression review checklist for diffs and files.",
                version = "1.0.0",
                badge = "Skill",
                skillCommand = "code-review",
                skillPromptBody = """
                    ---
                    name: Senior Code Review
                    command: code-review
                    description: Structured security, performance, and regression review for code changes.
                    read-only: true
                    ---
                    # Senior Code Review
                    Review the referenced files or git diff carefully:
                    1. Identify correctness bugs, edge cases, and concurrency/lifecycle hazards.
                    2. Flag security issues (secret leaks, injection, unsafe paths, SSRF).
                    3. Highlight concrete minimal fixes with file and line references.
                """.trimIndent()
            ),
            MarketplaceItem(
                id = "skill-android-debug",
                name = "Android & ADB Diagnostics",
                shelf = SHELF_SKILLS,
                kind = MarketplaceItemKind.SKILL,
                description = "Step-by-step Android logcat, memory, USB-C OTG, and Shizuku diagnostics playbook.",
                version = "1.0.0",
                badge = "Skill",
                skillCommand = "android-debug",
                skillPromptBody = """
                    ---
                    name: Android & ADB Diagnostics
                    command: android-debug
                    description: Diagnose Android crashes, storage, USB-C OTG, and Shizuku environment issues.
                    ---
                    # Android & ADB Diagnostics
                    Inspect available workspace files, Shizuku status, and USB-C OTG devices before recommending fixes.
                    Prefer read-only inspection commands first and report exact evidence.
                """.trimIndent()
            ),
            MarketplaceItem(
                id = "skill-deep-research",
                name = "Deep Synthesis & Citations",
                shelf = SHELF_SKILLS,
                kind = MarketplaceItemKind.SKILL,
                description = "Multi-source synthesis comparing local RAG documents and web pages with clear citations.",
                version = "1.0.0",
                badge = "Skill",
                skillCommand = "deep-research",
                skillPromptBody = """
                    ---
                    name: Deep Synthesis & Citations
                    command: deep-research
                    description: Conduct structured multi-source research combining local RAG and web results.
                    ---
                    # Deep Synthesis & Citations
                    1. Search the local RAG knowledge base first.
                    2. Cross-check key claims with web research when Browser/Web is enabled.
                    3. Present a clear executive summary, comparison table, and inline citations.
                """.trimIndent()
            )
        )
    }
}
