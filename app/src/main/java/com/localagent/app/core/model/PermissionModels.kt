package com.localagent.app.core.model

import kotlinx.serialization.Serializable

@Serializable
enum class PermissionMode(val label: String, val shortDescription: String) {
    SANDBOXED(
        label = "Request Review",
        shortDescription = "Least privilege. Read-only actions run automatically; edits, commands, and web writes ask first."
    ),
    BALANCED(
        label = "Balanced",
        shortDescription = "Allows safe workspace edits and read-only utilities; asks before shell mutations, web writes, or deletes."
    ),
    UNRESTRICTED(
        label = "Full Access",
        shortDescription = "Runs enabled tools without approval prompts. Activity logs and safety step limits stay active."
    )
}

@Serializable
enum class ToolCategory(val label: String, val description: String = "") {
    FILES("Files", "Read, create, edit, and search files in your workspace and granted folders."),
    TERMINAL("Terminal", "Run shell commands and local scripts inside the workspace."),
    BROWSER("Browser & Web", "Search the web, open pages, and interact with websites."),
    GITHUB("GitHub", "Read repositories, issues, and pull requests using your GitHub settings."),
    MCP("Connected Tools (MCP)", "Use local notes/tasks and external MCP tool servers."),
    RAG("Knowledge Base", "Search and index your local documents for grounded answers."),
    ANDROID("Device Actions", "Use Android clipboard, intents, and share integrations."),
    HARNESS("Agent Controls", "Planning checklists, skills, memory, and clarification prompts.")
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
    val toolAllowlistEnforced: Boolean = false,
    val ownerActorId: String = "local-owner",
    val planGateActive: Boolean = false,
    val readOnlySkillActive: Boolean = false,
    val criticGateEnabled: Boolean = false,
    val criticAllowLocalGguf: Boolean = false,
    val maxCriticRounds: Int = 1,
    val adaptiveEffortRoutingEnabled: Boolean = true,
    val autoCompactEnabled: Boolean = true,
    val autoCompactThresholdRatio: Float = 0.75f,
    val maxRunCostUsd: Double = 0.0
)
