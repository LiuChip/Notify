package com.example.qqaihelper.filter

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Test

class BurstBatcherTest {
    @Test fun burstsAreLimitedToTenAndPreserveOrderPerKey() = runBlocking {
        val batches = Channel<Pair<String, List<Int>>>(Channel.UNLIMITED)
        val batcher = BurstBatcher<String, Int>(this) { key, entries -> batches.send(key to entries) }
        try {
            repeat(300) { batcher.enqueue("one", it) }
            repeat(11) { batcher.enqueue("two", it) }
            val received = withTimeout(5_000L) { List(32) { batches.receive() } }
            assertEquals(List(30) { 10 }, received.filter { it.first == "one" }.map { it.second.size })
            assertEquals((0 until 300).toList(), received.filter { it.first == "one" }.flatMap { it.second })
            assertEquals((0 until 11).toList(), received.filter { it.first == "two" }.flatMap { it.second })
        } finally {
            batcher.job.cancelAndJoin()
        }
    }

    @Test fun cancellationDiscardsPendingMessages() = runBlocking {
        val emitted = CompletableDeferred<Unit>()
        val batcher = BurstBatcher<String, Int>(this) { _, _ -> emitted.complete(Unit) }
        batcher.enqueue("one", 1)
        batcher.job.cancelAndJoin()
        assertEquals(false, emitted.isCompleted)
    }
}
