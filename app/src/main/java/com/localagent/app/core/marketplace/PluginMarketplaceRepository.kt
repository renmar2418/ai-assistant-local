package com.localagent.app.core.marketplace

import com.localagent.app.core.model.McpServerConfig
import com.localagent.app.core.storage.McpServerConfigStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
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

/**
 * Smart Android Plugin & Customizations Marketplace Repository:
 * - Curated `Built for Android`, `Developer & Web MCPs`, and `Skills & Workflows` shelves
 * - Supports importing external JSON marketplace catalogs over HTTPS
 * - 1-tap install/remove directly persists MCP endpoints into [McpServerConfigStore]
 *   or writes real Markdown skills into `<workspace>/.harness/skills/`
 */
class PluginMarketplaceRepository(
    private val workspaceDir: File,
    private val mcpServerConfigStore: McpServerConfigStore
) {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private val httpClient = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .build()

    private val customItems = mutableListOf<MarketplaceItem>()

    fun catalogItems(): List<MarketplaceItem> = BUILTIN_CATALOG + customItems

    fun isInstalled(item: MarketplaceItem): Boolean = when (item.kind) {
        MarketplaceItemKind.BUILT_IN_ANDROID -> true
        MarketplaceItemKind.MCP_SERVER -> mcpServerConfigStore.listServers().any {
            it.id == "mkt_${item.id}" || it.endpointUrl.equals(item.mcpEndpointUrl, ignoreCase = true)
        }
        MarketplaceItemKind.SKILL -> {
            val file = skillFileFor(item)
            file.exists() && file.isFile
        }
    }

    fun installItem(item: MarketplaceItem): Result<String> = runCatching {
        when (item.kind) {
            MarketplaceItemKind.BUILT_IN_ANDROID -> "${item.name} is built into AI Assistant Local and active."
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
                "Installed MCP preset '${item.name}'. Refresh MCP tools to connect."
            }
            MarketplaceItemKind.SKILL -> {
                val target = skillFileFor(item)
                target.parentFile?.mkdirs()
                target.writeText(item.skillPromptBody.ifBlank {
                    """
                    ---
                    name: ${item.name}
                    command: ${item.skillCommand.ifBlank { item.id }}
                    description: ${item.description}
                    ---
                    # ${item.name}
                    ${item.description}
                    """.trimIndent()
                })
                "Installed skill '/${item.skillCommand.ifBlank { item.id }}' into .harness/skills/."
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
                if (target != null) {
                    mcpServerConfigStore.deleteServer(target.id)
                    "Removed MCP server '${item.name}'."
                } else {
                    "MCP server '${item.name}' was not installed."
                }
            }
            MarketplaceItemKind.SKILL -> {
                val file = skillFileFor(item)
                if (file.exists()) file.delete()
                "Removed skill '${item.name}'."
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
                tagged.size
            }
        }
    }

    private fun skillFileFor(item: MarketplaceItem): File {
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
