package com.example.qqaihelper

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import android.database.DatabaseErrorHandler
import android.database.sqlite.SQLiteDatabase
import com.example.qqaihelper.data.ApplicationBackup
import com.example.qqaihelper.data.BackupPart
import com.example.qqaihelper.data.Clock
import com.example.qqaihelper.data.LegacyMemoMigrator
import com.example.qqaihelper.data.ScheduleDbHelper
import com.example.qqaihelper.data.StorageUsage
import com.example.qqaihelper.data.copyLimited
import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.StandardOpenOption.CREATE_NEW

/**
 * The bridge has no receivers, services, worker initializers or other database writers.
 * Android stops the previous package process during the update. Never open its databases
 * with SQLite: even a read may checkpoint WAL or recover an interrupted transaction.
 */
internal object LegacyExport {
    const val LEGACY_PACKAGE = "com.example.qqaihelper"
    private const val CHAT_DB = "agent_conversations.db"
    private const val TEMP_PREFIX = "notify-legacy-export-"
    class NoSource : IOException()

    @Synchronized
    fun write(context: Context, output: OutputStream, password: CharArray, includeChats: Boolean) {
        check(context.packageName == LEGACY_PACKAGE || context.packageName == "com.github.liuchip.notify.automation")
        require(password.size in 8..1024)
        // Only remove this exporter's private scratch folders after an interrupted export.
        context.cacheDir.listFiles().orEmpty().filter {
            it.name.matches(Regex("$TEMP_PREFIX[0-9]+")) && Files.isDirectory(it.toPath(), NOFOLLOW_LINKS)
        }.forEach(::clean)
        val directory = Files.createTempDirectory(context.cacheDir.toPath(), TEMP_PREFIX).toFile()
        try {
            val isolated = CopyContext(context, directory)
            val schedule = copyDatabase(context, isolated, ScheduleDbHelper.DATABASE_NAME)
            val chats = includeChats && copyDatabase(context, isolated, CHAT_DB)
            val memo = File(context.filesDir, "memo_list.txt").toPath()
            val hasMemo = !schedule && Files.isRegularFile(memo, NOFOLLOW_LINKS) && Files.size(memo) > 0
            if (!schedule && !hasMemo && !chats) throw NoSource()

            ScheduleDbHelper(isolated).use { helper ->
                if (hasMemo) {
                    val text = Files.newInputStream(memo, NOFOLLOW_LINKS).use(DataImporter::readLegacyMemos)
                    LegacyMemoMigrator(isolated, helper, object : Clock {
                        override fun now() = System.currentTimeMillis()
                    }).importText(text)
                }
                val parts = buildSet {
                    if (schedule || hasMemo) add(BackupPart.ITEMS)
                    if (schedule) addAll(listOf(BackupPart.DRAFTS, BackupPart.PROFILES, BackupPart.RULES))
                    if (chats) addAll(listOf(BackupPart.CHATS, BackupPart.ATTACHMENTS))
                }
                ApplicationBackup(isolated, helper).export(output, parts, password)
            }
        } finally {
            clean(directory)
        }
    }

    private fun clean(directory: File) {
        // The scratch directory is flat. Never recurse into another directory or follow links.
        directory.listFiles().orEmpty().forEach { Files.deleteIfExists(it.toPath()) }
        Files.deleteIfExists(directory.toPath())
    }

    private fun copyDatabase(source: Context, target: Context, name: String): Boolean {
        val original = source.getDatabasePath(name)
        val copy = target.getDatabasePath(name)
        if (Files.notExists(original.toPath(), NOFOLLOW_LINKS)) return false
        // SQLite recreates shared memory from the WAL. Never copy a stale -shm index.
        for (suffix in listOf("", "-wal", "-journal")) {
            val file = File(original.path + suffix).toPath()
            if (suffix.isNotEmpty() && Files.notExists(file, NOFOLLOW_LINKS)) continue
            require(Files.isRegularFile(file, NOFOLLOW_LINKS))
            val size = Files.size(file)
            require(size <= StorageUsage.HARD_LIMIT_BYTES && size < target.cacheDir.usableSpace)
            Files.newInputStream(file, NOFOLLOW_LINKS).use { input ->
                Files.newOutputStream(File(copy.path + suffix).toPath(), CREATE_NEW).use { out ->
                    check(input.copyLimited(out, size) == size)
                }
            }
        }
        // Reject corrupt or uninitialized files before SQLiteOpenHelper can recreate them.
        SQLiteDatabase.openDatabase(copy.path, null, SQLiteDatabase.OPEN_READWRITE).use { db ->
            require(db.version > 0)
            db.rawQuery("PRAGMA quick_check", null).use { result ->
                require(result.moveToFirst() && result.getString(0) == "ok")
            }
        }
        return true
    }

    /** Redirect both SQLite helpers, their journals and all temporary exports to the copy. */
    private class CopyContext(base: Context, private val directory: File) : ContextWrapper(base) {
        override fun getApplicationContext(): Context = this
        override fun getCacheDir(): File = directory
        override fun getNoBackupFilesDir(): File = directory
        override fun getDatabasePath(name: String): File {
            require(name == ScheduleDbHelper.DATABASE_NAME || name == CHAT_DB)
            return File(directory, name)
        }
        override fun openOrCreateDatabase(name: String, mode: Int, factory: SQLiteDatabase.CursorFactory?) =
            SQLiteDatabase.openOrCreateDatabase(getDatabasePath(name), factory)
        override fun openOrCreateDatabase(
            name: String, mode: Int, factory: SQLiteDatabase.CursorFactory?, errorHandler: DatabaseErrorHandler?
        ): SQLiteDatabase = SQLiteDatabase.openOrCreateDatabase(getDatabasePath(name).path, factory, errorHandler)
        override fun deleteDatabase(name: String) = SQLiteDatabase.deleteDatabase(getDatabasePath(name))
        override fun getSharedPreferences(name: String, mode: Int): SharedPreferences {
            require(name == "app_settings")
            val original = super.getSharedPreferences(name, mode)
            return object : SharedPreferences by original {
                override fun edit(): SharedPreferences.Editor = error("Read-only migration source")
            }
        }
    }
}
