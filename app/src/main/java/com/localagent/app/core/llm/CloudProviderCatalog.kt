package com.localagent.app.core.llm

import kotlinx.serialization.Serializable

/**
 * Curated catalog of free-tier OpenAI-compatible cloud providers so users on mobile
 * can get 100-1,500+ tok/s frontier reasoning & tool calling with a free API key.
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
            keySignupUrl = "https://aistudio.google.com/apikey",
            requiresApiKey = true,
            defaultContextLength = 65536,
            defaultMaxTokens = 4096,
            notes = "Free API key (no card). Fast reasoning, huge context & top-tier tool calling."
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
            keySignupUrl = "https://console.groq.com/keys",
            requiresApiKey = true,
            defaultContextLength = 32768,
            defaultMaxTokens = 4096,
            notes = "Ultra-fast free tier powered by LPU chips — instant mobile chat responses."
        ),
        CloudProviderPreset(
            id = "openrouter",
            displayName = "OpenRouter (:free)",
            shortName = "OpenRouter",
            badge = "Free · Live :free Models",
            baseUrl = "https://openrouter.ai/api/v1",
            defaultModel = "openrouter/free",
            suggestedModels = listOf(
                "openrouter/free",
                "nvidia/nemotron-3-ultra-550b-a55b:free",
                "nvidia/nemotron-3.5-lightning:free",
                "nvidia/nemotron-3.5-super-vl:free",
                "z-ai/glm-5.3:free",
                "scaledown/toolcall:free"
            ),
            keySignupUrl = "https://openrouter.ai/settings/keys",
            requiresApiKey = true,
            defaultContextLength = 32768,
            defaultMaxTokens = 4096,
            notes = "Use openrouter/free for automatic free routing or tap Models to browse live :free models."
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
            keySignupUrl = "https://cloud.cerebras.ai/",
            requiresApiKey = true,
            defaultContextLength = 32768,
            defaultMaxTokens = 4096,
            notes = "Blazing-fast wafer-scale inference with a generous free developer tier."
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
            keySignupUrl = "https://github.com/settings/tokens",
            requiresApiKey = true,
            defaultContextLength = 32768,
            defaultMaxTokens = 4096,
            notes = "Works with your free GitHub Personal Access Token (models:read scope)."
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
