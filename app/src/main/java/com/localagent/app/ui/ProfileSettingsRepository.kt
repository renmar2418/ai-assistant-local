package com.localagent.app.ui

import android.content.SharedPreferences
import com.localagent.app.core.github.AppUpdater
import com.localagent.app.core.llm.*
import com.localagent.app.core.model.*
import com.localagent.app.core.skills.PersonaEngine
import com.localagent.app.core.storage.ModelRegistryStore
import com.localagent.app.core.storage.SecureSecretStore
import com.localagent.app.ui.theme.ThemePreference
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.util.UUID

@Serializable
data class BookmarkedMessage(
    val threadId: String,
    val messageId: String,
    val role: String,
    val preview: String,
    val timestampMs: Long = System.currentTimeMillis()
)

/**
 * Extracted from AppContainer (Wave 2 v1.4.7 monolith decomposition):
 * Owns Keystore-backed secret resolution, Cloud Profile multi-key CRUD,
 * Plan/Act/Subagent role routing, failover candidate building, thread metadata,
 * active Studio Persona persistence, and message bookmarks.
 */
class ProfileSettingsRepository(
    private val githubPrefs: SharedPreferences,
    private val llmPrefs: SharedPreferences,
    val secretStore: SecureSecretStore,
    private val modelRegistryStore: ModelRegistryStore,
    private val openAiCompatibleClient: OpenAiCompatibleClient,
    private val llamaCppClient: LlamaCppClient,
    private val cpuTopology: CpuTopology,
    private val prefsJson: Json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
) {
    fun getHfToken(): String? =
        secretStore.migrateLegacyPrefIfPresent(githubPrefs, "hf_token", SECRET_KEY_HF_TOKEN)
            ?.takeIf { it.isNotBlank() }

    fun saveHfToken(token: String) {
        githubPrefs.edit().remove("hf_token").apply()
        if (token.isNotBlank()) secretStore.putSecret(SECRET_KEY_HF_TOKEN, token.trim())
    }

    fun clearHfToken() {
        githubPrefs.edit().remove("hf_token").apply()
        secretStore.removeSecret(SECRET_KEY_HF_TOKEN)
    }

    fun getThemePreference(): ThemePreference {
        val raw = githubPrefs.getString("theme_pref", null) ?: return ThemePreference.SYSTEM
        return runCatching { ThemePreference.valueOf(raw) }.getOrDefault(ThemePreference.SYSTEM)
    }

    fun saveThemePreference(pref: ThemePreference) {
        githubPrefs.edit().putString("theme_pref", pref.name).apply()
    }

    fun loadStudioUxPreferences(): StudioUxPreferences {
        val raw = llmPrefs.getString(PREF_KEY_STUDIO_UX, null) ?: return StudioUxPreferences()
        return runCatching { prefsJson.decodeFromString<StudioUxPreferences>(raw) }
            .getOrDefault(StudioUxPreferences())
    }

    fun saveStudioUxPreferences(prefs: StudioUxPreferences) {
        runCatching {
            llmPrefs.edit()
                .putString(PREF_KEY_STUDIO_UX, prefsJson.encodeToString(prefs))
                .apply()
        }
    }

    fun loadPermissionPolicy(): PermissionPolicy {
        val raw = llmPrefs.getString(PREF_KEY_PERMISSION_POLICY, null) ?: return PermissionPolicy()
        return runCatching {
            prefsJson.decodeFromString<PermissionPolicy>(raw).copy(
                planGateActive = false,
                readOnlySkillActive = false,
                allowedToolNames = emptySet(),
                toolAllowlistEnforced = false
            )
        }.getOrDefault(PermissionPolicy())
    }

    fun savePermissionPolicy(policy: PermissionPolicy) {
        val sanitized = policy.copy(
            planGateActive = false,
            readOnlySkillActive = false,
            allowedToolNames = emptySet(),
            toolAllowlistEnforced = false
        )
        runCatching {
            llmPrefs.edit()
                .putString(PREF_KEY_PERMISSION_POLICY, prefsJson.encodeToString(sanitized))
                .apply()
        }
    }

    fun getActivePersonaId(): String =
        llmPrefs.getString("active_persona_id", PersonaEngine.DEFAULT_PERSONA_ID)
            ?.takeIf { it.isNotBlank() } ?: PersonaEngine.DEFAULT_PERSONA_ID

    fun saveActivePersonaId(personaId: String) {
        llmPrefs.edit().putString("active_persona_id", personaId.ifBlank { PersonaEngine.DEFAULT_PERSONA_ID }).apply()
    }

    fun getGitHubDefaultRepo(): String =
        githubPrefs.getString("default_repo", AppUpdater.DEFAULT_REPO)
            ?.takeIf { it.isNotBlank() } ?: AppUpdater.DEFAULT_REPO

    fun getGitHubPat(): String? =
        secretStore.migrateLegacyPrefIfPresent(githubPrefs, "pat", SECRET_KEY_GITHUB_PAT)
            ?.takeIf { it.isNotBlank() }

    fun saveGitHubConfig(defaultRepo: String, pat: String?) {
        val editor = githubPrefs.edit()
        editor.putString("default_repo", defaultRepo.trim().ifBlank { AppUpdater.DEFAULT_REPO })
        editor.remove("pat")
        editor.apply()
        if (pat != null && pat.isNotBlank()) {
            secretStore.putSecret(SECRET_KEY_GITHUB_PAT, pat.trim())
        }
    }

    fun clearGitHubPat() {
        githubPrefs.edit().remove("pat").apply()
        secretStore.removeSecret(SECRET_KEY_GITHUB_PAT)
    }

    fun loadPersistedLlmConfig(): LlmConfig {
        val raw = llmPrefs.getString("active_llm_config", null)
        if (!raw.isNullOrBlank()) {
            runCatching { prefsJson.decodeFromString<LlmConfig>(raw) }.getOrNull()?.let { saved ->
                if (saved.apiKey.isNotBlank()) {
                    secretStore.putSecret(SECRET_KEY_ACTIVE_LLM_API_KEY, saved.apiKey.trim())
                    runCatching {
                        llmPrefs.edit().putString("active_llm_config", prefsJson.encodeToString(saved.withoutSecrets())).apply()
                    }
                }
                return hydrateLlmConfigSecrets(saved)
            }
        }
        return LlmConfig(
            providerType = ModelProviderType.MOCK,
            modelName = "mock-offline-agent",
            maxTokens = PerformancePreset.BALANCED.maxTokens,
            contextLength = PerformancePreset.BALANCED.contextLength,
            threads = cpuTopology.recommendedDecodeThreads,
            prefillThreads = cpuTopology.recommendedPrefillThreads,
            performancePreset = PerformancePreset.BALANCED
        )
    }

    fun persistLlmConfig(config: LlmConfig) {
        if (config.apiKey.isNotBlank()) {
            secretStore.putSecret(SECRET_KEY_ACTIVE_LLM_API_KEY, config.apiKey.trim())
        } else {
            secretStore.removeSecret(SECRET_KEY_ACTIVE_LLM_API_KEY)
        }
        runCatching {
            llmPrefs.edit().putString("active_llm_config", prefsJson.encodeToString(config.withoutSecrets())).apply()
        }
    }

    fun hydrateLlmConfigSecrets(config: LlmConfig): LlmConfig {
        if (config.apiKey.isNotBlank() || config.providerType != ModelProviderType.OPENAI_COMPATIBLE) {
            return config
        }
        val profileKeyCandidates = listOf(config.activeCloudProfileId, config.activeCloudPresetId)
            .map { it.trim() }
            .filter { it.isNotBlank() }
            .distinct()
        for (id in profileKeyCandidates) {
            val secret = secretStore.getSecret(cloudProfileSecretKey(id))
            if (!secret.isNullOrBlank()) {
                return config.copy(apiKey = secret)
            }
        }
        val profiles = listSavedCloudProfiles()
        val matchedProfile = profiles.firstOrNull { p ->
            (config.activeCloudProfileId.isNotBlank() && p.effectiveId() == config.activeCloudProfileId) ||
                (config.activeCloudPresetId.isNotBlank() && p.presetId == config.activeCloudPresetId && p.apiKey.isNotBlank()) ||
                (config.baseUrl.isNotBlank() && OpenAiCompatibleClient.normalizeBaseUrl(p.baseUrl) == OpenAiCompatibleClient.normalizeBaseUrl(config.baseUrl) && p.apiKey.isNotBlank())
        }
        if (matchedProfile != null && matchedProfile.apiKey.isNotBlank()) {
            return config.copy(apiKey = matchedProfile.apiKey)
        }
        val storedActive = secretStore.getSecret(SECRET_KEY_ACTIVE_LLM_API_KEY)
        if (!storedActive.isNullOrBlank()) {
            return config.copy(apiKey = storedActive)
        }
        return config
    }

    fun loadRoleRoutingConfig(): ModelRoleRoutingConfig {
        val raw = llmPrefs.getString("role_routing_config", null) ?: return ModelRoleRoutingConfig()
        return runCatching { prefsJson.decodeFromString<ModelRoleRoutingConfig>(raw) }
            .getOrDefault(ModelRoleRoutingConfig())
    }

    fun saveRoleRoutingConfig(config: ModelRoleRoutingConfig) {
        runCatching {
            llmPrefs.edit().putString("role_routing_config", prefsJson.encodeToString(config)).apply()
        }
    }

    fun listSavedCloudProfiles(): List<SavedCloudProfile> {
        val raw = llmPrefs.getString("cloud_profiles", null)
        val savedList = if (!raw.isNullOrBlank()) {
            runCatching { prefsJson.decodeFromString<List<SavedCloudProfile>>(raw) }
                .getOrDefault(emptyList())
        } else emptyList()

        var migratedLegacyPlaintext = false
        val normalizedSaved = savedList.map { p ->
            val preset = CloudProviderCatalog.byId(p.presetId)
            val effId = p.effectiveId()
            val secretKey = cloudProfileSecretKey(effId)
            val legacyPlain = p.apiKey.trim()
            if (legacyPlain.isNotBlank()) {
                if (secretStore.getSecret(secretKey).isNullOrBlank()) {
                    secretStore.putSecret(secretKey, legacyPlain)
                }
                migratedLegacyPlaintext = true
            }
            val resolvedKey = secretStore.getSecret(secretKey)?.takeIf { it.isNotBlank() } ?: legacyPlain
            val pins = if (p.pinnedModels.isNotEmpty()) p.pinnedModels else preset?.suggestedModels.orEmpty()
            p.copy(
                profileId = effId,
                apiKey = resolvedKey,
                accountLabel = p.accountLabel.ifBlank { preset?.shortName ?: p.displayName },
                pinnedModels = (listOf(p.modelName) + pins).filter { it.isNotBlank() }.distinct()
            )
        }
        if (migratedLegacyPlaintext) {
            runCatching {
                llmPrefs.edit()
                    .putString("cloud_profiles", prefsJson.encodeToString(normalizedSaved.map { it.copy(apiKey = "") }))
                    .apply()
            }
        }

        val githubPat = getGitHubPat().orEmpty()
        val result = mutableListOf<SavedCloudProfile>()
        val seenIds = mutableSetOf<String>()

        for (preset in CloudProviderCatalog.presets) {
            val matches = normalizedSaved.filter { it.presetId == preset.id }
            if (matches.isNotEmpty()) {
                for (m in matches) {
                    val patched = if (preset.id == "github" && m.apiKey.isBlank() && githubPat.isNotBlank()) {
                        m.copy(apiKey = githubPat)
                    } else m
                    if (seenIds.add(patched.effectiveId())) result.add(patched)
                }
            } else {
                val defaultKey = if (preset.id == "github") githubPat else ""
                val def = CloudProviderCatalog.defaultProfileFor(preset, fallbackApiKey = defaultKey)
                if (seenIds.add(def.effectiveId())) result.add(def)
            }
        }
        for (extra in normalizedSaved) {
            if (seenIds.add(extra.effectiveId())) result.add(extra)
        }
        return result
    }

    fun persistCloudProfilesList(profiles: List<SavedCloudProfile>) {
        val stripped = profiles.map { p ->
            val effId = p.effectiveId()
            val cleanKey = p.apiKey.trim()
            val secretKey = cloudProfileSecretKey(effId)
            if (cleanKey.isNotBlank()) {
                val isInheritedGithubPat = p.presetId == "github" && cleanKey == getGitHubPat().orEmpty()
                if (!isInheritedGithubPat) {
                    secretStore.putSecret(secretKey, cleanKey)
                }
            } else {
                secretStore.removeSecret(secretKey)
            }
            p.copy(profileId = effId, apiKey = "")
        }
        runCatching {
            llmPrefs.edit().putString("cloud_profiles", prefsJson.encodeToString(stripped)).apply()
        }
    }

    fun saveCloudProfile(profile: SavedCloudProfile) {
        val preset = CloudProviderCatalog.byId(profile.presetId)
        val normalized = profile.copy(
            profileId = profile.effectiveId(),
            accountLabel = profile.accountLabel.ifBlank { preset?.shortName ?: profile.displayName },
            pinnedModels = (listOf(profile.modelName) + profile.pinnedModels.ifEmpty { preset?.suggestedModels.orEmpty() })
                .map { it.trim() }.filter { it.isNotBlank() }.distinct()
        )
        val current = listSavedCloudProfiles().toMutableList()
        val idx = current.indexOfFirst { it.effectiveId() == normalized.effectiveId() }
        if (idx >= 0) current[idx] = normalized else current.add(normalized)
        persistCloudProfilesList(current)
    }

    fun connectApiKeyProfile(
        rawKey: String,
        overridePresetId: String? = null,
        customLabel: String? = null
    ): SavedCloudProfile? {
        val key = rawKey.trim()
        if (key.isBlank()) return null
        val preset = overridePresetId?.let { CloudProviderCatalog.byId(it) }
            ?: CloudProviderCatalog.detectFromApiKey(key)
            ?: return null

        val all = listSavedCloudProfiles()
        val sameKey = all.firstOrNull { it.presetId == preset.id && it.apiKey.trim() == key }
        if (sameKey != null) {
            saveCloudProfile(sameKey)
            return sameKey
        }
        val emptySlot = all.firstOrNull { it.presetId == preset.id && it.apiKey.isBlank() }
        if (emptySlot != null) {
            val filled = emptySlot.copy(
                apiKey = key,
                baseUrl = preset.baseUrl,
                modelName = emptySlot.modelName.ifBlank { preset.defaultModel },
                accountLabel = customLabel?.takeIf { it.isNotBlank() } ?: preset.shortName,
                pinnedModels = (listOf(preset.defaultModel) + preset.suggestedModels).distinct(),
                enabledForFailover = true
            )
            saveCloudProfile(filled)
            return filled
        }
        val existingCount = all.count { it.presetId == preset.id }
        val newId = "${preset.id}-${UUID.randomUUID().toString().take(4)}"
        val label = customLabel?.takeIf { it.isNotBlank() } ?: "${preset.shortName} #${existingCount + 1}"
        val created = SavedCloudProfile(
            presetId = preset.id,
            displayName = "${preset.displayName} (#${existingCount + 1})",
            baseUrl = preset.baseUrl,
            modelName = preset.defaultModel,
            apiKey = key,
            contextLength = preset.defaultContextLength,
            maxTokens = preset.defaultMaxTokens,
            enabledForFailover = true,
            profileId = newId,
            accountLabel = label,
            pinnedModels = preset.suggestedModels
        )
        saveCloudProfile(created)
        return created
    }

    fun togglePinnedCloudModel(profileId: String, modelId: String): SavedCloudProfile? {
        val cleanModel = modelId.trim()
        if (cleanModel.isBlank()) return null
        val all = listSavedCloudProfiles()
        val target = all.firstOrNull { it.effectiveId() == profileId } ?: return null
        val preset = CloudProviderCatalog.byId(target.presetId)
        val currentPins = target.rosterModels(preset).toMutableList()
        if (currentPins.contains(cleanModel)) {
            if (currentPins.size > 1 && cleanModel != target.modelName) {
                currentPins.remove(cleanModel)
            }
        } else {
            currentPins.add(cleanModel)
        }
        val updated = target.copy(pinnedModels = currentPins.distinct())
        saveCloudProfile(updated)
        return updated
    }

    fun deleteCloudProfile(profileId: String) {
        val all = listSavedCloudProfiles().toMutableList()
        val idx = all.indexOfFirst { it.effectiveId() == profileId }
        if (idx < 0) return
        val victim = all[idx]
        secretStore.removeSecret(cloudProfileSecretKey(victim.effectiveId()))
        val samePresetCount = all.count { it.presetId == victim.presetId }
        if (samePresetCount > 1) {
            all.removeAt(idx)
        } else {
            val preset = CloudProviderCatalog.byId(victim.presetId)
            if (preset != null) {
                all[idx] = CloudProviderCatalog.defaultProfileFor(preset)
            } else {
                all.removeAt(idx)
            }
        }
        persistCloudProfilesList(all)
    }

    fun listSelectableModelTargets(
        installedModels: List<LocalModelInfo> = modelRegistryStore.listModels(),
        loadedGgufPath: String = LlamaCppBridge.loadedPath(),
        activeConfig: LlmConfig,
        preloadedCloudProfiles: List<SavedCloudProfile>? = null
    ): List<SelectableModelTarget> {
        val targets = mutableListOf<SelectableModelTarget>()
        val activeProfileId = activeConfig.activeCloudProfileId.ifBlank { activeConfig.activeCloudPresetId }
        val profiles = preloadedCloudProfiles ?: listSavedCloudProfiles()

        for (prof in profiles) {
            val preset = CloudProviderCatalog.byId(prof.presetId)
            val requiresKey = preset?.requiresApiKey ?: true
            if (!prof.isReady(requiresKey)) continue
            val effId = prof.effectiveId()
            val badge = prof.friendlyAccountName(preset)
            val handlePrefix = effId.lowercase().replace(Regex("[^a-z0-9_-]"), "")
            for (m in prof.rosterModels(preset)) {
                val friendly = CloudProviderCatalog.formatFriendlyModelName(m)
                val mention = if (m.equals("openrouter/free", ignoreCase = true) && effId == "openrouter") {
                    "openrouter/free"
                } else {
                    "$handlePrefix/${friendly.lowercase().replace(' ', '-')}"
                }
                val isAct = activeConfig.providerType == ModelProviderType.OPENAI_COMPATIBLE &&
                    activeProfileId == effId &&
                    activeConfig.modelName.equals(m, ignoreCase = true)
                targets.add(
                    SelectableModelTarget(
                        targetId = "cloud:$effId:$m",
                        mentionHandle = mention,
                        shortLabel = friendly,
                        providerBadge = badge,
                        providerType = ModelProviderType.OPENAI_COMPATIBLE,
                        profileId = effId,
                        presetId = prof.presetId,
                        modelName = m,
                        isActive = isAct
                    )
                )
            }
        }

        for (local in installedModels) {
            val isAct = activeConfig.providerType == ModelProviderType.LOCAL_GGUF &&
                loadedGgufPath == local.filePath
            val cleanName = local.name.lowercase().replace(Regex("[^a-z0-9._-]"), "-")
            targets.add(
                SelectableModelTarget(
                    targetId = "gguf:${local.id}",
                    mentionHandle = "gguf/$cleanName",
                    shortLabel = local.name,
                    providerBadge = "GGUF",
                    providerType = ModelProviderType.LOCAL_GGUF,
                    modelName = local.name,
                    localGguf = local,
                    isActive = isAct
                )
            )
        }
        return targets
    }

    fun resolveConfigForTarget(target: SelectableModelTarget, baseConfig: LlmConfig): LlmConfig {
        return when (target.providerType) {
            ModelProviderType.OPENAI_COMPATIBLE -> {
                val prof = listSavedCloudProfiles().firstOrNull { it.effectiveId() == target.profileId }
                if (prof != null) {
                    baseConfig.copy(
                        providerType = ModelProviderType.OPENAI_COMPATIBLE,
                        baseUrl = OpenAiCompatibleClient.normalizeBaseUrl(prof.baseUrl),
                        apiKey = prof.apiKey.trim(),
                        modelName = target.modelName,
                        contextLength = prof.contextLength.coerceAtLeast(8192),
                        maxTokens = prof.maxTokens.coerceAtLeast(1024),
                        activeCloudPresetId = prof.presetId,
                        activeCloudProfileId = prof.effectiveId()
                    )
                } else {
                    baseConfig.copy(modelName = target.modelName)
                }
            }
            ModelProviderType.LOCAL_GGUF -> {
                baseConfig.copy(
                    providerType = ModelProviderType.LOCAL_GGUF,
                    modelName = target.modelName,
                    contextLength = baseConfig.performancePreset.contextLength,
                    maxTokens = baseConfig.performancePreset.maxTokens
                )
            }
            ModelProviderType.MOCK -> baseConfig.copy(providerType = ModelProviderType.MOCK)
        }
    }

    fun resolveRoleConfig(
        isPlanningTurn: Boolean = false,
        isSubagent: Boolean = false,
        modelHint: String? = null,
        baseConfig: LlmConfig,
        isCritic: Boolean = false
    ): LlmConfig? {
        val targets = listSelectableModelTargets(activeConfig = baseConfig)
        if (targets.isEmpty()) return null
        val routing = loadRoleRoutingConfig()

        val hint = modelHint?.trim().orEmpty()
        if (hint.isNotBlank() && !hint.equals("default", ignoreCase = true)) {
            when (hint.lowercase()) {
                "reasoning", "plan" -> {
                    targets.firstOrNull { it.targetId == routing.planningTargetId }?.let {
                        return resolveConfigForTarget(it, baseConfig)
                    }
                }
                "critic", "checker", "review" -> {
                    val chosen = targets.firstOrNull { it.targetId == routing.criticTargetId }
                        ?: targets.firstOrNull { it.targetId == routing.planningTargetId }
                    if (chosen != null) return resolveConfigForTarget(chosen, baseConfig)
                }
                "fast", "act" -> {
                    val chosen = targets.firstOrNull { it.targetId == routing.subagentTargetId }
                        ?: targets.firstOrNull { it.targetId == routing.executionTargetId }
                    if (chosen != null) return resolveConfigForTarget(chosen, baseConfig)
                }
                else -> {
                    targets.firstOrNull {
                        it.targetId.equals(hint, ignoreCase = true) ||
                            it.mentionHandle.equals(hint, ignoreCase = true) ||
                            it.modelName.equals(hint, ignoreCase = true) ||
                            it.shortLabel.equals(hint, ignoreCase = true)
                    }?.let { return resolveConfigForTarget(it, baseConfig) }
                }
            }
        }

        val desiredTargetId = when {
            isCritic -> routing.criticTargetId.ifBlank { routing.planningTargetId }
            isSubagent -> routing.subagentTargetId.ifBlank { routing.executionTargetId }
            isPlanningTurn -> routing.planningTargetId
            else -> routing.executionTargetId
        }
        if (desiredTargetId.isBlank()) return null
        val found = targets.firstOrNull { it.targetId == desiredTargetId } ?: return null
        return resolveConfigForTarget(found, baseConfig)
    }

    fun buildFailoverCandidates(activeConfig: LlmConfig): List<FailoverCandidate> {
        val list = mutableListOf<FailoverCandidate>()
        val activePreset = CloudProviderCatalog.byId(activeConfig.activeCloudPresetId)
            ?: CloudProviderCatalog.detectFromApiKey(activeConfig.apiKey)
        if (activePreset != null && activeConfig.providerType == ModelProviderType.OPENAI_COMPATIBLE && activeConfig.apiKey.isNotBlank()) {
            for (fallbackModel in activePreset.fallbackModels) {
                if (fallbackModel.equals(activeConfig.modelName, ignoreCase = true)) continue
                list.add(
                    FailoverCandidate(
                        id = "${activePreset.id}_fallback_$fallbackModel",
                        label = "${activePreset.shortName} ($fallbackModel)",
                        client = openAiCompatibleClient,
                        config = activeConfig.copy(
                            baseUrl = activePreset.baseUrl,
                            modelName = fallbackModel,
                            activeCloudPresetId = activePreset.id
                        )
                    )
                )
            }
        }

        for (profile in listSavedCloudProfiles()) {
            val preset = CloudProviderCatalog.byId(profile.presetId)
            val requiresKey = preset?.requiresApiKey ?: true
            if (!profile.enabledForFailover || !profile.isReady(requiresKey)) continue
            if (profile.presetId == "custom" && profile.baseUrl.contains("127.0.0.1")) continue
            list.add(
                FailoverCandidate(
                    id = profile.effectiveId(),
                    label = "${profile.friendlyAccountName(preset)} (${profile.modelName})",
                    client = openAiCompatibleClient,
                    config = activeConfig.copy(
                        providerType = ModelProviderType.OPENAI_COMPATIBLE,
                        baseUrl = profile.baseUrl,
                        apiKey = profile.apiKey,
                        modelName = profile.modelName,
                        contextLength = profile.contextLength,
                        maxTokens = profile.maxTokens,
                        activeCloudPresetId = profile.presetId,
                        activeCloudProfileId = profile.effectiveId()
                    )
                )
            )
        }

        if (activeConfig.offlineLocalFallbackEnabled && LlamaCppBridge.isModelLoaded()) {
            val localName = LlamaCppBridge.loadedPath().substringAfterLast('/').ifBlank { "Local GGUF" }
            list.add(
                FailoverCandidate(
                    id = "local_gguf",
                    label = "Offline GGUF ($localName)",
                    client = llamaCppClient,
                    config = activeConfig.copy(
                        providerType = ModelProviderType.LOCAL_GGUF,
                        modelName = localName,
                        contextLength = activeConfig.performancePreset.contextLength,
                        maxTokens = activeConfig.performancePreset.maxTokens
                    )
                )
            )
        }
        return list
    }

    // --- Thread Metadata ---
    fun listThreadMetadata(): Map<String, ThreadMetadata> {
        val raw = llmPrefs.getString("thread_metadata", null) ?: return emptyMap()
        return runCatching {
            prefsJson.decodeFromString<List<ThreadMetadata>>(raw).associateBy { it.threadId }
        }.getOrDefault(emptyMap())
    }

    private fun saveThreadMetadataMap(map: Map<String, ThreadMetadata>) {
        runCatching {
            llmPrefs.edit().putString("thread_metadata", prefsJson.encodeToString(map.values.toList())).apply()
        }
    }

    fun renameThread(threadId: String, newTitle: String) {
        val map = listThreadMetadata().toMutableMap()
        val cur = map[threadId] ?: ThreadMetadata(threadId)
        map[threadId] = cur.copy(customTitle = newTitle.trim())
        saveThreadMetadataMap(map)
    }

    fun togglePinThread(threadId: String) {
        val map = listThreadMetadata().toMutableMap()
        val cur = map[threadId] ?: ThreadMetadata(threadId)
        map[threadId] = cur.copy(pinned = !cur.pinned)
        saveThreadMetadataMap(map)
    }

    fun toggleArchiveThread(threadId: String): Boolean {
        val map = listThreadMetadata().toMutableMap()
        val cur = map[threadId] ?: ThreadMetadata(threadId)
        val next = !cur.archived
        map[threadId] = cur.copy(archived = next)
        saveThreadMetadataMap(map)
        return next
    }

    fun setThreadProject(threadId: String, projectId: String?, createdAtMs: Long? = null) {
        val map = listThreadMetadata().toMutableMap()
        val cur = map[threadId] ?: ThreadMetadata(threadId, createdAtMs = createdAtMs ?: System.currentTimeMillis())
        val effectiveCreated = if (cur.createdAtMs > 0L) cur.createdAtMs else (createdAtMs ?: System.currentTimeMillis())
        map[threadId] = cur.copy(projectId = projectId, createdAtMs = effectiveCreated)
        saveThreadMetadataMap(map)
    }

    fun ensureThreadCreatedAt(threadId: String, fallbackMs: Long = System.currentTimeMillis()) {
        val map = listThreadMetadata().toMutableMap()
        val cur = map[threadId]
        if (cur == null) {
            map[threadId] = ThreadMetadata(threadId = threadId, createdAtMs = fallbackMs)
            saveThreadMetadataMap(map)
        } else if (cur.createdAtMs <= 0L) {
            map[threadId] = cur.copy(createdAtMs = fallbackMs)
            saveThreadMetadataMap(map)
        }
    }

    fun deleteThreadMetadata(threadId: String) {
        val map = listThreadMetadata().toMutableMap()
        if (map.remove(threadId) != null) saveThreadMetadataMap(map)
        removeBookmarksForThread(threadId)
    }

    // --- Projects (Antigravity Project Folders + SAF Links) ---
    fun listProjects(): List<ProjectFolder> {
        val raw = llmPrefs.getString(PREF_KEY_PROJECTS, null) ?: return emptyList()
        return runCatching {
            prefsJson.decodeFromString<List<ProjectFolder>>(raw)
                .sortedByDescending { it.updatedAtMs }
        }.getOrDefault(emptyList())
    }

    private fun saveProjectsList(projects: List<ProjectFolder>) {
        runCatching {
            llmPrefs.edit().putString(PREF_KEY_PROJECTS, prefsJson.encodeToString(projects)).apply()
        }
    }

    fun upsertProject(project: ProjectFolder) {
        val list = listProjects().toMutableList()
        val idx = list.indexOfFirst { it.id == project.id }
        if (idx >= 0) list[idx] = project else list.add(0, project)
        saveProjectsList(list)
    }

    fun renameProject(projectId: String, newName: String) {
        val clean = newName.trim()
        if (clean.isEmpty()) return
        val updated = listProjects().map {
            if (it.id == projectId) it.copy(name = clean, updatedAtMs = System.currentTimeMillis()) else it
        }
        saveProjectsList(updated)
    }

    fun deleteProject(projectId: String) {
        val remaining = listProjects().filterNot { it.id == projectId }
        saveProjectsList(remaining)
        val map = listThreadMetadata().toMutableMap()
        var changed = false
        for ((tid, meta) in map) {
            if (meta.projectId == projectId) {
                map[tid] = meta.copy(projectId = null)
                changed = true
            }
        }
        if (changed) saveThreadMetadataMap(map)
    }

    // --- Wave 2 Add-On: Message Bookmarks ---
    fun listBookmarks(): List<BookmarkedMessage> {
        val raw = llmPrefs.getString("bookmarked_messages", null) ?: return emptyList()
        return runCatching { prefsJson.decodeFromString<List<BookmarkedMessage>>(raw) }
            .getOrDefault(emptyList())
            .sortedByDescending { it.timestampMs }
    }

    fun toggleBookmark(threadId: String, message: ChatMessage): List<BookmarkedMessage> {
        val current = listBookmarks().toMutableList()
        val idx = current.indexOfFirst { it.threadId == threadId && it.messageId == message.id }
        if (idx >= 0) {
            current.removeAt(idx)
        } else {
            current.add(
                0,
                BookmarkedMessage(
                    threadId = threadId,
                    messageId = message.id,
                    role = message.role.name,
                    preview = message.content.replace("\n", " ").trim().take(120)
                )
            )
        }
        val capped = current.take(200)
        runCatching {
            llmPrefs.edit().putString("bookmarked_messages", prefsJson.encodeToString(capped)).apply()
        }
        return capped
    }

    fun removeBookmarksForThread(threadId: String) {
        val filtered = listBookmarks().filterNot { it.threadId == threadId }
        runCatching {
            llmPrefs.edit().putString("bookmarked_messages", prefsJson.encodeToString(filtered)).apply()
        }
    }

    companion object {
        const val SECRET_KEY_GITHUB_PAT = "github_pat"
        const val SECRET_KEY_HF_TOKEN = "hf_token"
        const val SECRET_KEY_ACTIVE_LLM_API_KEY = "active_llm_api_key"
        const val PREF_KEY_PERMISSION_POLICY = "permission_policy_v1"
        const val PREF_KEY_PROJECTS = "antigravity_projects_v1"
        const val PREF_KEY_STUDIO_UX = "studio_ux_preferences_v1"
        fun cloudProfileSecretKey(profileId: String): String = "cloud_api_key_$profileId"
    }
}
