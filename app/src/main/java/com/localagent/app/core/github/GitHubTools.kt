package com.localagent.app.core.github

import com.localagent.app.core.model.ToolCategory
import com.localagent.app.core.model.ToolRiskLevel
import com.localagent.app.core.tools.*

/**
 * Registers 6 GitHub Read + Write tools under [ToolCategory.GITHUB],
 * all governed by ControlsNode, Chatbox PermissionMode, Lethal Trifecta,
 * and untrusted-content framing.
 */
fun createGitHubTools(
    client: GitHubClient,
    defaultRepoProvider: () -> String = { AppUpdater.DEFAULT_REPO }
): List<AgentTool> {
    fun resolveOwnerRepo(args: Map<String, String>): Pair<String, String>? {
        val raw = args["repo"]?.takeIf { it.contains("/") } ?: defaultRepoProvider()
        val parts = raw.trim().split("/")
        return if (parts.size == 2 && parts[0].isNotBlank() && parts[1].isNotBlank()) {
            parts[0] to parts[1]
        } else null
    }

    return listOf(
        object : AgentTool {
            override val definition = ToolDefinition(
                name = "github_repo_info",
                description = "Fetch metadata (description, stars, branch, issues) for a GitHub repository.",
                category = ToolCategory.GITHUB,
                riskLevel = ToolRiskLevel.NETWORK_READ,
                parametersSchemaJson = """{"type":"object","properties":{"repo":{"type":"string","description":"owner/repo (optional, defaults to configured repo)"}}}"""
            )
            override suspend fun execute(argumentsJson: String, context: ToolExecutionContext): ToolResult {
                val (owner, repo) = resolveOwnerRepo(parseArgs(argumentsJson))
                    ?: return ToolResult(false, "", "Invalid repo slug; expected owner/repo")
                return client.getRepoInfo(owner, repo).fold(
                    onSuccess = { ToolResult(true, it, untrustedContent = true) },
                    onFailure = { ToolResult(false, "", it.message) }
                )
            }
        },
        object : AgentTool {
            override val definition = ToolDefinition(
                name = "github_read_file",
                description = "Read a file or list a directory inside a GitHub repository.",
                category = ToolCategory.GITHUB,
                riskLevel = ToolRiskLevel.NETWORK_READ,
                parametersSchemaJson = """{"type":"object","properties":{"repo":{"type":"string"},"path":{"type":"string"},"ref":{"type":"string"}},"required":["path"]}"""
            )
            override suspend fun execute(argumentsJson: String, context: ToolExecutionContext): ToolResult {
                val args = parseArgs(argumentsJson)
                val (owner, repo) = resolveOwnerRepo(args)
                    ?: return ToolResult(false, "", "Invalid repo slug; expected owner/repo")
                val path = args["path"].orEmpty()
                return client.readFile(owner, repo, path, args["ref"]).fold(
                    onSuccess = { ToolResult(true, it, untrustedContent = true) },
                    onFailure = { ToolResult(false, "", it.message) }
                )
            }
        },
        object : AgentTool {
            override val definition = ToolDefinition(
                name = "github_search_repos",
                description = "Search GitHub repositories by keyword.",
                category = ToolCategory.GITHUB,
                riskLevel = ToolRiskLevel.NETWORK_READ,
                parametersSchemaJson = """{"type":"object","properties":{"query":{"type":"string"}},"required":["query"]}"""
            )
            override suspend fun execute(argumentsJson: String, context: ToolExecutionContext): ToolResult {
                val q = parseArgs(argumentsJson)["query"].orEmpty()
                if (q.isBlank()) return ToolResult(false, "", "Missing 'query'")
                return client.searchRepos(q).fold(
                    onSuccess = { ToolResult(true, it, untrustedContent = true) },
                    onFailure = { ToolResult(false, "", it.message) }
                )
            }
        },
        object : AgentTool {
            override val definition = ToolDefinition(
                name = "github_list_issues",
                description = "List issues in a GitHub repository.",
                category = ToolCategory.GITHUB,
                riskLevel = ToolRiskLevel.NETWORK_READ,
                parametersSchemaJson = """{"type":"object","properties":{"repo":{"type":"string"},"state":{"type":"string"}}}"""
            )
            override suspend fun execute(argumentsJson: String, context: ToolExecutionContext): ToolResult {
                val args = parseArgs(argumentsJson)
                val (owner, repo) = resolveOwnerRepo(args)
                    ?: return ToolResult(false, "", "Invalid repo slug; expected owner/repo")
                return client.listIssues(owner, repo, args["state"] ?: "open").fold(
                    onSuccess = { ToolResult(true, it, untrustedContent = true) },
                    onFailure = { ToolResult(false, "", it.message) }
                )
            }
        },
        object : AgentTool {
            override val definition = ToolDefinition(
                name = "github_list_prs",
                description = "List pull requests in a GitHub repository.",
                category = ToolCategory.GITHUB,
                riskLevel = ToolRiskLevel.NETWORK_READ,
                parametersSchemaJson = """{"type":"object","properties":{"repo":{"type":"string"},"state":{"type":"string"}}}"""
            )
            override suspend fun execute(argumentsJson: String, context: ToolExecutionContext): ToolResult {
                val args = parseArgs(argumentsJson)
                val (owner, repo) = resolveOwnerRepo(args)
                    ?: return ToolResult(false, "", "Invalid repo slug; expected owner/repo")
                return client.listPullRequests(owner, repo, args["state"] ?: "open").fold(
                    onSuccess = { ToolResult(true, it, untrustedContent = true) },
                    onFailure = { ToolResult(false, "", it.message) }
                )
            }
        },
        object : AgentTool {
            override val definition = ToolDefinition(
                name = "github_create_issue",
                description = "Create a new issue in a GitHub repository (requires PAT and approval in Sandboxed/Balanced modes).",
                category = ToolCategory.GITHUB,
                riskLevel = ToolRiskLevel.NETWORK_WRITE,
                parametersSchemaJson = """{"type":"object","properties":{"repo":{"type":"string"},"title":{"type":"string"},"body":{"type":"string"}},"required":["title"]}"""
            )
            override suspend fun execute(argumentsJson: String, context: ToolExecutionContext): ToolResult {
                val args = parseArgs(argumentsJson)
                val (owner, repo) = resolveOwnerRepo(args)
                    ?: return ToolResult(false, "", "Invalid repo slug; expected owner/repo")
                val title = args["title"].orEmpty()
                if (title.isBlank()) return ToolResult(false, "", "Missing 'title'")
                return client.createIssue(owner, repo, title, args["body"].orEmpty()).fold(
                    onSuccess = { ToolResult(true, it) },
                    onFailure = { ToolResult(false, "", it.message) }
                )
            }
        }
    )
}
