package com.localagent.app.core.tools

import com.localagent.app.core.model.PermissionPolicy
import com.localagent.app.core.model.ToolCategory
import com.localagent.app.core.model.ToolRiskLevel
import java.util.concurrent.ConcurrentHashMap

data class ToolDefinition(
    val name: String,
    val description: String,
    val category: ToolCategory,
    val riskLevel: ToolRiskLevel,
    val parametersSchemaJson: String = """{"type":"object","properties":{}}""",
    val readOnlyVerified: Boolean = false
)

data class ToolExecutionContext(
    val threadId: String,
    val policy: PermissionPolicy
)

data class LoadedSkillScope(
    val command: String,
    val title: String,
    val readOnly: Boolean = false,
    val allowedTools: Set<String> = emptySet()
)

data class ToolResult(
    val success: Boolean,
    val output: String,
    val errorMessage: String? = null,
    val untrustedContent: Boolean = false,
    val containsPrivateData: Boolean = false,
    val diffPreview: String? = null,
    val diagnosticHint: String? = null,
    val updatedPlan: com.localagent.app.core.model.ExecutionPlan? = null,
    val askedQuestion: com.localagent.app.core.model.PendingUserQuestion? = null,
    val loadedSkill: LoadedSkillScope? = null,
    val updatedFocus: String? = null,
    val unlockedTools: Set<String> = emptySet()
)

interface AgentTool {
    val definition: ToolDefinition
    suspend fun execute(argumentsJson: String, context: ToolExecutionContext): ToolResult
}

class ToolRegistry {
    private val tools = ConcurrentHashMap<String, AgentTool>()

    fun register(tool: AgentTool) {
        tools[tool.definition.name] = tool
    }

    fun registerAll(list: List<AgentTool>) {
        list.forEach { register(it) }
    }

    fun unregisterByPrefix(prefix: String) {
        tools.keys.removeIf { it.startsWith(prefix) }
    }

    fun get(name: String): AgentTool? = tools[name]

    fun listAll(): List<AgentTool> = tools.values.sortedBy { it.definition.name }

    fun listDefinitions(enabledOnly: PermissionPolicy? = null): List<ToolDefinition> =
        listAll()
            .map { it.definition }
            .filter { def -> enabledOnly == null || enabledOnly.toggles.isEnabled(def.category) }
}
