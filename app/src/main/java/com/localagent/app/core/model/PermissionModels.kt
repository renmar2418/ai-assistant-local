package com.localagent.app.core.model

import kotlinx.serialization.Serializable

@Serializable
enum class PermissionMode(val label: String, val shortDescription: String) {
    SANDBOXED(
        label = "Sandboxed",
        shortDescription = "Least privilege. Read-only auto; writes, terminal & browser actions need approval."
    ),
    BALANCED(
        label = "Balanced",
        shortDescription = "Auto-allows safe local reads/writes & utility commands; guards deletes, shell mutations & risky compositions."
    ),
    UNRESTRICTED(
        label = "Unrestricted",
        shortDescription = "Power mode. Enabled tools execute directly with full trace logging & recursion limits."
    )
}

@Serializable
enum class ToolCategory(val label: String) {
    FILES("Files"),
    TERMINAL("Terminal"),
    BROWSER("Browser"),
    GITHUB("GitHub"),
    MCP("MCP"),
    RAG("RAG"),
    ANDROID("Android"),
    HARNESS("Harness")
}

@Serializable
data class ToolToggles(
    val filesEnabled: Boolean = true,
    val terminalEnabled: Boolean = true,
    val browserEnabled: Boolean = true,
    val githubEnabled: Boolean = true,
    val mcpEnabled: Boolean = true,
    val ragEnabled: Boolean = true,
    val androidEnabled: Boolean = true,
    val harnessEnabled: Boolean = true
) {
    fun isEnabled(category: ToolCategory): Boolean = when (category) {
        ToolCategory.FILES -> filesEnabled
        ToolCategory.TERMINAL -> terminalEnabled
        ToolCategory.BROWSER -> browserEnabled
        ToolCategory.GITHUB -> githubEnabled
        ToolCategory.MCP -> mcpEnabled
        ToolCategory.RAG -> ragEnabled
        ToolCategory.ANDROID -> androidEnabled
        ToolCategory.HARNESS -> harnessEnabled
    }

    fun toggle(category: ToolCategory): ToolToggles = when (category) {
        ToolCategory.FILES -> copy(filesEnabled = !filesEnabled)
        ToolCategory.TERMINAL -> copy(terminalEnabled = !terminalEnabled)
        ToolCategory.BROWSER -> copy(browserEnabled = !browserEnabled)
        ToolCategory.GITHUB -> copy(githubEnabled = !githubEnabled)
        ToolCategory.MCP -> copy(mcpEnabled = !mcpEnabled)
        ToolCategory.RAG -> copy(ragEnabled = !ragEnabled)
        ToolCategory.ANDROID -> copy(androidEnabled = !androidEnabled)
        ToolCategory.HARNESS -> copy(harnessEnabled = !harnessEnabled)
    }
}

@Serializable
enum class ExecutionStyle(val label: String, val description: String) {
    AUTO("Auto", "Fast single-pass for direct chat; full plan for tool/multi-step tasks."),
    FAST("Fast", "Stream responses directly without a separate planning call."),
    PLANNING("Planning", "Always generate a structured ExecutionPlan before acting.")
}

@Serializable
data class PermissionPolicy(
    val mode: PermissionMode = PermissionMode.SANDBOXED,
    val toggles: ToolToggles = ToolToggles(),
    val executionStyle: ExecutionStyle = ExecutionStyle.AUTO,
    val smartContextEnabled: Boolean = true,
    val promptCacheEnabled: Boolean = true,
    val allFilesAccessEnabled: Boolean = false,
    val allowedDomains: List<String> = emptyList(),
    val blockedDomains: List<String> = listOf("169.254.169.254", "metadata.google.internal"),
    val dualLlmGuardEnabled: Boolean = false,
    val maxSteps: Int = 12,
    val recursionLimit: Int = 24,
    val tokenBudget: Int = 4096,
    val maxRunTokens: Int = 0,
    val gracefulBudgetWindDown: Boolean = true,
    val preCompletionVerifyEnabled: Boolean = true,
    val progressiveCloudTools: Boolean = false,
    val allowedToolNames: Set<String> = emptySet(),
    val ownerActorId: String = "local-owner",
    val planGateActive: Boolean = false
)
