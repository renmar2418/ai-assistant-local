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
        },
        object : AgentTool {
            override val definition = ToolDefinition(
                name = "github_get_issue_or_pr",
                description = "Fetch the full body and recent comments of a GitHub issue or pull request by number.",
                category = ToolCategory.GITHUB,
                riskLevel = ToolRiskLevel.NETWORK_READ,
                parametersSchemaJson = """{"type":"object","properties":{"repo":{"type":"string"},"number":{"type":"integer"}},"required":["number"]}"""
            )
            override suspend fun execute(argumentsJson: String, context: ToolExecutionContext): ToolResult {
                val args = parseArgs(argumentsJson)
                val (owner, repo) = resolveOwnerRepo(args)
                    ?: return ToolResult(false, "", "Invalid repo slug; expected owner/repo")
                val num = args["number"]?.toIntOrNull()
                    ?: return ToolResult(false, "", "Missing or invalid 'number'")
                return client.getIssueOrPr(owner, repo, num).fold(
                    onSuccess = { ToolResult(true, it, untrustedContent = true) },
                    onFailure = { ToolResult(false, "", it.message) }
                )
            }
        },
        object : AgentTool {
            override val definition = ToolDefinition(
                name = "github_get_pr_diff",
                description = "Fetch the unified diff of a GitHub pull request by number.",
                category = ToolCategory.GITHUB,
                riskLevel = ToolRiskLevel.NETWORK_READ,
                parametersSchemaJson = """{"type":"object","properties":{"repo":{"type":"string"},"number":{"type":"integer"}},"required":["number"]}"""
            )
            override suspend fun execute(argumentsJson: String, context: ToolExecutionContext): ToolResult {
                val args = parseArgs(argumentsJson)
                val (owner, repo) = resolveOwnerRepo(args)
                    ?: return ToolResult(false, "", "Invalid repo slug; expected owner/repo")
                val num = args["number"]?.toIntOrNull()
                    ?: return ToolResult(false, "", "Missing or invalid 'number'")
                return client.getPrDiff(owner, repo, num).fold(
                    onSuccess = { ToolResult(true, it, untrustedContent = true) },
                    onFailure = { ToolResult(false, "", it.message) }
                )
            }
        },
        object : AgentTool {
            override val definition = ToolDefinition(
                name = "github_search_code",
                description = "Search code across GitHub repositories (scoped to the configured repo if provided).",
                category = ToolCategory.GITHUB,
                riskLevel = ToolRiskLevel.NETWORK_READ,
                parametersSchemaJson = """{"type":"object","properties":{"query":{"type":"string"},"repo":{"type":"string"},"limit":{"type":"integer"}},"required":["query"]}"""
            )
            override suspend fun execute(argumentsJson: String, context: ToolExecutionContext): ToolResult {
                val args = parseArgs(argumentsJson)
                val query = args["query"].orEmpty()
                if (query.isBlank()) return ToolResult(false, "", "Missing 'query'")
                val resolved = if (!args["repo"].isNullOrBlank()) resolveOwnerRepo(args) else null
                val limit = args["limit"]?.toIntOrNull() ?: 10
                return client.searchCode(query, resolved?.first, resolved?.second, limit).fold(
                    onSuccess = { ToolResult(true, it, untrustedContent = true) },
                    onFailure = { ToolResult(false, "", it.message) }
                )
            }
        },
        object : AgentTool {
            override val definition = ToolDefinition(
                name = "github_add_comment",
                description = "Post a comment on a GitHub issue or pull request (requires PAT and HITL approval).",
                category = ToolCategory.GITHUB,
                riskLevel = ToolRiskLevel.NETWORK_WRITE,
                parametersSchemaJson = """{"type":"object","properties":{"repo":{"type":"string"},"number":{"type":"integer"},"body":{"type":"string"}},"required":["number","body"]}"""
            )
            override suspend fun execute(argumentsJson: String, context: ToolExecutionContext): ToolResult {
                val args = parseArgs(argumentsJson)
                val (owner, repo) = resolveOwnerRepo(args)
                    ?: return ToolResult(false, "", "Invalid repo slug; expected owner/repo")
                val num = args["number"]?.toIntOrNull()
                    ?: return ToolResult(false, "", "Missing or invalid 'number'")
                val body = args["body"].orEmpty()
                if (body.isBlank()) return ToolResult(false, "", "Missing 'body'")
                return client.addComment(owner, repo, num, body).fold(
                    onSuccess = { ToolResult(true, it) },
                    onFailure = { ToolResult(false, "", it.message) }
                )
            }
        },
        object : AgentTool {
            override val definition = ToolDefinition(
                name = "github_list_commits",
                description = "List recent commits in a GitHub repository.",
                category = ToolCategory.GITHUB,
                riskLevel = ToolRiskLevel.NETWORK_READ,
                parametersSchemaJson = """{"type":"object","properties":{"repo":{"type":"string"},"ref":{"type":"string"},"limit":{"type":"integer"}}}"""
            )
            override suspend fun execute(argumentsJson: String, context: ToolExecutionContext): ToolResult {
                val args = parseArgs(argumentsJson)
                val (owner, repo) = resolveOwnerRepo(args)
                    ?: return ToolResult(false, "", "Invalid repo slug; expected owner/repo")
                val limit = args["limit"]?.toIntOrNull() ?: 12
                return client.listCommits(owner, repo, args["ref"], limit).fold(
                    onSuccess = { ToolResult(true, it, untrustedContent = true) },
                    onFailure = { ToolResult(false, "", it.message) }
                )
            }
        }
    )
}

/**
 * Structured workspace-contained read-only Git tools (`git_status`, `git_diff`, `git_log`).
 * Safely executes `git` strictly inside the workspace directory without shell injection.
 */
fun createLocalGitTools(workspaceDir: java.io.File): List<AgentTool> {
    fun runGit(vararg args: String, maxChars: Int = 10_000): ToolResult {
        if (!java.io.File(workspaceDir, ".git").exists()) {
            return ToolResult(false, "", "Workspace is not a git repository (no .git directory found).")
        }
        return runCatching {
            val pb = ProcessBuilder(listOf("git") + args.toList())
                .directory(workspaceDir)
                .redirectErrorStream(true)
            val proc = pb.start()
            val out = proc.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
            val finished = proc.waitFor(10, java.util.concurrent.TimeUnit.SECONDS)
            if (!finished) {
                proc.destroyForcibly()
                return ToolResult(false, "", "git command timed out after 10s")
            }
            val code = proc.exitValue()
            val trimmed = if (out.length > maxChars) out.take(maxChars) + "\n...[truncated]" else out.trimEnd()
            if (code == 0) {
                ToolResult(true, trimmed.ifBlank { "(clean / no output)" }, containsPrivateData = true)
            } else {
                ToolResult(false, trimmed, "git exited with code $code: ${trimmed.take(200)}")
            }
        }.getOrElse { err ->
            ToolResult(false, "", "git unavailable on this device: ${err.message}")
        }
    }

    return listOf(
        object : AgentTool {
            override val definition = ToolDefinition(
                name = "git_status",
                description = "Inspect structured git status (`git status --short --branch`) inside the local workspace.",
                category = ToolCategory.FILES,
                riskLevel = ToolRiskLevel.READ_ONLY,
                parametersSchemaJson = """{"type":"object","properties":{}}"""
            )
            override suspend fun execute(argumentsJson: String, context: ToolExecutionContext): ToolResult =
                runGit("status", "--short", "--branch")
        },
        object : AgentTool {
            override val definition = ToolDefinition(
                name = "git_diff",
                description = "Inspect unstaged or staged git diff inside the local workspace.",
                category = ToolCategory.FILES,
                riskLevel = ToolRiskLevel.READ_ONLY,
                parametersSchemaJson = """{"type":"object","properties":{"staged":{"type":"boolean"},"statOnly":{"type":"boolean"},"path":{"type":"string"}}}"""
            )
            override suspend fun execute(argumentsJson: String, context: ToolExecutionContext): ToolResult {
                val args = parseArgs(argumentsJson)
                val cmd = mutableListOf("diff")
                if (args["staged"]?.toBooleanStrictOrNull() == true) cmd.add("--cached")
                if (args["statOnly"]?.toBooleanStrictOrNull() == true) cmd.add("--stat")
                val path = args["path"]?.trim().orEmpty()
                if (path.isNotBlank() && !path.startsWith("-") && !path.contains("..")) {
                    cmd.add("--")
                    cmd.add(path)
                }
                return runGit(*cmd.toTypedArray())
            }
        },
        object : AgentTool {
            override val definition = ToolDefinition(
                name = "git_log",
                description = "Show recent git commit history (`git log --oneline`) inside the local workspace.",
                category = ToolCategory.FILES,
                riskLevel = ToolRiskLevel.READ_ONLY,
                parametersSchemaJson = """{"type":"object","properties":{"limit":{"type":"integer"}}}"""
            )
            override suspend fun execute(argumentsJson: String, context: ToolExecutionContext): ToolResult {
                val limit = parseArgs(argumentsJson)["limit"]?.toIntOrNull()?.coerceIn(1, 50) ?: 15
                return runGit("log", "-n", limit.toString(), "--oneline")
            }
        }
    )
}
