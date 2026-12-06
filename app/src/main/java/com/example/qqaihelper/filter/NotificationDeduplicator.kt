package com.example.qqaihelper.filter

internal class NotificationDeduplicator {
    private data class Key(val packageName: String, val title: String, val body: String)

    private val acceptedAt = LinkedHashMap<Key, Long>()

    /** Call with monotonic elapsed time, not the wall clock. */
    @Synchronized
    fun accept(packageName: String, title: String, body: String, nowMs: Long): Boolean {
        val entries = acceptedAt.entries.iterator()
        while (entries.hasNext()) {
            if (nowMs - entries.next().value <= WINDOW_MS) break
            entries.remove()
        }

        val key = Key(packageName, title, body)
        if (key in acceptedAt) return false
        acceptedAt[key] = nowMs
        return true
    }

    private companion object {
        const val WINDOW_MS = 10_000L
    }
}
