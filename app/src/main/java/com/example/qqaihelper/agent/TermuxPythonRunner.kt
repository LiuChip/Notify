package com.example.qqaihelper.agent

import java.io.File
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** Executes app-selected scripts using an APK-installed interpreter and verified runtime data. */
class TermuxPythonRunner private constructor(
    private val runtime: Runtime?,
    private val processStartGuard: (((() -> Process) -> Process))? = null,
) : PythonRunner {
    constructor() : this(null, null)

    internal constructor(executable: File, home: File, standardLibrary: File, script: File) :
        this(executable, home, standardLibrary, listOf(script))

    internal constructor(executable: File, home: File, standardLibrary: File, scripts: Collection<File>) :
        this(executable, home, standardLibrary, scripts, emptyList())

    internal constructor(executable: File, home: File, standardLibrary: File, scripts: Collection<File>,
                         largeReadScripts: Collection<File>) : this(
        executable, home, standardLibrary, scripts, largeReadScripts, null,
    )

    internal constructor(executable: File, home: File, standardLibrary: File, scripts: Collection<File>,
                         largeReadScripts: Collection<File>, processStartGuard: ((() -> Process) -> Process)?) :
        this(executable, home, standardLibrary, scripts, largeReadScripts, processStartGuard, null)

    internal constructor(executable: File, home: File, standardLibrary: File, scripts: Collection<File>,
                         largeReadScripts: Collection<File>, processStartGuard: ((() -> Process) -> Process)?,
                         additionalSitePackages: File?, reviewedPackages: File? = null) : this(
        Runtime(executable, home, standardLibrary, scripts.map { it.absolutePath }.toSet(),
            largeReadScripts.map { it.absolutePath }.toSet(), additionalSitePackages, reviewedPackages), processStartGuard,
    )

    override suspend fun run(argv: List<String>, timeoutMs: Long): PythonResult {
        currentCoroutineContext().ensureActive()
        val configured = runtime ?: return PythonResult.Unavailable
        val arguments = argv.toList()
        val script = arguments.getOrNull(1) ?: return PythonResult.Unavailable
        if (arguments.getOrNull(0) != "python3" ||
            script !in configured.scriptPaths ||
            arguments.any { '\u0000' in it }
        ) return PythonResult.Unavailable

        val nativeDirectory = configured.executable.parentFile!!
        val entryPoint = if (EXTENSION_FILES.any { File(nativeDirectory, it).isFile }) {
            listOf("-c", EXTENSION_ENTRY_POINT, nativeDirectory.absolutePath, script)
        } else {
            listOf(script)
        }
        val startProcess = {
            ProcessBuilder(
                listOf(configured.executable.absolutePath, "-S", "-B") + entryPoint + arguments.drop(2)
            ).directory(configured.home).apply {
                environment().apply {
                    clear()
                    put("PYTHONHOME", configured.home.absolutePath)
                    // -S skips site initialization, including .pth execution.
                    val library = configured.standardLibrary.absoluteFile
                    val packageRoot = if (library.isFile) library.parentFile else library
                    put("PYTHONPATH", buildList {
                        add(library)
                        add(File(packageRoot, "site-packages"))
                        configured.additionalSitePackages?.let(::add)
                        configured.reviewedPackages?.takeIf { it.isDirectory }?.let(::add)
                    }.joinToString(File.pathSeparator) { it.absolutePath })
                    put("PYTHONUTF8", "1")
                    put("LD_LIBRARY_PATH", configured.executable.parentFile!!.absolutePath)
                }
            }.start()
        }
        val start = { processStartGuard?.invoke(startProcess) ?: startProcess() }
        return if (script in configured.largeReadPaths) process.run(timeoutMs, LARGE_READ_LIMIT, start)
        else process.run(timeoutMs, start)
    }

    private data class Runtime(val executable: File, val home: File, val standardLibrary: File,
                               val scriptPaths: Set<String>, val largeReadPaths: Set<String>,
                               val additionalSitePackages: File?, val reviewedPackages: File?)

    private companion object {
        const val LARGE_READ_LIMIT = 1024 * 1024
        val process = BoundedProcess()
        val EXTENSION_FILES = listOf("libpython_ext__ssl.so", "libpython_ext__sqlite3.so", "libpython_ext_zlib.so")
        val EXTENSION_ENTRY_POINT = """
            import sys
            from importlib.machinery import ExtensionFileLoader, ModuleSpec
            from os.path import isfile, join, dirname

            native_dir, script = sys.argv[1:3]
            extensions = {
                '_ssl': 'libpython_ext__ssl.so',
                '_socket': 'libpython_ext__socket.so',
                '_struct': 'libpython_ext__struct.so',
                'binascii': 'libpython_ext_binascii.so',
                'math': 'libpython_ext_math.so',
                'pyexpat': 'libpython_ext_pyexpat.so',
                '_bisect': 'libpython_ext__bisect.so',
                '_bz2': 'libpython_ext__bz2.so',
                '_hashlib': 'libpython_ext__hashlib.so',
                '_hmac': 'libpython_ext__hmac.so',
                '_json': 'libpython_ext__json.so',
                '_heapq': 'libpython_ext__heapq.so',
                '_lzma': 'libpython_ext__lzma.so',
                '_pickle': 'libpython_ext__pickle.so',
                '_queue': 'libpython_ext__queue.so',
                'fcntl': 'libpython_ext_fcntl.so',
                'mmap': 'libpython_ext_mmap.so',
                '_elementtree': 'libpython_ext__elementtree.so',
                '_statistics': 'libpython_ext__statistics.so',
                '_zoneinfo': 'libpython_ext__zoneinfo.so',
                'cmath': 'libpython_ext_cmath.so',
                '_asyncio': 'libpython_ext__asyncio.so',
                '_csv': 'libpython_ext__csv.so',
                '_decimal': 'libpython_ext__decimal.so',
                'array': 'libpython_ext_array.so',
                '_blake2': 'libpython_ext__blake2.so',
                '_md5': 'libpython_ext__md5.so',
                '_posixsubprocess': 'libpython_ext__posixsubprocess.so',
                '_random': 'libpython_ext__random.so',
                '_sha1': 'libpython_ext__sha1.so',
                '_sha2': 'libpython_ext__sha2.so',
                '_sha3': 'libpython_ext__sha3.so',
                'select': 'libpython_ext_select.so',
                'unicodedata': 'libpython_ext_unicodedata.so',
                '_sqlite3': 'libpython_ext__sqlite3.so',
                'zlib': 'libpython_ext_zlib.so',
            }

            class ApkExtensions:
                def find_spec(self, fullname, path=None, target=None):
                    name = extensions.get(fullname)
                    if name is None:
                        return None
                    filename = join(native_dir, name)
                    if not isfile(filename):
                        return None
                    loader = ExtensionFileLoader(fullname, filename)
                    spec = ModuleSpec(fullname, loader, origin=filename)
                    spec.has_location = True
                    return spec

            sys.meta_path.insert(0, ApkExtensions())
            sys.argv[:] = sys.argv[2:]
            if not sys.flags.safe_path:
                sys.path[0] = dirname(script)
            import runpy
            runpy.run_path(script, run_name='__main__')
        """.trimIndent()
    }
}
