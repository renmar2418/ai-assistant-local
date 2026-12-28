package com.localagent.app.core.tools

import com.localagent.app.core.model.ToolCategory
import com.localagent.app.core.model.ToolRiskLevel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.mozilla.javascript.ClassShutter
import org.mozilla.javascript.Context
import org.mozilla.javascript.ContextFactory
import org.mozilla.javascript.Function
import org.mozilla.javascript.Scriptable
import org.mozilla.javascript.ScriptableObject

data class JsExecutionResult(
    val success: Boolean,
    val stdout: String,
    val returnValue: String,
    val errorMessage: String? = null,
    val durationMs: Long = 0L,
    val instructionsUsed: Int = 0,
    val accessedPrivateData: Boolean = false
)

/**
 * 100% On-Device Sandboxed JavaScript Execution Runtime (Component 4: Code Execution + Component 6: Sandbox).
 * Runs offline on both Android (Dalvik/ART via Rhino interpreted mode) and JVM unit tests with:
 * - Zero Java reflection / OS / network / ProcessBuilder access (`initSafeStandardObjects` + deny-all `ClassShutter`)
 * - Hard instruction-count ceiling & wall-clock timeout via `observeInstructionCount` (blocks `while(true){}`)
 * - Heap OOM DoS guards on `String.prototype.repeat`/`padStart`/`padEnd`/`concat` & `Array.prototype.join`/`fill`
 * - Safe stdout capture (`print`, `console.log`, `console.error`) + sandboxed workspace read helpers with private-data taint tracking.
 */
object SandboxedJsRuntime {
    private const val MAX_STDOUT_CHARS = 16_000
    private const val MAX_CODE_CHARS = 200_000
    private const val MAX_STRING_ALLOC_CHARS = 1_000_000
    private const val MAX_ARRAY_ALLOC_LEN = 200_000
    private const val OBSERVER_STEP = 1_000

    private val SANDBOX_MEMORY_GUARD_JS = """
        (function() {
            var MAX_STR = $MAX_STRING_ALLOC_CHARS;
            var MAX_ARR = $MAX_ARRAY_ALLOC_LEN;

            function lockProp(obj, name, fn) {
                try {
                    Object.defineProperty(obj, name, {
                        value: fn,
                        writable: false,
                        configurable: false,
                        enumerable: false
                    });
                } catch (_e) {
                    obj[name] = fn;
                }
            }

            var origRepeat = String.prototype.repeat;
            lockProp(String.prototype, 'repeat', function(count) {
                var str = String(this);
                var n = Number(count);
                if (isNaN(n)) n = 0;
                if (n < 0 || !isFinite(n)) {
                    throw new RangeError('Invalid count value for String.prototype.repeat');
                }
                n = Math.floor(n);
                if (str.length > 0 && n > Math.floor(MAX_STR / str.length)) {
                    throw new RangeError('Sandbox memory limit: String.prototype.repeat exceeds ' + MAX_STR + ' chars');
                }
                return origRepeat ? origRepeat.call(str, n) : (n === 0 ? '' : new Array(n + 1).join(str));
            });

            if (typeof String.prototype.padStart === 'function') {
                var origPadStart = String.prototype.padStart;
                lockProp(String.prototype, 'padStart', function(targetLength, padString) {
                    if (Number(targetLength) > MAX_STR) {
                        throw new RangeError('Sandbox memory limit: String.prototype.padStart exceeds ' + MAX_STR + ' chars');
                    }
                    return origPadStart.call(this, targetLength, padString);
                });
            }

            if (typeof String.prototype.padEnd === 'function') {
                var origPadEnd = String.prototype.padEnd;
                lockProp(String.prototype, 'padEnd', function(targetLength, padString) {
                    if (Number(targetLength) > MAX_STR) {
                        throw new RangeError('Sandbox memory limit: String.prototype.padEnd exceeds ' + MAX_STR + ' chars');
                    }
                    return origPadEnd.call(this, targetLength, padString);
                });
            }

            if (typeof String.prototype.concat === 'function') {
                var origConcat = String.prototype.concat;
                lockProp(String.prototype, 'concat', function() {
                    var total = String(this).length;
                    for (var i = 0; i < arguments.length; i++) {
                        total += String(arguments[i]).length;
                        if (total > MAX_STR) {
                            throw new RangeError('Sandbox memory limit: String.prototype.concat exceeds ' + MAX_STR + ' chars');
                        }
                    }
                    return origConcat.apply(this, arguments);
                });
            }

            if (typeof Array.prototype.join === 'function') {
                var origJoin = Array.prototype.join;
                lockProp(Array.prototype, 'join', function(sep) {
                    var len = Number(this.length) || 0;
                    if (len > MAX_ARR) {
                        throw new RangeError('Sandbox memory limit: Array.prototype.join exceeds ' + MAX_ARR + ' elements');
                    }
                    var sepLen = sep === undefined ? 1 : String(sep).length;
                    if (len > 1 && (len - 1) * sepLen > MAX_STR) {
                        throw new RangeError('Sandbox memory limit: Array.prototype.join exceeds ' + MAX_STR + ' chars');
                    }
                    var total = (len > 1) ? (len - 1) * sepLen : 0;
                    for (var i = 0; i < len; i++) {
                        var v = this[i];
                        if (v !== null && v !== undefined) {
                            total += String(v).length;
                            if (total > MAX_STR) {
                                throw new RangeError('Sandbox memory limit: Array.prototype.join exceeds ' + MAX_STR + ' chars');
                            }
                        }
                    }
                    return origJoin.call(this, sep);
                });
            }

            if (typeof Array.prototype.fill === 'function') {
                var origFill = Array.prototype.fill;
                lockProp(Array.prototype, 'fill', function(val, start, end) {
                    var len = Number(this.length) || 0;
                    if (len > MAX_ARR) {
                        throw new RangeError('Sandbox memory limit: Array.prototype.fill exceeds ' + MAX_ARR + ' elements');
                    }
                    return origFill.apply(this, arguments);
                });
            }
        })();
    """.trimIndent()

    private class SandboxAbortException(message: String) : Error(message)

    private class BudgetedContext(
        factory: ContextFactory,
        val deadlineMs: Long,
        val maxInstructions: Int
    ) : Context(factory) {
        var executedInstructions: Int = 0
    }

    private class SandboxContextFactory(
        private val timeoutMs: Long,
        private val maxInstructions: Int
    ) : ContextFactory() {
        override fun makeContext(): Context {
            val cx = BudgetedContext(this, System.currentTimeMillis() + timeoutMs, maxInstructions)
            // Interpreted mode (-1) is required on Android ART and enables instruction counting!
            cx.optimizationLevel = -1
            cx.languageVersion = Context.VERSION_ES6
            cx.instructionObserverThreshold = OBSERVER_STEP
            cx.setClassShutter(ClassShutter { false })
            cx.wrapFactory.isJavaPrimitiveWrap = false
            return cx
        }

        override fun observeInstructionCount(cx: Context, instructionCount: Int) {
            val bcx = cx as? BudgetedContext ?: return
            bcx.executedInstructions += instructionCount
            if (bcx.executedInstructions > bcx.maxInstructions) {
                throw SandboxAbortException("Execution aborted: exceeded instruction limit (${bcx.maxInstructions})")
            }
            if (System.currentTimeMillis() > bcx.deadlineMs) {
                throw SandboxAbortException("Execution timed out after ${timeoutMs}ms")
            }
        }
    }

    fun execute(
        code: String,
        fileAccessManager: FileAccessManager? = null,
        allFilesAccessEnabled: Boolean = false,
        filesAccessEnabled: Boolean = true,
        timeoutMs: Long = 3_000L,
        maxInstructions: Int = 200_000
    ): JsExecutionResult {
        if (code.length > MAX_CODE_CHARS) {
            return JsExecutionResult(
                success = false,
                stdout = "",
                returnValue = "",
                errorMessage = "Script exceeds maximum allowed length ($MAX_CODE_CHARS chars)"
            )
        }
        val safeTimeout = timeoutMs.coerceIn(200L, 10_000L)
        val safeMaxInstr = maxInstructions.coerceIn(10_000, 1_000_000)
        val startMs = System.currentTimeMillis()
        val stdout = StringBuilder()
        var privateDataAccessed = false

        fun appendLog(prefix: String, args: Array<out Any?>) {
            if (stdout.length >= MAX_STDOUT_CHARS) return
            val line = args.joinToString(" ") { formatJsArg(it) }
            if (prefix.isNotEmpty()) stdout.append(prefix)
            val remaining = MAX_STDOUT_CHARS - stdout.length
            if (line.length + 1 <= remaining) {
                stdout.append(line).append('\n')
            } else {
                stdout.append(line.take((remaining - 24).coerceAtLeast(0))).append("\n...[stdout truncated]\n")
            }
        }

        val factory = SandboxContextFactory(safeTimeout, safeMaxInstr)
        val cx = factory.enterContext() as BudgetedContext
        return try {
            val scope: ScriptableObject = cx.initSafeStandardObjects()

            // Remove any residual Java host bridges defensively
            listOf("Packages", "java", "javax", "org", "com", "edu", "net", "JavaAdapter", "JavaImporter", "importClass", "importPackage")
                .forEach { scope.delete(it) }

            // Harden built-in prototypes against heap OOM DoS (String.repeat, Array.join, etc.)
            cx.evaluateString(scope, SANDBOX_MEMORY_GUARD_JS, "sandbox-guard.js", 1, null)
            cx.executedInstructions = 0

            val printFn = object : org.mozilla.javascript.BaseFunction() {
                override fun call(cx: Context, scope: Scriptable, thisObj: Scriptable?, args: Array<out Any?>): Any {
                    appendLog("", args)
                    return Context.getUndefinedValue()
                }
            }
            ScriptableObject.putProperty(scope, "print", printFn)

            val consoleObj = cx.newObject(scope)
            ScriptableObject.putProperty(consoleObj, "log", printFn)
            ScriptableObject.putProperty(consoleObj, "info", printFn)
            ScriptableObject.putProperty(consoleObj, "warn", object : org.mozilla.javascript.BaseFunction() {
                override fun call(cx: Context, scope: Scriptable, thisObj: Scriptable?, args: Array<out Any?>): Any {
                    appendLog("[warn] ", args)
                    return Context.getUndefinedValue()
                }
            })
            ScriptableObject.putProperty(consoleObj, "error", object : org.mozilla.javascript.BaseFunction() {
                override fun call(cx: Context, scope: Scriptable, thisObj: Scriptable?, args: Array<out Any?>): Any {
                    appendLog("[error] ", args)
                    return Context.getUndefinedValue()
                }
            })
            ScriptableObject.putProperty(scope, "console", consoleObj)

            // Read-only workspace helpers (strictly enforced by Files toggle & FileAccessManager; taints privateDataAccessed)
            if (fileAccessManager != null) {
                ScriptableObject.putProperty(scope, "readWorkspaceFile", object : org.mozilla.javascript.BaseFunction() {
                    override fun call(cx: Context, scope: Scriptable, thisObj: Scriptable?, args: Array<out Any?>): Any {
                        if (!filesAccessEnabled) {
                            throw Context.reportRuntimeError("Access denied: Files access is turned off in Settings -> Permissions.")
                        }
                        val path = args.firstOrNull()?.let { Context.toString(it) }.orEmpty()
                        if (path.isBlank()) throw Context.reportRuntimeError("readWorkspaceFile(path) requires a non-empty path")
                        privateDataAccessed = true
                        return fileAccessManager.readTextFromSafOrLocal(path, allFilesAccessEnabled).getOrElse { err ->
                            throw Context.reportRuntimeError("readWorkspaceFile failed: ${err.message}")
                        }
                    }
                })
                ScriptableObject.putProperty(scope, "listWorkspaceFiles", object : org.mozilla.javascript.BaseFunction() {
                    override fun call(cx: Context, scope: Scriptable, thisObj: Scriptable?, args: Array<out Any?>): Any {
                        if (!filesAccessEnabled) {
                            throw Context.reportRuntimeError("Access denied: Files access is turned off in Settings -> Permissions.")
                        }
                        val path = args.firstOrNull()?.let { Context.toString(it) } ?: "."
                        privateDataAccessed = true
                        val entries = fileAccessManager.listEntries(path, allFilesAccessEnabled).getOrElse { err ->
                            throw Context.reportRuntimeError("listWorkspaceFiles failed: ${err.message}")
                        }
                        val jsArr = cx.newArray(scope, entries.size)
                        entries.forEachIndexed { idx, entry ->
                            jsArr.put(idx, jsArr, entry.path)
                        }
                        return jsArr
                    }
                })
            }

            val rawResult = cx.evaluateString(scope, code, "sandbox.js", 1, null)
            val formattedResult = formatReturnValue(rawResult)
            JsExecutionResult(
                success = true,
                stdout = stdout.toString().trimEnd(),
                returnValue = formattedResult,
                durationMs = (System.currentTimeMillis() - startMs).coerceAtLeast(1L),
                instructionsUsed = cx.executedInstructions,
                accessedPrivateData = privateDataAccessed
            )
        } catch (abort: SandboxAbortException) {
            JsExecutionResult(
                success = false,
                stdout = stdout.toString().trimEnd(),
                returnValue = "",
                errorMessage = abort.message ?: "Sandbox limit exceeded",
                durationMs = (System.currentTimeMillis() - startMs).coerceAtLeast(1L),
                instructionsUsed = cx.executedInstructions,
                accessedPrivateData = privateDataAccessed
            )
        } catch (_: OutOfMemoryError) {
            JsExecutionResult(
                success = false,
                stdout = stdout.toString().take(4_000).trimEnd(),
                returnValue = "",
                errorMessage = "Execution aborted: JavaScript sandbox exceeded memory limit (OutOfMemoryError)",
                durationMs = (System.currentTimeMillis() - startMs).coerceAtLeast(1L),
                instructionsUsed = cx.executedInstructions,
                accessedPrivateData = privateDataAccessed
            )
        } catch (t: Throwable) {
            JsExecutionResult(
                success = false,
                stdout = stdout.toString().trimEnd(),
                returnValue = "",
                errorMessage = t.message ?: t::class.java.simpleName,
                durationMs = (System.currentTimeMillis() - startMs).coerceAtLeast(1L),
                instructionsUsed = cx.executedInstructions,
                accessedPrivateData = privateDataAccessed
            )
        } finally {
            Context.exit()
        }
    }

    private fun formatJsArg(arg: Any?): String = when (arg) {
        null -> "null"
        is org.mozilla.javascript.Undefined -> "undefined"
        is Double -> if (arg % 1.0 == 0.0 && arg >= Long.MIN_VALUE && arg <= Long.MAX_VALUE) arg.toLong().toString() else arg.toString()
        is Function -> "[Function]"
        else -> runCatching { Context.toString(arg) }.getOrDefault(arg.toString())
    }

    private fun formatReturnValue(raw: Any?): String {
        if (raw == null || raw is org.mozilla.javascript.Undefined) return ""
        return formatJsArg(raw).take(8_000)
    }
}

fun createCodeExecutionTools(fileAccessManager: FileAccessManager): List<AgentTool> = listOf(
    object : AgentTool {
        override val definition = ToolDefinition(
            name = "code_exec",
            description = "Run sandboxed JavaScript (ES6) on-device with zero OS/network access for math, CSV/JSON parsing, data analysis, regex, or verifying algorithms. Helpers: console.log/print, readWorkspaceFile(path), listWorkspaceFiles(path).",
            category = ToolCategory.TERMINAL,
            riskLevel = ToolRiskLevel.EXECUTE_COMMAND,
            parametersSchemaJson = """{"type":"object","properties":{"code":{"type":"string","description":"JavaScript code to evaluate in the isolated sandbox"},"timeoutMs":{"type":"integer","description":"Optional timeout in ms (200..10000, default 3000)"}},"required":["code"]}"""
        )

        override suspend fun execute(argumentsJson: String, context: ToolExecutionContext): ToolResult {
            val args = parseArgs(argumentsJson)
            val code = args["code"].orEmpty()
            if (code.isBlank()) return ToolResult(false, "", "Missing required 'code' argument")
            val timeoutMs = args["timeoutMs"]?.toLongOrNull() ?: 3_000L

            val res = withContext(Dispatchers.Default) {
                SandboxedJsRuntime.execute(
                    code = code,
                    fileAccessManager = fileAccessManager,
                    allFilesAccessEnabled = context.policy.allFilesAccessEnabled,
                    filesAccessEnabled = context.policy.toggles.filesEnabled,
                    timeoutMs = timeoutMs
                )
            }
            val body = buildString {
                if (res.stdout.isNotBlank()) {
                    appendLine("[stdout]")
                    appendLine(res.stdout)
                }
                if (res.returnValue.isNotBlank()) {
                    appendLine("[result]")
                    appendLine(res.returnValue)
                }
                if (isEmpty() && res.success) {
                    appendLine("(executed cleanly in ${res.durationMs}ms with no output)")
                }
            }.trimEnd()

            return if (res.success) {
                ToolResult(
                    success = true,
                    output = body,
                    containsPrivateData = res.accessedPrivateData
                )
            } else {
                ToolResult(
                    success = false,
                    output = body,
                    errorMessage = res.errorMessage ?: "JavaScript sandbox error",
                    containsPrivateData = res.accessedPrivateData,
                    diagnosticHint = "Fix the JS syntax/logic error or stay within the sandbox (no Java/Node/fs imports; use built-in ES6 + readWorkspaceFile/listWorkspaceFiles)."
                )
            }
        }
    }
)
