package com.example.qqaihelper.agent

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class PackagedPythonIntegrationTest {
    @Test fun apkRuntimeInstallsAndExecutesScript() = assertScript(
        "import json\nprint(json.dumps({'status': 'runtime started'}))\n",
        "{\"status\": \"runtime started\"}",
    )

    @Test fun apkRuntimeInitializesSsl() = assertScript(
        "import ssl\nssl.SSLContext(ssl.PROTOCOL_TLS_CLIENT)\nprint('ssl ready')\n",
        "ssl ready",
    )

    @Test fun apkRuntimeRoundTripsZlib() = assertScript(
        "import zlib\nvalue = b'bootstrap' * 100\nassert zlib.decompress(zlib.compress(value)) == value\nprint('zlib ready')\n",
        "zlib ready",
    )

    @Test fun apkRuntimeQueriesSqlite() = assertScript(
        "import sqlite3\nwith sqlite3.connect(':memory:') as db:\n    print(db.execute('select 42').fetchone()[0])\n",
        "42",
    )

    private fun assertScript(source: String, expected: String) = runBlocking {
        val registry = InstrumentationRegistry.getInstrumentation()
        assumeTrue(InstrumentationRegistry.getArguments().getString("packagedPython") == "true")
        val context = registry.targetContext
        val root = Files.createTempDirectory(context.noBackupFilesDir.toPath(), "packaged-python-test-").toFile()
        try {
            val script = File(root, "probe.py").apply {
                writeText(source)
            }
            val runtime = PackagedPythonRuntime(
                File(context.applicationInfo.nativeLibraryDir), File(root, "runtime"), context.assets::open
            ).open(listOf(script))
            assertNotNull("Expected Python runtime in the APK", runtime)
            val result = requireNotNull(runtime).run(listOf("python3", script.absolutePath), 15_000)
            check(result is PythonResult.Completed) { "Python process did not complete: $result" }
            assertEquals(result.stderr, 0, result.exitCode)
            assertEquals(expected, result.stdout.trim())
        } finally {
            root.deleteRecursively()
        }
    }
}
