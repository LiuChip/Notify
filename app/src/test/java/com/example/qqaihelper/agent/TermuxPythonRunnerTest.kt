package com.example.qqaihelper.agent

import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class TermuxPythonRunnerTest {
    @get:Rule val temp = TemporaryFolder()

    @Test fun exposesPackagedDependenciesWithSiteInitializationDisabled() = runBlocking {
        val home = temp.newFolder("runtime")
        val stdlib = File(home, "lib/python3").apply { check(mkdirs()) }
        val packages = File(stdlib, "site-packages").apply { check(mkdir()) }
        val executable = temp.newFile("python3").apply {
            writeText("#!/bin/sh\n[ \"\$1\" = '-S' ] || exit 5\nprintf '%s' \"\$PYTHONPATH\"\n")
        }
        assertTrue(executable.setExecutable(true))
        val script = temp.newFile("converter.py")
        val result = TermuxPythonRunner(executable, home, stdlib, script)
            .run(listOf("python3", script.absolutePath), 5_000)
        assertEquals(PythonResult.Completed(0, "${stdlib.absolutePath}${File.pathSeparator}${packages.absolutePath}", ""), result)
    }
}
