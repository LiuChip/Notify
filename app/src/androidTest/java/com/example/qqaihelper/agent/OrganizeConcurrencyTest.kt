package com.example.qqaihelper.agent

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.work.testing.WorkManagerTestInitHelper
import com.example.qqaihelper.HomeActivity
import com.example.qqaihelper.ai.LlmClient
import com.example.qqaihelper.data.AppGraph
import com.example.qqaihelper.data.ScheduleDbHelper
import com.example.qqaihelper.reminder.ReminderScheduler
import com.example.qqaihelper.ui.OrganizeController
import com.example.qqaihelper.ui.OrganizeUndoVault
import java.io.File
import java.time.LocalDate
import java.util.UUID
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** Real chat schedule tools run alongside a separate organizer with a controllable model. */
@RunWith(AndroidJUnit4::class)
class OrganizeConcurrencyTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val automation get() = context.packageName == "com.github.liuchip.notify.automation"
    private lateinit var graph: AppGraph
    private val vaultDir = File(context.noBackupFilesDir, "organizer-test-${UUID.randomUUID()}")
    private val space by lazy { ChatWorkspace(context, UUID.randomUUID().toString()) }
    private val policy by lazy { ChatToolPolicy(context) }
    private var previous = emptyMap<ChatCapability, Boolean>()
    private var approve = true
    private val chat by lazy {
        ToolCatalog.chat(ChatCapabilities(graph, space, policy) { _, _ -> approve }.tools(), policy)
    }
    private val created = mutableSetOf<Long>()

    @Before fun setup() {
        assumeTrue(automation)
        WorkManagerTestInitHelper.initializeTestWorkManager(context)
        HomeActivity.resetGraphForTests()
        context.deleteDatabase(ScheduleDbHelper.DATABASE_NAME)
        graph = AppGraph(context)
        graph.helper.writableDatabase
        previous = listOf(ChatCapability.CREATE, ChatCapability.QUERY, ChatCapability.EDIT).associateWith(policy::enabled)
        previous.keys.forEach { policy.setEnabled(it, true) }
    }

    @After fun cleanup() {
        if (!automation || !::graph.isInitialized) return
        previous.forEach { (key, value) -> policy.setEnabled(key, value) }
        created.forEach(ReminderScheduler(context)::cancel)
        space.clear()
        graph.close()
        HomeActivity.resetGraphForTests()
        context.deleteDatabase(ScheduleDbHelper.DATABASE_NAME)
        vaultDir.deleteRecursively()
    }

    private suspend fun create(title: String, time: String): Long {
        val result = chat.dispatch("confirm_schedule_proposal", JSONObject().put("title", title)
            .put("start_date", LocalDate.now().plusDays(8).toString()).put("start_time", time))
        assertEquals("created", result.getString("status"))
        return result.getLong("item_id").also { created += it }
    }

    private suspend fun edit(id: Long, title: String) {
        val result = chat.dispatch("update_schedule", JSONObject().put("item_id", id)
            .put("title", title).put("start_time", "16:00"))
        assertTrue(result.getString("status") in setOf("updated", "sync_pending"))
        assertEquals(title, graph.items.get(id)?.title)
    }

    private suspend fun delete(id: Long) {
        val result = chat.dispatch("delete_schedule", JSONObject().put("item_id", id))
        assertEquals("deleted", result.getString("status"))
    }

    private class Script(val reply: suspend (Int, JSONObject) -> String) : LlmClient {
        val requests = mutableListOf<JSONObject>()
        override suspend fun complete(system: String, user: String, timeoutMs: Long): String {
            val request = JSONObject(user)
            requests += request
            return reply(requests.size, request)
        }
    }

    private fun organizer(model: LlmClient) =
        OrganizeController(graph, model, OrganizeUndoVault(vaultDir), loadTransactions = { null })

    private fun createGroup(name: String) = """{"tool":"create_event","args":{"title":"$name"}}"""

    private fun move(request: JSONObject, item: Long, groupObservation: Int): String {
        val ref = request.getJSONArray("observations").getJSONObject(groupObservation)
            .getJSONObject("result").getString("event_ref")
        return """{"tool":"attach_item","args":{"item_id":$item,"event_ref":"$ref"}}"""
    }

    @Test fun writesWhileWaitingForFinalReplyDiscardStagingAndRefreshOnce() = runBlocking {
        withTimeout(25_000) {
            val changed = create("初稿", "15:00")
            val removed = create("已取消", "13:00")
            val waiting = CompletableDeferred<Unit>()
            val resume = CompletableDeferred<Long>()
            val model = Script { round, request ->
                when (round) {
                    1 -> createGroup("过期方案")
                    2 -> {
                        waiting.complete(Unit)
                        resume.await()
                        FINAL
                    }
                    3 -> createGroup("课程设计")
                    4 -> move(request, changed, 0)
                    5 -> move(request, resume.await(), 0)
                    6 -> FINAL
                    else -> error("Unexpected model request")
                }
            }
            val controller = organizer(model)
            val pending = async { controller.propose("按课程整理") }
            waiting.await()
            edit(changed, "终稿")
            delete(removed)
            val added = create("答辩材料", "17:00")
            resume.complete(added)
            val review = pending.await()
            val fresh = model.requests[2]
            assertEquals("按课程整理", fresh.getString("request"))
            assertEquals("日程已经更新", fresh.getString("schedule_update"))
            assertEquals(0, fresh.getJSONArray("observations").length())
            val items = fresh.getJSONArray("effective_items")
            val rows = (0 until items.length()).map(items::getJSONObject).associateBy { it.getLong("id") }
            assertEquals(setOf(changed, added), rows.keys)
            assertEquals("终稿", rows.getValue(changed).getString("title"))
            assertEquals(graph.items.get(changed)?.dueAt, rows.getValue(changed).getString("due"))
            assertEquals(setOf(2, 3), review.indices)
            assertFalse(review.changes.any { "过期方案" in it.description })
            assertTrue(graph.events.listWithSummary().isEmpty())
            val old = model.requests[1].getJSONArray("observations").getJSONObject(0)
                .getJSONObject("result").getString("event_ref").substringBefore(':')
            assertEquals(ChangeTransactionStore.Status.ROLLED_BACK, graph.changeTransactions.status(old))
            assertEquals(ChangeTransactionStore.Status.ROLLED_BACK, controller.cancel(review))
            assertEquals(6, model.requests.size)
        }
    }

    @Test fun changesDuringReviewKeepSelectionAndUndoOnlyTheAcceptedMove() = runBlocking {
        val changed = create("初稿", "15:00")
        val removed = create("旧材料", "13:00")
        val accepted = create("答辩", "14:00")
        val model = Script { round, request ->
            when (round) {
                1 -> createGroup("不应创建")
                2 -> move(request, changed, 0)
                3 -> createGroup("课程设计")
                4 -> move(request, removed, 2)
                5 -> move(request, accepted, 2)
                6 -> FINAL
                else -> error("Review must not trigger inference")
            }
        }
        val controller = organizer(model)
        val review = controller.propose("按课程整理")
        assertEquals(setOf(2, 4, 5), review.indices)
        val before = checkNotNull(controller.conflicts(review, null))
        assertTrue(before.indices.isEmpty())
        edit(changed, "终稿")
        delete(removed)
        val added = create("临时事项", "17:00")
        val current = checkNotNull(controller.conflicts(review, before.version))
        assertEquals(setOf(2, 4), current.indices)
        assertEquals(setOf(4), current.deleted)
        assertNull(controller.conflicts(review, current.version))
        try {
            controller.apply(review, review.indices)
            error("Outdated moves were accepted")
        } catch (expected: SelectionConflict) {
            assertEquals(current.indices, expected.indices)
        }
        assertEquals(ChangeTransactionStore.Status.PROPOSED, graph.changeTransactions.status(review.id))
        assertTrue(graph.events.listWithSummary().isEmpty())
        val result = controller.apply(review, review.indices - current.indices)
        assertEquals(ChangeTransactionStore.Status.APPLIED, result.status)
        assertEquals(setOf(accepted), result.affectedItemIds)
        val group = graph.events.listWithSummary().single()
        assertEquals("课程设计", group.title)
        assertEquals(group.id, graph.items.get(accepted)?.eventId)
        assertNull(graph.items.get(changed)?.eventId)
        assertNull(graph.items.get(added)?.eventId)
        assertEquals(review.id, controller.latestUndo())
        assertEquals(ChangeTransactionStore.Status.ROLLED_BACK, controller.undo(review.id).status)
        assertNull(graph.items.get(accepted)?.eventId)
        assertTrue(graph.events.listWithSummary().isEmpty())
        assertEquals("终稿", graph.items.get(changed)?.title)
        assertNotNull(graph.items.get(removed)?.deletedAt)
        assertEquals("临时事项", graph.items.get(added)?.title)
        assertEquals(6, model.requests.size)
    }

    @Test fun queryAndDeclinedEditWhileGeneratingDoNotRestart() = runBlocking {
        val item = create("答辩", "15:00")
        val model = Script { round, _ ->
            when (round) {
                1 -> {
                    assertEquals("ok", chat.dispatch("query_schedule", JSONObject()).getString("status"))
                    approve = false
                    val response = chat.dispatch("update_schedule",
                        JSONObject().put("item_id", item).put("title", "未授权"))
                    assertEquals("declined", response.getString("status"))
                    createGroup("课程设计")
                }
                2 -> FINAL
                else -> error("Read-only activity must not trigger inference")
            }
        }
        val controller = organizer(model)
        val review = controller.propose("按课程整理")
        assertFalse(model.requests.any { it.has("schedule_update") })
        assertEquals("答辩", graph.items.get(item)?.title)
        assertEquals(ChangeTransactionStore.Status.ROLLED_BACK, controller.cancel(review))
    }

    private companion object {
        const val FINAL = """{"final":"preview-ready"}"""
    }
}
