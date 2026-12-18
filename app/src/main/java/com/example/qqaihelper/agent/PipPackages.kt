package com.example.qqaihelper.agent

import android.content.Context
import android.os.StatFs
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject

/** A small subset of requirement specifiers, never shell syntax or pip options. */
internal class PipRequest private constructor(val specs: List<String>, val names: List<String>) {
    val command = "pip install ${specs.joinToString(" ")}"

    companion object {
        private const val VERSION = "(?:==|!=|>=|<=|~=|>|<)[0-9][a-zA-Z0-9.]{0,39}"
        private val spec = Regex("([A-Za-z0-9](?:[A-Za-z0-9._-]{0,78}[A-Za-z0-9])?)(?:$VERSION(?:,$VERSION){0,3})?")
        private val archive = Regex(".*\\.(?:whl|zip|gz|bz2|xz|tar|tgz)")
        private val separators = Regex("[-_.]+")

        private val commands = listOf("pip install ", "pip3 install ", "python3 -m pip install ")

        fun fromCommand(input: String): PipRequest? = commands.firstOrNull { input.startsWith(it) }
            ?.let { parse(input.removePrefix(it)) }

        fun parse(input: String): PipRequest {
            require(input.length in 1..512 && input.none { it.isISOControl() })
            val specs = input.trim().split(Regex(" +"))
            require(specs.size in 1..8)
            val names = specs.map { value ->
                val name = requireNotNull(spec.matchEntire(value)).groupValues[1].lowercase()
                require(!archive.matches(name))
                name.replace(separators, "-")
            }
            require("pip" !in names && names.distinct().size == names.size)
            return PipRequest(specs, names)
        }
    }
}

/** A shared, private environment for approved converters only. Never loaded by the installer itself. */
internal class PipPackages(context: Context, private val runtime: PackagedPythonRuntime) {
    private val assets = context.assets
    private val root = File(context.noBackupFilesDir, "tool-pip-v1")
    private val active = File(root, "active")
    private val backup = File(root, "previous")
    private val work = File(root, "work")

    // A converter may import lazily. Hold the lock for its whole lifetime, not just ProcessBuilder.start.
    fun openReviewed(script: File, guard: (() -> Process) -> Process): PythonRunner? {
        val runner = runtime.open(listOf(script), reviewedPackages = File(active, "packages"),
            processStartGuard = guard) ?: return null
        return object : PythonRunner {
            override suspend fun run(argv: List<String>, timeoutMs: Long) = exclusive { runner.run(argv, timeoutMs) }
        }
    }

    suspend fun installed(): Map<String, String> = exclusive { versions(active) }

    suspend fun clear() = exclusive {
        if (active.exists()) move(active, work)
        remove(work)
    }

    suspend fun install(request: PipRequest, checkPermission: () -> Unit = {}): JSONObject = try {
        exclusive {
            checkPermission()
            Files.createDirectory(work.toPath())
            try {
                val script = File(work, "install_wheels.py")
                assets.open("tools/install_wheels.py").use { input -> script.outputStream().use { input.copyTo(it) } }
                val runner = runtime.open(listOf(script), processStartGuard = { launch -> checkPermission(); launch() })
                    ?: return@exclusive missing()
                // Count only free space, never ask Android to evict other caches for an install.
                if (StatFs(root.path).availableBytes < 192L * 1024 * 1024) return@exclusive failure("存储空间不足")
                val args = listOf("python3", script.path, File(active, "lock.json").path) + request.specs
                when (val result = runner.run(args, 90_000L)) {
                    PythonResult.Unavailable -> missing()
                    PythonResult.TimedOut -> failure("安装超时")
                    PythonResult.OutputLimitExceeded -> failure("输出超过限制")
                    is PythonResult.Completed -> when (result.exitCode) {
                        0 -> finish(request, checkPermission)
                        10 -> missing()
                        11 -> failure("包名或版本格式不正确")
                        12 -> failure("不能替换内置文档库")
                        13 -> failure(resolutionFailure(result.stderr))
                        15 -> failure("依赖不符合安全、完整性或容量限制")
                        else -> failure("无法安装该 wheel")
                    }
                }
            } finally {
                remove(work)
            }
        }
    } catch (_: IOException) {
        failure("请检查本地运行环境和存储空间")
    }

    private suspend fun finish(request: PipRequest, checkPermission: () -> Unit): JSONObject {
        val candidate = File(work, "candidate")
        val old = versions(active)
        val next = if (candidate.exists()) versions(candidate) else old
        val resolved = next.filter { (name, version) -> name in request.names || old[name] != version }
        val summary = resolved.map { (name, version) -> "$name==$version" }.joinToString()
        currentCoroutineContext().ensureActive()
        checkPermission()
        if (candidate.exists()) publish(candidate)
        return receipt("ok", "pip 依赖已就绪：${summary.ifBlank { request.specs.joinToString() }}。")
            .put("packages", JSONObject(resolved)).put("changed", old != next)
    }

    // Never echo pip diagnostics, paths or remote content into chat.
    private fun resolutionFailure(stderr: String) = when {
        "Rejected" in stderr -> "依赖不符合来源或容量限制"
        "Retrying" in stderr || "ConnectionError" in stderr || "SSLError" in stderr -> "无法连接 PyPI，请检查网络"
        "ResolutionImpossible" in stderr -> "版本冲突，请检查已安装的版本或一起指定需要更改的依赖"
        "No matching distribution" in stderr -> "找不到指定版本或不提供兼容的纯 Python wheel"
        else -> "无法从 PyPI 解析或下载依赖"
    }

    private fun missing() = unavailable("此安装包没有可用的内置 pip 运行时。")
    private fun failure(reason: String) = receipt("install_failed", "pip 安装失败：$reason。未切换依赖环境。")

    private fun versions(directory: File): Map<String, String> {
        if (!directory.exists()) return emptyMap()
        val file = File(directory, "lock.json")
        if (!File(directory, "packages").isDirectory || file.length() !in 1..32768) throw IOException()
        try {
            val lock = JSONObject(file.readText())
            return lock.keys().asSequence().associateWith { lock.getJSONObject(it).getString("version") }.toSortedMap()
        } catch (_: org.json.JSONException) { throw IOException("Invalid package lock") }
    }

    private suspend fun <T> exclusive(block: suspend () -> T): T = withContext(Dispatchers.IO) {
        mutex.withLock {
            Files.createDirectories(root.toPath())
            // Recover from a process death between the two atomic renames, or during a download.
            if (backup.exists() && !active.exists()) move(backup, active)
            remove(backup)
            remove(work)
            block()
        }
    }

    private fun publish(candidate: File) {
        if (active.exists()) move(active, backup)
        try {
            move(candidate, active)
        } finally {
            if (!active.exists() && backup.exists()) move(backup, active)
        }
        remove(backup)
    }

    private fun move(from: File, to: File) = Files.move(from.toPath(), to.toPath(), ATOMIC_MOVE)

    // Do not follow links left by a third-party tool during cleanup.
    private fun remove(file: File) {
        if (Files.isDirectory(file.toPath(), NOFOLLOW_LINKS)) file.listFiles()?.forEach(::remove)
        file.delete()
    }

    private companion object { val mutex = Mutex() }
}
