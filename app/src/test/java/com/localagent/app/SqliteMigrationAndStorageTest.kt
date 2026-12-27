package com.localagent.app

import com.localagent.app.core.model.*
import com.localagent.app.core.storage.*
import org.junit.Assert.*
import org.junit.Test
import java.util.Base64

/**
 * Verification suite for Wave 1 (v1.4.6) Keystore Secret Vault (`SecureSecretStore`)
 * and SQLite v3 Storage / Retention / Summary contracts.
 */
class SqliteMigrationAndStorageTest {

    @Test
    fun secureSecretStore_encryptDecryptRoundTripAndIdempotency() {
        val kv = InMemorySecretKeyValueStore()
        val backend = JvmAesGcmCryptoBackend(isHardwareBacked = false)
        val store = SecureSecretStore(kv, backend)

        assertFalse(store.isHardwareKeystoreActive())

        val secret = "sk-or-v1-super-secret-token-987654321"
        store.putSecret("cloud_api_key", secret)

        val storedRaw = kv.getString("cloud_api_key")
        assertNotNull(storedRaw)
        assertTrue("Stored payload must have enc:v1: prefix", SecureSecretStore.isEncryptedPayload(storedRaw))
        assertFalse("Plaintext must never sit in underlying KV store", storedRaw!!.contains("super-secret"))
        assertEquals(secret, store.getSecret("cloud_api_key"))

        // encryptText is idempotent on already-encrypted payloads and preserves empty string
        assertEquals("", store.encryptText(""))
        assertEquals("", store.decryptText(""))
        val cipher = store.encryptText("ghp_1234567890")
        assertTrue(cipher.startsWith(SecureSecretStore.ENC_PREFIX))
        assertEquals("Already-encrypted payload must not be double-encrypted", cipher, store.encryptText(cipher))
        assertEquals("ghp_1234567890", store.decryptText(cipher))

        // Removing or putting empty deletes key
        store.putSecret("cloud_api_key", "")
        assertNull(store.getSecret("cloud_api_key"))
    }

    @Test
    fun secureSecretStore_legacyPlaintextPassthroughAndTransparentMigration() {
        val kv = InMemorySecretKeyValueStore()
        val backend = JvmAesGcmCryptoBackend()
        val store = SecureSecretStore(kv, backend)

        // Direct decryptText passes legacy plaintext through losslessly
        assertEquals("legacy-plain-token", store.decryptText("legacy-plain-token"))
        assertEquals("legacy-plain-token", store.decryptTextOrNull("legacy-plain-token"))

        // Legacy plaintext seated directly in KV store migrates to encrypted on first getSecret()
        kv.putString("hf_token", "hf_legacy_plaintext_key")
        assertEquals("hf_legacy_plaintext_key", store.getSecret("hf_token"))
        assertTrue(
            "getSecret() should transparently re-encrypt legacy plaintext entry",
            SecureSecretStore.isEncryptedPayload(kv.getString("hf_token"))
        )
        assertEquals("hf_legacy_plaintext_key", store.getSecret("hf_token"))
    }

    @Test
    fun secureSecretStore_migrateLegacyStoreIfPresentIsLosslessAndIdempotent() {
        val legacyKv = InMemorySecretKeyValueStore()
        val secureKv = InMemorySecretKeyValueStore()
        val store = SecureSecretStore(secureKv, JvmAesGcmCryptoBackend())

        legacyKv.putString("github_pat", "ghp_legacy_pat_abc")

        // First migration copies to encrypted store and deletes legacy plaintext key
        val migrated = store.migrateLegacyStoreIfPresent(legacyKv, "github_pat")
        assertEquals("ghp_legacy_pat_abc", migrated)
        assertFalse("Legacy plaintext key must be removed after migration", legacyKv.contains("github_pat"))
        assertTrue(SecureSecretStore.isEncryptedPayload(secureKv.getString("github_pat")))

        // Second call is idempotent and returns the same decrypted secret
        assertEquals("ghp_legacy_pat_abc", store.migrateLegacyStoreIfPresent(legacyKv, "github_pat"))
    }

    @Test
    fun secureSecretStore_tamperDetectionAndResetAllSecrets() {
        val kv = InMemorySecretKeyValueStore()
        val backend = JvmAesGcmCryptoBackend()
        val store = SecureSecretStore(kv, backend)

        val cipher = store.encryptText("Bearer sensitive-mcp-token")
        val rawBytes = Base64.getDecoder().decode(cipher.removePrefix(SecureSecretStore.ENC_PREFIX))
        // Flip a bit in the GCM ciphertext/tag region
        rawBytes[rawBytes.lastIndex] = (rawBytes[rawBytes.lastIndex].toInt() xor 0xFF).toByte()
        val tampered = SecureSecretStore.ENC_PREFIX + Base64.getEncoder().encodeToString(rawBytes)

        assertNull("Tampered AES-GCM ciphertext must fail authentication", store.decryptTextOrNull(tampered))
        assertEquals("decryptText must return empty string on tampered payload", "", store.decryptText(tampered))

        // Store a secret and then resetAllSecrets(): wipes KV store AND rotates AES key
        store.putSecret("api_key", "sk-rotate-me")
        store.resetAllSecrets()
        assertNull("KV store must be wiped by resetAllSecrets()", store.getSecret("api_key"))
        assertNull("Old ciphertext must not decrypt after key rotation", store.decryptTextOrNull(cipher))
        assertEquals("", store.decryptText(cipher))

        // New secrets still work cleanly after reset
        store.putSecret("api_key", "sk-brand-new")
        assertEquals("sk-brand-new", store.getSecret("api_key"))
    }

    @Test
    fun storageContracts_sqliteV3VersionCheckpointPruningSummariesAndHealthStats() {
        assertTrue("SQLite schema version must be >= v3", LocalAgentDbHelper.DB_VERSION >= 3)
        assertEquals(15, SqliteCheckpointStore.MAX_CHECKPOINTS_PER_THREAD)

        val cpStore = InMemoryCheckpointStore(maxCheckpointsPerThread = 15)
        for (i in 1..20) {
            cpStore.saveCheckpoint(
                CheckpointRecord(
                    checkpointId = "cp-$i",
                    threadId = "t-prune",
                    parentCheckpointId = if (i > 1) "cp-${i - 1}" else null,
                    state = AgentGraphState(
                        threadId = "t-prune",
                        traceId = "tr-$i",
                        userPrompt = "Prompt $i",
                        messages = listOf(
                            ChatMessage("u-$i", ChatRole.USER, "Prompt $i"),
                            ChatMessage("a-$i", ChatRole.ASSISTANT, "Answer $i")
                        ),
                        status = GraphRunStatus.COMPLETED,
                        stepCount = i,
                        finalAnswer = "Answer $i",
                        updatedAtMs = 1_000L + i
                    ),
                    status = GraphRunStatus.COMPLETED,
                    updatedAtMs = 1_000L + i
                )
            )
        }

        val retained = cpStore.getCheckpoints("t-prune")
        assertEquals("InMemoryCheckpointStore must retain newest 15 checkpoints per thread", 15, retained.size)
        assertEquals("cp-20", cpStore.getLatestCheckpoint("t-prune")?.checkpointId)

        val summaries = cpStore.listThreadSummaries()
        assertEquals(1, summaries.size)
        val summary = summaries.single()
        assertEquals("t-prune", summary.threadId)
        assertEquals("Prompt 20", summary.userPrompt)
        assertEquals(GraphRunStatus.COMPLETED, summary.status)
        assertEquals(20, summary.stepCount)
        assertEquals(2, summary.messageCount)
        assertEquals("Answer 20", summary.lastPreview)

        cpStore.deleteThread("t-prune")
        assertTrue(cpStore.listThreads().isEmpty())

        // Verify TraceStore retention cap and ModelRegistry single-active invariant
        val traceStore = InMemoryTraceStore(maxTraceRows = 10)
        for (i in 1..15) {
            traceStore.recordSpan(TraceSpan("sp-$i", "tr", null, "t1", "node-$i", "AGENT"))
        }
        val spans = traceStore.listSpans(limit = 50)
        assertEquals(10, spans.size)
        assertEquals("sp-15", spans.first().spanId)

        val modelStore = InMemoryModelRegistryStore()
        modelStore.upsertModel(LocalModelInfo("m1", "Model 1", "/m1.gguf", 100L, isActive = true))
        modelStore.upsertModel(LocalModelInfo("m2", "Model 2", "/m2.gguf", 200L, isActive = true))
        assertEquals("m2", modelStore.getActiveModel()?.id)
        assertEquals(1, modelStore.listModels().count { it.isActive })

        // Verify StorageHealthStats & ThreadSummary contracts
        val stats = StorageHealthStats(
            dbVersion = LocalAgentDbHelper.DB_VERSION,
            dbSizeBytes = 65_536L,
            walSizeBytes = 4_096L,
            checkpointCount = 15,
            threadCount = 2,
            traceCount = 100,
            ragDocumentCount = 3,
            ragChunkCount = 42,
            lastPrunedAtMs = 123_456L
        )
        assertEquals(LocalAgentDbHelper.DB_VERSION, stats.dbVersion)
        assertEquals(65_536L, stats.dbSizeBytes)
        assertEquals(123_456L, stats.lastPrunedAtMs)
    }
}
