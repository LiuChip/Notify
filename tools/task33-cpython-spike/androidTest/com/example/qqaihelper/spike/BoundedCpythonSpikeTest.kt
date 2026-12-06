package com.example.qqaihelper.spike

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.example.qqaihelper.agent.BoundedProcess
import com.example.qqaihelper.agent.PythonResult
import com.example.qqaihelper.python.BootstrapInstaller
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.nio.file.Files
import java.io.ByteArrayOutputStream
import java.security.MessageDigest
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

@RunWith(AndroidJUnit4::class)
class BoundedCpythonSpikeTest {
    @Test fun runsPrivateScriptUsingVerifiedStandardLibrary() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val nativeDir = File(context.applicationInfo.nativeLibraryDir)
        val executable = File(nativeDir, "libtask33_python_spike.so")
        assertTrue(executable.canExecute())
        val root = Files.createTempDirectory(context.filesDir.toPath(), "verified-python-").toFile()
        try {
            val stdlibPath = "lib/python3/python314.zip"
            val standardLibrary = context.assets.open("task33-python314.zip").use { it.readBytes() }
            val archive = ByteArrayOutputStream().also { buffer ->
                ZipOutputStream(buffer).use { zip ->
                    zip.putNextEntry(ZipEntry(stdlibPath))
                    zip.write(standardLibrary)
                    zip.closeEntry()
                    zip.putNextEntry(ZipEntry("MANIFEST.sha256"))
                    zip.write("${sha256(standardLibrary)}  $stdlibPath\n".toByteArray())
                    zip.closeEntry()
                }
            }.toByteArray()
            val home = BootstrapInstaller(root.resolve("termux")).install(sha256(archive)) { archive.inputStream() }
            val installedLibrary = home.resolve(stdlibPath)
            val script = root.resolve("\u4e2d\u6587 script.py").apply {
                writeText("import json, sys\nassert json.__file__.startswith(sys.argv[2] + '/')\n" +
                    "print(json.dumps(sys.argv[1], ensure_ascii=False))\n")
            }
            val argument = "\u4e2d\u6587 two words"
            val builder = ProcessBuilder(executable.absolutePath, "-S", "-B", script.absolutePath,
                argument, installedLibrary.absolutePath).directory(root)
            builder.environment().apply {
                clear()
                put("PYTHONHOME", home.absolutePath)
                put("PYTHONPATH", installedLibrary.absolutePath)
                put("PYTHONUTF8", "1")
                put("LD_LIBRARY_PATH", nativeDir.absolutePath)
            }
            assertEquals(PythonResult.Completed(0, "\"$argument\"\n", ""),
                BoundedProcess().run(5_000) { builder.start() })
        } finally {
            check(root.deleteRecursively())
        }
    }

    private fun sha256(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(bytes)
        .joinToString("") { "%02x".format(it.toInt() and 255) }

    @Test fun stopsCpuBoundPythonOnTimeout() = runBlocking {
        withPython("while True: pass") { builder ->
            verifyStops(builder, 500, PythonResult.TimedOut)
        }
    }

    @Test fun stopsPythonWhenCombinedOutputExceedsLimit() = runBlocking {
        withPython("import sys; " +
            "sys.stdout.buffer.write(b'a' * 32768); sys.stdout.flush(); " +
            "sys.stderr.buffer.write(b'b' * 32769); sys.stderr.flush(); " +
            "exec('while True: pass')") { builder ->
            verifyStops(builder, 5_000, PythonResult.OutputLimitExceeded)
        }
    }

    private suspend fun verifyStops(builder: ProcessBuilder, timeoutMs: Long, expected: PythonResult) {
        var child: Process? = null
        try {
            val result = BoundedProcess().run(timeoutMs) { builder.start().also { child = it } }
            assertEquals(expected, result)
            assertFalse("The actual interpreter must be gone after run returns", checkNotNull(child).isAlive)
        } finally {
            child?.destroyForcibly()
        }
    }

    private suspend fun withPython(script: String, test: suspend (ProcessBuilder) -> Unit) {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val nativeDir = File(context.applicationInfo.nativeLibraryDir)
        val executable = File(nativeDir, "libtask33_python_spike.so")
        assertTrue("Missing APK-installed interpreter", executable.canExecute())
        val home = Files.createTempDirectory(context.cacheDir.toPath(), "bounded-python-").toFile()
        try {
            val lib = File(home, "lib")
            check(lib.mkdir())
            context.assets.open("task33-python314.zip").use { input ->
                File(lib, "python314.zip").outputStream().use { output -> input.copyTo(output) }
            }
            val builder = ProcessBuilder(executable.absolutePath, "-S", "-B", "-c", script)
            builder.environment().apply {
                clear()
                put("PYTHONHOME", home.absolutePath)
                put("LD_LIBRARY_PATH", nativeDir.absolutePath)
            }
            test(builder)
        } finally {
            check(home.deleteRecursively())
        }
    }
}
