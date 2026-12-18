package com.example.qqaihelper.input

import java.io.IOException
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ThreadFactory
import java.util.concurrent.SynchronousQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** Bridges coroutine cancellation to an interruptible native operation with explicit token ownership. */
internal class CancellableNativeCall<T>(
    private val executor: ThreadPoolExecutor,
    private val createToken: () -> Long,
    private val cancelToken: (Long) -> Unit,
    private val releaseToken: (Long) -> Unit,
    private val nullResult: () -> Exception = { IOException("Native operation failed") },
) {
    suspend fun run(invokeNative: (Long) -> T?): T = suspendCancellableCoroutine { continuation ->
        val token = try {
            createToken().also { check(it != 0L) { "Native cancellation token unavailable" } }
        } catch (failure: Throwable) {
            continuation.resumeWithException(failure)
            return@suspendCancellableCoroutine
        }

        continuation.invokeOnCancellation { runCatching { cancelToken(token) } }
        try {
            executor.execute {
                try {
                    val result = invokeNative(token) ?: throw nullResult()
                    continuation.resume(result)
                } catch (failure: Throwable) {
                    continuation.resumeWithException(failure)
                } finally {
                    runCatching { releaseToken(token) }
                }
            }
        } catch (failure: RejectedExecutionException) {
            runCatching { cancelToken(token) }
            runCatching { releaseToken(token) }
            continuation.resumeWithException(IOException("Local inference is busy; try again later", failure))
        }
    }
}

/** One active inference and no waiting sample arrays; concurrent calls fail closed with a retryable busy error. */
internal fun newBoundedNativeExecutor(threadName: String): ThreadPoolExecutor = ThreadPoolExecutor(
    1,
    1,
    0L,
    TimeUnit.MILLISECONDS,
    SynchronousQueue(),
    ThreadFactory { runnable -> Thread(runnable, threadName).apply { isDaemon = true } },
    ThreadPoolExecutor.AbortPolicy(),
)
