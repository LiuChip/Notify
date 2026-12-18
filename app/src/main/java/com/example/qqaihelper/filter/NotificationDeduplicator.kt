package com.example.qqaihelper.filter

internal class NotificationDeduplicator {
    internal enum class Admission {
        ACCEPTED,
        DUPLICATE,
        BUSY
    }

    private data class Key(val packageName: String, val title: String, val body: String)

    private val acceptedAt = LinkedHashMap<Key, Long>()

    /** Call with monotonic elapsed time, not the wall clock. */
    @Synchronized
    fun accept(packageName: String, title: String, body: String, nowMs: Long): Boolean =
        admit(packageName, title, body, nowMs) { true } == Admission.ACCEPTED

    /**
     * Atomically checks the dedup window and performs a non-suspending admission.
     *
     * The callback must only attempt the actual bounded enqueue (for example,
     * Channel.trySend). The key is reserved only after that callback succeeds,
     * so a full queue never poisons a later retry.
     */
    @Synchronized
    fun admit(
        packageName: String,
        title: String,
        body: String,
        nowMs: Long,
        tryEnqueue: () -> Boolean
    ): Admission {
        val entries = acceptedAt.entries.iterator()
        while (entries.hasNext()) {
            if (nowMs - entries.next().value <= WINDOW_MS) break
            entries.remove()
        }

        val key = Key(packageName, title, body)
        if (key in acceptedAt) return Admission.DUPLICATE
        if (!tryEnqueue()) return Admission.BUSY
        acceptedAt[key] = nowMs
        return Admission.ACCEPTED
    }

    private companion object {
        const val WINDOW_MS = 10_000L
    }
}
