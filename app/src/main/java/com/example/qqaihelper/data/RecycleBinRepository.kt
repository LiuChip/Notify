package com.example.qqaihelper.data

/** User-visible recycle bin policy. Deleted rows are retained for 30 days by default. */
class RecycleBinRepository(private val items: ItemRepository) {
    fun list(): List<Item> = items.listDeleted()
    fun restore(id: Long, now: Long): Boolean = items.restore(id, now)
    fun purge(id: Long): Boolean = items.purge(id)
    fun cleanup(now: Long, retentionDays: Long = RETENTION_DAYS): Int =
        items.purgeDeletedBefore(now - retentionDays * 86_400_000L)

    companion object {
        const val RETENTION_DAYS = 30L
    }
}
