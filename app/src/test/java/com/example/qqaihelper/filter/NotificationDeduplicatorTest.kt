package com.example.qqaihelper.filter

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NotificationDeduplicatorTest {
    @Test fun interleavedAppsDoNotHideOrResetOneAnother() {
        val deduplicator = NotificationDeduplicator()
        assertTrue(deduplicator.accept("one", "title", "body", 0))
        assertTrue(deduplicator.accept("two", "title", "body", 1))
        assertTrue(deduplicator.accept("one", "title", "different body", 2))
        assertFalse(deduplicator.accept("one", "title", "body", 10_000))
        assertTrue(deduplicator.accept("one", "title", "body", 10_001))
    }

    @Test fun titleAndBodyBoundariesArePartOfTheKey() {
        val deduplicator = NotificationDeduplicator()
        assertTrue(deduplicator.accept("one", "a\nb", "c", 0))
        assertTrue(deduplicator.accept("one", "a", "b\nc", 0))
    }
}
