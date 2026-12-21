package com.example.qqaihelper.agent

import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assume.assumeFalse
import org.junit.Before
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class TermuxPythonRunnerTest {
    @get:Rule val temp = TemporaryFolder()

    @Before fun requirePosixShell() {
        assumeFalse("This fixture creates executable POSIX shell scripts", isWindows())
    }

    @Test fun executesOnlyScriptsInConfiguredSnapshot() = runBlocking {
        val home = temp.newFolder("home")
        val executable = temp.newFile("python3").apply {
            writeText("#!/bin/sh\nprintf '%s:%s' \"\$3\" \"\$4\"\n")
        }
        assertTrue(executable.setExecutable(true))
        val read = temp.newFile("read.py")
        val propose = temp.newFile("propose.py")
        val other = temp.newFile("other.py")
        val scripts = mutableListOf(read, propose)
        val runner = TermuxPythonRunner(executable, home, home, scripts)
        scripts.clear()
        scripts.add(other)

        for (script in listOf(read, propose)) {
            assertEquals(PythonResult.Completed(0, "${script.absolutePath}:arg", ""),
                runner.run(listOf("python3", script.absolutePath, "arg"), 5_000))
        }
        assertEquals(PythonResult.Unavailable, runner.run(listOf("python3", other.absolutePath), 5_000))
    }

    @Test fun onlyExplicitlyConfiguredReadsCanExceedDefaultOutputBudget() = runBlocking {
        val home = temp.newFolder("read-budget")
        val executable = temp.newFile("python3").apply {
            writeText("#!/bin/sh\nprintf '%70000s' x\n")
        }
        assertTrue(executable.setExecutable(true))
        val read = temp.newFile("read.py")
        val other = temp.newFile("other.py")
        val runner = TermuxPythonRunner(executable, home, home, listOf(read, other), largeReadScripts = listOf(read))
        assertEquals(PythonResult.Completed(0, "x".padStart(70_000), ""),
            runner.run(listOf("python3", read.absolutePath), 5_000))
        assertEquals(PythonResult.OutputLimitExceeded,
            runner.run(listOf("python3", other.absolutePath), 5_000))
        Unit
    }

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

    private fun isWindows() = System.getProperty("os.name")?.startsWith("Windows", ignoreCase = true) == true
}
