package com.localagent.app.core.llm

import com.localagent.app.core.model.LocalModelInfo
import com.localagent.app.core.model.ModelProviderType
import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayInputStream

class ModelHubValidationAndDeletionTest {

    @Test
    fun hasGgufMagicHeaderValidatesExactFourByteMagic() {
        val valid = byteArrayOf(0x47, 0x47, 0x55, 0x46, 0x03, 0x00, 0x00, 0x00)
        assertTrue(ModelHubRepository.hasGgufMagicHeader(valid))
        assertTrue(ModelHubRepository.hasGgufMagicHeader("GGUF".toByteArray(Charsets.US_ASCII)))

        // APK / ZIP header PK\x03\x04
        val apkZip = byteArrayOf(0x50, 0x4B, 0x03, 0x04, 0x14, 0x00)
        assertFalse(ModelHubRepository.hasGgufMagicHeader(apkZip))

        // Lowercase / wrong magic
        assertFalse(ModelHubRepository.hasGgufMagicHeader("gguf".toByteArray(Charsets.US_ASCII)))

        // Too short & empty
        assertFalse(ModelHubRepository.hasGgufMagicHeader(byteArrayOf(0x47, 0x47, 0x55)))
        assertFalse(ModelHubRepository.hasGgufMagicHeader(byteArrayOf()))
    }

    @Test
    fun readAndValidateGgufHeaderRejectsInvalidStreamsAndReturnsValidHeader() {
        val okRes = ModelHubRepository.readAndValidateGgufHeader(
            ByteArrayInputStream("GGUF\u0003\u0000\u0000\u0000rest".toByteArray(Charsets.ISO_8859_1))
        )
        assertTrue(okRes.isSuccess)
        assertArrayEquals("GGUF".toByteArray(Charsets.US_ASCII), okRes.getOrThrow())

        val badApk = ModelHubRepository.readAndValidateGgufHeader(
            ByteArrayInputStream(byteArrayOf(0x50, 0x4B, 0x03, 0x04, 0x00, 0x00))
        )
        assertTrue(badApk.isFailure)
        assertEquals(ModelHubRepository.INVALID_GGUF_MESSAGE, badApk.exceptionOrNull()?.message)

        val empty = ModelHubRepository.readAndValidateGgufHeader(ByteArrayInputStream(byteArrayOf()))
        assertTrue(empty.isFailure)

        val shortFile = ModelHubRepository.readAndValidateGgufHeader(
            ByteArrayInputStream(byteArrayOf(0x47, 0x47))
        )
        assertTrue(shortFile.isFailure)
    }

    @Test
    fun hasGgufExtensionIsCaseInsensitiveAndRejectsNonGguf() {
        assertTrue(ModelHubRepository.hasGgufExtension("SmolLM2-135M-Instruct-Q4_K_M.gguf"))
        assertTrue(ModelHubRepository.hasGgufExtension("MODEL.GGUF"))
        assertTrue(ModelHubRepository.hasGgufExtension("  adapter.GgUf  "))

        assertFalse(ModelHubRepository.hasGgufExtension("app-debug.apk"))
        assertFalse(ModelHubRepository.hasGgufExtension("notes.txt"))
        assertFalse(ModelHubRepository.hasGgufExtension("21511"))
        assertFalse(ModelHubRepository.hasGgufExtension("model.gguf.bin"))
        assertFalse(ModelHubRepository.hasGgufExtension(""))

        // Explicit non-GGUF extensions are rejected pre-stream; extensionless SAF IDs proceed to magic-header check.
        assertTrue(ModelHubRepository.hasExplicitNonGgufExtension("app-debug.apk"))
        assertTrue(ModelHubRepository.hasExplicitNonGgufExtension("notes.txt"))
        assertTrue(ModelHubRepository.hasExplicitNonGgufExtension("model.gguf.bin"))
        assertFalse(ModelHubRepository.hasExplicitNonGgufExtension("SmolLM2-135M-Instruct-Q4_K_M.gguf"))
        assertFalse(ModelHubRepository.hasExplicitNonGgufExtension("21511"))
        assertFalse(ModelHubRepository.hasExplicitNonGgufExtension("msf:1000012345"))
    }

    @Test
    fun stripGgufExtensionAndInferQuantPreserveModelMetadata() {
        val fileName = "SmolLM2-135M-Instruct-Q4_K_M.gguf"
        assertEquals("SmolLM2-135M-Instruct-Q4_K_M", ModelHubRepository.stripGgufExtension(fileName))
        assertEquals("Q4_K_M", ModelHubRepository.inferQuant(fileName))

        assertEquals("my-model", ModelHubRepository.stripGgufExtension("my-model.GGUF"))
        assertEquals("IQ4_XS", ModelHubRepository.inferQuant("Qwen2.5-3B-IQ4_XS.gguf"))
        assertEquals("F16", ModelHubRepository.inferQuant("tiny-f16.gguf"))
        assertEquals("GGUF", ModelHubRepository.inferQuant("plain-model.gguf"))
    }

    @Test
    fun resolveConfigAfterModelDeletionFallsBackToReadyCloudProfile() {
        val deleted = LocalModelInfo(
            id = "local-1",
            name = "21511",
            filePath = "/files/models/21511.gguf",
            sizeBytes = 100L
        )
        val localCfg = LlmConfig(
            providerType = ModelProviderType.LOCAL_GGUF,
            modelName = "21511",
            contextLength = 2048,
            maxTokens = 768
        )
        val geminiPreset = CloudProviderCatalog.byId("gemini")!!
        val customPreset = CloudProviderCatalog.byId("custom")!!
        val profiles = listOf(
            CloudProviderCatalog.defaultProfileFor(customPreset), // default 127.0.0.1
            CloudProviderCatalog.defaultProfileFor(geminiPreset, fallbackApiKey = "AIzaTestKey123")
        )

        val resolved = ModelHubRepository.resolveConfigAfterModelDeletion(
            currentConfig = localCfg,
            deletedModel = deleted,
            loadedGgufPath = deleted.filePath,
            availableCloudProfiles = profiles
        )

        assertNotNull(resolved)
        assertEquals(ModelProviderType.OPENAI_COMPATIBLE, resolved!!.providerType)
        assertEquals("gemini", resolved.activeCloudPresetId)
        assertEquals(geminiPreset.defaultModel, resolved.modelName)
        assertEquals("AIzaTestKey123", resolved.apiKey)
    }

    @Test
    fun resolveConfigAfterModelDeletionResetsToMockWhenNoCloudProfileConfigured() {
        val deleted = LocalModelInfo(
            id = "local-1",
            name = "21511",
            filePath = "/files/models/21511.gguf",
            sizeBytes = 100L
        )
        val localCfg = LlmConfig(
            providerType = ModelProviderType.LOCAL_GGUF,
            modelName = "21511",
            contextLength = 131072,
            maxTokens = 4096,
            performancePreset = PerformancePreset.BALANCED
        )
        val customDefault = CloudProviderCatalog.defaultProfileFor(CloudProviderCatalog.byId("custom")!!)

        val resolved = ModelHubRepository.resolveConfigAfterModelDeletion(
            currentConfig = localCfg,
            deletedModel = deleted,
            loadedGgufPath = "",
            availableCloudProfiles = listOf(customDefault)
        )

        assertNotNull(resolved)
        assertEquals(ModelProviderType.MOCK, resolved!!.providerType)
        assertEquals("mock-offline-agent", resolved.modelName)
        assertEquals(PerformancePreset.BALANCED.contextLength, resolved.contextLength)
        assertEquals("", resolved.activeCloudPresetId)
        assertEquals("", resolved.activeCloudProfileId)
    }

    @Test
    fun resolveConfigAfterModelDeletionPreservesUnrelatedActiveConfig() {
        val deleted = LocalModelInfo(
            id = "local-1",
            name = "SmolLM2",
            filePath = "/files/models/SmolLM2.gguf",
            sizeBytes = 100L
        )
        val cloudCfg = LlmConfig(
            providerType = ModelProviderType.OPENAI_COMPATIBLE,
            modelName = "gemini-2.5-flash",
            activeCloudPresetId = "gemini",
            activeCloudProfileId = "gemini",
            apiKey = "AIzaKeepMe"
        )
        assertNull(
            ModelHubRepository.resolveConfigAfterModelDeletion(
                currentConfig = cloudCfg,
                deletedModel = deleted,
                loadedGgufPath = "",
                availableCloudProfiles = emptyList()
            )
        )

        val otherLocalCfg = LlmConfig(
            providerType = ModelProviderType.LOCAL_GGUF,
            modelName = "OtherModel"
        )
        assertNull(
            ModelHubRepository.resolveConfigAfterModelDeletion(
                currentConfig = otherLocalCfg,
                deletedModel = deleted,
                loadedGgufPath = "/files/models/OtherModel.gguf",
                availableCloudProfiles = emptyList()
            )
        )
    }

    @Test
    fun countConnectedProvidersSeparatesCloudApiKeysFromCustomLanEndpoint() {
        val gemini = CloudProviderCatalog.defaultProfileFor(
            CloudProviderCatalog.byId("gemini")!!,
            fallbackApiKey = "AIzaTest123"
        )
        val openRouterEmpty = CloudProviderCatalog.defaultProfileFor(
            CloudProviderCatalog.byId("openrouter")!!
        )
        val customLan = CloudProviderCatalog.defaultProfileFor(
            CloudProviderCatalog.byId("custom")!!
        )

        val both = CloudProviderCatalog.countConnectedProviders(listOf(gemini, openRouterEmpty, customLan))
        assertEquals(1, both.cloudApiKeyCount)
        assertEquals(1, both.customEndpointCount)
        assertEquals(2, both.totalReadyCount)
        assertEquals("1 API · 1 LAN", both.badgeLabel())
        assertEquals("1 key(s) · 1 LAN · 12 chatbox model(s)", both.rosterSubtitle(12))

        val apiOnly = CloudProviderCatalog.countConnectedProviders(listOf(gemini, openRouterEmpty))
        assertEquals("1 Ready", apiOnly.badgeLabel())
        assertEquals("1 connected key(s) · 9 chatbox model(s)", apiOnly.rosterSubtitle(9))

        val lanOnly = CloudProviderCatalog.countConnectedProviders(listOf(openRouterEmpty, customLan))
        assertEquals("1 LAN", lanOnly.badgeLabel())
        assertEquals("1 LAN/custom endpoint(s) · 3 chatbox model(s)", lanOnly.rosterSubtitle(3))
    }
}
