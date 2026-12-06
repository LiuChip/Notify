package com.example.qqaihelper.agent

import java.io.File
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** Executes one app-selected script using an APK-installed interpreter and verified runtime data. */
class TermuxPythonRunner private constructor(private val runtime: Runtime?) : PythonRunner {
    constructor() : this(null)

    internal constructor(executable: File, home: File, standardLibrary: File, script: File) :
        this(Runtime(executable, home, standardLibrary, script))

    override suspend fun run(argv: List<String>, timeoutMs: Long): PythonResult {
        currentCoroutineContext().ensureActive()
        val configured = runtime ?: return PythonResult.Unavailable
        val arguments = argv.toList()
        if (arguments.getOrNull(0) != "python3" ||
            arguments.getOrNull(1) != configured.script.absolutePath ||
            arguments.any { '\u0000' in it }
        ) return PythonResult.Unavailable

        return process.run(timeoutMs) {
            ProcessBuilder(
                listOf(configured.executable.absolutePath, "-S", "-B", configured.script.absolutePath) +
                    arguments.drop(2)
            ).directory(configured.home).apply {
                environment().apply {
                    clear()
                    put("PYTHONHOME", configured.home.absolutePath)
                    // -S skips site initialization, including .pth execution.
                    val library = configured.standardLibrary.absoluteFile
                    val packageRoot = if (library.isFile) library.parentFile else library
                    put("PYTHONPATH", listOf(
                        library,
                        File(packageRoot, "site-packages")
                    ).joinToString(File.pathSeparator) { it.absolutePath })
                    put("PYTHONUTF8", "1")
                    put("LD_LIBRARY_PATH", configured.executable.parentFile!!.absolutePath)
                }
            }.start()
        }
    }

    private data class Runtime(val executable: File, val home: File, val standardLibrary: File, val script: File)

    private companion object {
        val process = BoundedProcess()
    }
}
