package com.example.qqaihelper.data

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class StorageUsageTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()

    @Test fun hardLimitIncludesModelsAttachmentsAndCachesButReportsToolStorageSeparately() {
        val files = context.filesDir
        val noBackup = context.noBackupFilesDir
        val roots = listOf(
            files.resolve("attachments"), files.resolve("plugins"),
            noBackup.resolve("models"), noBackup.resolve("tools"),
            noBackup.resolve("tool-pip-v1"), noBackup.resolve("budget-test"),
            context.cacheDir.resolve("budget-test"),
        )
        roots.forEach { it.mkdirs() }
        try {
            files.resolve("attachments/budget-test").writeBytes(ByteArray(100))
            files.resolve("plugins/budget-test").writeBytes(ByteArray(200))
            noBackup.resolve("models/budget-test").writeBytes(ByteArray(300))
            noBackup.resolve("tools/budget-test").writeBytes(ByteArray(400))
            noBackup.resolve("tool-pip-v1/budget-test").writeBytes(ByteArray(500))
            noBackup.resolve("budget-test/data").writeBytes(ByteArray(600))
            context.cacheDir.resolve("budget-test/cache").writeBytes(ByteArray(700))

            val usage = StorageUsage.measure(context)
            assertEquals(100L, usage.attachmentBytes)
            assertEquals(500L, usage.modelBytes)
            assertEquals(900L, usage.toolBytes)
            assertTrue(usage.dataBytes >= 600)
            assertTrue(usage.withinHardLimit)
            assertEquals(300_000_000L, usage.hardLimitBytes)
        } finally {
            roots.forEach { it.deleteRecursively() }
        }
    }

    @Test fun cacheCleanupNeverDeletesAttachmentsOrUserData() {
        val marker = context.filesDir.resolve("budget-preserve-test.txt").apply { writeText("user") }
        val cached = context.cacheDir.resolve("budget-cache-test.txt").apply {
            writeBytes(ByteArray(16 * 1024))
            setLastModified(System.currentTimeMillis() - 2 * 86_400_000L)
        }
        try {
            val usage = StorageUsage.measure(context)
            StorageUsage.enforceCacheLimit(context, usage.appBytes - cached.length() / 2)
            assertTrue(marker.exists())
            assertEquals("user", marker.readText())
            assertFalse(cached.exists())
        } finally {
            marker.delete()
            cached.delete()
        }
    }

    @Test fun expiredCacheCanBeClearedManuallyButRecentAndStagedFilesArePreserved() {
        val stale = context.cacheDir.resolve("stale-preview-test").apply {
            writeText("stale")
            setLastModified(System.currentTimeMillis() - 2 * 86_400_000L)
        }
        val recent = context.cacheDir.resolve("recent-preview-test").apply { writeText("active") }
        val staged = context.cacheDir.resolve("sqlite-import-preserve-test.db").apply {
            writeText("staged")
            setLastModified(System.currentTimeMillis() - 2 * 86_400_000L)
        }
        try {
            StorageUsage.clearExpiredCache(context)
            assertFalse(stale.exists())
            assertTrue(recent.exists())
            assertTrue(staged.exists())
        } finally {
            stale.delete()
            recent.delete()
            staged.delete()
        }
    }
}
