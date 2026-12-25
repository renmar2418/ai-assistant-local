package com.localagent.app.core.llm

import kotlinx.serialization.Serializable

/**
 * Curated catalog of free-tier & major OpenAI-compatible cloud providers with
 * automatic API-key prefix detection (Paste-Key-Only UX) and same-key smart fallback models.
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
    val enabledForFailover: Boolean = true
) {
    fun isReady(requiresKey: Boolean): Boolean =
        baseUrl.isNotBlank() && modelName.isNotBlank() && (!requiresKey || apiKey.isNotBlank())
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
                "gemini-2.5-flash-lite",
                "gemini-2.5-pro",
                "gemini-2.0-flash"
            ),
            fallbackModels = listOf("gemini-2.5-flash-lite", "gemini-2.0-flash"),
            keySignupUrl = "https://aistudio.google.com/apikey",
            requiresApiKey = true,
            defaultContextLength = 65536,
            defaultMaxTokens = 4096,
            notes = "Free API key (starts with AIza). Fast reasoning, huge context & top-tier tool calling."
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
            notes = "Ultra-fast free tier (starts with gsk_). Instant mobile responses."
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
                "nvidia/nemotron-3.5-super-vl:free",
                "z-ai/glm-5.3:free",
                "scaledown/toolcall:free",
                "nvidia/nemotron-3-ultra-550b-a55b:free"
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

    fun byId(id: String): CloudProviderPreset? = presets.firstOrNull { it.id == id }

    /**
     * Zero-config Paste-Key-Only provider auto-detector: identifies the cloud provider
     * immediately from standard API key prefixes so the user never has to type a Base URL or model ID.
     */
    fun detectFromApiKey(rawKey: String): CloudProviderPreset? {
        val k = rawKey.trim()
        if (k.length < 6) return null
        return when {
            k.startsWith("sk-or-v1-", ignoreCase = true) || k.startsWith("sk-or-", ignoreCase = true) -> byId("openrouter")
            k.startsWith("AIza") -> byId("gemini")
            k.startsWith("gsk_") -> byId("groq")
            k.startsWith("csk-") -> byId("cerebras")
            k.startsWith("ghp_") || k.startsWith("github_pat_") -> byId("github")
            k.startsWith("nvapi-") -> byId("nvidia")
            k.startsWith("sk-proj-") || (k.startsWith("sk-") && !k.startsWith("sk-ant-")) -> byId("openai")
            else -> null
        }
    }

    fun defaultProfileFor(preset: CloudProviderPreset, fallbackApiKey: String = ""): SavedCloudProfile =
        SavedCloudProfile(
            presetId = preset.id,
            displayName = preset.displayName,
            baseUrl = preset.baseUrl,
            modelName = preset.defaultModel,
            apiKey = fallbackApiKey,
            contextLength = preset.defaultContextLength,
            maxTokens = preset.defaultMaxTokens,
            enabledForFailover = true
        )
}
