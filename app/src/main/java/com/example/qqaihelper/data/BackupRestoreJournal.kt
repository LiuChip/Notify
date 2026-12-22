package com.example.qqaihelper.data

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import com.example.qqaihelper.data.BackupArchive.Companion.sha256
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.util.UUID
import org.json.JSONArray
import org.json.JSONObject

/**
 * The database can roll back an interrupted transaction, but file moves and preference writes
 * survive process death. Persist their compensation before the first move. The commit token
 * lives in the same SQLite transaction as the restored rows, never in the imported database.
 * All callers hold ApplicationBackup's process lock.
 */
internal class BackupRestoreJournal(
    private val app: Context,
    private val helper: ScheduleDbHelper,
    private val beforeRecover: () -> Unit = {}
) {
    private val record get() = File(app.noBackupFilesDir, "notify-restore.json")

    /** Keep staged files when recovery could not finish so a later launch can retry safely. */
    fun hasPendingRestore(): Boolean = record.isFile

    fun prepare(
        live: SQLiteDatabase,
        staging: File,
        files: Map<BackupFile, File>,
        preferences: Map<String, Any>
    ) {
        if (files.isEmpty() && preferences.isEmpty()) return
        check(live.inTransaction() && !record.exists())
        val policy = SqliteBackup(app, helper)
        val incoming = JSONObject(preferences)
        policy.parsePreferences(incoming) // Reject keys outside the portable settings allowlist.
        val previous = policy.parsePreferences(JSONObject(policy.exportPreferences()))
            .filterKeys { it in preferences }
        val token = UUID.randomUUID().toString()
        val pending = JSONObject().put("token", token).put("staging", staging.name)
            .put("files", JSONArray(files.map { (file, source) ->
                require(source.parentFile == staging && !file.destination(app).exists())
                file.json().put("source", source.name)
            }))
            .put("incoming", incoming).put("previous", JSONObject(previous))
        val target = record
        val temp = File(app.noBackupFilesDir, "notify-restore.tmp")
        try {
            temp.outputStream().use {
                it.write(pending.toString().toByteArray())
                it.fd.sync()
            }
            Files.move(temp.toPath(), target.toPath(), ATOMIC_MOVE)
        } finally {
            temp.delete()
        }
        live.execSQL("CREATE TABLE IF NOT EXISTS main.notify_restore_commit(token TEXT NOT NULL)")
        live.execSQL("DELETE FROM main.notify_restore_commit")
        live.execSQL("INSERT INTO main.notify_restore_commit(token) VALUES (?)", arrayOf(token))
    }

    fun recover() {
        beforeRecover()
        val path = record
        if (!path.exists()) return
        val pending = JSONObject(path.readText())
        val db = helper.writableDatabase
        val hasMarker = db.rawQuery(
            "SELECT 1 FROM sqlite_master WHERE type='table' AND name='notify_restore_commit'", null
        ).use { it.moveToFirst() }
        val committed = hasMarker && db.rawQuery(
            "SELECT 1 FROM main.notify_restore_commit WHERE token=?", arrayOf(pending.getString("token"))
        ).use { it.moveToFirst() }
        val name = pending.getString("staging")
        require(name.matches(Regex("notify-import-[A-Za-z0-9_-]+")))
        val staging = File(app.cacheDir, name)
        require(!Files.isSymbolicLink(staging.toPath()))
        if (!committed) {
            val files = pending.getJSONArray("files")
            for (index in files.length() - 1 downTo 0) {
                val entry = files.getJSONObject(index)
                val source = entry.getString("source")
                require(source.matches(Regex("file-[0-9]+")))
                if (File(staging, source).exists()) continue // Move was never attempted or failed.
                val ref = BackupFile(BackupPart.valueOf(entry.getString("part")), entry.getString("key"),
                    entry.getLong("size"), entry.getString("hash"))
                val target = ref.destination(app)
                // Never delete a file that was changed after the interruption.
                if (target.isFile && target.length() == ref.size && target.sha256() == ref.hash) {
                    Files.deleteIfExists(target.toPath())
                }
            }
            val policy = SqliteBackup(app, helper)
            val previous = policy.parsePreferences(pending.getJSONObject("previous"))
            val current = app.getSharedPreferences("app_settings", Context.MODE_PRIVATE).all
            val revert = policy.parsePreferences(pending.getJSONObject("incoming"))
                .filter { (key, value) -> current[key] == value }.keys.associateWith { previous[it] }
            if (revert.isNotEmpty()) policy.applyPreferences(revert)
        }
        // Delete the record first. Once the marker disappears, a remaining record would cause
        // recovery to undo changes belonging to a successfully committed restore.
        if (!path.delete()) throw IOException("Unable to finish restore recovery")
        if (hasMarker) db.execSQL("DROP TABLE main.notify_restore_commit")
        staging.deleteRecursively()
    }
}
