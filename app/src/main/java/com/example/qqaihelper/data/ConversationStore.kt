package com.example.qqaihelper.data

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import org.json.JSONArray
import androidx.core.database.sqlite.transaction
import java.util.UUID

/** Durable, local-only chat history kept in an isolated database. */
class ConversationStore(context: Context) {
    private val helper = ConversationDatabase(context.applicationContext)

    fun close() = helper.close()

    fun sessions(): List<ConversationSession> = helper.readableDatabase.rawQuery(
        "SELECT id,title,updated_at,title_custom FROM chat_session ORDER BY updated_at DESC", null
    ).use { cursor ->
        buildList {
            while (cursor.moveToNext()) add(
                ConversationSession(cursor.getString(0), cursor.getString(1), cursor.getLong(2), cursor.getInt(3) != 0)
            )
        }
    }

    fun createSession(now: Long = System.currentTimeMillis()): ConversationSession =
        insertSession(helper.writableDatabase, now)

    /** A custom title survives later turns without moving the chat in the history. */
    fun renameSession(id: String, title: String): Boolean {
        val name = title.trim()
        if (name.isEmpty() || name.length > MANUAL_TITLE_LIMIT) return false
        return helper.writableDatabase.update(
            "chat_session",
            ContentValues().apply {
                put("title", name)
                put("title_custom", 1)
            },
            "id=?", arrayOf(id),
        ) == 1
    }

    /** Deletes one conversation and its messages as one transaction. */
    fun deleteSession(sessionId: String): Boolean {
        val db = helper.writableDatabase
        db.beginTransaction()
        try {
            val exists = db.rawQuery("SELECT 1 FROM chat_session WHERE id=?", arrayOf(sessionId)).use { it.moveToFirst() }
            if (!exists) return false
            db.delete("chat_pending", "session_id=?", arrayOf(sessionId))
            db.delete("chat_message", "session_id=?", arrayOf(sessionId))
            check(db.delete("chat_session", "id=?", arrayOf(sessionId)) == 1) { "Conversation changed during deletion" }
            db.setTransactionSuccessful()
            return true
        } finally {
            db.endTransaction()
        }
    }

    /** Clears every conversation and creates a fresh one atomically, so chat is always usable. */
    fun clearAllAndCreateSession(now: Long = System.currentTimeMillis()): ConversationSession {
        val db = helper.writableDatabase
        db.beginTransaction()
        try {
            db.delete("chat_pending", null, null)
            db.delete("chat_message", null, null)
            db.delete("chat_session", null, null)
            val session = insertSession(db, now)
            db.setTransactionSuccessful()
            return session
        } finally {
            db.endTransaction()
        }
    }

    private fun insertSession(db: SQLiteDatabase, now: Long): ConversationSession {
        val session = ConversationSession(UUID.randomUUID().toString(), DEFAULT_TITLE, now)
        db.insertOrThrow("chat_session", null, ContentValues().apply {
            put("id", session.id)
            put("title", session.title)
            put("created_at", now)
            put("updated_at", now)
        })
        return session
    }

    fun latestSession(): ConversationSession? = sessions().firstOrNull()

    fun messages(sessionId: String): List<ConversationMessage> = helper.readableDatabase.rawQuery(
        "SELECT id,session_id,role,content,events_json,complete,created_at,attachment_name,attachment_content,tool_history,attachments_json FROM chat_message WHERE session_id=? ORDER BY id",
        arrayOf(sessionId)
    ).use { cursor ->
        buildList {
            while (cursor.moveToNext()) add(
                ConversationMessage(
                    id = cursor.getLong(0),
                    sessionId = cursor.getString(1),
                    role = cursor.getString(2),
                    content = cursor.getString(3),
                    events = decodeEvents(cursor.getString(4)),
                    complete = cursor.getInt(5) != 0,
                    createdAt = cursor.getLong(6),
                    attachmentName = cursor.getString(7),
                    attachmentContent = cursor.getString(8),
                    toolHistory = cursor.getString(9),
                    attachments = decodeAttachments(cursor.getString(10)),
                )
            )
        }
    }

    /** Pending attachments, the user message and its reply placeholder commit together. */
    internal fun <T> recordTurn(block: () -> T): T =
        helper.writableDatabase.transaction { block() }

    fun addMessage(
        sessionId: String,
        role: String,
        content: String,
        events: List<String> = emptyList(),
        complete: Boolean = true,
        attachmentName: String? = null,
        attachmentContent: String? = null,
        now: Long = System.currentTimeMillis(),
        attachments: List<ConversationAttachmentRef> = emptyList(),
    ): Long {
        require(role == ROLE_USER || role == ROLE_ASSISTANT)
        val db = helper.writableDatabase
        return db.transaction {
            if (role == ROLE_USER && attachments.isNotEmpty()) {
                val remaining = pending(sessionId).filterNot { it in attachments }
                savePending(sessionId, remaining)
            }
            val id = db.insertOrThrow("chat_message", null, ContentValues().apply {
                put("session_id", sessionId)
                put("role", role)
                put("content", content)
                put("events_json", encodeEvents(events))
                put("complete", if (complete) 1 else 0)
                put("created_at", now)
                attachmentName?.let { put("attachment_name", it) }
                attachmentContent?.let { put("attachment_content", it) }
                put("attachments_json", encodeAttachments(attachments))
            })
            updateActivity(db, sessionId, now, content.takeIf { role == ROLE_USER && it.isNotBlank() })
            id
        }
    }

    private fun updateActivity(db: SQLiteDatabase, sessionId: String, now: Long, titleSource: String?) {
        val candidate = titleSource?.let { it.lineSequence().first().trim().take(TITLE_LIMIT).ifBlank { DEFAULT_TITLE } }
        db.execSQL(
            """UPDATE chat_session SET updated_at=?,
               title=CASE WHEN title_custom=0 THEN COALESCE(?, title) ELSE title END WHERE id=?""",
            arrayOf<Any?>(now, candidate, sessionId),
        )
    }

    /** Unsent private copies survive tab changes and process recreation, scoped to one chat. */
    fun pending(sessionId: String): List<ConversationAttachmentRef> = helper.readableDatabase.rawQuery(
        "SELECT attachments_json FROM chat_pending WHERE session_id=?", arrayOf(sessionId)
    ).use { if (it.moveToFirst()) decodeAttachments(it.getString(0)) else emptyList() }

    fun savePending(sessionId: String, refs: List<ConversationAttachmentRef>) {
        require(refs.size <= AttachmentStore.MAX_COUNT && refs.all { it.size in 1..AttachmentStore.MAX_BYTES } &&
            refs.sumOf { it.size } <= AttachmentStore.MAX_BYTES) { AttachmentStore.LIMIT_MESSAGE }
        val db = helper.writableDatabase
        if (refs.isEmpty()) db.delete("chat_pending", "session_id=?", arrayOf(sessionId))
        else db.execSQL(
            "INSERT OR REPLACE INTO chat_pending SELECT id,? FROM chat_session WHERE id=?",
            arrayOf(encodeAttachments(refs), sessionId)
        )
    }

    fun updateAssistant(id: Long, content: String, events: List<String>, complete: Boolean, toolHistory: String = "[]") {
        helper.writableDatabase.update(
            "chat_message",
            ContentValues().apply {
                put("content", content)
                put("events_json", encodeEvents(events))
                put("tool_history", toolHistory)
                put("complete", if (complete) 1 else 0)
            },
            "id=? AND role=?",
            arrayOf(id.toString(), ROLE_ASSISTANT),
        )
    }

    fun referencedAttachmentIds(): Set<String> = helper.readableDatabase.rawQuery(
        "SELECT attachments_json FROM chat_message UNION ALL SELECT attachments_json FROM chat_pending", null
    ).use { cursor ->
        buildSet { while (cursor.moveToNext()) decodeAttachments(cursor.getString(0)).forEach { add(it.id) } }
    }

    /** Edits a user turn and atomically removes all later assistant/tool context before regeneration. */
    fun editUserAndTrim(id: Long, content: String, now: Long = System.currentTimeMillis()): String? {
        require(content.isNotBlank())
        val db = helper.writableDatabase
        db.beginTransaction()
        try {
            val sessionId = db.rawQuery(
                "SELECT session_id FROM chat_message WHERE id=? AND role=?",
                arrayOf(id.toString(), ROLE_USER)
            ).use { if (it.moveToFirst()) it.getString(0) else null } ?: return null
            // Preserve the guard on the user row in the same transaction that removes the
            // receipts. It must survive a crash before regeneration and subsequent edits.
            val changes = ContentValues().apply { put("content", content.trim()) }
            db.rawQuery(
                "SELECT events_json,tool_history != '[]',complete FROM chat_message WHERE session_id=? AND id>=? ORDER BY id",
                arrayOf(sessionId, id.toString()),
            ).use { rows ->
                check(rows.moveToFirst())
                val originalEvents = decodeEvents(rows.getString(0))
                do {
                    if (needsAnswerOnlyEdit(decodeEvents(rows.getString(0)), rows.getInt(1) != 0, rows.getInt(2) != 0)) {
                        if (ANSWER_ONLY_EDIT !in originalEvents) {
                            changes.put("events_json", encodeEvents(originalEvents + ANSWER_ONLY_EDIT))
                        }
                        break
                    }
                } while (rows.moveToNext())
            }
            db.update("chat_message", changes, "id=?", arrayOf(id.toString()))
            db.delete("chat_message", "session_id=? AND id>?", arrayOf(sessionId, id.toString()))
            val firstUser = db.rawQuery(
                "SELECT content FROM chat_message WHERE session_id=? AND role=? ORDER BY id LIMIT 1",
                arrayOf(sessionId, ROLE_USER)
            ).use { if (it.moveToFirst()) it.getString(0) else content }
            updateActivity(db, sessionId, now, firstUser)
            db.setTransactionSuccessful()
            return sessionId
        } finally {
            db.endTransaction()
        }
    }

    /** Retracts a user turn and all dependent messages after it. */
    fun retractFrom(id: Long): String? {
        val db = helper.writableDatabase
        val sessionId = db.rawQuery(
            "SELECT session_id FROM chat_message WHERE id=? AND role=?",
            arrayOf(id.toString(), ROLE_USER)
        ).use { if (it.moveToFirst()) it.getString(0) else null } ?: return null
        db.delete("chat_message", "session_id=? AND id>=?", arrayOf(sessionId, id.toString()))
        db.execSQL(
            """UPDATE chat_session SET title=CASE WHEN title_custom=0 THEN
               COALESCE((SELECT substr(trim(content),1,$TITLE_LIMIT) FROM chat_message
                         WHERE session_id=? AND role=? ORDER BY id LIMIT 1), ?)
               ELSE title END, updated_at=? WHERE id=?""",
            arrayOf<Any?>(sessionId, ROLE_USER, DEFAULT_TITLE, System.currentTimeMillis(), sessionId),
        )
        return sessionId
    }

    private fun encodeEvents(events: List<String>) = JSONArray().also { array -> events.forEach(array::put) }.toString()

    private fun decodeEvents(raw: String): List<String> = try {
        val array = JSONArray(raw)
        buildList { for (index in 0 until array.length()) array.optString(index).takeIf(String::isNotBlank)?.let(::add) }
    } catch (_: Exception) { emptyList() }

    private fun encodeAttachments(attachments: List<ConversationAttachmentRef>) = JSONArray().also { array ->
        attachments.forEach { attachment ->
            array.put(org.json.JSONObject().put("id", attachment.id).put("name", attachment.name)
                .put("mime_type", attachment.mimeType).put("size", attachment.size).put("sha256", attachment.sha256).put("source", attachment.source))
        }
    }.toString()

    private fun decodeAttachments(raw: String): List<ConversationAttachmentRef> = try {
        val array = JSONArray(raw)
        buildList {
            for (index in 0 until array.length()) {
                val item = array.getJSONObject(index)
                val id = item.getString("id")
                val name = item.getString("name")
                val mime = item.getString("mime_type")
                val size = item.getLong("size")
                val sha256 = item.getString("sha256")
                if (id.isNotBlank() && name.isNotBlank() && mime.isNotBlank() && size >= 0 && sha256.length == 64) {
                    add(ConversationAttachmentRef(id, name, mime, size, sha256, item.optString("source", "picker")))
                }
            }
        }
    } catch (_: Exception) { emptyList() }

    companion object {
        const val ROLE_USER = "user"
        const val ROLE_ASSISTANT = "assistant"
        const val DEFAULT_TITLE = "新对话"
        const val MANUAL_TITLE_LIMIT = 80
        private const val TITLE_LIMIT = 32
        private const val ANSWER_ONLY_EDIT = "notify:answer_only_edit"

        internal fun needsAnswerOnlyEdit(message: ConversationMessage): Boolean =
            needsAnswerOnlyEdit(message.events, message.toolHistory != "[]", message.complete)

        private fun needsAnswerOnlyEdit(events: List<String>, hasReceipt: Boolean, complete: Boolean): Boolean =
            hasReceipt || !complete || ANSWER_ONLY_EDIT in events || events.any {
                // Older or interrupted turns can have a call checkpoint without a complete batch.
                it.startsWith("模型请求调用：") || it.startsWith("执行中断，")
            }
    }
}

data class ConversationSession(
    val id: String,
    val title: String,
    val updatedAt: Long,
    val customTitle: Boolean = false,
)

data class ConversationMessage(
    val id: Long,
    val sessionId: String,
    val role: String,
    val content: String,
    val events: List<String>,
    val complete: Boolean,
    val createdAt: Long,
    val attachmentName: String?,
    val attachmentContent: String?,
    val toolHistory: String = "[]",
    val attachments: List<ConversationAttachmentRef> = emptyList(),
)

data class ConversationAttachmentRef(
    val id: String,
    val name: String,
    val mimeType: String,
    val size: Long,
    val sha256: String,
    val source: String = "picker",
)

internal class ConversationDatabase(context: Context) : SQLiteOpenHelper(context, DATABASE_NAME, null, VERSION) {
    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("""
            CREATE TABLE chat_session(
                id TEXT PRIMARY KEY NOT NULL,
                title TEXT NOT NULL,
                created_at INTEGER NOT NULL,
                updated_at INTEGER NOT NULL,
                title_custom INTEGER NOT NULL DEFAULT 0
            )
        """.trimIndent())
        db.execSQL("""
            CREATE TABLE chat_message(
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                session_id TEXT NOT NULL REFERENCES chat_session(id) ON DELETE CASCADE,
                role TEXT NOT NULL CHECK(role IN ('user','assistant')),
                content TEXT NOT NULL,
                events_json TEXT NOT NULL,
                complete INTEGER NOT NULL CHECK(complete IN (0,1)),
                created_at INTEGER NOT NULL,
                attachment_name TEXT,
                attachment_content TEXT,
                tool_history TEXT NOT NULL DEFAULT '[]',
                attachments_json TEXT NOT NULL DEFAULT '[]'
            )
        """.trimIndent())
        db.execSQL(CREATE_PENDING)
        db.execSQL("CREATE INDEX chat_message_session_order ON chat_message(session_id,id)")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        if (oldVersion < 4) db.execSQL(CREATE_PENDING)
        if (oldVersion < 2) {
            db.execSQL("ALTER TABLE chat_message ADD COLUMN tool_history TEXT NOT NULL DEFAULT '[]'")
        }
        if (oldVersion < 3) {
            db.execSQL("ALTER TABLE chat_message ADD COLUMN attachments_json TEXT NOT NULL DEFAULT '[]'")
        }
        if (oldVersion < 5) db.execSQL(ADD_CUSTOM_TITLE)
    }

    companion object {
        private const val DATABASE_NAME = "agent_conversations.db"
        private const val VERSION = 5
        const val ADD_CUSTOM_TITLE = "ALTER TABLE chat_session ADD COLUMN title_custom INTEGER NOT NULL DEFAULT 0"
        private const val CREATE_PENDING =
            "CREATE TABLE chat_pending(session_id TEXT PRIMARY KEY NOT NULL, attachments_json TEXT NOT NULL)"
    }
}
