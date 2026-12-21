package com.example.qqaihelper.data

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import com.example.qqaihelper.agent.ChatWorkspace
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.security.DigestOutputStream
import java.security.MessageDigest
import java.util.UUID
import java.util.zip.CRC32
import java.util.zip.CheckedInputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream
import org.json.JSONArray
import org.json.JSONObject

enum class BackupPart { ITEMS, DRAFTS, PROFILES, RULES, CHATS, ATTACHMENTS, TOOLS, WORKSPACES }
enum class RestoreMode { MERGE, REPLACE }

data class BackupChange(
    val part: BackupPart,
    val added: Int,
    val replaced: Int,
    val skipped: Int,
    val conflicts: Int,
    val removed: Int,
    val fileBytes: Long
)

data class BackupPreview(
    val formatVersion: Int,
    val databaseVersion: Int,
    val archiveBytes: Long,
    val encrypted: Boolean,
    val changes: List<BackupChange>,
    val digest: String,
    val mode: RestoreMode
)

internal val legacyParts = setOf(
    BackupPart.ITEMS, BackupPart.DRAFTS, BackupPart.PROFILES, BackupPart.RULES, BackupPart.TOOLS
)

/** Entry names are generated from validated logical keys, never used as filesystem paths. */
internal data class BackupFile(val part: BackupPart, val key: String, val size: Long, val hash: String) {
    val entry get() = "files/${part.name}/$key"

    fun destination(context: Context): File {
        require(size in 0..AttachmentStore.MAX_BYTES && Regex("[a-f0-9]{64}").matches(hash))
        val (root, name) = when (part) {
            BackupPart.ATTACHMENTS -> {
                require(UUID.fromString(key).toString() == key && size > 0)
                File(context.filesDir, "attachments") to key
            }
            BackupPart.TOOLS -> {
                require(key.toLong() > 0 && key.toLong().toString() == key && size > 0)
                File(context.noBackupFilesDir, "tools") to "$key.py"
            }
            BackupPart.WORKSPACES -> {
                val id = key.substringBefore('/')
                val file = key.substringAfter('/')
                require('/' in key && UUID.fromString(id).toString() == id && ChatWorkspace.valid(file))
                val parent = File(context.noBackupFilesDir, "chat-workspaces")
                require(!Files.isSymbolicLink(parent.toPath()))
                File(parent, id).also { require(!Files.isSymbolicLink(it.toPath())) } to file
            }
            else -> throw IOException("Invalid category for file")
        }
        val path = File(root, name)
        require(!Files.isSymbolicLink(root.toPath()) && !Files.isSymbolicLink(path.toPath()))
        return path
    }

    fun json() = JSONObject().put("part", part.name).put("key", key).put("size", size).put("hash", hash)
}

internal class BackupArchive(private val context: Context) {
    data class Contents(
        val version: Int, val databaseVersion: Int, val parts: Set<BackupPart>,
        val prefs: JSONObject, val files: Map<BackupFile, File>, val archiveBytes: Long,
        val encrypted: Boolean, val hash: String
    )

    fun candidates(parts: Set<BackupPart>, db: SQLiteDatabase, chat: SQLiteDatabase?): List<Pair<BackupFile, File>> {
        val result = mutableListOf<Pair<BackupFile, File>>()
        fun add(part: BackupPart, key: String, expected: String? = null) {
            val candidate = BackupFile(part, key, 1L, "0".repeat(64))
            val file = candidate.destination(context)
            require(Files.isRegularFile(file.toPath(), NOFOLLOW_LINKS))
            require(file.length() <= AttachmentStore.MAX_BYTES && result.size < MAX_FILES)
            val hash = file.sha256()
            if (expected != null) require(hash == expected)
            result.add(candidate.copy(size = file.length(), hash = hash) to file)
        }
        if (BackupPart.ATTACHMENTS in parts) {
            attachmentRefs(requireNotNull(chat)).forEach { (id, ref) ->
                add(BackupPart.ATTACHMENTS, id, ref.second)
                require(result.last().first.size == ref.first)
            }
        }
        if (BackupPart.TOOLS in parts) {
            db.rawQuery("SELECT id FROM tool WHERE builtin=0", null).use { rows ->
                while (rows.moveToNext()) add(BackupPart.TOOLS, rows.getString(0))
            }
        }
        if (BackupPart.WORKSPACES in parts) {
            requireNotNull(chat).rawQuery("SELECT id FROM chat_session", null).use { rows ->
                while (rows.moveToNext()) {
                    val session = rows.getString(0)
                    val folder = File(File(context.noBackupFilesDir, "chat-workspaces"), session)
                    if (folder.isDirectory) ChatWorkspace(context, session).files().forEach { file ->
                        add(BackupPart.WORKSPACES, "$session/${file.name}")
                    }
                }
            }
        }
        return result
    }

    fun write(
        output: OutputStream, database: File, prefs: String, parts: Set<BackupPart>,
        legacy: Boolean, password: CharArray?, files: List<Pair<BackupFile, File>>
    ) {
        val manifest = JSONObject().put("format", FORMAT)
            .put("formatVersion", if (legacy) 1 else 2)
            .put("databaseVersion", ScheduleDbHelper.DATABASE_VERSION)
        if (!legacy) {
            manifest.put("parts", JSONArray(parts.map { it.name }))
                .put("files", JSONArray(files.map { it.first.json() }))
                .put("databaseSha256", database.sha256())
                .put("prefsSha256", digest().digest(prefs.toByteArray()).hex())
        }
        val metadata = manifest.toString().toByteArray()
        require(metadata.size <= MAX_METADATA && database.length() <= MAX_DATABASE)
        require(files.sumOf { it.first.size } + database.length() <= MAX_CONTENT)
        BackupEnvelope.write(output, password) { stream ->
            val wrapper = object : java.io.FilterOutputStream(stream) {
                override fun close() = flush()
                override fun write(bytes: ByteArray, off: Int, len: Int) = out.write(bytes, off, len)
            }
            ZipOutputStream(wrapper).use { zip ->
                fun entry(name: String, block: () -> Unit) {
                    zip.putNextEntry(ZipEntry(name))
                    block()
                    zip.closeEntry()
                }
                entry(MANIFEST) { zip.write(metadata) }
                entry(PREFS) { zip.write(prefs.toByteArray()) }
                entry(DB) { database.inputStream().use { it.copyLimited(zip, MAX_DATABASE) } }
                files.forEach { (value, file) ->
                    entry(value.entry) {
                        val digest = digest()
                        Files.newInputStream(file.toPath(), NOFOLLOW_LINKS).use {
                            require(it.copyLimited(DigestOutputStream(zip, digest), value.size) == value.size)
                        }
                        require(digest.digest().hex() == value.hash)
                    }
                }
            }
        }
    }

    fun read(input: InputStream, dir: File, password: CharArray?, extract: Boolean): Contents {
        val archive = File(dir, "import.zip")
        val (bytes, encrypted) = archive.outputStream().use {
            BackupEnvelope.read(input, it, password, MAX_CONTENT + 8L * 1024 * 1024)
        }
        val hash = archive.sha256()
        ZipFile(archive).use { zip ->
            val all = zip.entries().asSequence().take(MAX_FILES + 4).toList()
            val names = all.map { it.name }.toSet()
            require(all.size == names.size && all.none { it.isDirectory })
            if (names == setOf("memo_list.txt") || names == setOf("memo_list.txt", PREFS)) {
                throw SqliteBackup.LegacyBackupException()
            }
            fun read(name: String, output: OutputStream, limit: Long, expected: String? = null) {
                val entry = requireNotNull(zip.getEntry(name))
                require(entry.size in 0..limit)
                val digest = digest()
                CheckedInputStream(zip.getInputStream(entry), CRC32()).use { stream ->
                    val size = stream.copyLimited(DigestOutputStream(output, digest), limit)
                    require(size == entry.size && stream.checksum.value == entry.crc)
                    if (expected != null) require(digest.digest().hex() == expected)
                }
            }
            fun json(name: String, limit: Long, expected: String? = null): JSONObject {
                val data = ByteArrayOutputStream()
                read(name, data, limit, expected)
                return JSONObject(data.toString("UTF-8"))
            }
            val manifest = json(MANIFEST, MAX_METADATA)
            val version = manifest.getInt("formatVersion")
            val dbVersion = manifest.getInt("databaseVersion")
            require(manifest.getString("format") == FORMAT && version in 1..2)
            require(SqliteBackup.supportsDatabaseVersion(dbVersion))
            val keys = setOf("format", "formatVersion", "databaseVersion")
            require(manifest.keys().asSequence().toSet() == if (version == 1) keys else
                keys + setOf("parts", "files", "databaseSha256", "prefsSha256"))
            val parts = if (version == 1) legacyParts else manifest.getJSONArray("parts").let { array ->
                val values = List(array.length()) { BackupPart.valueOf(array.getString(it)) }.toSet()
                require(values.isNotEmpty() && values.size == array.length())
                values
            }
            val files = if (version == 1) emptyList() else manifest.getJSONArray("files").let { array ->
                require(array.length() <= MAX_FILES)
                List(array.length()) { index ->
                    val value = array.getJSONObject(index)
                    BackupFile(BackupPart.valueOf(value.getString("part")), value.getString("key"),
                        value.getLong("size"), value.getString("hash")).also {
                        require(it.part in parts)
                        it.destination(context)
                    }
                }
            }
            require(names == setOf(DB, PREFS, MANIFEST) + files.map { it.entry } && names.size == files.size + 3)
            val prefs = json(PREFS, 64 * 1024L, if (version == 2) manifest.getString("prefsSha256") else null)
            require(BackupPart.ITEMS in parts || prefs.length() == 0)
            val database = File(dir, DB)
            database.outputStream().use {
                read(DB, it, MAX_DATABASE, if (version == 2) manifest.getString("databaseSha256") else null)
            }
            require(database.length() + files.sumOf { it.size } <= MAX_CONTENT)
            val paths = linkedMapOf<BackupFile, File>()
            val sink = object : OutputStream() {
                override fun write(b: Int) = Unit
                override fun write(b: ByteArray, off: Int, len: Int) = Unit
            }
            files.forEachIndexed { index, file ->
                val path = File(dir, "file-$index")
                require(zip.getEntry(file.entry).size == file.size)
                (if (extract) path.outputStream() else sink).use { read(file.entry, it, file.size, file.hash) }
                paths[file] = path
            }
            return Contents(version, dbVersion, parts, prefs, paths, bytes, encrypted, hash)
        }
    }

    companion object {
        const val DB = "schedule.db"
        private const val MANIFEST = "manifest.json"
        private const val PREFS = "prefs.json"
        private const val FORMAT = "messageaihelper-sqlite-backup"
        private const val MAX_FILES = 4096
        private const val MAX_METADATA = 4L * 1024 * 1024
        private const val MAX_DATABASE = 300_000_000L
        private const val MAX_CONTENT = 300_000_000L

        private fun digest() = MessageDigest.getInstance("SHA-256")
        private fun ByteArray.hex() = joinToString("") { "%02x".format(it) }
        fun File.sha256(): String {
            val digest = digest()
            Files.newInputStream(toPath(), NOFOLLOW_LINKS).use { stream ->
                val buffer = ByteArray(32 * 1024)
                while (true) {
                    val count = stream.read(buffer)
                    if (count < 0) break
                    digest.update(buffer, 0, count)
                }
            }
            return digest.digest().hex()
        }

        fun attachmentRefs(db: SQLiteDatabase): Map<String, Pair<Long, String>> {
            val refs = mutableMapOf<String, Pair<Long, String>>()
            db.rawQuery("SELECT attachments_json FROM chat_message UNION ALL SELECT attachments_json FROM chat_pending", null).use { rows ->
                while (rows.moveToNext()) {
                    val array = JSONArray(rows.getString(0))
                    require(array.length() <= AttachmentStore.MAX_COUNT)
                    var total = 0L
                    repeat(array.length()) { index ->
                        val ref = array.getJSONObject(index)
                        val id = ref.getString("id")
                        val value = ref.getLong("size") to ref.getString("sha256")
                        require(UUID.fromString(id).toString() == id && value.first in 1..AttachmentStore.MAX_BYTES)
                        require(Regex("[a-f0-9]{64}").matches(value.second))
                        total += value.first
                        val previous = refs.put(id, value)
                        require(previous == null || previous == value)
                    }
                    require(total <= AttachmentStore.MAX_BYTES)
                }
            }
            return refs
        }
    }
}
