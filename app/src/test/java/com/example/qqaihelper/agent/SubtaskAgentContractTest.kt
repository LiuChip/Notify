package com.example.qqaihelper.agent

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.example.qqaihelper.HomeActivity
import com.example.qqaihelper.data.Item
import com.example.qqaihelper.data.ItemType
import com.example.qqaihelper.data.ScheduleDbHelper
import com.example.qqaihelper.data.ScheduleTime
import com.example.qqaihelper.data.SubtaskRepository
import com.example.qqaihelper.reminder.ReminderStore
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.UUID

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class SubtaskAgentContractTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private lateinit var graph: com.example.qqaihelper.data.AppGraph
    private lateinit var policy: ChatToolPolicy
    private lateinit var space: ChatWorkspace

    @Before fun setUp() {
        HomeActivity.resetGraphForTests()
        context.deleteDatabase(ScheduleDbHelper.DATABASE_NAME)
        graph = HomeActivity.graphFor(context)
        policy = ChatToolPolicy(context)
        ChatCapability.entries.forEach { policy.setEnabled(it, it == ChatCapability.QUERY) }
        space = ChatWorkspace(context, UUID.randomUUID().toString())
    }

    @After fun tearDown() {
        space.clear()
        context.getSharedPreferences("chat_tools", 0).edit().clear().commit()
        HomeActivity.resetGraphForTests()
        context.deleteDatabase(ScheduleDbHelper.DATABASE_NAME)
    }

    @Test fun agentCanQueryTheParentFromAChildAndReceivesOrderedProgress() = runBlocking {
        val now = graph.clock.now()
        val parent = graph.items.create(task("Submit application", now), now)
        val repository = SubtaskRepository(graph.helper)
        val children = repository.createChildren(parent, listOf(
            SubtaskRepository.NewChild(
                "Gather forms", null,
                listOf(ReminderStore.Spec(ScheduleTime.iso(now + HOUR_MILLIS))),
            ),
            SubtaskRepository.NewChild("Submit forms", now + DAY_MILLIS, emptyList()),
        ), now) ?: error("parent should accept a valid confirmed proposal")
        graph.items.setDone(children[1], true, now + 1)
        val catalog = ToolCatalog.chat(
            ChatCapabilities(graph, space, policy) { _, _ -> true }.tools(), policy,
        )
        val result = catalog.dispatch("query_subtasks", JSONObject().put("item_id", children[1]))
        assertEquals("ok", result.getString("status"))
        assertEquals(2, result.getInt("total"))
        assertEquals(1, result.getInt("completed"))
        assertEquals(parent, result.getJSONObject("parent").getLong("item_id"))
        val returned = result.getJSONArray("subtasks")
        assertEquals(children, (0 until returned.length()).map { returned.getJSONObject(it).getLong("item_id") })
        assertEquals("Gather forms", returned.getJSONObject(0).getString("title"))
        assertTrue(returned.getJSONObject(1).getBoolean("done"))
        assertTrue(catalog.modelToolsForPrompt().none { it.name == "create_schedule" })
    }

    private fun task(title: String, now: Long) = Item(
        id = 0, eventId = null, type = ItemType.TASK, title = title, due = ScheduleTime.iso(now + 7 * DAY_MILLIS),
        dueInferred = false, dueRaw = null, nextOccurrence = null, rrule = null, done = false, content = null,
        sourceItems = null, mergedInto = null, deletedAt = null, sourceApp = null, sourceSender = null,
        importance = null, aiCreated = false, createdAt = ScheduleTime.iso(now), updatedAt = null,
    )

    private companion object {
        const val HOUR_MILLIS = 60 * 60 * 1_000L
        const val DAY_MILLIS = 24 * HOUR_MILLIS
    }
}
