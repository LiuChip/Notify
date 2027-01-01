package com.example.qqaihelper.agent

import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import com.google.android.material.bottomsheet.BottomSheetDialog
import androidx.fragment.app.DialogFragment
import androidx.test.core.app.ActivityScenario
import com.example.qqaihelper.AiOptionsActivity
import com.example.qqaihelper.ai.ModelCredentials
import com.example.qqaihelper.HomeActivity
import com.example.qqaihelper.R
import kotlinx.coroutines.delay
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.work.testing.WorkManagerTestInitHelper
import com.example.qqaihelper.ai.LlmClient
import com.example.qqaihelper.ai.OpenAiCompatibleClient
import java.net.InetAddress
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import okhttp3.Call
import okhttp3.EventListener
import okhttp3.OkHttpClient
import okhttp3.Response
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant
import com.example.qqaihelper.data.AppGraph
import com.example.qqaihelper.data.Clock
import com.example.qqaihelper.data.ItemType
import com.example.qqaihelper.data.ScheduleDbHelper
import com.example.qqaihelper.tools.BuiltInOrganizerScripts
import com.example.qqaihelper.ui.OrganizeController
import com.example.qqaihelper.ui.OrganizeUndoVault
import java.io.File
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.assertNotEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class OrganizeProductionIntegrationTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val vaultDir = File(context.noBackupFilesDir, "organizer-test-${UUID.randomUUID()}")
    private val vault get() = OrganizeUndoVault(vaultDir)

    @Before fun setup() {
        WorkManagerTestInitHelper.initializeTestWorkManager(context)
        context.deleteDatabase(ScheduleDbHelper.DATABASE_NAME)
        // Prevent local legacy imports in the disposable instrumentation database.
        ScheduleDbHelper(context).use { it.writableDatabase }
    }

    @After fun cleanup() {
        context.deleteDatabase(ScheduleDbHelper.DATABASE_NAME)
        vaultDir.deleteRecursively()
    }

    @Test fun previewLeavesScheduleUnchangedAndCancelRollsBack() = runBlocking {
        val graph = AppGraph(context)
        try {
            val flow = organizer(graph)
            val review = flow.propose("Create a review event")
            assertTrue(review.changes.single().description.contains("Quarterly review"))
            assertTrue(graph.events.listWithSummary().isEmpty())
            assertEquals(ChangeTransactionStore.Status.ROLLED_BACK, flow.cancel(review))
            assertEquals(ChangeTransactionStore.Status.ROLLED_BACK, graph.changeTransactions.status(review.id))
            assertTrue(graph.events.listWithSummary().isEmpty())
            assertNull(flow.latestUndo())
        } finally {
            graph.close()
        }
    }

    @Test fun cancellingPreviewAllowsAnotherProposalInSameController() = runBlocking {
        val graph = AppGraph(context)
        try {
            val flow = organizer(graph, runs = 2)
            val first = flow.propose("Create a review event")
            assertEquals(ChangeTransactionStore.Status.ROLLED_BACK, flow.cancel(first))
            val second = flow.propose("Create another review event")
            assertTrue(first.id != second.id)
            assertEquals(ChangeTransactionStore.Status.ROLLED_BACK, flow.cancel(second))
        } finally {
            graph.close()
        }
    }

    @Test fun cancellingDelayedModelResponseRollsBackStagingAndAllowsRerun() = runBlocking {
        org.junit.Assume.assumeTrue(
            "Packaged Python runtime required",
            androidx.test.platform.app.InstrumentationRegistry.getArguments().getString("packagedPython") == "true"
        )
        checkDelayedResponseCancellation(packaged = true)
    }

    @Test fun kotlinCancellationDuringDelayedResponseRollsBackAndAllowsRerun() = runBlocking {
        checkDelayedResponseCancellation(packaged = false)
    }

    private suspend fun checkDelayedResponseCancellation(packaged: Boolean) = kotlinx.coroutines.coroutineScope {
        val graph = AppGraph(context)
        try {
            MockWebServer().use { server ->
                server.start(InetAddress.getByName("127.0.0.1"), 0)
                fun modelReply(content: String) = MockResponse().setBody(
                    JSONObject().put("choices", org.json.JSONArray().put(
                        JSONObject().put("message", JSONObject().put("content", content))
                    )).toString()
                )
                val create = """{"tool":"create_event","args":{"title":"Quarterly review"}}"""
                val preview = """{"final":"preview-ready"}"""
                server.enqueue(modelReply(create))
                server.enqueue(modelReply(preview).addHeader("X-Delayed-Reply", "yes").setBodyDelay(5, TimeUnit.SECONDS))
                server.enqueue(modelReply(create))
                server.enqueue(modelReply(preview))
                val delayedCall = CompletableDeferred<Call>()
                val client = OkHttpClient.Builder().eventListener(object : EventListener() {
                    override fun responseHeadersEnd(call: Call, response: Response) {
                        if (response.header("X-Delayed-Reply") == "yes") delayedCall.complete(call)
                    }
                }).build()
                val model = OpenAiCompatibleClient(
                    server.url("/v1/chat/completions").toString(), "fixture-key", "fixture-model", client
                )
                val flow = if (packaged) graph.createOrganizer(model, vault)
                    else OrganizeController(graph, model, vault,
                        loadPythonTools = { null }, loadWriters = { null }, loadTransactions = { null })
                val proposal = launch { flow.propose("Stage then cancel") }
                try {
                    val call = withTimeout(15_000) { delayedCall.await() }
                    val id = graph.helper.readableDatabase.rawQuery(
                        "SELECT id FROM change_transaction WHERE status='proposed' AND kind='organizer'", null
                    ).use { cursor -> assertTrue(cursor.moveToFirst()); cursor.getString(0) }
                    graph.helper.readableDatabase.rawQuery(
                        "SELECT COUNT(*) FROM change_operation WHERE transaction_id=?", arrayOf(id)
                    ).use { cursor -> assertTrue(cursor.moveToFirst()); assertEquals(1, cursor.getInt(0)) }
                    withTimeout(4_000) { proposal.cancelAndJoin() }
                    assertTrue(call.isCanceled())
                    assertEquals(ChangeTransactionStore.Status.ROLLED_BACK, graph.changeTransactions.status(id))
                    assertTrue(graph.events.listWithSummary().isEmpty())
                } finally {
                    proposal.cancelAndJoin()
                }
                val next = flow.propose("Try again")
                assertEquals(1, next.changes.size)
                assertEquals(ChangeTransactionStore.Status.ROLLED_BACK, flow.cancel(next))
            }
        } finally {
            graph.close()
        }
    }

    @Test fun activityRecreationKeepsPendingReviewUntilExplicitConfirmation() = runBlocking {
        val prefs = context.getSharedPreferences(AiOptionsActivity.PREFS_NAME, Context.MODE_PRIVATE)
        val settingKeys = listOf(
            AiOptionsActivity.KEY_API_URL, AiOptionsActivity.KEY_API_KEY,
            AiOptionsActivity.KEY_MODEL_NAME, AiOptionsActivity.KEY_LOCAL_MODEL_ENABLED, ModelCredentials.SEALED
        )
        val previousSettings = prefs.all.filterKeys { it in settingKeys }
        HomeActivity.resetGraphForTests()
        try {
            MockWebServer().use { server ->
                server.start(InetAddress.getByName("127.0.0.1"), 0)
                for (content in listOf(
                    """{"tool":"create_event","args":{"title":"Recreated review"}}""",
                    """{"final":"preview-ready"}"""
                )) {
                    server.enqueue(MockResponse().setBody(JSONObject().put("choices", org.json.JSONArray().put(
                        JSONObject().put("message", JSONObject().put("content", content))
                    )).toString()))
                }
                prefs.edit().remove(ModelCredentials.SEALED).putString("api_url", server.url("/v1/chat/completions").toString())
                    .putString("api_key", "fixture-key").putString("model_name", "fixture-model")
                    .putBoolean(AiOptionsActivity.KEY_LOCAL_MODEL_ENABLED, false).commit()
                val graph = HomeActivity.graphFor(context)
                graph.ensureColdStart()
                ActivityScenario.launch(HomeActivity::class.java).use { scenario ->
                    fun dialogIn(activity: HomeActivity): BottomSheetDialog? {
                        val schedule = activity.supportFragmentManager.findFragmentById(R.id.fragmentContainer)
                        return (schedule?.childFragmentManager?.findFragmentByTag("organizeCalendar")
                            as? DialogFragment)?.dialog as? BottomSheetDialog
                    }
                    suspend fun awaitConfirmation(phase: String) {
                        val ready = kotlinx.coroutines.withTimeoutOrNull(30_000) {
                            var visible = false
                            while (!visible) {
                                scenario.onActivity { activity ->
                                    val sheet = dialogIn(activity)
                                    val button = sheet?.findViewById<View>(R.id.organizePrimary)
                                    visible = sheet?.findViewById<View>(R.id.organizeChanges)?.visibility == View.VISIBLE &&
                                        button?.visibility == View.VISIBLE && button.isEnabled
                                }
                                if (!visible) delay(25)
                            }
                            true
                        }
                        assertEquals("Confirmation $phase, model requests=${server.requestCount}", true, ready)
                    }
                    scenario.onActivity { activity ->
                        activity.run {
                        findViewById<android.view.View>(R.id.homeMore).performClick()
                        val manager = supportFragmentManager.findFragmentById(R.id.fragmentContainer)!!.childFragmentManager
                        manager.executePendingTransactions()
                        val sheet = manager.fragments.filterIsInstance<com.example.qqaihelper.ui.ScheduleActionsSheet>().single()
                        sheet.requireView().findViewById<android.view.View>(R.id.scheduleOrganize).performClick()
                    }
                        activity.supportFragmentManager.findFragmentById(R.id.fragmentContainer)!!
                            .childFragmentManager.executePendingTransactions()
                    }
                    scenario.onActivity { activity ->
                        val dialog = requireNotNull(dialogIn(activity))
                        val editor = requireNotNull((dialog.window!!.decorView as ViewGroup).findPrompt())
                        editor.setText("Create one event")
                        requireNotNull(dialog.findViewById<View>(R.id.organizePrimary)).performClick()
                    }
                    awaitConfirmation("before recreation")
                    val id = graph.helper.readableDatabase.rawQuery(
                        "SELECT id FROM change_transaction WHERE status='proposed' AND kind='organizer'", null
                    ).use { cursor -> assertTrue(cursor.moveToFirst()); cursor.getString(0) }
                    assertTrue(graph.events.listWithSummary().isEmpty())
                    scenario.recreate()
                    awaitConfirmation("after recreation, transaction=${graph.changeTransactions.status(id)}")
                    assertEquals(ChangeTransactionStore.Status.PROPOSED, graph.changeTransactions.status(id))
                    assertTrue(graph.events.listWithSummary().isEmpty())
                    scenario.onActivity { activity ->
                        requireNotNull(dialogIn(activity)?.findViewById<View>(R.id.organizePrimary)).performClick()
                    }
                    withTimeout(10_000) {
                        while (graph.changeTransactions.status(id) != ChangeTransactionStore.Status.APPLIED) {
                            delay(25)
                        }
                    }
                    assertEquals("Recreated review", graph.events.listWithSummary().single().title)
                    assertEquals(2, server.requestCount)
                }
            }
        } finally {
            HomeActivity.resetGraphForTests()
            prefs.edit().apply {
                for (key in settingKeys) {
                    when (val value = previousSettings[key]) {
                        is String -> putString(key, value)
                        is Boolean -> putBoolean(key, value)
                        else -> remove(key)
                    }
                }
            }.commit()
        }
    }

    private fun ViewGroup.findPrompt(): EditText? {
        for (index in 0 until childCount) {
            when (val child = getChildAt(index)) {
                is EditText -> return child
                is ViewGroup -> child.findPrompt()?.let { return it }
            }
        }
        return null
    }

    @Test fun confirmedDiffIsUndoableFromANewGraph() = runBlocking {
        val first = AppGraph(context)
        val id = try {
            val flow = organizer(first)
            val review = flow.propose("Create a review event")
            assertTrue(first.events.listWithSummary().isEmpty())
            assertEquals(ChangeTransactionStore.Status.APPLIED, flow.apply(review).status)
            assertEquals("Quarterly review", first.events.listWithSummary().single().title)
            val token = vault.load(review.id) ?: error("Expected a recoverable credential")
            assertFalse(vaultDir.listFiles().orEmpty().any { it.readBytes().toString(Charsets.ISO_8859_1).contains(token) })
            review.id
        } finally {
            first.close()
        }
        val second = AppGraph(context)
        try {
            val packaged = androidx.test.platform.app.InstrumentationRegistry.getArguments()
                .getString("packagedPython") == "true"
            val flow = if (packaged) {
                context.assets.open("bootstrap-arm64-v8a.zip.sha256").use { assertTrue(it.read() != -1) }
                second.createOrganizer(object : LlmClient {
                    override suspend fun complete(system: String, user: String, timeoutMs: Long): String =
                        error("Undo must not call the model")
                }, vault)
            } else organizer(second)
            assertEquals(id, flow.latestUndo())
            assertEquals(ChangeTransactionStore.Status.ROLLED_BACK, flow.undo(id).status)
            assertTrue(second.events.listWithSummary().isEmpty())
            assertNull(flow.latestUndo())
        } finally {
            second.close()
        }
    }

    @Test fun kotlinRecurringOrganizerReviewsCancelsAppliesAndUndoes() = runBlocking {
        checkRecurringOrganizer(packaged = false)
    }

    @Test fun packagedTermuxRecurringOrganizerReviewsCancelsAppliesAndUndoes() = runBlocking {
        org.junit.Assume.assumeTrue(
            "Packaged Termux runtime required",
            androidx.test.platform.app.InstrumentationRegistry.getArguments().getString("packagedPython") == "true"
        )
        checkRecurringOrganizer(packaged = true)
    }

    private suspend fun checkRecurringOrganizer(packaged: Boolean) {
        val now = "2035-01-02T03:04:05.000Z"
        val past = "2035-01-01T03:04:05.000Z"
        val tomorrow = "2035-01-03T03:04:05.000Z"
        val later = "2099-01-01T00:00:00.000Z"
        val weekly = "FREQ=WEEKLY;BYDAY=WE"
        val daily = "FREQ=DAILY"
        val mergedTitle = "Combined meeting notes"
        val eventTitle = "Follow-up review"
        val graph = AppGraph(context, object : Clock {
            override fun now() = Instant.parse(now).toEpochMilli()
        })
        var taskForCleanup: Long? = null
        try {
            graph.ensureColdStart()
            val db = graph.helper.writableDatabase
            val oldEvent = graph.events.createManual("Current event", null, null, graph.clock.now())
            // Keep 40 effective rows alongside an expired, a completed, and a deleted row.
            val ids = (1..43).associateWith { number ->
                db.insertOrThrow("item", null, ContentValues().apply {
                    val type = when (number) {
                        3, 5 -> "schedule"
                        4, 6 -> "task"
                        else -> "memo"
                    }
                    put("title", "$type $number")
                    put("type", type)
                    val due = when (number) {
                        3, 4 -> past
                        5 -> "2000-01-01T03:04:05.000Z"
                        else -> later
                    }
                    put("due", due)
                    // These rows have explicit deadlines. The legacy due column alone
                    // does not supply a user-visible due date for a new item.
                    put("due_at", due)
                    put("created_at", due.coerceAtMost(past))
                    put("content", "Original content $number")
                    if (number == 3) {
                        put("next_occurrence", tomorrow)
                        put("rrule", weekly)
                    }
                    if (number == 4 || number == 5) {
                        put("event_id", oldEvent)
                        // The expired occurrence also predates the device clock used by the Kotlin writer.
                        put("next_occurrence", if (number == 4) now else "2000-01-02T03:04:05.000Z")
                        put("rrule", daily)
                    }
                    if (number == 6) put("done", 1)
                    if (number == 7) put("deleted_at", past)
                })
            }
            val task = ids.getValue(4)
            taskForCleanup = task
            val sources = listOf(ids.getValue(1), ids.getValue(2))
            val effectiveIds = (listOf(4, 3, 1, 2) + (8..43)).map(ids::getValue)

            fun assertProjection(rows: JSONArray) {
                assertEquals(effectiveIds, (0 until rows.length()).map { rows.getJSONObject(it).getLong("id") })
                val taskRow = rows.getJSONObject(0)
                assertEquals("TASK", taskRow.getString("type"))
                assertEquals(oldEvent, taskRow.getLong("event_id"))
                assertEquals(past, taskRow.getString("due"))
                assertEquals(now, taskRow.getString("next_occurrence"))
                assertEquals(daily, taskRow.getString("rrule"))
                val scheduleRow = rows.getJSONObject(1)
                assertEquals("SCHEDULE", scheduleRow.getString("type"))
                assertEquals(past, scheduleRow.getString("due"))
                assertEquals(tomorrow, scheduleRow.getString("next_occurrence"))
                assertEquals(weekly, scheduleRow.getString("rrule"))
                for (index in 2 until rows.length()) {
                    val memo = rows.getJSONObject(index)
                    assertEquals("MEMO", memo.getString("type"))
                    assertEquals(later, memo.getString("due"))
                    assertEquals(JSONObject.NULL, memo.get("next_occurrence"))
                    assertEquals(JSONObject.NULL, memo.get("rrule"))
                }
            }

            var rounds = 0
            val model = object : LlmClient {
                override suspend fun complete(system: String, user: String, timeoutMs: Long): String {
                    val request = JSONObject(user)
                    val observations = request.getJSONArray("observations")
                    val round = rounds++ % 5
                    assertEquals(round, observations.length())
                    fun result(index: Int, tool: String): JSONObject {
                        val observation = observations.getJSONObject(index)
                        assertEquals(tool, observation.getString("tool"))
                        return observation.getJSONObject("result")
                    }
                    return when (round) {
                        0 -> {
                            assertProjection(request.getJSONArray("effective_items"))
                            """{"tool":"query_effective_items","args":{}}"""
                        }
                        1 -> {
                            assertProjection(result(0, "query_effective_items").getJSONArray("items"))
                            """{"tool":"merge_items","args":{"ids":[${sources.joinToString(",")}],"title":"$mergedTitle"}}"""
                        }
                        2 -> {
                            assertTrue(result(1, "merge_items").getBoolean("staged"))
                            """{"tool":"create_event","args":{"title":"$eventTitle"}}"""
                        }
                        3 -> {
                            val ref = result(2, "create_event").getString("event_ref")
                            """{"tool":"attach_item","args":{"item_id":$task,"event_ref":"$ref"}}"""
                        }
                        else -> {
                            assertTrue(result(3, "attach_item").getBoolean("staged"))
                            """{"final":"preview-ready"}"""
                        }
                    }
                }
            }

            val pythonCalls = mutableListOf<String>()
            val flow = if (packaged) packagedRecurringOrganizer(graph, model, pythonCalls) else {
                OrganizeController(graph, model, vault,
                    pythonCreateEvent = null, pythonEventReader = null, pythonItemReader = null,
                    loadPythonTools = { null }, loadWriters = { null }, loadTransactions = { null })
            }
            val proposalScripts = listOf(
                "organize_effective_items.py", "organize_begin_transaction.py", "organize_effective_items.py",
                "organize_create_event.py", "organize_stage_operation.py",
                "organize_create_event.py", "organize_stage_operation.py",
                "organize_create_event.py", "organize_stage_operation.py"
            )
            fun assertPythonCalls(expected: List<String>) {
                assertEquals(if (packaged) expected else emptyList<String>(), pythonCalls.toList())
                pythonCalls.clear()
            }

            fun persistedIds() = db.rawQuery("SELECT id FROM item ORDER BY id", null).use { cursor ->
                buildList { while (cursor.moveToNext()) add(cursor.getLong(0)) }
            }
            val beforeItems = ids.values.map { checkNotNull(graph.items.get(it)) }
            val beforeEvent = checkNotNull(graph.events.get(oldEvent))
            fun assertOriginalRows() {
                assertEquals(ids.values.toList(), persistedIds())
                assertEquals(beforeItems, ids.values.map(graph.items::get))
                assertEquals(listOf(oldEvent), graph.events.listWithSummary().map { it.id })
                assertEquals(beforeEvent, graph.events.get(oldEvent))
                assertEquals(effectiveIds, graph.items.queryEffective(graph.clock.now()).map { it.id })
            }
            suspend fun propose(): OrganizeController.Review {
                val review = flow.propose("Merge meeting notes and move the recurring task into a new event")
                assertPythonCalls(proposalScripts)
                assertEquals(ChangeTransactionStore.Status.PROPOSED, graph.changeTransactions.status(review.id))
                val changes = review.changes.map { it.description }
                assertEquals(3, changes.size)
                assertTrue(changes[0].contains(mergedTitle))
                assertTrue(changes[1].contains(eventTitle))
                assertTrue(changes[2].contains("\"$eventTitle\" (new event)"))
                assertOriginalRows()
                return review
            }

            val cancelled = propose()
            assertEquals(ChangeTransactionStore.Status.ROLLED_BACK, flow.cancel(cancelled))
            assertPythonCalls(listOf("organize_rollback_transaction.py"))
            assertEquals(ChangeTransactionStore.Status.ROLLED_BACK, graph.changeTransactions.status(cancelled.id))
            assertOriginalRows()
            assertNull(flow.latestUndo())

            val confirmed = propose()
            assertNotEquals(cancelled.id, confirmed.id)
            assertEquals(10, rounds)
            assertEquals(ChangeTransactionStore.Status.APPLIED, flow.apply(confirmed).status)
            assertPythonCalls(listOf("organize_commit.py"))
            assertEquals(ChangeTransactionStore.Status.APPLIED, graph.changeTransactions.status(confirmed.id))
            val events = graph.events.listWithSummary()
            val created = events.single { it.id != oldEvent }
            assertEquals(eventTitle, created.title)
            assertEquals("active", created.status)
            assertEquals(1, created.itemCount)
            assertEquals(1, created.taskOpen)
            assertEquals("archived", events.single { it.id == oldEvent }.status)
            val effective = graph.items.queryEffective(graph.clock.now())
            val merged = effective.single { it.title == mergedTitle }
            assertEquals(ItemType.MEMO, merged.type)
            assertEquals(later, merged.due)
            val sourceIds = JSONObject(checkNotNull(merged.sourceItems)).getJSONArray("source_ids")
            assertEquals(sources, (0 until sourceIds.length()).map(sourceIds::getLong))
            assertEquals(ids.values.toList() + merged.id, persistedIds())
            assertEquals(effectiveIds.filterNot { it in sources } + merged.id, effective.map { it.id })
            assertEquals(beforeItems.map { item ->
                when (item.id) {
                    task -> item.copy(eventId = created.id)
                    in sources -> item.copy(mergedInto = merged.id)
                    else -> item
                }
            }, ids.values.map(graph.items::get))
            assertEquals(confirmed.id, flow.latestUndo())

            assertEquals(ChangeTransactionStore.Status.ROLLED_BACK, flow.undo(confirmed.id).status)
            assertPythonCalls(listOf("organize_undo.py"))
            assertEquals(ChangeTransactionStore.Status.ROLLED_BACK, graph.changeTransactions.status(confirmed.id))
            assertOriginalRows()
            assertNull(flow.latestUndo())
        } finally {
            taskForCleanup?.let { com.example.qqaihelper.reminder.ReminderScheduler(context).cancel(it) }
            graph.close()
        }
    }

    private fun packagedRecurringOrganizer(
        graph: AppGraph,
        model: LlmClient,
        calls: MutableList<String>
    ): OrganizeController {
        val root = File(vaultDir, "packaged")
        val scripts = BuiltInOrganizerScripts(File(root, "scripts"), context.assets).install().associateBy(File::getName)
        val effective = scripts.getValue("organize_effective_items.py")
        val visible = scripts.getValue("organize_list_items.py")
        val events = scripts.getValue("organize_list_events.py")
        val similar = scripts.getValue("organize_similar_items.py")
        val actual = checkNotNull(PackagedPythonRuntime(
            File(context.applicationInfo.nativeLibraryDir), File(root, "runtime"), context.assets::open
        ).open(scripts.values, largeReadScripts = listOf(effective, visible, events, similar))) {
            "Packaged organizer requires the APK's Python executable and bootstrap payload"
        }
        val recordingRunner = object : PythonRunner {
            override suspend fun run(argv: List<String>, timeoutMs: Long): PythonResult {
                val script = File(argv[1])
                assertEquals(scripts.getValue(script.name).absolutePath, script.absolutePath)
                val result = actual.run(argv, timeoutMs)
                assertTrue("Packaged ${script.name} must complete successfully",
                    result is PythonResult.Completed && result.exitCode == 0)
                calls += script.name
                return result
            }
        }
        val requests = File(root, "requests")
        return OrganizeController(graph, model, vault,
            loadPythonTools = {
                OrganizeController.PythonTools(
                    PythonCreateEventTool(scripts.getValue("organize_create_event.py"), recordingRunner),
                    PythonEventReader(events, graph.databaseFile, recordingRunner),
                    PythonItemReader(visible, effective, graph.databaseFile, recordingRunner, similar),
                    PythonStageOperation(scripts.getValue("organize_stage_operation.py"), recordingRunner)
                )
            },
            loadWriters = {
                OrganizeController.Writers(
                    PythonOrganizerWriter(scripts.getValue("organize_commit.py"), requests, recordingRunner),
                    PythonOrganizerWriter(scripts.getValue("organize_undo.py"), requests, recordingRunner)
                )
            },
            loadTransactions = {
                PythonBeginTransaction(scripts.getValue("organize_begin_transaction.py"),
                    scripts.getValue("organize_rollback_transaction.py"), recordingRunner)
            })
    }

    @Test fun packagedTermuxReadsFortyItemsAndSupportsReviewAndUndo() = runBlocking {
        org.junit.Assume.assumeTrue(
            androidx.test.platform.app.InstrumentationRegistry.getArguments().getString("packagedPython") == "true"
        )
        // A missing payload must fail this opt-in test, not exercise the Kotlin fallback.
        context.assets.open("bootstrap-arm64-v8a.zip.sha256").use { assertTrue(it.read() != -1) }
        val now = "2035-01-02T03:04:05.000Z"
        val graph = AppGraph(context, object : com.example.qqaihelper.data.Clock {
            override fun now() = java.time.Instant.parse(now).toEpochMilli()
        })
        try {
            val db = graph.helper.writableDatabase
            val ids = (1..40).map { index ->
                db.compileStatement(
                    "INSERT INTO item(title,type,due,created_at) VALUES(?,?,'2099-01-01T00:00:00.000Z','2026-01-01T00:00:00.000Z')"
                ).use {
                    it.bindString(1, when (index) {
                        1, 3 -> "项目会议"
                        2 -> "项目会议纪要"
                        // ASCII-escaped by Python: the effective projection exceeds 64 KiB.
                        else -> "Memo-$index-${"长".repeat(350)}"
                    })
                    it.bindString(2, when (index) {
                        4 -> "schedule"
                        5 -> "task"
                        else -> "memo"
                    })
                    it.executeInsert()
                }
            }
            val taskId = ids[4]
            var rounds = 0
            val model = object : LlmClient {
                override suspend fun complete(system: String, user: String, timeoutMs: Long): String = when (++rounds) {
                    1 -> {
                        val initial = org.json.JSONObject(user).getJSONArray("effective_items")
                        assertEquals(ids, (0 until initial.length()).map { initial.getJSONObject(it).getLong("id") })
                        """{"tool":"query_effective_items","args":{}}"""
                    }
                    2 -> {
                        val rows = org.json.JSONObject(user).getJSONArray("observations").getJSONObject(0)
                            .getJSONObject("result").getJSONArray("items")
                        assertEquals(ids, (0 until rows.length()).map { rows.getJSONObject(it).getLong("id") })
                        """{"tool":"get_similar_items","args":{"item_id":${ids.first()}}}"""
                    }
                    3 -> {
                        val observation = org.json.JSONObject(user).getJSONArray("observations").getJSONObject(1)
                        assertEquals("get_similar_items", observation.getString("tool"))
                        val rows = observation.getJSONObject("result").getJSONArray("items")
                        assertEquals(listOf(ids[2], ids[1]), (0 until rows.length()).map { rows.getJSONObject(it).getLong("id") })
                        """{"tool":"create_event","args":{"title":"Review 40 memos"}}"""
                    }
                    4 -> {
                        val created = org.json.JSONObject(user).getJSONArray("observations").getJSONObject(2)
                            .getJSONObject("result").getString("event_ref")
                        org.json.JSONObject().put("tool", "attach_item").put("args", org.json.JSONObject()
                            .put("item_id", taskId).put("event_ref", created)).toString()
                    }
                    5 -> """{"final":"preview-ready"}"""
                    else -> error("Unexpected model round")
                }
            }
            val flow = graph.createOrganizer(model)
            val before = graph.items.queryEffective(graph.clock.now())
            val review = flow.propose("Create a review event for the effective memos")
            assertEquals(5, rounds)
            assertEquals(2, review.changes.size)
            assertTrue(review.changes.first().description.contains("Review 40 memos"))
            assertEquals(before, graph.items.queryEffective(graph.clock.now()))
            // The private staging script must be installed as part of the production runner's allowlist.
            assertTrue(context.noBackupFilesDir.resolve("organizer-scripts/organize_stage_operation.py").isFile)
            db.rawQuery("SELECT seq, forward_args FROM change_operation WHERE transaction_id=?", arrayOf(review.id)).use {
                assertTrue(it.moveToFirst())
                assertEquals(1, it.getInt(0))
                assertEquals("Review 40 memos", org.json.JSONObject(it.getString(1)).getString("title"))
                assertTrue(it.moveToNext())
                assertEquals(2, it.getInt(0))
                assertEquals(taskId, org.json.JSONObject(it.getString(1)).getLong("itemId"))
                assertFalse(it.moveToNext())
            }
            assertTrue(graph.events.listWithSummary().isEmpty())
            assertEquals(ChangeTransactionStore.Status.APPLIED, flow.apply(review).status)
            assertEquals("Review 40 memos", graph.events.listWithSummary().single().title)
            assertTrue(graph.items.get(taskId)?.eventId != null)
            assertTrue(ids.filterNot { it == taskId }.all { graph.items.get(it)?.eventId == null })
            fun generation(): String = db.rawQuery(
                "SELECT generation FROM reminder_recovery WHERE item_id=?", arrayOf(taskId.toString())
            ).use { cursor -> assertTrue(cursor.moveToFirst()); cursor.getString(0) }
            val appliedGeneration = generation()
            assertEquals(ChangeTransactionStore.Status.ROLLED_BACK, flow.undo(review.id).status)
            assertTrue(appliedGeneration != generation())
            db.rawQuery("SELECT trigger_at FROM reminder WHERE item_id=?", arrayOf(taskId.toString())).use {
                assertTrue(it.moveToFirst())
                assertEquals("2099-01-01T00:00:00.000Z", it.getString(0))
            }
            try {
                assertTrue(com.example.qqaihelper.reminder.ReminderRecoveryWorker.drain(context, graph.helper))
                assertFalse(com.example.qqaihelper.reminder.ReminderRecoveryStore.hasPending(db))
            } finally {
                com.example.qqaihelper.reminder.ReminderScheduler(context).cancel(taskId)
            }
            assertTrue(graph.events.listWithSummary().isEmpty())
            assertEquals(before, graph.items.queryEffective(graph.clock.now()))
            db.rawQuery("SELECT applied_at, rolled_back_at FROM change_transaction WHERE id=?", arrayOf(review.id)).use {
                assertTrue(it.moveToFirst())
                assertEquals(now, it.getString(0))
                assertEquals(now, it.getString(1))
            }
        } finally {
            graph.close()
        }
    }

    @Test fun packagedTermuxCancelsPreviewWithAppClockWithoutChangingSchedule() = runBlocking {
        org.junit.Assume.assumeTrue(
            androidx.test.platform.app.InstrumentationRegistry.getArguments().getString("packagedPython") == "true"
        )
        context.assets.open("bootstrap-arm64-v8a.zip.sha256").use { assertTrue(it.read() != -1) }
        val now = "2035-01-02T03:04:05.000Z"
        val graph = AppGraph(context, object : com.example.qqaihelper.data.Clock {
            override fun now() = java.time.Instant.parse(now).toEpochMilli()
        })
        try {
            var rounds = 0
            val flow = graph.createOrganizer(object : LlmClient {
                override suspend fun complete(system: String, user: String, timeoutMs: Long): String =
                    if (++rounds == 1) """{"tool":"create_event","args":{"title":"Cancelled review"}}"""
                    else """{"final":"preview-ready"}"""
            })
            val review = flow.propose("Create a review event")
            assertEquals(1, review.changes.size)
            assertEquals(ChangeTransactionStore.Status.ROLLED_BACK, flow.cancel(review))
            assertEquals(ChangeTransactionStore.Status.STALE, flow.cancel(review))
            graph.helper.readableDatabase.rawQuery(
                "SELECT rolled_back_at FROM change_transaction WHERE id=?", arrayOf(review.id)
            ).use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals(now, cursor.getString(0))
            }
            assertTrue(graph.events.listWithSummary().isEmpty())
        } finally {
            graph.close()
        }
    }

    @Test fun deleteItemsStagesBothRowsAndSupportsUndo() = runBlocking {
        val graph = AppGraph(context)
        try {
            val db = graph.helper.writableDatabase
            val ids = List(2) { index ->
                db.compileStatement("INSERT INTO item(title,type,due,created_at) VALUES(?,'memo','2099-01-01T00:00:00.000Z','2026-01-01T00:00:00.000Z')").use {
                    it.bindString(1, "Memo $index")
                    it.executeInsert()
                }
            }
            val flow = organizer(graph, toolCall = """{"tool":"delete_items","args":{"ids":[${ids.joinToString(",")}]}}""")
            val review = flow.propose("Remove these memos")
            assertEquals(2, review.changes.size)
            ids.forEach { assertNull(checkNotNull(graph.items.get(it)).deletedAt) }
            assertEquals(ChangeTransactionStore.Status.APPLIED, flow.apply(review).status)
            ids.forEach { assertTrue(checkNotNull(graph.items.get(it)).deletedAt != null) }
            assertEquals(ChangeTransactionStore.Status.ROLLED_BACK, flow.undo(review.id).status)
            ids.forEach { assertNull(checkNotNull(graph.items.get(it)).deletedAt) }
        } finally {
            graph.close()
        }
    }

    @Test fun mergeItemsPreservesSourcesAndRestoresThemOnUndo() = runBlocking {
        val graph = AppGraph(context)
        try {
            val ids = listOf("First memo", "Second memo").map { title ->
                graph.helper.writableDatabase.compileStatement(
                    "INSERT INTO item(title,type,due,created_at,content) VALUES(?,'memo','2099-01-01T00:00:00.000Z','2026-01-01T00:00:00.000Z',?)"
                ).use {
                    it.bindString(1, title)
                    it.bindString(2, title)
                    it.executeInsert()
                }
            }
            val flow = organizer(graph, toolCall = """{"tool":"merge_items","args":{"ids":[${ids.joinToString(",")}],"title":"Combined memos"}}""")
            val review = flow.propose("Merge the two memos")
            val now = graph.clock.now()
            assertEquals(ids, graph.items.queryEffective(now).map { it.id })
            assertEquals(ChangeTransactionStore.Status.APPLIED, flow.apply(review).status)
            val merged = graph.items.queryEffective(now).single()
            assertEquals("Combined memos", merged.title)
            assertEquals("2099-01-01T00:00:00.000Z", merged.due)
            val sourceIds = org.json.JSONObject(checkNotNull(merged.sourceItems)).getJSONArray("source_ids")
            assertEquals(ids, (0 until sourceIds.length()).map { sourceIds.getLong(it) })
            assertEquals(listOf("First memo", "Second memo"), ids.map { graph.items.get(it)?.content })
            assertEquals(ChangeTransactionStore.Status.ROLLED_BACK, flow.undo(review.id).status)
            assertEquals(ids, graph.items.queryEffective(now).map { it.id })
        } finally {
            graph.close()
        }
    }

    @Test fun eventListingUsesConfiguredPythonReader() = runBlocking {
        val graph = AppGraph(context)
        try {
            val script = File(vaultDir, "organize_list_events.py")
            val database = context.getDatabasePath(ScheduleDbHelper.DATABASE_NAME)
            var calls = 0
            val reader = PythonEventReader(script, database, object : PythonRunner {
                override suspend fun run(argv: List<String>, timeoutMs: Long): PythonResult {
                    assertEquals(listOf("python3", script.absolutePath, database.absolutePath), argv)
                    calls++
                    return PythonResult.Completed(0,
                        """{"ok":true,"events":[{"id":42,"title":"Trip","status":"active","item_count":1,"schedule_count":0,"task_count":1,"task_done":0,"task_open":1}]}""", "")
                }
            })
            val tools = com.example.qqaihelper.ui.OrganizeProposalTools(
                graph, DefaultAgentPermission(), pythonEventReader = reader
            )
            val result = tools.dispatch("unused-for-reads", "list_events", org.json.JSONObject())
            assertEquals(1, calls)
            assertEquals(42L, result.getJSONArray("events").getJSONObject(0).getLong("id"))
            assertFalse(result.has("ok"))
            assertTrue(graph.events.listWithSummary().isEmpty())
        } finally {
            graph.close()
        }
    }

    @Test fun itemQueriesUseFixedScriptsAndApplicationClock() = runBlocking {
        val graph = AppGraph(context, object : com.example.qqaihelper.data.Clock {
            override fun now() = 0L
        })
        try {
            val visible = File(vaultDir, "organize_list_items.py")
            val effective = File(vaultDir, "organize_effective_items.py")
            val database = context.getDatabasePath(ScheduleDbHelper.DATABASE_NAME)
            val calls = mutableListOf<List<String>>()
            val reader = PythonItemReader(visible, effective, database, object : PythonRunner {
                override suspend fun run(argv: List<String>, timeoutMs: Long): PythonResult {
                    calls.add(argv)
                    assertEquals(5_000L, timeoutMs)
                    val row = org.json.JSONObject(
                        """{"id":42,"title":"Pack","event_id":null,"due":"2099-01-01T00:00:00.000Z","type":"TASK","done":false}"""
                    )
                    if (argv[1] == effective.absolutePath) {
                        row.put("next_occurrence", org.json.JSONObject.NULL)
                        row.put("rrule", org.json.JSONObject.NULL)
                    }
                    return PythonResult.Completed(0, org.json.JSONObject().put("ok", true)
                        .put("items", org.json.JSONArray().put(row)).toString(), "")
                }
            })
            val tools = com.example.qqaihelper.ui.OrganizeProposalTools(
                graph, DefaultAgentPermission(), pythonItemReader = reader
            )
            val filters = org.json.JSONObject("""{"event_id":null,"done":false}""")
            val listed = tools.dispatch("unused-for-reads", "list_items", filters)
            val active = tools.dispatch("unused-for-reads", "query_effective_items", org.json.JSONObject())
            assertEquals(listOf(
                listOf("python3", visible.absolutePath, database.absolutePath, filters.toString()),
                listOf("python3", effective.absolutePath, database.absolutePath, "1970-01-01T00:00:00.000Z")
            ), calls)
            assertEquals(42L, listed.getJSONArray("items").getJSONObject(0).getLong("id"))
            val activeRow = active.getJSONArray("items").getJSONObject(0)
            assertTrue(activeRow.has("next_occurrence") && activeRow.isNull("next_occurrence"))
            assertTrue(activeRow.has("rrule") && activeRow.isNull("rrule"))
            activeRow.remove("next_occurrence")
            activeRow.remove("rrule")
            assertEquals(listed.toString(), active.toString())
            assertFalse(active.has("ok"))
        } finally {
            graph.close()
        }
    }

    @Test fun eventListingIncludesChildCountsWithoutChangingRows() = runBlocking {
        val graph = AppGraph(context)
        try {
            val db = graph.helper.writableDatabase
            val eventId = db.compileStatement("INSERT INTO event(title,created_at) VALUES('Trip','2026-01-01T00:00:00.000Z')").use { it.executeInsert() }
            db.execSQL("INSERT INTO item(event_id,title,type,due,created_at) VALUES(?,'Pack','task','2099-01-01T00:00:00.000Z','2026-01-01T00:00:00.000Z')", arrayOf(eventId))
            val tools = com.example.qqaihelper.ui.OrganizeProposalTools(graph, DefaultAgentPermission())
            val result = tools.dispatch("unused-for-reads", "list_events", org.json.JSONObject())
                .getJSONArray("events").getJSONObject(0)
            assertEquals(eventId, result.getLong("id"))
            assertEquals(1, result.getInt("item_count"))
            assertEquals(1, result.getInt("task_open"))
            assertEquals(0, result.getInt("task_done"))
            assertEquals(0, result.getInt("schedule_count"))
            assertEquals(1, graph.events.listWithSummary().single().itemCount)
        } finally {
            graph.close()
        }
    }

    @Test fun kotlinEffectiveItemsExposeOriginalDueAndRecurrence() = runBlocking {
        val graph = AppGraph(context, object : com.example.qqaihelper.data.Clock {
            override fun now() = java.time.Instant.parse("2026-12-09T00:00:00Z").toEpochMilli()
        })
        try {
            val db = graph.helper.writableDatabase
            val due = "2026-12-07T08:00:00.000Z"
            val next = "2026-12-14T08:00:00.000Z"
            db.execSQL(
                "INSERT INTO item(title,type,due,next_occurrence,rrule,created_at) VALUES('Weekly','schedule',?,?,?,?)",
                arrayOf(due, next, "FREQ=WEEKLY", due),
            )
            val tools = com.example.qqaihelper.ui.OrganizeProposalTools(graph, DefaultAgentPermission())
            val row = tools.readEffectiveItems().getJSONArray("items").getJSONObject(0)
            assertEquals("Weekly", row.getString("title"))
            assertEquals(due, row.getString("due"))
            assertEquals(next, row.optString("next_occurrence"))
            assertEquals("FREQ=WEEKLY", row.optString("rrule"))
        } finally {
            graph.close()
        }
    }

    @Test fun listItemsFiltersVisibleHistoryWithoutChangingEffectiveQuery() = runBlocking {
        val graph = AppGraph(context)
        try {
            val db = graph.helper.writableDatabase
            val eventId = db.compileStatement(
                "INSERT INTO event(title,created_at) VALUES('Trip','2026-01-01T00:00:00.000Z')"
            ).use { it.executeInsert() }
            fun add(title: String, type: String, done: Int, event: Long?, deletedAt: String? = null) {
                db.execSQL(
                    "INSERT INTO item(event_id,title,type,done,due,created_at,deleted_at) VALUES(?,?,?,?,'2099-01-01T00:00:00.000Z','2026-01-01T00:00:00.000Z',?)",
                    arrayOf(event, title, type, done, deletedAt)
                )
            }
            add("Completed task", "task", 1, eventId)
            add("Open task", "task", 0, eventId)
            add("Completed memo", "memo", 1, eventId)
            add("Ungrouped task", "task", 1, null)
            add("Deleted task", "task", 1, eventId, "2026-01-01T00:00:00.000Z")
            val tools = com.example.qqaihelper.ui.OrganizeProposalTools(graph, DefaultAgentPermission())
            suspend fun titles(tool: String, args: String): List<String> {
                val rows = tools.dispatch("unused-for-reads", tool, org.json.JSONObject(args)).getJSONArray("items")
                return (0 until rows.length()).map { rows.getJSONObject(it).getString("title") }
            }
            assertEquals(listOf("Completed task"), titles("list_items", """{"event_id":$eventId,"type":"task","done":true}"""))
            assertEquals(listOf("Ungrouped task"), titles("list_items", """{"event_id":null}"""))
            assertEquals(listOf("Open task"), titles("query_effective_items", "{}"))
        } finally {
            graph.close()
        }
    }

    @Test fun similarItemsRanksVisibleCandidatesWithoutMutatingThem() = runBlocking {
        val graph = AppGraph(context)
        try {
            val db = graph.helper.writableDatabase
            fun add(title: String, due: String, content: String, deletedAt: String? = null): Long =
                db.compileStatement("INSERT INTO item(title,type,due,content,created_at,deleted_at) VALUES(?,'memo',?,?,'2026-01-01T00:00:00.000Z',?)").use {
                    it.bindString(1, title)
                    it.bindString(2, due)
                    it.bindString(3, content)
                    if (deletedAt == null) it.bindNull(4) else it.bindString(4, deletedAt)
                    it.executeInsert()
                }
            val date = "2099-01-01T00:00:00.000Z"
            val source = add("Team planning", date, "roadmap budget")
            val far = add("Team planning", "2099-04-01T00:00:00.000Z", "roadmap budget")
            val near = add("TEAM planning", date, "roadmap budget")
            val keyword = add("Budget discussion", date, "roadmap budget")
            val unrelated = add("Dinner", date, "menu")
            add("Team planning", date, "roadmap budget", date)
            val tools = com.example.qqaihelper.ui.OrganizeProposalTools(graph, DefaultAgentPermission())
            val before = graph.items.listVisible(null, false, null, null)
            val rows = tools.dispatch("unused-for-reads", "get_similar_items", org.json.JSONObject().put("item_id", source))
                .getJSONArray("items")
            val ids = (0 until rows.length()).map { rows.getJSONObject(it).getLong("id") }
            assertEquals(listOf(near, far, keyword), ids)
            assertFalse(unrelated in ids)
            assertEquals(before, graph.items.listVisible(null, false, null, null))
        } finally {
            graph.close()
        }
    }

    @Test fun mergeEventsPreservesOriginalMembershipAndSupportsUndo() = runBlocking {
        val graph = AppGraph(context)
        try {
            val db = graph.helper.writableDatabase
            val sourceIds = listOf("Interview", "Application").map { title ->
                db.compileStatement("INSERT INTO event(title,created_at) VALUES(?,'2026-01-01T00:00:00.000Z')").use {
                    it.bindString(1, title)
                    it.executeInsert()
                }
            }
            sourceIds.forEach { id ->
                db.execSQL("INSERT INTO item(event_id,title,type,due,created_at) VALUES(?,'Follow up','memo','2099-01-01T00:00:00.000Z','2026-01-01T00:00:00.000Z')", arrayOf(id))
            }
            val flow = organizer(graph, toolCall = """{"tool":"merge_events","args":{"ids":[${sourceIds.joinToString(",")}],"title":"Job search"}}""")
            val review = flow.propose("Combine these related events")
            val now = graph.clock.now()
            val original = graph.items.queryEffective(now).associate { it.id to it.eventId }
            assertEquals(sourceIds.toSet(), original.values.toSet())
            assertTrue(review.changes.single().description.contains("Interview"))
            assertEquals(ChangeTransactionStore.Status.APPLIED, flow.apply(review).status)
            val merged = graph.events.listWithSummary().single { it.status == "active" }
            assertEquals("Job search", merged.title)
            assertEquals(2, merged.itemCount)
            assertEquals(setOf(merged.id), graph.items.queryEffective(now).map { it.eventId }.toSet())
            val provenance = db.rawQuery("SELECT merged_from FROM event WHERE id=?", arrayOf(merged.id.toString())).use {
                assertTrue(it.moveToFirst())
                org.json.JSONArray(it.getString(0))
            }
            assertEquals(sourceIds, (0 until provenance.length()).map { provenance.getJSONObject(it).getLong("id") })
            assertEquals(ChangeTransactionStore.Status.ROLLED_BACK, flow.undo(review.id).status)
            assertEquals(original, graph.items.queryEffective(now).associate { it.id to it.eventId })
            assertEquals(sourceIds.toSet(), graph.events.listWithSummary().map { it.id }.toSet())
        } finally {
            graph.close()
        }
    }

    @Test fun splitEventRestoresMembershipAndCanBeUndone() = runBlocking {
        val graph = AppGraph(context)
        try {
            val db = graph.helper.writableDatabase
            val now = graph.clock.now()
            val sourceIds = listOf("Interview", "Application").map { title ->
                db.compileStatement("INSERT INTO event(title,created_at) VALUES(?,'2026-01-01T00:00:00.000Z')").use {
                    it.bindString(1, title)
                    it.executeInsert()
                }
            }
            sourceIds.forEach { id ->
                db.execSQL("INSERT INTO item(event_id,title,type,due,created_at) VALUES(?,'Follow up','memo','2099-01-01T00:00:00.000Z','2026-01-01T00:00:00.000Z')", arrayOf(id))
            }
            fun membership() = graph.items.queryEffective(now).associate { it.id to it.eventId }
            val original = membership()
            val merger = organizer(graph, toolCall = """{"tool":"merge_events","args":{"ids":[${sourceIds.joinToString(",")}],"title":"Job search"}}""")
            assertEquals(ChangeTransactionStore.Status.APPLIED, merger.apply(merger.propose("Merge events")).status)
            val merged = graph.events.listWithSummary().single { it.status == "active" }
            val mergedMembership = membership()
            val splitter = organizer(graph, toolCall = """{"tool":"split_event","args":{"event_id":${merged.id}}}""")
            val review = splitter.propose("Restore the original events")
            assertEquals(mergedMembership, membership())
            assertTrue(review.changes.single().description.contains("Interview"))
            assertEquals(ChangeTransactionStore.Status.APPLIED, splitter.apply(review).status)
            assertEquals(original, membership())
            assertEquals("archived", graph.events.get(merged.id)?.status)
            assertEquals(ChangeTransactionStore.Status.ROLLED_BACK, splitter.undo(review.id).status)
            assertEquals(mergedMembership, membership())
        } finally {
            graph.close()
        }
    }

    @Test fun pythonEventProposalUsesTheSameReviewAndUndoBoundary() = runBlocking {
        val graph = AppGraph(context)
        try {
            val script = File(vaultDir, "organize_create_event.py")
            var calls = 0
            val tool = PythonCreateEventTool(script, object : PythonRunner {
                override suspend fun run(argv: List<String>, timeoutMs: Long): PythonResult {
                    assertEquals(listOf("python3", script.absolutePath, """{"title":"Quarterly review"}"""), argv)
                    calls++
                    return PythonResult.Completed(0,
                        """{"ok":true,"operation":{"kind":"create_event","title":"Quarterly review"}}""", "")
                }
            })
            val flow = organizer(graph, runs = 2, pythonCreateEvent = tool)
            val cancelled = flow.propose("Create and then discard the review")
            assertTrue(cancelled.changes.single().description.contains("Quarterly review"))
            assertTrue(graph.events.listWithSummary().isEmpty())
            assertEquals(ChangeTransactionStore.Status.ROLLED_BACK, flow.cancel(cancelled))
            assertTrue(graph.events.listWithSummary().isEmpty())

            val confirmed = flow.propose("Create the review")
            assertTrue(graph.events.listWithSummary().isEmpty())
            assertEquals(2, calls)
            assertEquals(ChangeTransactionStore.Status.APPLIED, flow.apply(confirmed).status)
            assertEquals("Quarterly review", graph.events.listWithSummary().single().title)
            assertEquals(ChangeTransactionStore.Status.ROLLED_BACK, flow.undo(confirmed.id).status)
            assertTrue(graph.events.listWithSummary().isEmpty())
        } finally {
            graph.close()
        }
    }

    @Test fun modelCannotCommitAfterStagingAnEvent() = runBlocking {
        val graph = AppGraph(context)
        try {
            val create = """{"tool":"create_event","args":{"title":"Quarterly review"}}"""
            val replies = ArrayDeque(listOf(
                create,
                """{"tool":"commit_transaction","args":{}}""",
                create,
                """{"final":"preview-ready"}"""
            ))
            val flow = OrganizeController(graph, object : LlmClient {
                override suspend fun complete(system: String, user: String, timeoutMs: Long): String =
                    replies.removeFirst()
            }, vault)

            val failure = runCatching { flow.propose("Create a review event") }.exceptionOrNull()
            assertTrue(failure is AgentPermissionDenied)
            assertTrue(graph.events.listWithSummary().isEmpty())
            assertNull(flow.latestUndo())
            graph.helper.readableDatabase.rawQuery("SELECT status FROM change_transaction", null).use {
                assertTrue(it.moveToFirst())
                assertEquals("rolled_back", it.getString(0))
                assertFalse(it.moveToNext())
            }

            val review = flow.propose("Create a review event")
            assertEquals(1, review.changes.size)
            assertTrue(graph.events.listWithSummary().isEmpty())
            assertEquals(ChangeTransactionStore.Status.APPLIED, flow.apply(review).status)
            assertEquals("Quarterly review", graph.events.listWithSummary().single().title)
        } finally {
            graph.close()
        }
    }

    @Test fun mismatchedPythonReplyRollsBackPreviouslyStagedChanges() = runBlocking {
        val graph = AppGraph(context)
        try {
            val script = File(vaultDir, "organize_create_event.py")
            var calls = 0
            val tool = PythonCreateEventTool(script, object : PythonRunner {
                override suspend fun run(argv: List<String>, timeoutMs: Long): PythonResult {
                    val title = if (++calls == 2) "Unrequested event" else "Quarterly review"
                    return PythonResult.Completed(0,
                        """{"ok":true,"operation":{"kind":"create_event","title":"$title"}}""", "")
                }
            })
            val create = """{"tool":"create_event","args":{"title":"Quarterly review"}}"""
            val replies = ArrayDeque(listOf(create, create, create, """{"final":"preview-ready"}"""))
            val flow = OrganizeController(graph, object : LlmClient {
                override suspend fun complete(system: String, user: String, timeoutMs: Long) = replies.removeFirst()
            }, vault, pythonCreateEvent = tool)

            val failure = runCatching { flow.propose("Create two events") }.exceptionOrNull()
            assertTrue(failure is AgentLoopFailure)
            assertEquals(2, calls)
            assertTrue(graph.events.listWithSummary().isEmpty())
            graph.helper.readableDatabase.rawQuery("SELECT status FROM change_transaction", null).use {
                assertTrue(it.moveToFirst())
                assertEquals("rolled_back", it.getString(0))
                assertFalse(it.moveToNext())
            }
            assertNull(flow.latestUndo())

            val retry = flow.propose("Create one event")
            assertEquals(1, retry.changes.size)
            assertEquals(ChangeTransactionStore.Status.APPLIED, flow.apply(retry).status)
            assertEquals("Quarterly review", graph.events.listWithSummary().single().title)
        } finally {
            graph.close()
        }
    }

    @Test fun configuredPythonReadsReachNextModelRoundBeforePreview() = runBlocking {
        val graph = AppGraph(context)
        try {
            val listScript = File(vaultDir, "organize_list_items.py")
            val effectiveScript = File(vaultDir, "organize_effective_items.py")
            val database = context.getDatabasePath(ScheduleDbHelper.DATABASE_NAME)
            val reader = PythonItemReader(listScript, effectiveScript, database, object : PythonRunner {
                override suspend fun run(argv: List<String>, timeoutMs: Long): PythonResult {
                    assertEquals(effectiveScript.absolutePath, argv[1])
                    return PythonResult.Completed(0,
                        """{"ok":true,"items":[{"id":42,"title":"Pack for trip","event_id":null,"due":"2099-01-01T00:00:00.000Z","type":"TASK","done":false,"next_occurrence":"2099-01-08T00:00:00.000Z","rrule":"FREQ=WEEKLY"}]}""", "")
                }
            })
            var calls = 0
            val flow = OrganizeController(graph, object : LlmClient {
                override suspend fun complete(system: String, user: String, timeoutMs: Long): String =
                    when (++calls) {
                        1 -> {
                            val initial = org.json.JSONObject(user).getJSONArray("effective_items")
                            assertEquals(42L, initial.getJSONObject(0).getLong("id"))
                            """{"tool":"query_effective_items","args":{}}"""
                        }
                        2 -> {
                            val observed = org.json.JSONObject(user).getJSONArray("observations")
                                .getJSONObject(0).getJSONObject("result").getJSONArray("items")
                            val row = observed.getJSONObject(0)
                            assertEquals("Pack for trip", row.getString("title"))
                            assertEquals("2099-01-08T00:00:00.000Z", row.getString("next_occurrence"))
                            assertEquals("FREQ=WEEKLY", row.getString("rrule"))
                            """{"tool":"create_event","args":{"title":"Trip"}}"""
                        }
                        3 -> """{"final":"preview-ready"}"""
                        else -> error("Unexpected model call")
                    }
            }, vault, pythonItemReader = reader)
            val preview = flow.propose("Group travel preparations")
            assertEquals(3, calls)
            assertEquals(1, preview.changes.size)
            assertTrue(graph.events.listWithSummary().isEmpty())
            assertEquals(ChangeTransactionStore.Status.APPLIED, flow.apply(preview).status)
            assertEquals("Trip", graph.events.listWithSummary().single().title)
        } finally {
            graph.close()
        }
    }


    @Test fun lostBeginAcknowledgementCleansExactRequestAndNextBeginWorks() = runBlocking {
        org.junit.Assume.assumeTrue(
            "Packaged Python runtime required",
            androidx.test.platform.app.InstrumentationRegistry.getArguments().getString("packagedPython") == "true"
        )
        val graph = AppGraph(context)
        val runtimeRoot = File(context.noBackupFilesDir, "organizer-runtime-${UUID.randomUUID()}")
        try {
            // Seed after cold-start recovery, which intentionally rolls back persisted proposals.
            graph.ensureColdStart()
            val unrelatedId = UUID.randomUUID().toString()
            val unrelatedLifecycle = UUID.randomUUID().toString()
            graph.helper.writableDatabase.execSQL(
                "INSERT INTO change_transaction(id,status,created_at,kind,lifecycle_id) VALUES(?, 'proposed', ?, 'organizer', ?)",
                arrayOf(unrelatedId, graph.isoNow(), unrelatedLifecycle)
            )
            val scripts = BuiltInOrganizerScripts(File(context.noBackupFilesDir, "organizer-scripts"), context.assets)
                .install().associateBy(File::getName)
            val beginScript = scripts.getValue("organize_begin_transaction.py")
            val runner = checkNotNull(PackagedPythonRuntime(
                File(context.applicationInfo.nativeLibraryDir), File(runtimeRoot, "runtime"), context.assets::open
            ).open(scripts.values))
            var lostBeginId: String? = null
            var dropped = false
            val faultRunner = object : PythonRunner {
                override suspend fun run(argv: List<String>, timeoutMs: Long): PythonResult {
                    val isBegin = argv.getOrNull(1) == beginScript.absolutePath
                    val actual = runner.run(argv, timeoutMs)
                    if (!dropped && isBegin) {
                        assertTrue(actual is PythonResult.Completed && actual.exitCode == 0)
                        val transactionId = argv[3]
                        lostBeginId = transactionId
                        graph.helper.readableDatabase.rawQuery(
                            "SELECT status,kind,lifecycle_id FROM change_transaction WHERE id=?", arrayOf(transactionId)
                        ).use {
                            assertTrue("begin row must be committed before its acknowledgement is dropped", it.moveToFirst())
                            assertEquals("proposed", it.getString(0))
                            assertEquals("organizer", it.getString(1))
                            assertEquals(argv[4], it.getString(2))
                        }
                        dropped = true
                        return PythonResult.TimedOut
                    }
                    return actual
                }
            }
            val transactions = PythonBeginTransaction(beginScript,
                scripts.getValue("organize_rollback_transaction.py"), faultRunner)
            val replies = ArrayDeque(listOf(
                """{"tool":"create_event","args":{"title":"Quarterly review"}}""",
                """{"final":"preview-ready"}"""
            ))
            val flow = OrganizeController(graph, object : LlmClient {
                override suspend fun complete(system: String, user: String, timeoutMs: Long): String = replies.removeFirst()
            }, vault, loadTransactions = { transactions })
            assertTrue(runCatching { flow.propose("lost ack") }.exceptionOrNull() is AgentLoopFailure)
            assertTrue(dropped)
            val targetId = requireNotNull(lostBeginId)
            graph.helper.readableDatabase.rawQuery(
                "SELECT status,kind,lifecycle_id FROM change_transaction WHERE id=?", arrayOf(targetId)
            ).use {
                assertTrue(it.moveToFirst())
                assertEquals("rolled_back", it.getString(0))
                assertEquals("organizer", it.getString(1))
            }
            graph.helper.readableDatabase.rawQuery(
                "SELECT COUNT(*) FROM change_operation WHERE transaction_id=?", arrayOf(targetId)
            ).use { assertTrue(it.moveToFirst()); assertEquals(0, it.getInt(0)) }
            graph.helper.readableDatabase.rawQuery(
                "SELECT status FROM change_transaction WHERE id=?", arrayOf(unrelatedId)
            ).use { assertTrue(it.moveToFirst()); assertEquals("proposed", it.getString(0)) }
            val next = flow.propose("next proposal")
            assertEquals(1, next.changes.size)
            assertEquals(ChangeTransactionStore.Status.ROLLED_BACK, flow.cancel(next))
        } finally {
            graph.close()
            runtimeRoot.deleteRecursively()
        }
    }

    @Test fun lostRollbackAcknowledgementStillCancelsPreviewAndAllowsNextProposal() = runBlocking {
        checkRollbackTimeout(afterWrite = true)
    }

    @Test fun rollbackTimeoutBeforeWritePreservesPreviewAndAllowsRetry() = runBlocking {
        checkRollbackTimeout(afterWrite = false)
    }

    private suspend fun checkRollbackTimeout(afterWrite: Boolean) {
        org.junit.Assume.assumeTrue(
            "Packaged Python runtime required",
            androidx.test.platform.app.InstrumentationRegistry.getArguments().getString("packagedPython") == "true"
        )
        val graph = AppGraph(context)
        val runtimeRoot = File(context.noBackupFilesDir, "organizer-runtime-${UUID.randomUUID()}")
        try {
            graph.ensureColdStart()
            val scripts = BuiltInOrganizerScripts(File(runtimeRoot, "scripts"), context.assets)
                .install().associateBy(File::getName)
            val begin = scripts.getValue("organize_begin_transaction.py")
            val rollback = scripts.getValue("organize_rollback_transaction.py")
            val runner = checkNotNull(PackagedPythonRuntime(
                File(context.applicationInfo.nativeLibraryDir), File(runtimeRoot, "runtime"), context.assets::open
            ).open(scripts.values))
            var dropped = false
            val faultRunner = object : PythonRunner {
                override suspend fun run(argv: List<String>, timeoutMs: Long): PythonResult {
                    if (dropped || argv.getOrNull(1) != rollback.absolutePath) {
                        return runner.run(argv, timeoutMs)
                    }
                    dropped = true
                    if (afterWrite) {
                        val actual = runner.run(argv, timeoutMs)
                        assertTrue(actual is PythonResult.Completed && actual.exitCode == 0)
                        graph.helper.readableDatabase.rawQuery(
                            "SELECT status FROM change_transaction WHERE id=? AND lifecycle_id=?",
                            arrayOf(argv[3], argv[4])
                        ).use {
                            assertTrue(it.moveToFirst())
                            assertEquals("rolled_back", it.getString(0))
                        }
                    }
                    return PythonResult.TimedOut
                }
            }
            val responses = ArrayDeque(List(2) {
                listOf("""{"tool":"create_event","args":{"title":"Quarterly review"}}""", """{"final":"preview-ready"}""")
            }.flatten())
            val flow = OrganizeController(graph, object : LlmClient {
                override suspend fun complete(system: String, user: String, timeoutMs: Long): String = responses.removeFirst()
            }, vault, loadTransactions = { PythonBeginTransaction(begin, rollback, faultRunner) })
            val review = flow.propose("cancel this proposal")
            if (!afterWrite) {
                val failure = runCatching { flow.cancel(review) }.exceptionOrNull()
                assertTrue("A timeout before the write must surface as a failure", failure is AgentLoopFailure)
                assertEquals(ChangeTransactionStore.Status.PROPOSED, graph.changeTransactions.status(review.id))
                assertTrue(graph.events.listWithSummary().isEmpty())
            }
            assertEquals(ChangeTransactionStore.Status.ROLLED_BACK, flow.cancel(review))
            assertTrue(dropped)
            assertTrue(graph.events.listWithSummary().isEmpty())
            val next = flow.propose("next proposal")
            assertEquals(ChangeTransactionStore.Status.ROLLED_BACK, flow.cancel(next))
        } finally {
            graph.close()
            runtimeRoot.deleteRecursively()
        }
    }

    @Test fun kotlinFallbackProcessDeathRollsBackStagedProposal() = withBoundaryFixture { target, token ->
        val launch = processFixtureIntent(target, token, OrganizerProcessBoundaryService.ACTION_STAGE)
        val stage = launchBoundary(target, launch, token)
        val id = stage.getString("id")
        val oldPid = stage.getInt("pid")
        assertNotEquals("Fixture must run in an isolated process", android.os.Process.myPid(), oldPid)
        assertEquals("PROPOSED", stage.getString("status"))
        stopBoundaryProcess(target, oldPid)
        val recovery = launchBoundary(target,
            processFixtureIntent(target, token, OrganizerProcessBoundaryService.ACTION_RECOVER, id), token)
        assertNotEquals(oldPid, recovery.getInt("pid"))
        assertEquals("ROLLED_BACK", recovery.getString("status"))
        assertEquals(0, recovery.getInt("event_count"))
        assertEquals("PROPOSED", recovery.getString("fresh_status"))
    }

    @Test fun packagedTermuxProcessDeathRecoversCommittedUndoWithoutReapplying() = withBoundaryFixture { target, token ->
        assumePackagedPython()
        val applyIntent = processFixtureIntent(target, token, OrganizerProcessBoundaryService.ACTION_APPLY)
        val applied = launchBoundary(target, applyIntent, token, expectSignal = false)
        val appliedId = applied.getString("id")
        val appliedPid = applied.getInt("pid")
        val persisted = File(target.noBackupFilesDir, OrganizerProcessBoundaryService.VAULT_DIR)
            .listFiles().orEmpty().any { it.name == appliedId }
        assertTrue("Commit fixture did not persist undo token before withholding acknowledgement", persisted)

        stopBoundaryProcess(target, appliedPid)
        val recovery = launchBoundary(target,
            processFixtureIntent(target, token, OrganizerProcessBoundaryService.ACTION_RECOVER, appliedId), token)
        assertNotEquals("Fixture process PID must change after lost commit acknowledgement", appliedPid, recovery.getInt("pid"))
        assertEquals("APPLIED", recovery.getString("status"))
        assertEquals("APPLIED", applied.getString("status"))
        assertEquals(appliedId, recovery.getString("undo_id"))
        assertEquals(1, recovery.getInt("event_count"))
        assertEquals("PROPOSED", recovery.getString("fresh_status"))
    }

    @Test fun agentProcessDeathAfterCommitDoesNotRepeatSchedule() = withBoundaryFixture { target, token ->
        val committed = launchBoundary(target,
            processFixtureIntent(target, token, OrganizerProcessBoundaryService.ACTION_AGENT_CREATE),
            token, expectSignal = false)
        val originalPid = committed.getInt("pid")
        stopBoundaryProcess(target, originalPid)
        val recovered = launchBoundary(target,
            processFixtureIntent(target, token, OrganizerProcessBoundaryService.ACTION_AGENT_RECOVER), token)
        assertNotEquals(originalPid, recovered.getInt("pid"))
        assertEquals(committed.getString("id"), recovered.getString("id"))
        assertEquals(committed.getLong("item"), recovered.getLong("item"))
        assertEquals("RECOVERABLE", recovered.getString("status"))
        assertFalse(recovered.getBoolean("claimedAgain"))
        assertEquals(1, recovered.getInt("itemCount"))
    }

    private fun withBoundaryFixture(test: (Context, String) -> Unit) {
        val token = "organizer-boundary-${UUID.randomUUID()}"
        try {
            test(context, token)
        } finally {
            // Also handle timeout or failure before the fixture has reported its PID.
            getProcessPid(context)?.let { stopBoundaryProcess(context, it) }
            signalFile(context, token).delete()
            signalFile(context, "$token.committed").delete()
            signalFile(context, "$token.tmp").delete()
            File(context.noBackupFilesDir, OrganizerProcessBoundaryService.VAULT_DIR).deleteRecursively()
        }
    }

    private fun processFixtureIntent(target: Context, token: String, action: String, id: String? = null) =
        Intent(target, OrganizerProcessBoundaryService::class.java)
            .putExtra(OrganizerProcessBoundaryService.ACTION_EXTRA, action)
            .putExtra(OrganizerProcessBoundaryService.TOKEN_EXTRA, token)
            .putExtra(OrganizerProcessBoundaryService.ID_EXTRA, id)

    private fun signalFile(target: Context, token: String) = File(target.cacheDir, token)

    private fun assumePackagedPython() {
        org.junit.Assume.assumeTrue("Packaged Termux runtime is required",
            androidx.test.platform.app.InstrumentationRegistry.getArguments().getString("packagedPython") == "true")
    }

    private fun launchBoundary(
        target: Context,
        intent: Intent,
        token: String,
        expectSignal: Boolean = true
    ): JSONObject {
        signalFile(target, token).delete()
        File(target.cacheDir, "$token.committed").delete()
        val connection = object : android.content.ServiceConnection {
            override fun onServiceConnected(name: android.content.ComponentName, binder: android.os.IBinder) = Unit
            override fun onServiceDisconnected(name: android.content.ComponentName) = Unit
        }
        check(target.bindService(intent, connection, Context.BIND_AUTO_CREATE)) { "Cannot bind process fixture" }
        try {
            return awaitBoundarySignal(target, token, expectSignal)
        } finally {
            // Do not let Android automatically restart the service after the intentional process death.
            target.unbindService(connection)
        }
    }

    private fun awaitBoundarySignal(target: Context, token: String, expectSignal: Boolean): JSONObject {
        val signal = signalFile(target, token)
        val deadline = android.os.SystemClock.uptimeMillis() + 45_000
        if (expectSignal) {
            while (!signal.isFile && android.os.SystemClock.uptimeMillis() < deadline) Thread.sleep(25)
            check(signal.isFile) { "Process fixture did not publish its signal file" }
            val result = JSONObject(signal.readText())
            val payload = result.getString("result")
            check(!payload.startsWith("ERROR:")) { "Process fixture failed: $payload" }
            return JSONObject(payload).put("pid", result.getInt("pid"))
        }
        val committed = File(target.cacheDir, "$token.committed")
        while (!committed.isFile && !signal.isFile && android.os.SystemClock.uptimeMillis() < deadline) {
            Thread.sleep(25)
        }
        check(!signal.isFile) { "Commit fixture failed: ${JSONObject(signal.readText()).getString("result")}" }
        check(committed.isFile) { "Commit was not durably reported before acknowledgement loss" }
        return JSONObject(committed.readText())
    }

    private fun stopBoundaryProcess(target: Context, pid: Int) {
        check(pid > 0 && pid != android.os.Process.myPid()) { "Invalid fixture PID: $pid" }
        if (getProcessPid(target) != pid) return
        android.os.Process.killProcess(pid)
        val deadline = android.os.SystemClock.uptimeMillis() + 10_000
        while (getProcessPid(target) == pid) {
            check(android.os.SystemClock.uptimeMillis() < deadline) { "Fixture process $pid did not exit" }
            Thread.sleep(25)
        }
    }

    private fun getProcessPid(target: Context): Int? =
        target.getSystemService(android.app.ActivityManager::class.java).runningAppProcesses
            ?.singleOrNull {
                it.uid == android.os.Process.myUid() &&
                    it.processName == "${target.packageName}:organizer_process_boundary"
            }?.pid

    @Test fun lostCommitAcknowledgementRecoversAppliedTransactionAndUndoCredential() = runBlocking {
        checkWriterTimeout(WriterOperation.COMMIT, afterWrite = true)
    }

    @Test fun commitTimeoutBeforeWriteLeavesScheduleUnchanged() = runBlocking {
        checkWriterTimeout(WriterOperation.COMMIT, afterWrite = false)
    }

    @Test fun lostUndoAcknowledgementRecoversRolledBackTransactionAndConsumesCredential() = runBlocking {
        checkWriterTimeout(WriterOperation.UNDO, afterWrite = true)
    }

    @Test fun undoTimeoutBeforeWritePreservesAppliedTransactionAndAllowsRetry() = runBlocking {
        checkWriterTimeout(WriterOperation.UNDO, afterWrite = false)
    }

    private enum class WriterOperation(val scriptName: String) {
        COMMIT("organize_commit.py"), UNDO("organize_undo.py")
    }

    private fun assertWriterState(graph: AppGraph, id: String, status: String, hasEvent: Boolean) {
        graph.helper.readableDatabase.rawQuery(
            "SELECT status, undo_token_hash FROM change_transaction WHERE id=? AND kind='organizer'",
            arrayOf(id)
        ).use {
            assertTrue("Expected organizer transaction $id", it.moveToFirst())
            assertEquals(status, it.getString(0))
            assertEquals(status == "applied", !it.isNull(1))
        }
        val titles = graph.events.listWithSummary().map { it.title }
        assertEquals(if (hasEvent) listOf("Quarterly review") else emptyList<String>(), titles)
    }

    private suspend fun checkWriterTimeout(operation: WriterOperation, afterWrite: Boolean) {
        org.junit.Assume.assumeTrue(
            "Packaged Python runtime required",
            androidx.test.platform.app.InstrumentationRegistry.getArguments().getString("packagedPython") == "true"
        )
        val graph = AppGraph(context)
        val runtimeRoot = File(context.noBackupFilesDir, "organizer-writer-test-${UUID.randomUUID()}")
        try {
            val scripts = BuiltInOrganizerScripts(File(runtimeRoot, "scripts"), context.assets)
                .install().associateBy(File::getName)
            val commit = scripts.getValue(WriterOperation.COMMIT.scriptName)
            val undo = scripts.getValue(WriterOperation.UNDO.scriptName)
            val runner = checkNotNull(PackagedPythonRuntime(
                File(context.applicationInfo.nativeLibraryDir), File(runtimeRoot, "runtime"), context.assets::open
            ).open(listOf(commit, undo)))
            val requests = File(runtimeRoot, "requests")
            val faultScript = scripts.getValue(operation.scriptName)
            val isUndo = operation == WriterOperation.UNDO
            val testVault = vault
            var injected = false
            var expectedId: String? = null
            val faultRunner = object : PythonRunner {
                override suspend fun run(argv: List<String>, timeoutMs: Long): PythonResult {
                    if (injected || argv.getOrNull(1) != faultScript.absolutePath) {
                        return runner.run(argv, timeoutMs)
                    }
                    assertEquals(graph.databaseFile.absolutePath, argv[2])
                    val request = org.json.JSONObject(File(argv[3]).readText())
                    val id = request.getString("transaction_id")
                    assertEquals(expectedId, id)
                    assertWriterState(graph, id, if (isUndo) "applied" else "proposed", hasEvent = isUndo)
                    if (afterWrite) {
                        val actual = runner.run(argv, timeoutMs)
                        assertTrue("Packaged writer must complete before discarding its reply",
                            actual is PythonResult.Completed && actual.exitCode == 0)
                        val reply = org.json.JSONObject((actual as PythonResult.Completed).stdout)
                        assertTrue(reply.optJSONArray("item_ids") != null)
                        assertWriterState(graph, id, if (isUndo) "rolled_back" else "applied", hasEvent = !isUndo)
                    }
                    injected = true
                    return PythonResult.TimedOut
                }
            }
            val flow = organizer(graph, loadWriters = {
                OrganizeController.Writers(
                    PythonOrganizerWriter(commit, requests, faultRunner),
                    PythonOrganizerWriter(undo, requests, faultRunner)
                )
            })
            val review = flow.propose("Create a review event")
            val id = review.id
            expectedId = id
            if (isUndo) {
                assertEquals(ChangeTransactionStore.Status.APPLIED, flow.apply(review).status)
                assertEquals(id, flow.latestUndo())
                val token = checkNotNull(testVault.load(id))
                if (afterWrite) {
                    assertEquals(ChangeTransactionStore.Status.ROLLED_BACK, flow.undo(id).status)
                } else {
                    assertTrue(runCatching { flow.undo(id) }.exceptionOrNull() is AgentLoopFailure)
                    assertTrue(injected)
                    assertWriterState(graph, id, "applied", hasEvent = true)
                    assertEquals(token, testVault.load(id))
                    assertEquals(id, flow.latestUndo())
                    assertEquals(ChangeTransactionStore.Status.ROLLED_BACK, flow.undo(id).status)
                }
                assertWriterState(graph, id, "rolled_back", hasEvent = false)
                assertNull(testVault.load(id))
                assertEquals(ChangeTransactionStore.Status.STALE, flow.undo(id).status)
            } else if (afterWrite) {
                assertEquals(ChangeTransactionStore.Status.APPLIED, flow.apply(review).status)
                assertTrue(injected)
                assertWriterState(graph, id, "applied", hasEvent = true)
                checkNotNull(testVault.load(id))
                assertEquals(id, flow.latestUndo())
                assertEquals(ChangeTransactionStore.Status.ROLLED_BACK, flow.undo(id).status)
                assertWriterState(graph, id, "rolled_back", hasEvent = false)
                assertNull(testVault.load(id))
            } else {
                assertTrue(runCatching { flow.apply(review) }.exceptionOrNull() is AgentLoopFailure)
                assertWriterState(graph, id, "rolled_back", hasEvent = false)
                assertNull(flow.latestUndo())
                assertEquals(ChangeTransactionStore.Status.STALE, flow.undo(id).status)
            }
            assertTrue("Expected the targeted writer timeout", injected)
            assertNull(flow.latestUndo())
            assertTrue("Writer payload files should be removed", requests.listFiles().orEmpty().isEmpty())
        } finally {
            graph.close()
            runtimeRoot.deleteRecursively()
        }
    }

    @Test fun runtimeLoadFailureStopsBeforeModelOrTransaction() = runBlocking {
        val graph = AppGraph(context)
        try {
            var attempts = 0
            val flow = OrganizeController(graph, object : LlmClient {
                override suspend fun complete(system: String, user: String, timeoutMs: Long): String =
                    error("Model must not be called after runtime load failure")
            }, vault, loadPythonTools = {
                attempts++
                throw java.io.IOException("Invalid packaged runtime")
            })
            assertEquals(0, attempts)
            val failure = runCatching { flow.propose("Organize events") }.exceptionOrNull()
            assertTrue(failure is java.io.IOException)
            assertEquals(1, attempts)
            graph.helper.readableDatabase.rawQuery("SELECT COUNT(*) FROM change_transaction", null).use {
                assertTrue(it.moveToFirst())
                assertEquals(0, it.getInt(0))
            }
        } finally {
            graph.close()
        }
    }

    private fun organizer(
        graph: AppGraph,
        runs: Int = 1,
        toolCall: String = """{"tool":"create_event","args":{"title":"Quarterly review"}}""",
        pythonCreateEvent: PythonCreateEventTool? = null,
        loadWriters: () -> OrganizeController.Writers? = { null }
    ): OrganizeController =
        OrganizeController(graph, object : LlmClient {
            private val replies = ArrayDeque(List(runs) {
                listOf(
                    toolCall,
                    """{"final":"preview-ready"}"""
                )
            }.flatten())
            override suspend fun complete(system: String, user: String, timeoutMs: Long) = replies.removeFirst()
        }, vault, pythonCreateEvent = pythonCreateEvent, loadWriters = loadWriters)
}
