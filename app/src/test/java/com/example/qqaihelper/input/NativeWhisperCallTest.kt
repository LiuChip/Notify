package com.example.qqaihelper.input

import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class NativeWhisperCallTest {
    @Test
    fun cancellationSignalsNativeAndReleasesTokenAfterNativeReturns() = runBlocking {
        val executor = newBoundedNativeExecutor("native-whisper-test")
        val started = CountDownLatch(1)
        val cancelled = CountDownLatch(1)
        val released = CountDownLatch(1)
        val token = 73L
        val call = CancellableNativeCall<String>(
            executor = executor,
            createToken = { token },
            cancelToken = { assertEquals(token, it); cancelled.countDown() },
            releaseToken = { assertEquals(token, it); released.countDown() },
        )
        try {
            val job = async(Dispatchers.Default) { call.run {
                started.countDown()
                assertTrue("native work should observe cancellation", cancelled.await(2, TimeUnit.SECONDS))
                null
            } }
            assertTrue(started.await(2, TimeUnit.SECONDS))
            job.cancelAndJoin()
            assertTrue("cancel handler must signal native code", cancelled.await(2, TimeUnit.SECONDS))
            assertTrue("native token remains owned until worker exits", released.await(2, TimeUnit.SECONDS))
        } finally {
            executor.shutdownNow()
        }
    }

    @Test
    fun timeoutSignalsNativeAndNativeWorkerCanFinishCleanup() = runBlocking {
        val executor = newBoundedNativeExecutor("native-whisper-test")
        val cancelled = CountDownLatch(1)
        val released = CountDownLatch(1)
        val call = CancellableNativeCall<String>(
            executor = executor,
            createToken = { 9L },
            cancelToken = { cancelled.countDown() },
            releaseToken = { released.countDown() },
        )
        try {
            val result = withTimeoutOrNull(50) { call.run {
                assertTrue(cancelled.await(2, TimeUnit.SECONDS))
                null
            } }
            assertEquals(null, result)
            assertTrue(cancelled.await(2, TimeUnit.SECONDS))
            assertTrue(released.await(2, TimeUnit.SECONDS))
        } finally {
            executor.shutdownNow()
        }
    }

    @Test
    fun lateNativeResultCannotResumeCancelledCaller() = runBlocking {
        val executor = newBoundedNativeExecutor("native-whisper-test")
        val started = CountDownLatch(1)
        val finish = CountDownLatch(1)
        val released = CountDownLatch(1)
        val cancelled = CountDownLatch(1)
        val call = CancellableNativeCall<String>(
            executor = executor,
            createToken = { 10L },
            cancelToken = { cancelled.countDown() },
            releaseToken = { released.countDown() },
        )
        try {
            val job = async(Dispatchers.Default) { call.run {
                started.countDown()
                finish.await(2, TimeUnit.SECONDS)
                "late result"
            } }
            assertTrue(started.await(2, TimeUnit.SECONDS))
            job.cancelAndJoin()
            assertTrue(cancelled.await(2, TimeUnit.SECONDS))
            finish.countDown()
            assertTrue(released.await(2, TimeUnit.SECONDS))
            assertTrue(job.isCancelled)
        } finally {
            finish.countDown()
            executor.shutdownNow()
        }
    }

    @Test
    fun singleFlightExecutorRejectsConcurrentWorkWithoutQueueingSampleArrays() = runBlocking {
        val executor = newBoundedNativeExecutor("native-whisper-test")
        val firstStarted = CountDownLatch(1)
        val releaseFirst = CountDownLatch(1)
        val rejectedCancelled = CountDownLatch(1)
        val rejectedReleased = CountDownLatch(1)
        val first = CancellableNativeCall<String>(executor, { 21L }, {}, {}, nullResult = { IOException("failed") })
        val rejected = CancellableNativeCall<String>(
            executor, { 23L }, { rejectedCancelled.countDown() }, { rejectedReleased.countDown() },
        )
        val next = CancellableNativeCall<String>(executor, { 24L }, {}, {}, nullResult = { IOException("failed") })
        try {
            val firstJob = async(Dispatchers.Default) {
                first.run {
                    firstStarted.countDown()
                    assertTrue(releaseFirst.await(2, TimeUnit.SECONDS))
                    "first"
                }
            }
            assertTrue(firstStarted.await(2, TimeUnit.SECONDS))
            val failure = runCatching { rejected.run { "must not execute" } }.exceptionOrNull()
            assertTrue("concurrent request fails with a controlled IO error", failure is IOException)
            assertTrue(rejectedCancelled.await(2, TimeUnit.SECONDS))
            assertTrue(rejectedReleased.await(2, TimeUnit.SECONDS))
            assertEquals("inference must not retain a waiting request", 0, executor.queue.size)
            releaseFirst.countDown()
            assertEquals("first", firstJob.await())
            assertEquals("executor accepts new work after the active call completes", "next", next.run { "next" })
        } finally {
            releaseFirst.countDown()
            executor.shutdownNow()
        }
    }

    @Test
    fun nativeFailureIsDeliveredAndTokenReleased() = runBlocking {
        val executor = newBoundedNativeExecutor("native-whisper-test")
        val released = CountDownLatch(1)
        val call = CancellableNativeCall<String>(
            executor = executor,
            createToken = { 11L },
            cancelToken = {},
            releaseToken = { released.countDown() },
        )
        try {
            val failure = runCatching { call.run { throw IOException("native failed") } }.exceptionOrNull()
            assertTrue(failure is IOException)
            assertTrue(released.await(2, TimeUnit.SECONDS))
        } finally {
            executor.shutdownNow()
        }
    }
}
