package com.localagent.app.core.multiagent

import com.localagent.app.core.model.ToolCategory
import com.localagent.app.core.model.ToolRiskLevel
import com.localagent.app.core.tools.AgentTool
import com.localagent.app.core.tools.ToolDefinition
import com.localagent.app.core.tools.ToolExecutionContext
import com.localagent.app.core.tools.ToolResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.mozilla.javascript.ClassShutter
import org.mozilla.javascript.Context
import org.mozilla.javascript.ContextFactory
import org.mozilla.javascript.Function
import org.mozilla.javascript.NativeArray
import org.mozilla.javascript.NativeObject
import org.mozilla.javascript.Scriptable
import org.mozilla.javascript.ScriptableObject
import java.util.concurrent.atomic.AtomicInteger

data class WorkflowBudget(
    val maxAgents: Int = 6,
    val maxToolCalls: Int = 16,
    val maxWallClockMs: Long = 45_000L,
    val maxInstructions: Int = 400_000
)

data class WorkflowExecutionResult(
    val success: Boolean,
    val output: String,
    val phasesRun: List<String>,
    val logs: List<String>,
    val agentsInvoked: Int,
    val toolsInvoked: Int,
    val durationMs: Long,
    val errorMessage: String? = null
)

/**
 * Antigravity Dynamic Workflows (`run_workflow` — SDK v0.1.22–v0.1.24 + v1.6.2 Budget Caps):
 * Runs sandboxed JavaScript orchestration scripts on-device via Mozilla Rhino (interpreted mode,
 * deny-all ClassShutter, strict agent-count / tool-call / instruction / wall-clock budget caps)
 * exposing `phase(title, fn)`, `log(msg)`, `callTool(name, args)`, `agent(promptOrOpts)`,
 * `parallel(tasks)`, and `pipeline(stages)`.
 */
class DynamicWorkflowEngine(
    private val toolInvoker: suspend (toolName: String, argsJson: String) -> String,
    private val agentInvoker: suspend (prompt: String, role: String, modelHint: String?) -> String
) {
    private val json = Json { ignoreUnknownKeys = true }

    private class BudgetedContext(factory: ContextFactory) : Context(factory) {
        var startMs: Long = 0L
        var maxMs: Long = 45_000L
        var maxInstructions: Int = 400_000
        var instructionsUsed: Int = 0
    }

    private class BudgetedContextFactory : ContextFactory() {
        override fun makeContext(): Context = BudgetedContext(this).apply {
            optimizationLevel = -1
            instructionObserverThreshold = 1_000
            setClassShutter(ClassShutter { false })
        }

        override fun observeInstructionCount(cx: Context?, instructionCount: Int) {
            val b = cx as? BudgetedContext ?: return
            b.instructionsUsed += instructionCount
            if (b.instructionsUsed > b.maxInstructions) {
                throw IllegalStateException("Workflow aborted: instruction budget exceeded (${b.maxInstructions}).")
            }
            if (System.currentTimeMillis() - b.startMs > b.maxMs) {
                throw IllegalStateException("Workflow aborted: wall-clock timeout (${b.maxMs} ms) exceeded.")
            }
        }
    }

    suspend fun runScript(
        script: String,
        budget: WorkflowBudget = WorkflowBudget()
    ): WorkflowExecutionResult = withContext(Dispatchers.IO) {
        val started = System.currentTimeMillis()
        val phases = mutableListOf<String>()
        val logs = mutableListOf<String>()
        val agentCount = AtomicInteger(0)
        val toolCount = AtomicInteger(0)

        if (script.isBlank()) {
            return@withContext WorkflowExecutionResult(
                success = false,
                output = "",
                phasesRun = emptyList(),
                logs = emptyList(),
                agentsInvoked = 0,
                toolsInvoked = 0,
                durationMs = 0L,
                errorMessage = "Workflow script cannot be empty."
            )
        }

        val factory = BudgetedContextFactory()
        val cx = factory.enterContext() as BudgetedContext
        cx.startMs = started
        cx.maxMs = budget.maxWallClockMs
        cx.maxInstructions = budget.maxInstructions

        try {
            val scope: ScriptableObject = cx.initSafeStandardObjects()

            fun invokeAgentInternal(arg: Any?): String {
                val count = agentCount.incrementAndGet()
                if (count > budget.maxAgents) {
                    throw IllegalStateException("Workflow agent budget exceeded (max ${budget.maxAgents} agents).")
                }
                val (prompt, role, modelHint) = when (arg) {
                    is NativeObject -> Triple(
                        arg["prompt"]?.toString().orEmpty(),
                        arg["role"]?.toString().orEmpty().ifBlank { "Worker #$count" },
                        arg["model"]?.toString()?.takeIf { it.isNotBlank() && it != "undefined" && it != "null" }
                    )
                    else -> Triple(arg?.toString().orEmpty(), "Worker #$count", null)
                }
                require(prompt.isNotBlank()) { "agent() requires a non-empty prompt" }
                return runBlocking { agentInvoker(prompt, role, modelHint) }
            }

            fun invokeToolInternal(name: String, argsObj: Any?): String {
                val count = toolCount.incrementAndGet()
                if (count > budget.maxToolCalls) {
                    throw IllegalStateException("Workflow tool-call budget exceeded (max ${budget.maxToolCalls} tool calls).")
                }
                require(name.isNotBlank()) { "callTool() requires a non-empty tool name" }
                val argsJson = when (argsObj) {
                    null, Context.getUndefinedValue() -> "{}"
                    is String -> argsObj.ifBlank { "{}" }
                    else -> jsToJsonString(argsObj)
                }
                return runBlocking { toolInvoker(name, argsJson) }
            }

            // log(msg)
            ScriptableObject.putProperty(scope, "log", object : org.mozilla.javascript.BaseFunction() {
                override fun call(c: Context, s: Scriptable, thisObj: Scriptable?, args: Array<out Any?>): Any {
                    val line = args.joinToString(" ") { Context.toString(it) }
                    if (logs.size < 200) logs.add(line.take(500))
                    return Context.getUndefinedValue()
                }
            })

            // phase(title, fn)
            ScriptableObject.putProperty(scope, "phase", object : org.mozilla.javascript.BaseFunction() {
                override fun call(c: Context, s: Scriptable, thisObj: Scriptable?, args: Array<out Any?>): Any {
                    val title = args.getOrNull(0)?.let { Context.toString(it) }.orEmpty().ifBlank { "Phase ${phases.size + 1}" }
                    phases.add(title)
                    logs.add("[phase] $title")
                    val fn = args.getOrNull(1) as? Function ?: return Context.getUndefinedValue()
                    return fn.call(c, s, thisObj, emptyArray())
                }
            })

            // callTool(name, args)
            ScriptableObject.putProperty(scope, "callTool", object : org.mozilla.javascript.BaseFunction() {
                override fun call(c: Context, s: Scriptable, thisObj: Scriptable?, args: Array<out Any?>): Any {
                    val name = args.getOrNull(0)?.let { Context.toString(it) }.orEmpty()
                    return invokeToolInternal(name, args.getOrNull(1))
                }
            })

            // agent(promptOrOpts)
            ScriptableObject.putProperty(scope, "agent", object : org.mozilla.javascript.BaseFunction() {
                override fun call(c: Context, s: Scriptable, thisObj: Scriptable?, args: Array<out Any?>): Any {
                    return invokeAgentInternal(args.getOrNull(0))
                }
            })

            // parallel(arrayOfFunctionsOrAgentSpecs)
            ScriptableObject.putProperty(scope, "parallel", object : org.mozilla.javascript.BaseFunction() {
                override fun call(c: Context, s: Scriptable, thisObj: Scriptable?, args: Array<out Any?>): Any {
                    val arr = args.getOrNull(0) as? NativeArray
                        ?: throw IllegalArgumentException("parallel() expects an array of tasks")
                    val results = Array<Any?>(arr.length.toInt()) { idx ->
                        val item = arr.get(idx, arr)
                        when (item) {
                            is Function -> item.call(c, s, thisObj, emptyArray())
                            else -> invokeAgentInternal(item)
                        }
                    }
                    return c.newArray(s, results)
                }
            })

            // pipeline(arrayOfStages, initialInput)
            ScriptableObject.putProperty(scope, "pipeline", object : org.mozilla.javascript.BaseFunction() {
                override fun call(c: Context, s: Scriptable, thisObj: Scriptable?, args: Array<out Any?>): Any {
                    val arr = args.getOrNull(0) as? NativeArray
                        ?: throw IllegalArgumentException("pipeline() expects an array of stage functions")
                    var current: Any? = args.getOrNull(1) ?: ""
                    for (i in 0 until arr.length.toInt()) {
                        val stage = arr.get(i, arr) as? Function
                            ?: throw IllegalArgumentException("pipeline() stage $i must be a function")
                        current = stage.call(c, s, thisObj, arrayOf(current))
                    }
                    return current ?: ""
                }
            })

            val evalResult = cx.evaluateString(scope, script, "workflow.js", 1, null)
            val resultStr = if (evalResult == null || evalResult == Context.getUndefinedValue()) {
                ""
            } else {
                Context.toString(evalResult)
            }
            val elapsed = (System.currentTimeMillis() - started).coerceAtLeast(1L)
            val summary = buildString {
                if (phases.isNotEmpty()) appendLine("Phases: ${phases.joinToString(" -> ")}")
                if (logs.isNotEmpty()) {
                    appendLine("Logs:")
                    logs.forEach { appendLine("  $it") }
                }
                if (resultStr.isNotBlank()) {
                    appendLine("Result:")
                    append(resultStr)
                }
            }.trim().ifBlank { "Workflow completed (${agentCount.get()} agents, ${toolCount.get()} tools)." }

            WorkflowExecutionResult(
                success = true,
                output = summary,
                phasesRun = phases.toList(),
                logs = logs.toList(),
                agentsInvoked = agentCount.get(),
                toolsInvoked = toolCount.get(),
                durationMs = elapsed
            )
        } catch (t: Throwable) {
            val elapsed = (System.currentTimeMillis() - started).coerceAtLeast(1L)
            WorkflowExecutionResult(
                success = false,
                output = logs.joinToString("\n"),
                phasesRun = phases.toList(),
                logs = logs.toList(),
                agentsInvoked = agentCount.get(),
                toolsInvoked = toolCount.get(),
                durationMs = elapsed,
                errorMessage = t.message ?: t::class.java.simpleName
            )
        } finally {
            Context.exit()
        }
    }

    private fun jsToJsonString(value: Any?): String = when (value) {
        null -> "null"
        is Boolean, is Number -> value.toString()
        is String -> json.encodeToString(kotlinx.serialization.serializer<String>(), value)
        is NativeArray -> (0 until value.length.toInt()).joinToString(",", "[", "]") { i ->
            jsToJsonString(value.get(i, value))
        }
        is NativeObject -> value.ids.joinToString(",", "{", "}") { k ->
            val key = k.toString()
            "${jsToJsonString(key)}:${jsToJsonString(value.get(key, value))}"
        }
        else -> jsToJsonString(value.toString())
    }
}

fun createDynamicWorkflowTool(engine: DynamicWorkflowEngine): AgentTool = object : AgentTool {
    private val json = Json { ignoreUnknownKeys = true }

    override val definition = ToolDefinition(
        name = "run_workflow",
        description = "Execute a budgeted JavaScript orchestration workflow using phase(title, fn), log(msg), callTool(name, args), agent({prompt, role, model}), parallel([...]), and pipeline([...], init).",
        category = ToolCategory.HARNESS,
        riskLevel = ToolRiskLevel.READ_ONLY,
        parametersSchemaJson = """{"type":"object","properties":{"script":{"type":"string","description":"JavaScript workflow body using phase/log/callTool/agent/parallel/pipeline"},"maxAgents":{"type":"integer","description":"Agent call cap (1..6, default 6)"},"maxToolCalls":{"type":"integer","description":"Tool call cap (1..16, default 16)"}},"required":["script"]}"""
    )

    override suspend fun execute(argumentsJson: String, context: ToolExecutionContext): ToolResult {
        val obj = runCatching { json.parseToJsonElement(argumentsJson).jsonObject }.getOrNull()
        val script = obj?.get("script")?.jsonPrimitive?.contentOrNull.orEmpty()
        val maxAgents = (obj?.get("maxAgents")?.jsonPrimitive?.intOrNull ?: 6).coerceIn(1, 6)
        val maxTools = (obj?.get("maxToolCalls")?.jsonPrimitive?.intOrNull ?: 16).coerceIn(1, 16)
        val res = engine.runScript(script, WorkflowBudget(maxAgents = maxAgents, maxToolCalls = maxTools))
        return if (res.success) {
            ToolResult(
                success = true,
                output = res.output
            )
        } else {
            ToolResult(
                success = false,
                output = res.output,
                errorMessage = res.errorMessage ?: "Workflow failed"
            )
        }
    }
}
