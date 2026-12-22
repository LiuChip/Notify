package com.example.qqaihelper.agent

import com.example.qqaihelper.R
import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import org.json.JSONObject

internal fun ChatCapabilities.runtimeTools() = listOf(
    function("run_python", "在内置 CPython 的受限计算环境运行 Python 子集。支持赋值、for、if、列表推导、math、json.loads、sum、range；用 print 输出。不支持任意导入、系统调用、文件访问、网络、函数定义。",
        field("code"), field("input_file", "可选：工作区 UTF-8 文件名，内容通过变量 data 提供", false)) { args ->
        val code = args.getString("code")
        require(code.isNotBlank())
        val input = args.optional("input_file")
        if (input != null) policy.require("read_file", RunPhase.CHAT)
        if (input != null) require(space.file(input).isFile)
        if (!approve("run_python", "运行 Python 计算？", (input?.let { "输入文件：$it\n\n" } ?: "") + code, input)) return@function declined()
        val request = JSONObject().put("code", code)
        if (input != null) {
            policy.require("read_file", RunPhase.CHAT)
            request.put("data", space.text(input))
        }
        python("run_python", request).report("Python 计算")
    },
    function("install_dependency", "为审核后的第三方工具包执行 pip install，从 PyPI 安装纯 Python wheel 及传递依赖，需用户确认。不会开放 run_python 导入权限。",
        field("package", "PyPI 包名和可选版本，如 humanize、python-dateutil==2.9.0.post0、requests>=2.31,<3。多包用空格，不要命令、选项或链接。")) { args ->
        install(PipRequest.parse(args.getString("package")))
    },
    function("execute_shell", "应用内部终端，单条命令：date、echo 文本、python3 --version、ls、cat/wc/head/tail 文件名。工作区命令需文件权限。pip install 包名需 Python 权限并逐次确认。无管道、重定向、root 或任意命令。",
        field("command")) { args ->
        val command = args.getString("command").trim()
        PipRequest.fromCommand(command)?.let { return@function install(it, viaTerminal = true) }
        require(command.length in 1..256 && command.none { it.isISOControl() || it in "|;&<>`$\\" })
        val verb = command.substringBefore(' ')
        val argument = command.substringAfter(' ', "").trim()
        val readsFile = verb in setOf("ls", "cat", "wc", "head", "tail")
        if (readsFile) policy.require("list_files", RunPhase.CHAT)
        // Never pass model text to a shell parser. Each applet gets fixed argv positions.
        val argv = when (verb) {
            "ls" -> { require(argument.isEmpty()); listOf("ls", "-1") }
            "date" -> { require(argument.isEmpty()); listOf("date") }
            "echo" -> listOf("echo", argument)
            "python3" -> {
                require(argument == "--version")
                policy.require("run_python", RunPhase.CHAT)
                emptyList()
            }
            "cat", "wc", "head", "tail" -> {
                require(space.file(argument).isFile)
                listOf(verb, "./$argument")
            }
            else -> throw IllegalArgumentException()
        }
        val input = argument.takeIf { readsFile && verb != "ls" }
        if (!approve("execute_shell", "运行只读终端命令？", command, input)) return@function declined()
        val result = if (verb == "python3") {
            policy.require("run_python", RunPhase.CHAT)
            python("execute_shell", JSONObject().put("version", true))
        } else terminal.run(5000L) {
            policy.require("execute_shell", RunPhase.CHAT)
            if (readsFile) policy.require("list_files", RunPhase.CHAT)
            ProcessBuilder(listOf("/system/bin/toybox") + argv).directory(space.directory()).apply {
                environment().clear()
            }.start()
        }
        result.report("终端 $verb")
    },
)

private suspend fun ChatCapabilities.install(request: PipRequest, viaTerminal: Boolean = false): JSONObject {
    fun checkAccess() {
        policy.require("install_dependency", RunPhase.CHAT)
        if (viaTerminal) policy.require("execute_shell", RunPhase.CHAT)
    }
    checkAccess()
    val bundled = request.names.singleOrNull()?.replace('-', '_')
    if (bundled != null && bundled in setOf("pypdf", "openpyxl", "et_xmlfile", "defusedxml") &&
        request.specs.single().lowercase().replace('-', '_') == bundled) {
        if (!approve("install_dependency", "验证内置离线依赖？", bundled)) return declined()
        checkAccess()
        return python("install_dependency", JSONObject().put("dependency", bundled)).report("离线依赖 $bundled 验证")
    }
    val context = graph.appContextValue
    if (!approve("install_dependency", context.getString(R.string.pip_confirm),
            context.getString(R.string.pip_warning, request.command))) return declined()
    return graph.pipPackages.install(request, ::checkAccess)
}

private val terminal = BoundedProcess()

private suspend fun ChatCapabilities.python(tool: String, request: JSONObject): PythonResult {
    val context = graph.appContextValue
    // Keep request data in a transient JSON file, never as command-line text or executable source.
    val folder = Files.createTempDirectory(context.cacheDir.toPath(), "chat-python-").toFile()
    try {
        val script = File(folder, "chat_python.py")
        context.assets.open("tools/chat_python.py").use { input -> script.outputStream().use { input.copyTo(it) } }
        val data = File.createTempFile("request", ".json", folder)
        data.writeText(request.toString())
        val runtime = graph.packagedPythonRuntime.open(listOf(script), processStartGuard = { launch ->
            policy.require(tool, RunPhase.CHAT)
            if (request.has("data")) policy.require("read_file", RunPhase.CHAT)
            if (request.has("version")) policy.require("run_python", RunPhase.CHAT)
            launch()
        }) ?: return PythonResult.Unavailable
        currentCoroutineContext().ensureActive()
        return runtime.run(listOf("python3", script.absolutePath, data.absolutePath), 15_000L)
    } finally { folder.deleteRecursively() }
}

private fun PythonResult.report(label: String) = when (this) {
    PythonResult.Unavailable -> unavailable("此安装包没有内置 Python 环境。")
    PythonResult.OutputLimitExceeded -> receipt("output_limit", "$label 输出超限，已停止。")
    PythonResult.TimedOut -> receipt("timeout", "$label 超时，已停止。")
    is PythonResult.Completed -> when (exitCode) {
        0 -> receipt("ok", "$label 已完成。").put("stdout", stdout.take(8192)).put("truncated", stdout.length > 8192)
        2 -> receipt("unsupported", "$label 不支持该操作或超过计算限制。")
        else -> receipt("execution_failed", "$label 执行失败（退出码 $exitCode）。")
    }
}
