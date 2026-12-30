package com.localagent.app.core.llm

import com.localagent.app.core.model.LocalModelInfo
import com.localagent.app.core.model.ModelProviderType
import kotlinx.serialization.Serializable

/**
 * Curated catalog of 14 free-tier & major OpenAI-compatible cloud providers with
 * automatic API-key prefix detection (Paste-Key-Only UX), multi-account support,
 * and same-key smart fallback models.
 */
@Serializable
data class CloudProviderPreset(
    val id: String,
    val displayName: String,
    val shortName: String,
    val badge: String,
    val baseUrl: String,
    val defaultModel: String,
    val suggestedModels: List<String>,
    val fallbackModels: List<String> = emptyList(),
    val keySignupUrl: String,
    val requiresApiKey: Boolean = true,
    val defaultContextLength: Int = 32768,
    val defaultMaxTokens: Int = 4096,
    val notes: String = ""
)

@Serializable
data class SavedCloudProfile(
    val presetId: String,
    val displayName: String,
    val baseUrl: String,
    val modelName: String,
    val apiKey: String = "",
    val contextLength: Int = 32768,
    val maxTokens: Int = 4096,
    val enabledForFailover: Boolean = true,
    val profileId: String = "",
    val accountLabel: String = "",
    val pinnedModels: List<String> = emptyList()
) {
    fun effectiveId(): String = profileId.ifBlank { presetId }

    fun friendlyAccountName(preset: CloudProviderPreset? = null): String =
        accountLabel.ifBlank { preset?.shortName ?: displayName }

    fun rosterModels(preset: CloudProviderPreset? = null): List<String> {
        val base = if (pinnedModels.isNotEmpty()) pinnedModels else preset?.suggestedModels.orEmpty()
        return (listOf(modelName) + base).map { it.trim() }.filter { it.isNotBlank() }.distinct()
    }

    fun isReady(requiresKey: Boolean): Boolean =
        baseUrl.isNotBlank() && modelName.isNotBlank() && (!requiresKey || apiKey.isNotBlank())
}

/**
 * Unified selectable model entry displayed inside the Antigravity chatbox `[✦ Model ▾]` sheet,
 * `@` mention palette, and Start Screen quick-insert bar.
 */
data class SelectableModelTarget(
    val targetId: String,
    val mentionHandle: String,
    val shortLabel: String,
    val providerBadge: String,
    val providerType: ModelProviderType,
    val profileId: String = "",
    val presetId: String = "",
    val modelName: String,
    val localGguf: LocalModelInfo? = null,
    val isActive: Boolean = false
)

/**
 * Phase & Role-based Multi-API Model Routing (Claude Code `opusplan` + Cline Plan/Act + Subagents).
 * Empty targetId falls back cleanly to the user's current active model.
 */
@Serializable
data class ModelRoleRoutingConfig(
    val planningTargetId: String = "",
    val executionTargetId: String = "",
    val subagentTargetId: String = "",
    val criticTargetId: String = "",
    val orchestratorEnabled: Boolean = false
) {
    fun hasAnyCustomBinding(): Boolean =
        planningTargetId.isNotBlank() ||
            executionTargetId.isNotBlank() ||
            subagentTargetId.isNotBlank() ||
            criticTargetId.isNotBlank()
}

data class ConnectedProviderCounts(
    val cloudApiKeyCount: Int,
    val customEndpointCount: Int
) {
    val totalReadyCount: Int get() = cloudApiKeyCount + customEndpointCount

    fun badgeLabel(): String = when {
        customEndpointCount == 0 -> "$cloudApiKeyCount Ready"
        cloudApiKeyCount == 0 -> "$customEndpointCount LAN"
        else -> "$cloudApiKeyCount API · $customEndpointCount LAN"
    }

    fun rosterSubtitle(selectableModelCount: Int): String {
        val providerPart = when {
            customEndpointCount == 0 -> "$cloudApiKeyCount connected key(s)"
            cloudApiKeyCount == 0 -> "$customEndpointCount LAN/custom endpoint(s)"
            else -> "$cloudApiKeyCount key(s) · $customEndpointCount LAN"
        }
        return "$providerPart · $selectableModelCount chatbox model(s)"
    }
}

object CloudProviderCatalog {
    val presets: List<CloudProviderPreset> = listOf(
        CloudProviderPreset(
            id = "gemini",
            displayName = "Google AI Studio (Gemini)",
            shortName = "Gemini",
            badge = "Free · Best Tools",
            baseUrl = "https://generativelanguage.googleapis.com/v1beta/openai",
            defaultModel = "gemini-2.5-flash",
            suggestedModels = listOf(
                "gemini-2.5-flash",
                "gemini-2.5-pro",
                "gemini-3.1-flash-lite",
                "gemini-3.1-pro-preview",
                "gemini-4-neon",
                "gemini-4-carbon",
                "gemini-4-hydrogen",
                "gemini-2.5-flash-lite",
                "gemini-2.0-flash"
            ),
            fallbackModels = listOf("gemini-3.1-flash-lite", "gemini-2.5-flash-lite", "gemini-2.0-flash"),
            keySignupUrl = "https://aistudio.google.com/apikey",
            requiresApiKey = true,
            defaultContextLength = 65536,
            defaultMaxTokens = 4096,
            notes = "Free API key (starts with AIza). Fast reasoning, thinking effort (Low/Med/High/Extra) & top-tier tool calling."
        ),
        CloudProviderPreset(
            id = "openrouter",
            displayName = "OpenRouter (:free)",
            shortName = "OpenRouter",
            badge = "Free · Auto Router",
            baseUrl = "https://openrouter.ai/api/v1",
            defaultModel = "openrouter/free",
            suggestedModels = listOf(
                "openrouter/free",
                "nvidia/nemotron-3.5-lightning:free",
                "z-ai/glm-5.3:free",
                "deepseek/deepseek-r1:free",
                "google/gemma-3-27b-it:free"
            ),
            fallbackModels = listOf(
                "openrouter/free",
                "nvidia/nemotron-3.5-lightning:free",
                "z-ai/glm-5.3:free"
            ),
            keySignupUrl = "https://openrouter.ai/settings/keys",
            requiresApiKey = true,
            defaultContextLength = 32768,
            defaultMaxTokens = 4096,
            notes = "Paste sk-or-v1-... key. Defaults to openrouter/free so dead upstream models auto-recover."
        ),
        CloudProviderPreset(
            id = "groq",
            displayName = "Groq Cloud (LPU)",
            shortName = "Groq",
            badge = "Free · 300+ tok/s",
            baseUrl = "https://api.groq.com/openai/v1",
            defaultModel = "llama-3.3-70b-versatile",
            suggestedModels = listOf(
                "llama-3.3-70b-versatile",
                "meta-llama/llama-4-scout-17b-16e-instruct",
                "qwen/qwen3-32b",
                "llama-3.1-8b-instant"
            ),
            fallbackModels = listOf("llama-3.1-8b-instant", "meta-llama/llama-4-scout-17b-16e-instruct"),
            keySignupUrl = "https://console.groq.com/keys",
            requiresApiKey = true,
            defaultContextLength = 32768,
            defaultMaxTokens = 4096,
            notes = "Ultra-fast free tier (starts with gsk_). Instant mobile Act/Execution responses."
        ),
        CloudProviderPreset(
            id = "cerebras",
            displayName = "Cerebras Cloud",
            shortName = "Cerebras",
            badge = "Free · 1500+ tok/s",
            baseUrl = "https://api.cerebras.ai/v1",
            defaultModel = "llama-3.3-70b",
            suggestedModels = listOf(
                "llama-3.3-70b",
                "qwen-3-32b",
                "llama3.1-8b"
            ),
            fallbackModels = listOf("llama3.1-8b", "qwen-3-32b"),
            keySignupUrl = "https://cloud.cerebras.ai/",
            requiresApiKey = true,
            defaultContextLength = 32768,
            defaultMaxTokens = 4096,
            notes = "Blazing-fast wafer-scale inference (starts with csk-)."
        ),
        CloudProviderPreset(
            id = "sambanova",
            displayName = "SambaNova Cloud",
            shortName = "SambaNova",
            badge = "Free · RDU Fast",
            baseUrl = "https://api.sambanova.ai/v1",
            defaultModel = "Meta-Llama-3.3-70B-Instruct",
            suggestedModels = listOf(
                "Meta-Llama-3.3-70B-Instruct",
                "DeepSeek-R1-Distill-Llama-70B",
                "Qwen2.5-Coder-32B-Instruct"
            ),
            fallbackModels = listOf("Meta-Llama-3.3-70B-Instruct"),
            keySignupUrl = "https://cloud.sambanova.ai/apis",
            requiresApiKey = true,
            defaultContextLength = 32768,
            defaultMaxTokens = 4096,
            notes = "Fast free-tier RDU cloud hosting Llama 3.3 70B & DeepSeek-R1."
        ),
        CloudProviderPreset(
            id = "mistral",
            displayName = "Mistral La Plateforme",
            shortName = "Mistral",
            badge = "Free Experiment Tier",
            baseUrl = "https://api.mistral.ai/v1",
            defaultModel = "mistral-small-latest",
            suggestedModels = listOf(
                "mistral-small-latest",
                "codestral-latest",
                "mistral-large-latest"
            ),
            fallbackModels = listOf("mistral-small-latest"),
            keySignupUrl = "https://console.mistral.ai/api-keys/",
            requiresApiKey = true,
            defaultContextLength = 32768,
            defaultMaxTokens = 4096,
            notes = "Free Experiment tier with strong coding & tool calling."
        ),
        CloudProviderPreset(
            id = "github",
            displayName = "GitHub Models",
            shortName = "GitHub",
            badge = "Free · GitHub PAT",
            baseUrl = "https://models.inference.ai.azure.com",
            defaultModel = "gpt-4o-mini",
            suggestedModels = listOf(
                "gpt-4o-mini",
                "gpt-4o",
                "Llama-3.3-70B-Instruct",
                "DeepSeek-R1"
            ),
            fallbackModels = listOf("gpt-4o-mini", "Llama-3.3-70B-Instruct"),
            keySignupUrl = "https://github.com/settings/tokens",
            requiresApiKey = true,
            defaultContextLength = 32768,
            defaultMaxTokens = 4096,
            notes = "Free with a GitHub Personal Access Token (ghp_ or github_pat_)."
        ),
        CloudProviderPreset(
            id = "nvidia",
            displayName = "NVIDIA NIM Direct",
            shortName = "NVIDIA",
            badge = "Free Credits",
            baseUrl = "https://integrate.api.nvidia.com/v1",
            defaultModel = "meta/llama-3.3-70b-instruct",
            suggestedModels = listOf(
                "meta/llama-3.3-70b-instruct",
                "nvidia/llama-3.3-nemotron-super-49b-v1",
                "qwen/qwen2.5-coder-32b-instruct"
            ),
            fallbackModels = listOf("meta/llama-3.3-70b-instruct"),
            keySignupUrl = "https://build.nvidia.com/",
            requiresApiKey = true,
            defaultContextLength = 32768,
            defaultMaxTokens = 4096,
            notes = "Direct NVIDIA API key (starts with nvapi-)."
        ),
        CloudProviderPreset(
            id = "anthropic",
            displayName = "Anthropic (Claude API)",
            shortName = "Claude",
            badge = "Native Messages + Cache",
            baseUrl = "https://api.anthropic.com/v1",
            defaultModel = "claude-sonnet-4-6",
            suggestedModels = listOf(
                "claude-sonnet-4-6",
                "claude-opus-4-6",
                "claude-haiku-4-5-20251001",
                "claude-sonnet-4-5-20250929",
                "claude-sonnet-4-20250514",
                "claude-opus-4-20250514"
            ),
            fallbackModels = listOf("claude-haiku-4-5-20251001", "claude-sonnet-4-20250514"),
            keySignupUrl = "https://console.anthropic.com/settings/keys",
            requiresApiKey = true,
            defaultContextLength = 200000,
            defaultMaxTokens = 8192,
            notes = "Native Anthropic /v1/messages with ephemeral prompt caching (cache_control), extended thinking, and PDF/document citations."
        ),
        CloudProviderPreset(
            id = "deepseek",
            displayName = "DeepSeek API",
            shortName = "DeepSeek",
            badge = "Reasoning & Code",
            baseUrl = "https://api.deepseek.com/v1",
            defaultModel = "deepseek-chat",
            suggestedModels = listOf(
                "deepseek-chat",
                "deepseek-reasoner"
            ),
            fallbackModels = listOf("deepseek-chat"),
            keySignupUrl = "https://platform.deepseek.com/api_keys",
            requiresApiKey = true,
            defaultContextLength = 65536,
            defaultMaxTokens = 4096,
            notes = "DeepSeek V3 / R1 direct API."
        ),
        CloudProviderPreset(
            id = "xai",
            displayName = "xAI (Grok)",
            shortName = "xAI",
            badge = "Direct API",
            baseUrl = "https://api.x.ai/v1",
            defaultModel = "grok-3-mini",
            suggestedModels = listOf(
                "grok-3-mini",
                "grok-3"
            ),
            fallbackModels = listOf("grok-3-mini"),
            keySignupUrl = "https://console.x.ai/",
            requiresApiKey = true,
            defaultContextLength = 65536,
            defaultMaxTokens = 4096,
            notes = "Direct xAI Grok key (starts with xai-)."
        ),
        CloudProviderPreset(
            id = "fireworks",
            displayName = "Fireworks AI",
            shortName = "Fireworks",
            badge = "Fast Serverless",
            baseUrl = "https://api.fireworks.ai/inference/v1",
            defaultModel = "accounts/fireworks/models/llama-v3p3-70b-instruct",
            suggestedModels = listOf(
                "accounts/fireworks/models/llama-v3p3-70b-instruct",
                "accounts/fireworks/models/deepseek-r1"
            ),
            fallbackModels = listOf("accounts/fireworks/models/llama-v3p3-70b-instruct"),
            keySignupUrl = "https://fireworks.ai/account/api-keys",
            requiresApiKey = true,
            defaultContextLength = 32768,
            defaultMaxTokens = 4096,
            notes = "Fast serverless inference (starts with fw_)."
        ),
        CloudProviderPreset(
            id = "openai",
            displayName = "OpenAI API",
            shortName = "OpenAI",
            badge = "Direct API",
            baseUrl = "https://api.openai.com/v1",
            defaultModel = "gpt-4o-mini",
            suggestedModels = listOf(
                "gpt-4o-mini",
                "gpt-4.1-mini",
                "gpt-4.1"
            ),
            fallbackModels = listOf("gpt-4o-mini"),
            keySignupUrl = "https://platform.openai.com/api-keys",
            requiresApiKey = true,
            defaultContextLength = 65536,
            defaultMaxTokens = 4096,
            notes = "Direct OpenAI API key (starts with sk-proj- or sk-)."
        ),
        CloudProviderPreset(
            id = "custom",
            displayName = "Custom LAN / Ollama / API",
            shortName = "LAN / Custom",
            badge = "Self-Hosted",
            baseUrl = "http://127.0.0.1:11434/v1",
            defaultModel = "qwen2.5:7b",
            suggestedModels = listOf(
                "qwen2.5:7b",
                "llama3.2:3b",
                "deepseek-r1:8b"
            ),
            keySignupUrl = "",
            requiresApiKey = false,
            defaultContextLength = 32768,
            defaultMaxTokens = 4096,
            notes = "Connect to Ollama, LM Studio, vLLM, or any OpenAI-compatible server."
        )
    )

    val freeKeyGrabberPresets: List<CloudProviderPreset>
        get() = listOf("gemini", "openrouter", "groq", "cerebras", "sambanova", "mistral").mapNotNull { byId(it) }

    fun byId(id: String): CloudProviderPreset? = presets.firstOrNull { it.id == id }

    fun countConnectedProviders(profiles: List<SavedCloudProfile>): ConnectedProviderCounts {
        var cloudKeys = 0
        var customEndpoints = 0
        for (p in profiles) {
            val preset = byId(p.presetId)
            val requiresKey = preset?.requiresApiKey ?: true
            if (!p.isReady(requiresKey)) continue
            if (p.presetId == "custom") {
                customEndpoints++
            } else {
                cloudKeys++
            }
        }
        return ConnectedProviderCounts(
            cloudApiKeyCount = cloudKeys,
            customEndpointCount = customEndpoints
        )
    }

    /**
     * Zero-config Paste-Key-Only provider auto-detector: identifies the cloud provider
     * immediately from standard API key prefixes so the user never has to type a Base URL or model ID.
     */
    fun detectFromApiKey(rawKey: String): CloudProviderPreset? {
        val k = rawKey.trim()
        if (k.length < 6 || k.contains(' ') || k.contains('\n')) return null
        return when {
            k.startsWith("sk-or-v1-", ignoreCase = true) || k.startsWith("sk-or-", ignoreCase = true) -> byId("openrouter")
            k.startsWith("sk-ant-", ignoreCase = true) -> byId("anthropic")
            k.startsWith("AIza") -> byId("gemini")
            k.startsWith("gsk_") -> byId("groq")
            k.startsWith("csk-") -> byId("cerebras")
            k.startsWith("ghp_") || k.startsWith("github_pat_") -> byId("github")
            k.startsWith("nvapi-") -> byId("nvidia")
            k.startsWith("xai-") -> byId("xai")
            k.startsWith("fw_") -> byId("fireworks")
            k.startsWith("sk-proj-") || (k.startsWith("sk-") && k.length >= 20) -> byId("openai")
            else -> null
        }
    }

    fun formatFriendlyModelName(modelName: String): String {
        val raw = modelName.trim()
        if (raw.isBlank()) return "Cloud API"
        val tail = raw.substringAfterLast('/')
        return if (tail.equals("free", ignoreCase = true) || tail.equals("auto", ignoreCase = true)) {
            raw
        } else {
            tail
        }
    }

    fun defaultProfileFor(
        preset: CloudProviderPreset,
        fallbackApiKey: String = "",
        profileId: String = preset.id,
        accountLabel: String = preset.shortName
    ): SavedCloudProfile =
        SavedCloudProfile(
            presetId = preset.id,
            displayName = preset.displayName,
            baseUrl = preset.baseUrl,
            modelName = preset.defaultModel,
            apiKey = fallbackApiKey,
            contextLength = preset.defaultContextLength,
            maxTokens = preset.defaultMaxTokens,
            enabledForFailover = true,
            profileId = profileId,
            accountLabel = accountLabel,
            pinnedModels = preset.suggestedModels
        )
}
