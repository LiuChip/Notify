package com.example.qqaihelper.filter

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Assert.fail
import org.junit.Test

class NotificationDeduplicatorAdmissionTest {
    @Test
    fun busyAdmissionDoesNotReserveKeyAndRetryCanBeAccepted() {
        val deduplicator = NotificationDeduplicator()
        var available = false

        assertEquals(
            NotificationDeduplicator.Admission.BUSY,
            deduplicator.admit("webhook", "title", "body", 0) { available }
        )

        available = true
        assertEquals(
            NotificationDeduplicator.Admission.ACCEPTED,
            deduplicator.admit("webhook", "title", "body", 1) { available }
        )
        assertEquals(
            NotificationDeduplicator.Admission.DUPLICATE,
            deduplicator.admit("webhook", "title", "body", 2) { throw AssertionError("duplicate must not enqueue") }
        )
    }

    @Test
    fun failedEnqueueCallbackDoesNotStampTheDedupWindow() {
        val deduplicator = NotificationDeduplicator()
        var calls = 0
        val first = deduplicator.admit("webhook", "title", "body", 0) { calls++; false }
        val second = deduplicator.admit("webhook", "title", "body", 1) { calls++; true }

        assertEquals(NotificationDeduplicator.Admission.BUSY, first)
        assertEquals(NotificationDeduplicator.Admission.ACCEPTED, second)
        assertEquals(2, calls)
        assertFalse(deduplicator.accept("webhook", "title", "body", 2))
    }

    @Test
    fun concurrentSameKeyOnlyQueuesOnce() {
        val deduplicator = NotificationDeduplicator()
        val ready = CountDownLatch(8)
        val start = CountDownLatch(1)
        val enqueueCalls = AtomicInteger()
        val acceptedCalls = AtomicInteger()
        val accepted = (0 until 8).map {
            Thread {
                ready.countDown()
                start.await()
                if (deduplicator.admit("webhook", "title", "body", 0) { enqueueCalls.incrementAndGet(); true } ==
                    NotificationDeduplicator.Admission.ACCEPTED
                ) acceptedCalls.incrementAndGet()
            }.apply { start() }
        }
        ready.await()
        start.countDown()
        accepted.forEach { it.join() }

        assertEquals(1, enqueueCalls.get())
        assertEquals(1, acceptedCalls.get())
        assertEquals(
            NotificationDeduplicator.Admission.DUPLICATE,
            deduplicator.admit("webhook", "title", "body", 1) { throw AssertionError("duplicate must not enqueue") }
        )
    }

    @Test
    fun legacyAcceptStillReservesOnlyOnce() {
        val deduplicator = NotificationDeduplicator()
        assertTrue(deduplicator.accept("app", "title", "body", 0))
        assertFalse(deduplicator.accept("app", "title", "body", 1))
    }
}
