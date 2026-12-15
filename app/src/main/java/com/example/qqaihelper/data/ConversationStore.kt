package com.example.qqaihelper.data

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import org.json.JSONArray
import java.util.UUID

/** Durable, local-only chat history kept in an isolated database. */
class ConversationStore(context: Context) {
    private val helper = ConversationDatabase(context.applicationContext)

    fun close() = helper.close()

    fun sessions(): List<ConversationSession> = helper.readableDatabase.rawQuery(
        "SELECT id,title,updated_at FROM chat_session ORDER BY updated_at DESC", null
    ).use { cursor ->
        buildList {
            while (cursor.moveToNext()) add(
                ConversationSession(cursor.getString(0), cursor.getString(1), cursor.getLong(2))
            )
        }
    }

    fun createSession(now: Long = System.currentTimeMillis()): ConversationSession =
        insertSession(helper.writableDatabase, now)

    /** Deletes one conversation and its messages as one transaction. */
    fun deleteSession(sessionId: String): Boolean {
        val db = helper.writableDatabase
        db.beginTransaction()
        try {
            val exists = db.rawQuery("SELECT 1 FROM chat_session WHERE id=?", arrayOf(sessionId)).use { it.moveToFirst() }
            if (!exists) return false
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
        "SELECT id,session_id,role,content,events_json,complete,created_at,attachment_name,attachment_content,tool_history FROM chat_message WHERE session_id=? ORDER BY id",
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
                )
            )
        }
    }

    fun addMessage(
        sessionId: String,
        role: String,
        content: String,
        events: List<String> = emptyList(),
        complete: Boolean = true,
        attachmentName: String? = null,
        attachmentContent: String? = null,
        now: Long = System.currentTimeMillis(),
    ): Long {
        require(role == ROLE_USER || role == ROLE_ASSISTANT)
        val db = helper.writableDatabase
        val id = db.insertOrThrow("chat_message", null, ContentValues().apply {
            put("session_id", sessionId)
            put("role", role)
            put("content", content)
            put("events_json", encodeEvents(events))
            put("complete", if (complete) 1 else 0)
            put("created_at", now)
            attachmentName?.let { put("attachment_name", it) }
            attachmentContent?.let { put("attachment_content", it) }
        })
        val sessionUpdates = ContentValues().apply { put("updated_at", now) }
        if (role == ROLE_USER && content.isNotBlank()) {
            val title = content.lineSequence().first().trim().take(TITLE_LIMIT).ifBlank { DEFAULT_TITLE }
            sessionUpdates.put("title", title)
        }
        db.update("chat_session", sessionUpdates, "id=?", arrayOf(sessionId))
        return id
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
            db.update("chat_message", ContentValues().apply { put("content", content.trim()) }, "id=?", arrayOf(id.toString()))
            db.delete("chat_message", "session_id=? AND id>?", arrayOf(sessionId, id.toString()))
            val firstUser = db.rawQuery(
                "SELECT content FROM chat_message WHERE session_id=? AND role=? ORDER BY id LIMIT 1",
                arrayOf(sessionId, ROLE_USER)
            ).use { if (it.moveToFirst()) it.getString(0) else content }
            db.update(
                "chat_session",
                ContentValues().apply {
                    put("title", firstUser.lineSequence().first().trim().take(TITLE_LIMIT).ifBlank { DEFAULT_TITLE })
                    put("updated_at", now)
                },
                "id=?",
                arrayOf(sessionId),
            )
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
            "UPDATE chat_session SET title=COALESCE((SELECT substr(trim(content),1,$TITLE_LIMIT) FROM chat_message WHERE session_id=? AND role=? ORDER BY id LIMIT 1), ?), updated_at=? WHERE id=?",
            arrayOf<Any?>(sessionId, ROLE_USER, DEFAULT_TITLE, System.currentTimeMillis(), sessionId),
        )
        return sessionId
    }

    private fun encodeEvents(events: List<String>) = JSONArray().also { array -> events.forEach(array::put) }.toString()

    private fun decodeEvents(raw: String): List<String> = try {
        val array = JSONArray(raw)
        buildList { for (index in 0 until array.length()) array.optString(index).takeIf(String::isNotBlank)?.let(::add) }
    } catch (_: Exception) { emptyList() }

    companion object {
        const val ROLE_USER = "user"
        const val ROLE_ASSISTANT = "assistant"
        const val DEFAULT_TITLE = "新对话"
        private const val TITLE_LIMIT = 32
    }
}

data class ConversationSession(val id: String, val title: String, val updatedAt: Long)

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
)

private class ConversationDatabase(context: Context) : SQLiteOpenHelper(context, DATABASE_NAME, null, VERSION) {
    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("""
            CREATE TABLE chat_session(
                id TEXT PRIMARY KEY NOT NULL,
                title TEXT NOT NULL,
                created_at INTEGER NOT NULL,
                updated_at INTEGER NOT NULL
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
                tool_history TEXT NOT NULL DEFAULT '[]'
            )
        """.trimIndent())
        db.execSQL("CREATE INDEX chat_message_session_order ON chat_message(session_id,id)")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        if (oldVersion < 2) {
            db.execSQL("ALTER TABLE chat_message ADD COLUMN tool_history TEXT NOT NULL DEFAULT '[]'")
        }
    }

    companion object {
        private const val DATABASE_NAME = "agent_conversations.db"
        private const val VERSION = 2
    }
}
