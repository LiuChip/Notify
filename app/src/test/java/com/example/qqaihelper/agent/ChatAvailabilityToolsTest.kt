package com.example.qqaihelper.agent

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.example.qqaihelper.HomeActivity
import com.example.qqaihelper.ai.LlmClient
import com.example.qqaihelper.ai.LlmMessage
import com.example.qqaihelper.ai.ToolCall
import com.example.qqaihelper.data.Event
import com.example.qqaihelper.data.Item
import com.example.qqaihelper.data.ItemType
import com.example.qqaihelper.data.ScheduleDbHelper
import com.example.qqaihelper.data.ScheduleTime
import com.example.qqaihelper.data.EventSummary
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.OffsetDateTime
import java.time.LocalTime
import java.time.temporal.ChronoUnit
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ChatAvailabilityToolsTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private lateinit var graph: com.example.qqaihelper.data.AppGraph
    private lateinit var policy: ChatToolPolicy
    private lateinit var space: ChatWorkspace

    @Before fun setUp() {
        HomeActivity.resetGraphForTests()
        context.deleteDatabase(ScheduleDbHelper.DATABASE_NAME)
        graph = HomeActivity.graphFor(context)
        policy = ChatToolPolicy(context)
        ChatCapability.entries.forEach { policy.setEnabled(it, it in setOf(ChatCapability.CREATE, ChatCapability.AVAILABILITY)) }
        space = ChatWorkspace(context, UUID.randomUUID().toString())
    }

    @After fun tearDown() {
        space.clear()
        HomeActivity.resetGraphForTests()
        context.deleteDatabase(ScheduleDbHelper.DATABASE_NAME)
    }

    @Test fun snapshotIncludesPreviousDayOverlapExplicitEndAndStaleRecurrence() {
        val zone = ZoneId.of("America/Los_Angeles")
        val day = LocalDate.now(zone).plusDays(2)
        val start = day.atStartOfDay(zone).toInstant().toEpochMilli()
        val previous = item(1, "Previous evening", start - 30 * 60_000L)
        val recurringAnchor = day.minusDays(8).atTime(LocalTime.of(23, 30)).atZone(zone).toInstant().toEpochMilli()
        val recurring = item(2, "Daily overnight", recurringAnchor).copy(
            rrule = "FREQ=DAILY", nextOccurrence = ScheduleTime.iso(start - 1L),
        )
        val explicitStart = start + 3 * 3_600_000L
        val explicitEnd = explicitStart + 2 * 3_600_000L
        val event = item(3, "Confirmed window", explicitEnd, eventId = 9)
        val summary = EventSummary(9, "Confirmed window", null, "active",
            ScheduleTime.iso(explicitStart), ScheduleTime.iso(explicitEnd), 1, 1, 0, 0, 0)
        val snapshot = ScheduleAvailability.snapshot(
            listOf(previous, recurring, event), mapOf(9L to summary), zone,
            start, start + 6 * 3_600_000L, start,
        )
        assertTrue(snapshot.busy.any { it.itemId == 1L && it.startMillis < start && it.endMillis == start + 30 * 60_000L })
        assertTrue(snapshot.busy.any { it.itemId == 2L && it.startMillis < start && it.endMillis == start + 30 * 60_000L })
        assertTrue(snapshot.busy.any { it.itemId == 3L && it.startMillis == explicitStart && it.endMillis == explicitEnd })
        assertEquals(1, snapshot.staleRecurrences)
    }

    @Test fun conflictToolNamesConflictingItemAndDoesNotReportUnknownAsFree() = runBlocking {
        val zone = ZoneId.systemDefault()
        val now = graph.clock.now()
        val start = LocalDate.now(zone).plusDays(1).atTime(9, 0).atZone(zone).toInstant().toEpochMilli()
        val title = "Untimed morning schedule"
        val id = graph.items.create(item(0, title, start - 30 * 60_000L), now)
        val caps = capabilities { _, _ -> true }
        val tool = caps.availabilityTools().single { it.name == "check_schedule_conflicts" }
        val result = tool.execute(JSONObject().put("start_at", OffsetDateTime.ofInstant(Instant.ofEpochMilli(start), zone).toString())
            .put("end_at", OffsetDateTime.ofInstant(Instant.ofEpochMilli(start + 2 * 3_600_000L), zone).toString()))
        assertEquals("ok", result.getString("status"))
        assertTrue(result.getBoolean("has_conflict"))
        val conflict = result.getJSONArray("conflicts").getJSONObject(0)
        assertEquals(id, conflict.getLong("item_id"))
        assertEquals(title, conflict.getString("title"))
        assertTrue(result.getString("message").contains("60 分钟"))

        val emptyContext = context
        HomeActivity.resetGraphForTests()
        emptyContext.deleteDatabase(ScheduleDbHelper.DATABASE_NAME)
        graph = HomeActivity.graphFor(emptyContext)
        val empty = capabilities { _, _ -> true }.availabilityTools().single { it.name == "check_schedule_conflicts" }
            .execute(JSONObject().put("start_at", OffsetDateTime.ofInstant(Instant.ofEpochMilli(start), zone).toString())
                .put("end_at", OffsetDateTime.ofInstant(Instant.ofEpochMilli(start + 3_600_000L), zone).toString()))
        assertTrue(empty.isNull("has_conflict"))
        assertTrue(empty.getJSONArray("warnings").length() > 0)
    }

    @Test fun queryingAvailabilityBlocksDirectCreationAndAcceptedProposalShowsExactTime() = runBlocking {
        val zone = ZoneId.systemDefault()
        val date = LocalDate.now(zone).plusDays(3)
        val whenTime = date.atTime(15, 30).atZone(zone).toOffsetDateTime()
        val args = JSONObject().put("title", "Discuss availability").put("type", "schedule")
            .put("start_date", date.toString()).put("start_time", "15:30")
        val calls = listOf(
            ToolCall("availability", "find_free_slots", JSONObject().put("start_date", date.toString())
                .put("end_date", date.toString()).put("duration_minutes", 60).toString()),
            ToolCall("unconfirmed-write", "create_schedule", args.toString()),
        )
        val results = mutableListOf<JSONObject>()
        val catalog = ToolCatalog.chat(
            listOf(com.example.qqaihelper.agent.CreateScheduleTool(graph.decisionApplier, graph.clock, "requested", zone)) +
                capabilities { _, _ -> true }.tools(),
            policy,
        )
        ChatAgentLoop(ScriptedClient(listOf(LlmMessage("assistant", "", calls), LlmMessage("assistant", "No schedule created."))), catalog)
            .run("system", emptyList(), 1_000, onResult = { _, result -> results += result })
        assertEquals("ok", results[0].getString("status"))
        assertEquals("confirmation_required", results[1].getString("status"))
        assertNull(graph.items.search("Discuss availability").firstOrNull())

        var approvalText = ""
        var requests = 0
        val declining = capabilities { _, _ -> requests++; false }
        val confirm = declining.scheduleTools().single { it.name == "confirm_schedule_proposal" }
        val proposal = JSONObject().put("title", "Discuss availability")
            .put("start_date", date.toString()).put("start_time", "15:30")
        assertEquals("declined", confirm.execute(proposal).getString("status"))
        assertNull(graph.items.search("Discuss availability").firstOrNull())
        assertEquals("declined", confirm.execute(proposal).getString("status"))
        assertEquals(1, requests)
        // A refusal is final within one turn. Only a new user turn can ask again.
        val accepting = capabilities { _, summary -> approvalText = summary; true }
        val accepted = accepting.scheduleTools().single { it.name == "confirm_schedule_proposal" }.execute(proposal)
        assertEquals("created", accepted.getString("status"))
        assertTrue(approvalText.contains(date.toString()))
        assertTrue(approvalText.contains("15:30"))
        assertEquals("Discuss availability", graph.items.search("Discuss availability").single().title)
        assertEquals(whenTime.toInstant().toEpochMilli(), ScheduleTime.epoch(requireNotNull(
            graph.items.search("Discuss availability").single().dueAt,
        )))
    }

    @Test fun freeSlotAndConflictQueriesBothBlockDirectWritesInAnyBatchOrder() = runBlocking {
        val zone = ZoneId.systemDefault()
        val date = LocalDate.now(zone).plusDays(4)
        val start = date.atTime(9, 0).atZone(zone).toOffsetDateTime()
        val end = start.plusHours(1)
        val catalog = ToolCatalog.chat(
            listOf(CreateScheduleTool(graph.decisionApplier, graph.clock, "requested", zone)) +
                capabilities { _, _ -> true }.tools(),
            policy,
        )

        listOf("find_free_slots", "check_schedule_conflicts").forEachIndexed { index, queryName ->
            val title = "Blocked direct write $index"
            val query = if (queryName == "find_free_slots") {
                ToolCall("availability-$index", queryName, JSONObject()
                    .put("start_date", date.toString()).put("end_date", date.toString())
                    .put("duration_minutes", 60).toString())
            } else {
                ToolCall("availability-$index", queryName, JSONObject()
                    .put("start_at", start.toString()).put("end_at", end.toString()).toString())
            }
            val write = ToolCall("write-$index", "create_schedule", JSONObject()
                .put("title", title).put("type", "schedule").put("start_date", date.toString())
                .put("start_time", "15:30").toString())
            val calls = if (index == 0) listOf(write, query) else listOf(query, write)
            val results = mutableMapOf<String, JSONObject>()
            ChatAgentLoop(
                ScriptedClient(listOf(LlmMessage("assistant", "", calls), LlmMessage("assistant", "Done"))),
                catalog,
            ).run("system", emptyList(), 1_000, onResult = { call, result -> results[call.id] = result })

            assertEquals("ok", results.getValue(query.id).getString("status"))
            assertEquals("confirmation_required", results.getValue(write.id).getString("status"))
            assertNull(graph.items.search(title).firstOrNull())
        }
    }

    private fun capabilities(approval: suspend (String, String) -> Boolean) =
        ChatCapabilities(graph, space, policy, approval)

    private fun item(id: Long, title: String, due: Long, eventId: Long? = null) = Item(
        id = id, eventId = eventId, type = ItemType.SCHEDULE, title = title, due = ScheduleTime.iso(due),
        dueInferred = false, dueRaw = null, nextOccurrence = null, rrule = null, done = false,
        content = null, sourceItems = null, mergedInto = null, deletedAt = null, sourceApp = null,
        sourceSender = null, importance = null, aiCreated = false, createdAt = ScheduleTime.iso(0),
        updatedAt = null, dueAt = ScheduleTime.iso(due),
    )

    private class ScriptedClient(private val replies: List<LlmMessage>) : LlmClient {
        private var index = 0
        override suspend fun complete(system: String, user: String, timeoutMs: Long): String = error("Agent path expected")
        override suspend fun completeAgent(
            system: String, messages: List<LlmMessage>, tools: List<ToolDescription>, timeoutMs: Long,
            onContent: (String) -> Unit, onThinking: () -> Unit,
        ): LlmMessage = replies[index++]
    }
}
