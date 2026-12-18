package com.example.qqaihelper.agent

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.InterruptedIOException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/** Runs a fixed, app-owned child. Process-tree isolation belongs to the runtime launcher. */
internal class BoundedProcess {
    private val slot = Mutex()

    suspend fun run(timeoutMs: Long, start: () -> Process): PythonResult =
        run(timeoutMs, MAX_OUTPUT_BYTES, start)

    suspend fun run(timeoutMs: Long, outputLimit: Int, start: () -> Process): PythonResult = slot.withLock {
        require(timeoutMs > 0)
        withContext(Dispatchers.IO) {
            coroutineScope {
                currentCoroutineContext().ensureActive()
                val child = start()
                val stopping = AtomicBoolean()
                try {
                    child.outputStream.close()
                    val bytesRead = AtomicInteger()
                    val stdout = async { child.inputStream.readDuringRun(bytesRead, stopping, outputLimit) }
                    val stderr = async { child.errorStream.readDuringRun(bytesRead, stopping, outputLimit) }
                    withTimeoutOrNull(timeoutMs.coerceAtMost(MAX_TIMEOUT_MS)) {
                        while (child.isAlive && bytesRead.get() <= outputLimit) delay(10)
                        if (bytesRead.get() > outputLimit) {
                            PythonResult.OutputLimitExceeded
                        } else {
                            val out = stdout.await()
                            val err = stderr.await()
                            if (out == null || err == null) PythonResult.OutputLimitExceeded
                            else PythonResult.Completed(child.exitValue(), out, err)
                        }
                    } ?: PythonResult.TimedOut
                } finally {
                    stopping.set(true)
                    withContext(NonCancellable) {
                        if (child.isAlive) {
                            child.destroyForcibly()
                            check(child.waitFor(5, TimeUnit.SECONDS)) { "Child process did not terminate" }
                        }
                    }
                }
            }
        }
    }

    private fun InputStream.readDuringRun(bytesRead: AtomicInteger, stopping: AtomicBoolean, outputLimit: Int): String? =
        try {
            readBounded(bytesRead, outputLimit)
        } catch (error: InterruptedIOException) {
            // Android closes the pipe during forced termination, interrupting a blocked read.
            if (!stopping.get()) throw error
            null
        }

    private fun InputStream.readBounded(bytesRead: AtomicInteger, outputLimit: Int): String? = use { input ->
        val output = ByteArrayOutputStream()
        val buffer = ByteArray(4096)
        while (true) {
            val count = input.read(buffer)
            if (count < 0) break
            if (bytesRead.addAndGet(count) > outputLimit) return null
            output.write(buffer, 0, count)
        }
        output.toString(Charsets.UTF_8.name())
    }

    private companion object {
        const val MAX_OUTPUT_BYTES = 64 * 1024
        const val MAX_TIMEOUT_MS = 90_000L
    }
}
