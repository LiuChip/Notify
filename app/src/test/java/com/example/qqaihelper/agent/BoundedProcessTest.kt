package com.example.qqaihelper.agent

import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assume.assumeFalse
import org.junit.Before
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.concurrent.LinkedBlockingQueue

class BoundedProcessTest {
    @Before fun requirePosixProcessTools() {
        assumeFalse("This process fixture requires POSIX shell commands", isWindows())
    }

    @Test fun preservesSeparateStreamsAndExitStatus() = runBlocking {
        val result = BoundedProcess().run(2_000) {
            ProcessBuilder("/bin/sh", "-c", "printf out; printf err >&2; exit 7").start()
        }
        assertEquals(PythonResult.Completed(7, "out", "err"), result)
    }

    @Test fun timeoutStopsProcess() = runBlocking {
        val child = ProcessBuilder("/bin/sleep", "30").start()
        try {
            assertEquals(PythonResult.TimedOut, BoundedProcess().run(250) { child })
            assertFalse(child.isAlive)
        } finally {
            child.destroyForcibly()
        }
    }

    @Test fun outputLimitStopsProcess() = runBlocking {
        val child = ProcessBuilder("/usr/bin/yes").start()
        try {
            assertEquals(PythonResult.OutputLimitExceeded, BoundedProcess().run(2_000) { child })
            assertFalse(child.isAlive)
        } finally {
            child.destroyForcibly()
        }
    }

    @Test fun cancellationStopsProcess() = runBlocking {
        val started = LinkedBlockingQueue<Process>()
        val child = ProcessBuilder(File("/bin/sleep").absolutePath, "30").start()
        try {
            val job = launch {
                BoundedProcess().run(20_000) { child.also { started.add(it) } }
            }
            withTimeout(5_000) {
                while (started.poll() == null) kotlinx.coroutines.delay(10)
                assertTrue(child.isAlive)
                job.cancelAndJoin()
            }
            assertFalse(child.isAlive)
        } finally {
            child.destroyForcibly()
        }
    }

    private fun isWindows() = System.getProperty("os.name")?.startsWith("Windows", ignoreCase = true) == true
}
