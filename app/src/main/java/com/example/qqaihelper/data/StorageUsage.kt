package com.example.qqaihelper.data

import android.content.Context
import java.io.File
import java.nio.file.Files

/** Disk accounting for the Notify app boundary. User tools are reported separately. */
data class StorageUsage(
    val packageBytes: Long,
    val modelBytes: Long,
    val dataBytes: Long,
    val attachmentBytes: Long,
    val cacheBytes: Long,
    val toolBytes: Long,
    val hardLimitBytes: Long = HARD_LIMIT_BYTES
) {
    val appBytes: Long get() = packageBytes + modelBytes + dataBytes + attachmentBytes + cacheBytes
    val totalBytes: Long get() = appBytes + toolBytes
    val withinHardLimit: Boolean get() = appBytes <= hardLimitBytes

    companion object {
        const val HARD_LIMIT_BYTES = 300_000_000L
        private val appWriteBudgetLock = Any()

        /** Serializes bounded imports that share the 300 MB application budget. */
        internal fun <T> withBudgetLock(block: () -> T): T = synchronized(appWriteBudgetLock) { block() }

        fun measure(context: Context): StorageUsage {
            val app = context.applicationContext
            val packageRoots = buildList {
                app.applicationInfo.sourceDir?.let(::File)?.let(::add)
                app.applicationInfo.splitSourceDirs?.forEach { add(File(it)) }
                app.applicationInfo.nativeLibraryDir?.let { add(File(it)) }
            }
            val external = app.getExternalFilesDirs(null).filterNotNull()
            val modelRoots = listOf(
                File(app.noBackupFilesDir, "models"), File(app.filesDir, "plugins"),
                File(app.filesDir, "whisper-models"), File(app.filesDir, "model_downloads")
            ) + external.map { File(it, "model_downloads") }
            val attachmentRoot = File(app.filesDir, "attachments")
            val toolRoots = listOf(File(app.noBackupFilesDir, "tools"), File(app.noBackupFilesDir, "tool-pip-v1"))
            val excludedFromData = modelRoots + listOf(attachmentRoot) + toolRoots
            val cacheRoots = listOf(app.cacheDir, app.codeCacheDir) + app.externalCacheDirs.filterNotNull()
            val dataRoots = listOf(app.dataDir) + external
            return StorageUsage(
                packageBytes = sumDistinct(packageRoots),
                modelBytes = sumDistinct(modelRoots),
                dataBytes = sumDistinct(dataRoots, excludedFromData + cacheRoots + packageRoots),
                attachmentBytes = sumDistinct(listOf(attachmentRoot)),
                cacheBytes = sumDistinct(cacheRoots),
                toolBytes = sumDistinct(toolRoots)
            )
        }

        /** Keep active recordings, camera inputs, conversions, and backup staging intact. */
        fun enforceCacheLimit(context: Context, limitBytes: Long = HARD_LIMIT_BYTES): StorageUsage = withBudgetLock {
            val app = context.applicationContext
            val usage = measure(app)
            if (usage.appBytes <= limitBytes) return@withBudgetLock usage
            val cutoff = System.currentTimeMillis() - 86_400_000L
            val candidates = expiredCacheFiles(app, cutoff).sortedBy { it.lastModified() }
            var remaining = usage.appBytes - limitBytes
            for (file in candidates) {
                if (remaining <= 0) break
                val size = file.length()
                if (file.delete()) remaining -= size
            }
            measure(app)
        }

        /** Manual cleanup can remove stale temporary cache even when the hard limit is not reached. */
        fun clearExpiredCache(context: Context, maxAgeMillis: Long = 86_400_000L): StorageUsage = withBudgetLock {
            require(maxAgeMillis >= 0)
            val app = context.applicationContext
            val cutoff = System.currentTimeMillis() - maxAgeMillis
            expiredCacheFiles(app, cutoff).forEach { it.delete() }
            measure(app)
        }

        private fun expiredCacheFiles(context: Context, cutoff: Long): List<File> =
            (listOf(context.cacheDir) + context.externalCacheDirs.filterNotNull()).flatMap { root ->
                files(root).filter { file ->
                    file.lastModified() < cutoff &&
                        !file.name.startsWith("sqlite-") && !file.name.endsWith(".part")
                }.toList()
            }

        private fun files(root: File) = root.walkTopDown()
            .onEnter { !Files.isSymbolicLink(it.toPath()) }
            .filter { !Files.isSymbolicLink(it.toPath()) && it.isFile }

        private fun sumDistinct(roots: List<File>, excluded: List<File> = emptyList()): Long {
            val seen = HashSet<String>()
            val excludedPaths = excluded.map { it.canonicalFile.toPath() }
            return roots.filter { it.exists() }.sumOf { root ->
                files(root).filter { file ->
                    val path = file.canonicalFile.toPath()
                    excludedPaths.none { path.startsWith(it) } && seen.add(path.toString())
                }.sumOf { it.length() }
            }
        }
    }
}

