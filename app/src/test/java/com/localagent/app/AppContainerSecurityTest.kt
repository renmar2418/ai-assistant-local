package com.localagent.app

import com.localagent.app.core.llm.LlmConfig
import com.localagent.app.core.model.McpServerConfig
import com.localagent.app.core.model.ModelProviderType
import com.localagent.app.core.model.withoutSecrets
import com.localagent.app.core.storage.InMemorySecretKeyValueStore
import com.localagent.app.core.storage.JvmAesGcmCryptoBackend
import com.localagent.app.core.storage.SecureSecretStore
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.*
import org.junit.Test

/**
 * Security contract tests for AppContainer secret-stripping (`LlmConfig.withoutSecrets()`),
 * cloud profile secret hydration, and `McpServerConfig` auth-header encryption/decryption codecs.
 */
class AppContainerSecurityTest {

    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    @Test
    fun llmConfig_withoutSecretsStripsApiKeyAndPreservesModelAndProfileSettings() {
        val original = LlmConfig(
            providerType = ModelProviderType.OPENAI_COMPATIBLE,
            baseUrl = "https://openrouter.ai/api/v1",
            apiKey = "sk-or-v1-top-secret-key-xyz",
            modelName = "deepseek/deepseek-r1:free",
            activeCloudPresetId = "openrouter",
            activeCloudProfileId = "profile-openrouter-main",
            temperature = 0.25f,
            maxTokens = 2048,
            contextLength = 32768
        )

        val stripped = original.withoutSecrets()
        assertEquals("apiKey must be stripped to empty string", "", stripped.apiKey)
        assertEquals(original.providerType, stripped.providerType)
        assertEquals(original.baseUrl, stripped.baseUrl)
        assertEquals(original.modelName, stripped.modelName)
        assertEquals(original.activeCloudPresetId, stripped.activeCloudPresetId)
        assertEquals(original.activeCloudProfileId, stripped.activeCloudProfileId)
        assertEquals(original.temperature, stripped.temperature, 0.0001f)
        assertEquals(original.maxTokens, stripped.maxTokens)
        assertEquals(original.contextLength, stripped.contextLength)

        // Serialized JSON of stripped config must contain zero raw secret bytes
        val encoded = json.encodeToString(stripped)
        assertFalse("Serialized stripped LlmConfig must never contain raw apiKey", encoded.contains("top-secret-key-xyz"))
        val decoded = json.decodeFromString<LlmConfig>(encoded)
        assertEquals("", decoded.apiKey)
        assertEquals("profile-openrouter-main", decoded.activeCloudProfileId)
    }

    @Test
    fun mcpServerConfig_secretCodecAndDecoderRoundTripWithSecureSecretStore() {
        val kv = InMemorySecretKeyValueStore()
        val secretStore = SecureSecretStore(kv, JvmAesGcmCryptoBackend())
        val secretCodec: (String) -> String = secretStore::encryptText
        val secretDecoder: (String) -> String = secretStore::decryptText

        // Simulates SqliteMcpServerConfigStore encoding/decoding logic on JVM
        fun encodeMcpAuth(server: McpServerConfig): String =
            if (server.authHeader.isBlank()) "" else secretCodec(server.authHeader)

        fun decodeMcpAuth(rawDbAuth: String): String =
            if (rawDbAuth.isBlank()) "" else secretDecoder(rawDbAuth)

        // 1) Blank auth stays blank
        val noAuth = McpServerConfig("s1", "Public MCP", endpointUrl = "https://mcp.example.com", authHeader = "")
        assertEquals("", encodeMcpAuth(noAuth))
        assertEquals("", decodeMcpAuth(""))

        // 2) Bearer token round-trip
        val bearerServer = McpServerConfig(
            id = "s2",
            name = "Private MCP",
            endpointUrl = "https://mcp.private.dev/rpc",
            authHeader = "Bearer mcp-secret-token-42"
        )
        val persistedBearer = encodeMcpAuth(bearerServer)
        assertTrue("Persisted MCP auth_header must be encrypted", SecureSecretStore.isEncryptedPayload(persistedBearer))
        assertFalse(persistedBearer.contains("mcp-secret-token-42"))
        assertEquals("Bearer mcp-secret-token-42", decodeMcpAuth(persistedBearer))

        // 3) Custom header round-trip
        val customServer = McpServerConfig(
            id = "s3",
            name = "Custom Header MCP",
            endpointUrl = "https://mcp.custom.dev/rpc",
            authHeader = "X-API-Key: custom-val-999"
        )
        val persistedCustom = encodeMcpAuth(customServer)
        assertTrue(SecureSecretStore.isEncryptedPayload(persistedCustom))
        assertEquals("X-API-Key: custom-val-999", decodeMcpAuth(persistedCustom))

        // 4) Legacy plaintext row in SQLite decodes losslessly
        assertEquals("Bearer legacy-plain-mcp", decodeMcpAuth("Bearer legacy-plain-mcp"))

        // 5) After resetAllSecrets(), undecryptable auth_header returns "" gracefully (no crash)
        secretStore.resetAllSecrets()
        assertEquals("", decodeMcpAuth(persistedBearer))
    }

    @Test
    fun cloudProfileSecretHydration_restoresApiKeyFromSecureStoreByProfileId() {
        val secretStore = SecureSecretStore(InMemorySecretKeyValueStore(), JvmAesGcmCryptoBackend())
        val profileKey = "cloud_profile_api_key:prof-anthropic"
        secretStore.putSecret(profileKey, "sk-ant-vault-secret-777")

        val strippedCfg = LlmConfig(
            providerType = ModelProviderType.OPENAI_COMPATIBLE,
            baseUrl = "https://api.anthropic.com/v1",
            apiKey = "sk-ant-vault-secret-777",
            modelName = "claude-3-7-sonnet",
            activeCloudProfileId = "prof-anthropic"
        ).withoutSecrets()

        assertEquals("", strippedCfg.apiKey)

        val hydrator: (LlmConfig) -> LlmConfig = { cfg ->
            if (cfg.apiKey.isNotBlank()) {
                cfg
            } else {
                val restored = cfg.activeCloudProfileId
                    .takeIf { it.isNotBlank() }
                    ?.let { secretStore.getSecret("cloud_profile_api_key:$it") }
                    .orEmpty()
                if (restored.isNotBlank()) cfg.copy(apiKey = restored) else cfg
            }
        }

        val hydrated = hydrator(strippedCfg)
        assertEquals("sk-ant-vault-secret-777", hydrated.apiKey)
        assertEquals("prof-anthropic", hydrated.activeCloudProfileId)
    }
}
