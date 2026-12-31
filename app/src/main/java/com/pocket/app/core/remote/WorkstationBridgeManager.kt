package com.pocket.app.core.remote

import com.pocket.app.core.llm.LlmConfig
import com.pocket.app.core.model.McpServerConfig
import com.pocket.app.core.model.ModelProviderType
import com.pocket.app.core.model.PairedWorkstation
import com.pocket.app.core.storage.PocketPaths
import com.pocket.app.core.storage.SecureSecretStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.net.URI
import java.net.URLDecoder
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

data class PairingImportResult(
    val workstation: PairedWorkstation,
    val tokenStored: Boolean
)

/**
 * Antigravity Mobile Paired Workstation Remote Control Bridge:
 * - Persists paired LAN/Tailscale/HTTPS workstations (OpenAI-compatible LLM + Streamable HTTP MCP)
 *   with tokens stored exclusively in [SecureSecretStore] (Android Keystore AES-256-GCM).
 * - Tracks per-session biometric/screen-lock unlock state for workstations with [PairedWorkstation.requireBiometric].
 * - Parses 1-paste `antigravity-local://pair?...` URIs or JSON payloads emitted by `scripts/remote-control-host.py`.
 */
class WorkstationBridgeManager(
    private val workspaceDir: File,
    private val secretStore: SecureSecretStore? = null,
    private val httpClient: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(4, TimeUnit.SECONDS)
        .readTimeout(6, TimeUnit.SECONDS)
        .build(),
    private val pocketPaths: PocketPaths = PocketPaths.forWorkspace(workspaceDir)
) {
    private val json = Json { ignoreUnknownKeys = true; prettyPrint = true; encodeDefaults = true }
    private val storeFile = pocketPaths.pairedWorkstationsJsonFile
    private val legacyStoreFile = File(workspaceDir, ".harness/paired_workstations.json")
    private val inMemoryTokens = ConcurrentHashMap<String, String>()
    private val unlockedIds = ConcurrentHashMap.newKeySet<String>()

    fun listWorkstations(): List<PairedWorkstation> {
        val src = when {
            storeFile.exists() && storeFile.isFile -> storeFile
            legacyStoreFile.exists() && legacyStoreFile.isFile -> legacyStoreFile
            else -> return emptyList()
        }
        return runCatching {
            json.decodeFromString<List<PairedWorkstation>>(src.readText(Charsets.UTF_8))
        }.getOrDefault(emptyList())
    }

    private fun saveAll(list: List<PairedWorkstation>) {
        runCatching {
            storeFile.parentFile?.mkdirs()
            storeFile.writeText(json.encodeToString(list), Charsets.UTF_8)
        }
    }

    fun getToken(workstationId: String): String {
        val secret = secretStore?.getSecret(secretKey(workstationId))
        if (!secret.isNullOrBlank()) return secret
        return inMemoryTokens[workstationId].orEmpty()
    }

    fun saveToken(workstationId: String, token: String) {
        val clean = token.trim()
        if (clean.isBlank()) {
            secretStore?.removeSecret(secretKey(workstationId))
            inMemoryTokens.remove(workstationId)
        } else {
            secretStore?.putSecret(secretKey(workstationId), clean)
            inMemoryTokens[workstationId] = clean
        }
    }

    fun isUnlocked(workstation: PairedWorkstation): Boolean =
        !workstation.requireBiometric || workstation.id in unlockedIds

    fun markUnlocked(workstationId: String) {
        unlockedIds.add(workstationId)
    }

    fun lockAll() {
        unlockedIds.clear()
    }

    fun upsertWorkstation(station: PairedWorkstation, bearerToken: String? = null): PairedWorkstation {
        val existing = listWorkstations().toMutableList()
        val idx = existing.indexOfFirst { it.id == station.id }
        if (idx >= 0) existing[idx] = station else existing.add(station)
        saveAll(existing)
        if (bearerToken != null) {
            saveToken(station.id, bearerToken)
        }
        return station
    }

    fun removeWorkstation(workstationId: String) {
        val next = listWorkstations().filterNot { it.id == workstationId }
        saveAll(next)
        saveToken(workstationId, "")
        unlockedIds.remove(workstationId)
    }

    fun parseAndImportPairing(rawInput: String): Result<PairingImportResult> = runCatching {
        val trimmed = rawInput.trim()
        require(trimmed.isNotBlank()) { "Pairing link or JSON payload cannot be empty" }

        val (station, token) = if (trimmed.startsWith("{")) {
            val obj = json.parseToJsonElement(trimmed).jsonObject
            val baseUrl = obj["baseUrl"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                .ifBlank { obj["url"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty() }
            require(baseUrl.startsWith("http://") || baseUrl.startsWith("https://")) {
                "Invalid workstation baseUrl in JSON payload"
            }
            val name = obj["name"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                .ifBlank { URI(baseUrl).host ?: "Workstation" }
            val mcpUrl = obj["mcpUrl"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                .ifBlank { "${baseUrl.trimEnd('/')}/mcp" }
            val model = obj["model"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
            val tok = obj["token"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
            val id = obj["id"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                .ifBlank { "ws-${UUID.randomUUID().toString().take(8)}" }
            PairedWorkstation(
                id = id,
                name = name,
                baseUrl = baseUrl.trimEnd('/'),
                mcpEndpointUrl = mcpUrl,
                modelName = model,
                requireBiometric = true,
                status = "AVAILABLE"
            ) to tok
        } else if (trimmed.startsWith("antigravity-local://", ignoreCase = true) || trimmed.startsWith("antigravity://", ignoreCase = true)) {
            val uri = URI(trimmed)
            val params = parseQueryParams(uri.rawQuery.orEmpty())
            val baseUrl = params["baseUrl"].orEmpty().ifBlank { params["url"].orEmpty() }
            require(baseUrl.startsWith("http://") || baseUrl.startsWith("https://")) {
                "Pairing URI missing valid baseUrl (http:// or https://)"
            }
            val name = params["name"].orEmpty().ifBlank { URI(baseUrl).host ?: "Workstation" }
            val mcpUrl = params["mcpUrl"].orEmpty().ifBlank { "${baseUrl.trimEnd('/')}/mcp" }
            val model = params["model"].orEmpty()
            val tok = params["token"].orEmpty()
            PairedWorkstation(
                id = params["id"].orEmpty().ifBlank { "ws-${UUID.randomUUID().toString().take(8)}" },
                name = name,
                baseUrl = baseUrl.trimEnd('/'),
                mcpEndpointUrl = mcpUrl,
                modelName = model,
                requireBiometric = true,
                status = "AVAILABLE"
            ) to tok
        } else if (trimmed.startsWith("http://") || trimmed.startsWith("https://")) {
            val uri = URI(trimmed)
            val host = uri.host?.takeIf { it.isNotBlank() } ?: throw IllegalArgumentException("Invalid workstation URL")
            val base = trimmed.trimEnd('/')
            PairedWorkstation(
                id = "ws-${UUID.randomUUID().toString().take(8)}",
                name = host,
                baseUrl = base,
                mcpEndpointUrl = "$base/mcp",
                requireBiometric = true,
                status = "AVAILABLE"
            ) to ""
        } else {
            throw IllegalArgumentException("Expected an antigravity-local://pair?... link, https:// host URL, or JSON payload.")
        }

        val saved = upsertWorkstation(station, token.takeIf { it.isNotBlank() })
        PairingImportResult(workstation = saved, tokenStored = token.isNotBlank())
    }

    suspend fun probeWorkstation(workstationId: String): PairedWorkstation? = withContext(Dispatchers.IO) {
        val current = listWorkstations().firstOrNull { it.id == workstationId } ?: return@withContext null
        val token = getToken(workstationId)
        val healthUrl = "${current.baseUrl.trimEnd('/')}/health"
        val reqBuilder = Request.Builder().url(healthUrl).get()
        if (token.isNotBlank()) reqBuilder.header("Authorization", "Bearer $token")
        val ok = runCatching {
            httpClient.newCall(reqBuilder.build()).execute().use { it.isSuccessful }
        }.getOrDefault(false)

        val nextStatus = when {
            !ok -> "OFFLINE"
            !isUnlocked(current) -> "LOCKED"
            else -> "CONNECTED"
        }
        val updated = current.copy(
            status = nextStatus,
            lastSeenMs = if (ok) System.currentTimeMillis() else current.lastSeenMs
        )
        upsertWorkstation(updated)
    }

    fun buildLlmConfigForWorkstation(station: PairedWorkstation, baseConfig: LlmConfig): LlmConfig {
        val cleanBase = station.baseUrl.trimEnd('/')
        val openAiBase = if (cleanBase.endsWith("/v1")) cleanBase else "$cleanBase/v1"
        return baseConfig.copy(
            providerType = ModelProviderType.OPENAI_COMPATIBLE,
            baseUrl = openAiBase,
            apiKey = getToken(station.id),
            modelName = station.modelName.ifBlank { baseConfig.modelName },
            activeCloudPresetId = "workstation_${station.id}",
            activeCloudProfileId = "workstation_${station.id}"
        )
    }

    fun buildMcpConfigForWorkstation(station: PairedWorkstation): McpServerConfig? {
        val url = station.mcpEndpointUrl.trim()
        if (url.isBlank()) return null
        val tok = getToken(station.id)
        return McpServerConfig(
            id = "ws_${station.id}",
            name = "${station.name} (Remote Host)",
            transportType = "HTTP",
            endpointUrl = url,
            enabled = true,
            authHeader = if (tok.isNotBlank()) "Bearer $tok" else ""
        )
    }

    companion object {
        private fun secretKey(workstationId: String): String = "workstation_token_$workstationId"

        fun parseQueryParams(rawQuery: String): Map<String, String> {
            if (rawQuery.isBlank()) return emptyMap()
            val out = LinkedHashMap<String, String>()
            for (part in rawQuery.split('&')) {
                val idx = part.indexOf('=')
                if (idx <= 0) continue
                val k = URLDecoder.decode(part.substring(0, idx), "UTF-8")
                val v = URLDecoder.decode(part.substring(idx + 1), "UTF-8")
                out[k] = v
            }
            return out
        }
    }
}
