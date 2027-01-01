package com.example.qqaihelper.data

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.test.core.app.ApplicationProvider
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ConversationStoreTest {
    private lateinit var store: ConversationStore
    private val context: Context = ApplicationProvider.getApplicationContext()

    @Before fun setUp() {
        context.deleteDatabase("agent_conversations.db")
        store = ConversationStore(context)
    }

    @After fun tearDown() {
        store.close()
        context.deleteDatabase("agent_conversations.db")
    }

    private fun SQLiteDatabase.createLegacySession() {
        execSQL("""CREATE TABLE chat_session(id TEXT PRIMARY KEY NOT NULL, title TEXT NOT NULL,
            created_at INTEGER NOT NULL, updated_at INTEGER NOT NULL)""")
        execSQL("INSERT INTO chat_session VALUES('old', '原有标题', 100, 123)")
    }

    @Test fun upgradingVersionOnePreservesExistingConversationAndEnablesToolHistory() {
        context.openOrCreateDatabase("agent_conversations.db", Context.MODE_PRIVATE, null).use { db ->
            db.createLegacySession()
            db.execSQL("CREATE TABLE chat_message(id INTEGER PRIMARY KEY,session_id TEXT,role TEXT,content TEXT,events_json TEXT,complete INTEGER,created_at INTEGER,attachment_name TEXT,attachment_content TEXT)")
            db.execSQL("INSERT INTO chat_message VALUES (1,'old','assistant','原有内容','[]',1,123,null,null)")
            db.version = 1
        }
        val original = store.messages("old").single()
        assertEquals("原有内容", original.content)
        assertEquals("[]", original.toolHistory)
        store.updateAssistant(1, "更新", emptyList(), true, "[{}]")
        assertEquals("[{}]", store.messages("old").single().toolHistory)
    }

    @Test fun upgradingVersionTwoKeepsLegacyTextAndToolHistoryAndStartsWithEmptyDraft() {
        context.openOrCreateDatabase("agent_conversations.db", Context.MODE_PRIVATE, null).use { db ->
            db.createLegacySession()
            db.execSQL("CREATE TABLE chat_message(id INTEGER PRIMARY KEY,session_id TEXT,role TEXT,content TEXT,events_json TEXT,complete INTEGER,created_at INTEGER,attachment_name TEXT,attachment_content TEXT,tool_history TEXT)")
            db.execSQL("INSERT INTO chat_message VALUES (1,'old','user','prompt','[]',1,1,'a.txt','old data','[{}]')")
            db.version = 2
        }
        val msg = store.messages("old").single()
        assertEquals("old data", msg.attachmentContent)
        assertEquals("[{}]", msg.toolHistory)
        assertTrue(msg.attachments.isEmpty())
        assertTrue(store.pending("old").isEmpty())
    }

    @Test fun upgradingVersionFourKeepsAutomaticTitlesUntilTheUserRenamesTheChat() {
        context.openOrCreateDatabase("agent_conversations.db", Context.MODE_PRIVATE, null).use { db ->
            db.createLegacySession()
            db.execSQL("""CREATE TABLE chat_message(
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                session_id TEXT NOT NULL REFERENCES chat_session(id) ON DELETE CASCADE,
                role TEXT NOT NULL CHECK(role IN ('user','assistant')),
                content TEXT NOT NULL, events_json TEXT NOT NULL, complete INTEGER NOT NULL CHECK(complete IN (0,1)),
                created_at INTEGER NOT NULL, attachment_name TEXT, attachment_content TEXT,
                tool_history TEXT NOT NULL DEFAULT '[]', attachments_json TEXT NOT NULL DEFAULT '[]')""")
            db.execSQL("CREATE INDEX chat_message_session_order ON chat_message(session_id,id)")
            db.execSQL("CREATE TABLE chat_pending(session_id TEXT PRIMARY KEY NOT NULL, attachments_json TEXT NOT NULL)")
            db.execSQL("""INSERT INTO chat_message(session_id,role,content,events_json,complete,created_at)
                VALUES('old','user','原有内容','[]',1,123)""")
            db.version = 4
        }
        assertEquals(ConversationSession("old", "原有标题", 123), store.sessions().single())
        assertEquals("原有内容", store.messages("old").single().content)
        store.addMessage("old", "user", "自动标题")
        assertEquals("自动标题", store.sessions().single().title)
        assertTrue(store.renameSession("old", "自选标题"))
        store.addMessage("old", "user", "继续对话")
        assertEquals("自选标题", store.sessions().single().title)
    }

    @Test fun customTitleSurvivesReopeningSendingEditingAndRetractingEvenTheFirstMessage() {
        val chat = store.createSession(now = 1)
        val other = store.createSession(now = 2)
        val title = "课程设计 · 周报"
        assertTrue(store.renameSession(chat.id, "  $title  "))
        store.close()
        store = ConversationStore(context)
        val renamed = chat.copy(title = title, customTitle = true)
        assertEquals(listOf(other, renamed), store.sessions())
        val first = store.addMessage(chat.id, "user", "第一条消息", now = 3)
        store.addMessage(chat.id, "assistant", "收到", now = 4)
        assertEquals(renamed.copy(updatedAt = 4), store.latestSession())
        assertEquals(chat.id, store.editUserAndTrim(first, "修改后的消息", now = 5))
        assertEquals(renamed.copy(updatedAt = 5), store.latestSession())
        assertEquals(chat.id, store.retractFrom(first))
        assertTrue(store.messages(chat.id).isEmpty())
        assertEquals(title, store.latestSession()?.title)
        assertTrue(store.renameSession(chat.id, "第二个标题"))
        assertEquals("第二个标题", store.latestSession()?.title)
    }

    @Test fun explicitDefaultTitleIsStillACustomTitle() {
        val chat = store.createSession()
        assertTrue(store.renameSession(chat.id, ConversationStore.DEFAULT_TITLE))
        store.addMessage(chat.id, "user", "保留原名")
        assertEquals(ConversationStore.DEFAULT_TITLE, store.sessions().single().title)
        assertTrue(store.sessions().single().customTitle)
    }

    @Test fun invalidRenamesNeverChangeTheChatOrDisableAutomaticNaming() {
        val chat = store.createSession()
        val limit = "名".repeat(ConversationStore.MANUAL_TITLE_LIMIT)
        assertFalse(store.renameSession("missing", "不存在"))
        assertFalse(store.renameSession(chat.id, " \t\n　"))
        assertFalse(store.renameSession(chat.id, limit + "名"))
        assertEquals(chat, store.sessions().single())
        store.addMessage(chat.id, "user", "自动命名")
        assertEquals("自动命名", store.sessions().single().title)
        assertTrue(store.renameSession(chat.id, limit))
        assertEquals(limit, store.sessions().single().title)
    }

    @Test fun persistsMessagesProcessDetailsAndSelectedFileContentLocally() {
        val session = store.createSession(now = 1)
        val userId = store.addMessage(session.id, "user", "Summarize this", attachmentName = "notes.txt", attachmentContent = "private notes", now = 2)
        val assistantId = store.addMessage(session.id, "assistant", "Summary", listOf("read file", "requested model"), now = 3)

        val reopened = ConversationStore(context)
        try {
            val restored = reopened.messages(session.id)

            assertEquals(listOf(userId, assistantId), restored.map { it.id })
            assertEquals("notes.txt", restored.first().attachmentName)
            assertEquals("private notes", restored.first().attachmentContent)
            assertEquals(listOf("read file", "requested model"), restored.last().events)
            assertEquals("Summary", restored.last().content)
        } finally {
            reopened.close()
        }
    }

    @Test fun failedPlaceholderWriteRestoresPendingFilesAndChatTitle() {
        val session = store.createSession()
        val refs = listOf(
            ConversationAttachmentRef("00000000-0000-0000-0000-000000000001", "draft.png", "image/png", 12, "a".repeat(64)),
        )
        store.savePending(session.id, refs)
        context.openOrCreateDatabase("agent_conversations.db", Context.MODE_PRIVATE, null).use { db ->
            db.execSQL("""CREATE TRIGGER block_reply BEFORE INSERT ON chat_message
                WHEN NEW.role='assistant' BEGIN SELECT RAISE(ABORT, 'reply failed'); END""")
            org.junit.Assert.assertThrows(android.database.sqlite.SQLiteException::class.java) {
                store.recordTurn {
                    store.addMessage(session.id, "user", "Review these", attachments = refs)
                    store.addMessage(session.id, "assistant", "", complete = false)
                }
            }
        }
        assertEquals(session, store.sessions().single())
        assertEquals(refs, store.pending(session.id))
        assertTrue(store.messages(session.id).isEmpty())
        assertEquals(setOf(refs.single().id), store.referencedAttachmentIds())
    }

    @Test fun persistsOrderedAttachmentReferencesAndCanFindOrphansAfterMessageRemoval() {
        val session = store.createSession()
        val attachments = listOf(
            ConversationAttachmentRef("00000000-0000-0000-0000-000000000001", "first.png", "image/png", 12, "a".repeat(64)),
            ConversationAttachmentRef("00000000-0000-0000-0000-000000000002", "schedule.pdf", "application/pdf", 34, "b".repeat(64)),
        )
        val userId = store.addMessage(session.id, "user", "Review these", attachments = attachments)
        assertEquals(attachments, store.messages(session.id).single().attachments)
        assertEquals(setOf(attachments[0].id, attachments[1].id), store.referencedAttachmentIds())

        store.retractFrom(userId)
        assertTrue(store.referencedAttachmentIds().isEmpty())
    }

    @Test fun editingUserMessageRemovesDependentLaterTurnsAndRebasesTitle() {
        val session = store.createSession()
        val first = store.addMessage(session.id, "user", "First prompt")
        val firstAnswer = store.addMessage(session.id, "assistant", "Answer one")
        val second = store.addMessage(session.id, "user", "Second prompt")
        store.addMessage(session.id, "assistant", "Answer two")

        assertEquals(session.id, store.editUserAndTrim(second, "Edited second prompt"))
        val messages = store.messages(session.id)
        assertEquals(listOf(first, firstAnswer, second), messages.map { it.id })
        assertEquals("Edited second prompt", messages.last().content)
        assertEquals("First prompt", store.sessions().single().title)
    }

    @Test fun retractingUserTurnRemovesAllLaterMessagesButKeepsPriorHistory() {
        val session = store.createSession()
        val first = store.addMessage(session.id, "user", "Keep this")
        store.addMessage(session.id, "assistant", "Kept answer")
        val second = store.addMessage(session.id, "user", "Withdraw this")
        store.addMessage(session.id, "assistant", "This depends on it")

        assertEquals(session.id, store.retractFrom(second))
        assertEquals(listOf(first), store.messages(session.id).filter { it.role == "user" }.map { it.id })
        assertEquals(2, store.messages(session.id).size)
        assertEquals("Keep this", store.sessions().single().title)
        assertNull(store.retractFrom(second))
        assertNotNull(store.latestSession())
    }


    @Test fun deletingSessionRemovesOnlyItsMessages() {
        val removed = store.createSession()
        val retained = store.createSession()
        store.addMessage(removed.id, "user", "Remove me")
        store.addMessage(retained.id, "user", "Keep me")

        assertTrue(store.deleteSession(removed.id))
        assertFalse(store.deleteSession(removed.id))
        assertEquals(listOf(retained.id), store.sessions().map { it.id })
        assertTrue(store.messages(removed.id).isEmpty())
        assertEquals("Keep me", store.messages(retained.id).single().content)
    }

    @Test fun clearingHistoryCreatesFreshEmptySessionAtomically() {
        val old = store.createSession()
        store.addMessage(old.id, "user", "Old prompt")
        val another = store.createSession()
        store.addMessage(another.id, "assistant", "Old answer")

        val fresh = store.clearAllAndCreateSession(now = 1234L)

        assertEquals(listOf(fresh), store.sessions())
        assertTrue(store.messages(fresh.id).isEmpty())
        assertEquals(1234L, fresh.updatedAt)
    }

    @Test fun emptySessionHasFallbackTitleAndIncompleteAssistantCanBeUpdated() {
        val session = store.createSession()
        val pending = store.addMessage(session.id, "assistant", "", listOf("waiting"), complete = false)
        assertEquals(ConversationStore.DEFAULT_TITLE, store.sessions().single().title)
        store.updateAssistant(pending, "Done", listOf("finished"), complete = true)
        val result = store.messages(session.id).single()
        assertTrue(result.complete)
        assertEquals("Done", result.content)
        assertEquals(listOf("finished"), result.events)
        assertFalse(store.sessions().isEmpty())
    }
}
