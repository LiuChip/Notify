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
    @Test fun apkRuntimeInstallsAndExecutesScript() = runBlocking {
        val registry = InstrumentationRegistry.getInstrumentation()
        assumeTrue(InstrumentationRegistry.getArguments().getString("packagedPython") == "true")
        val context = registry.targetContext
        val root = Files.createTempDirectory(context.noBackupFilesDir.toPath(), "packaged-python-test-").toFile()
        try {
            val script = File(root, "probe.py").apply {
                writeText("import json\nprint(json.dumps({'status': 'runtime started'}))\n")
            }
            val runtime = PackagedPythonRuntime(
                File(context.applicationInfo.nativeLibraryDir), File(root, "runtime"), context.assets::open
            ).open(listOf(script))
            assertNotNull("Expected Python runtime in the APK", runtime)
            val result = requireNotNull(runtime).run(listOf("python3", script.absolutePath), 15_000)
            check(result is PythonResult.Completed) { "Python process did not complete: $result" }
            assertEquals(result.stderr, 0, result.exitCode)
            assertEquals("{\"status\": \"runtime started\"}", result.stdout.trim())
        } finally {
            root.deleteRecursively()
        }
    }
}
