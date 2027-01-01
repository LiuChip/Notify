package com.example.qqaihelper.ai

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.database.sqlite.SQLiteDatabase
import androidx.recyclerview.widget.RecyclerView
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.core.app.ActivityScenario
import com.example.qqaihelper.AiOptionsActivity
import com.example.qqaihelper.HomeActivity
import com.example.qqaihelper.R
import com.example.qqaihelper.reminder.ReminderScheduler
import com.google.android.material.button.MaterialButton
import com.google.android.material.textfield.TextInputEditText
import com.example.qqaihelper.data.Action
import com.example.qqaihelper.data.AnalysisRequest
import com.example.qqaihelper.data.AppGraph
import com.example.qqaihelper.data.ConversationStore
import com.example.qqaihelper.data.AiUndoRepository
import com.example.qqaihelper.ui.ScheduleFragment
import com.example.qqaihelper.ui.ScheduleViewModel
import com.example.qqaihelper.data.Clock
import com.example.qqaihelper.data.Decision
import com.example.qqaihelper.data.DraftRepository
import com.example.qqaihelper.data.EventRepository
import com.example.qqaihelper.data.InputSource
import com.example.qqaihelper.data.ItemRepository
import com.example.qqaihelper.data.ItemType
import com.example.qqaihelper.data.ProfileRepository
import com.example.qqaihelper.data.ScheduleDbHelper
import com.example.qqaihelper.data.ScheduleTime
import com.example.qqaihelper.ui.AnalysisState
import com.example.qqaihelper.ui.InputViewModel
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class TextInputIntegrationTest {
    private lateinit var context: Context
    private lateinit var helper: ScheduleDbHelper
    private lateinit var db: SQLiteDatabase
    private lateinit var items: ItemRepository
    private lateinit var events: EventRepository
    private lateinit var drafts: DraftRepository
    private lateinit var profiles: ProfileRepository

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        HomeActivity.resetGraphForTests()
        context.deleteDatabase(ScheduleDbHelper.DATABASE_NAME)
        context.deleteDatabase("agent_conversations.db")
        helper = ScheduleDbHelper(context)
        db = helper.writableDatabase
        items = ItemRepository(helper)
        events = EventRepository(helper)
        drafts = DraftRepository(helper)
        profiles = ProfileRepository(helper)
    }

    @After
    fun tearDown() {
        HomeActivity.resetGraphForTests()
        helper.close()
        context.deleteDatabase(ScheduleDbHelper.DATABASE_NAME)
    }

    @Test
    fun notificationBatchFiltersBeforeFullContextAnalysisAndWritesOnlyKeptItems() = runBlocking {
        val clock = FixedClock(NOW)
        val graph = AppGraph(context, clock)
        try {
            val day = java.time.LocalDate.of(2027, 1, 15)
            val pkg = "test.recruiting"
            val rule = com.example.qqaihelper.data.CaptureRule(
                pkg, true, listOf("confirmed"), com.example.qqaihelper.data.KeywordMode.OR, true, "Keep recruiting events"
            )
            graph.captureRules.save(rule)
            fun seedItem(title: String, due: String, done: Boolean = false): Long =
                db.insertOrThrow("item", null, android.content.ContentValues().apply {
                    put("type", "memo"); put("title", title); put("due", due)
                    put("done", if (done) 1 else 0); put("created_at", due)
                })
            val expected = (1..55).map { seedItem("Existing $it", "2028-01-01T00:00:00.000Z") }.toMutableSet()
            seedItem("Expired", "2026-01-01T00:00:00.000Z")
            seedItem("Done", "2028-01-01T00:00:00.000Z", done = true)
            // Relevance is checked before exposure. Match every retained input, including the pending fact.
            val topics = "confirmed interview connection malformed"
            (1..31).forEach {
                graph.profiles.insert("Fact $it", 0.9, "test", null, NOW - 32 + it, description = topics)
            }
            val pending = graph.profiles.propose("Unconfirmed", 0.8, "test", null, NOW, description = topics)
            assertTrue(pending > 0)

            var genericCalls = 0
            val generic = object : LlmClient {
                override suspend fun complete(system: String, user: String, timeoutMs: Long): String {
                    genericCalls++
                    val payload = org.json.JSONObject(user).getJSONArray("messages")
                    return when (payload.getJSONObject(0).getString("content")) {
                        "sale" -> {
                            assertEquals(2, payload.length())
                            assertEquals("interview", payload.getJSONObject(1).getString("content"))
                            """{"results":[{"i":1,"keep":true,"reason":"interview"},{"i":0,"keep":false,"reason":"sale"}]}"""
                        }
                        "connection failure" -> throw LlmException("offline")
                        "malformed reply" -> "not JSON"
                        else -> error("Unexpected generic filter input")
                    }
                }
            }
            val analyses = mutableListOf<String>()
            val coordinator = AnalysisCoordinator(graph.items, graph.profiles, object : LlmClient {
                override suspend fun complete(system: String, user: String, timeoutMs: Long): String {
                    fun section(label: String) = org.json.JSONArray(user.substringAfter(label).substringAfter('\n').substringBefore('\n'))
                    val items = section(AnalysisPrompt.EFFECTIVE_SECTION)
                    assertEquals(expected.sorted(), (0 until items.length()).map { items.getJSONObject(it).getLong("id") }.sorted())
                    val facts = section(AnalysisPrompt.PROFILE_SECTION)
                    // Exposure makes the 30 included facts equally recent after the first reply;
                    // the repository then breaks ties by ID (insertion order).
                    val order = if (analyses.isEmpty()) 31 downTo 2 else 2..31
                    assertEquals(order.map { "Fact $it" }, (0 until facts.length()).map { facts.getJSONObject(it).getString("fact") })
                    val input = user.substringAfter("正文：\n")
                    analyses += input
                    // Unique dates isolate filtering from the separately tested conflict-to-draft path.
                    val due = "2027-05-0${analyses.size}T14:00:00.000Z"
                    return """{"action":"create","confidence":0.9,"reason":"test","title":"$input","due_text":"$due","type":"schedule"}"""
                }
            }, clock)
            val processor = com.example.qqaihelper.filter.NotificationBatchProcessor(com.example.qqaihelper.filter.GenericFilter(generic))
            suspend fun process(packageName: String, vararg messages: String) {
                val retained = mutableListOf<com.example.qqaihelper.filter.CapturedNotification>()
                processor.process(
                    graph.captureRules.get(packageName),
                    messages.map { com.example.qqaihelper.filter.CapturedNotification(packageName, "Recruiter", it, day) },
                    { date, delta -> graph.ruleStats.record(packageName, date, delta) },
                    { retained.add(it) }
                )
                for (entry in retained) {
                    expected += graph.analyzeNotification(
                        AnalysisRequest(InputSource.NOTIFICATION, entry.message, entry.app, entry.sender, null), coordinator
                    ).single()
                }
            }
            process("test.unselected", "confirmed unselected")
            process(pkg, "confirmed meeting", "sale", "interview")
            process(pkg, "connection failure")
            process(pkg, "malformed reply")
            assertEquals(3, genericCalls)
            assertEquals(listOf("confirmed meeting", "interview", "connection failure", "malformed reply"), analyses)
            assertEquals(expected.sorted(), graph.items.queryEffective(NOW).map { it.id }.sorted())
            assertEquals(com.example.qqaihelper.data.RuleStats(keywordHit = 1, genericJudged = 4, genericKept = 3), graph.ruleStats.lastSevenDays(pkg, day))
        } finally {
            graph.helper.close()
        }
    }

    @Test
    fun notificationAnalysisUsesRealStorageAndSharedCoordinator() = runBlocking {
        val clock = FixedClock(NOW)
        val graph = AppGraph(context, clock)
        try {
            val client = FakeLlmClient(
                """{"action":"create","confidence":0.9,"reason":"Calendar notice","title":"Notification appointment","due_text":"2027-05-01T14:00:00.000Z","type":"schedule"}"""
            )
            val coordinator = AnalysisCoordinator(graph.items, graph.profiles, client, clock)
            val request = AnalysisRequest(
                source = InputSource.NOTIFICATION,
                rawContent = "Appointment reminder",
                sourceApp = "test.calendar",
                sourceSender = "Calendar",
                documentUri = null
            )
            val item = graph.items.get(graph.analyzeNotification(request, coordinator).single())!!
            assertEquals("Notification appointment", item.title)
            assertEquals("test.calendar", item.sourceApp)
            assertEquals("Calendar", item.sourceSender)
            assertTrue(item.aiCreated)
        } finally {
            graph.helper.close()
        }
    }

    @Test
    fun confirmedAudioUsesSharedContextAndPersistsOnlyAfterPreview() = runBlocking {
        db.execSQL("INSERT INTO item(type,title,due,created_at) VALUES('memo','Existing audio context','2028-01-01T00:00:00.000Z','2027-01-01T00:00:00.000Z')")
        profiles.insert("Confirmed audio context", 0.9, "test", null, NOW, profileKey = "transcript")
        val clock = FixedClock(NOW)
        val calls = mutableListOf<String>()
        val coordinator = AnalysisCoordinator(items, profiles, object : LlmClient {
            override suspend fun complete(system: String, user: String, timeoutMs: Long): String {
                calls += user
                return """{"action":"create","confidence":0.9,"reason":"test","title":"Audio appointment","due_text":"2027-05-01T14:00:00.000Z","type":"schedule"}"""
            }
        }, clock)
        val audioAnalysis = com.example.qqaihelper.input.AudioAnalysis(
            coordinator, DecisionApplier(items, events, drafts, helper, clock)
        ) { items.queryEffective(NOW) }
        val transcriber = object : com.example.qqaihelper.input.AudioTranscriber {
            override suspend fun transcribe(uri: android.net.Uri) = "Original transcript"
        }
        com.example.qqaihelper.input.AudioInputController(
            transcriber, audioAnalysis::prepare, kotlinx.coroutines.Dispatchers.IO
        ).use { controller ->
            checkNotNull(controller.requestTranscription(android.net.Uri.parse("content://test/audio"))).join()
            assertTrue(calls.isEmpty())
            assertEquals(1L, countRows("item"))
            controller.editPreview("Reviewed transcript")
            checkNotNull(controller.confirmPreview()).join()
        }
        val prompt = calls.single()
        assertTrue(prompt.contains("Existing audio context"))
        assertTrue(prompt.contains("Confirmed audio context"))
        assertTrue(prompt.contains("Reviewed transcript"))
        assertTrue(!prompt.contains("Original transcript"))
        assertEquals(setOf("Existing audio context", "Audio appointment"), items.queryEffective(NOW).map { it.title }.toSet())
    }

    @Test
    fun confidentTextDecisionCreatesItemThroughViewModel() {
        val viewModel = viewModelFor(
            """{"action":"create","confidence":0.9,"reason":"明确日程","title":"明天开会","due_text":"2027-05-01T14:00:00.000Z","type":"schedule"}"""
        )

        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            viewModel.analyzeText("明天下午两点开会")
        }
        val state = awaitState(viewModel)

        assertTrue("终态=$state", state is AnalysisState.Success)
        assertEquals(1, (state as AnalysisState.Success).itemIds.size)
        assertEquals(1L, countRows("item"))
        val item = items.get(state.itemIds.single())!!
        assertEquals("明天开会", item.title)
        assertEquals("2027-05-01T14:00:00.000Z", item.due)
        assertTrue(item.aiCreated)
    }

    @Test
    fun confirmedPdfChunksAreMergedAndAppliedAfterEveryAnalysisSucceeds() {
        val clock = FixedClock(NOW)
        var calls = 0
        val coordinator = AnalysisCoordinator(items, profiles, object : LlmClient {
            override suspend fun complete(system: String, user: String, timeoutMs: Long): String {
                calls++
                return """{"action":"create","confidence":0.9,"reason":"PDF chunk $calls","title":"PDF item $calls","due_text":"2027-05-0${calls}T14:00:00.000Z","type":"task"}"""
            }
        }, clock)
        val viewModel = InputViewModel(coordinator, DecisionApplier(items, events, drafts, helper, clock)) {
            items.queryEffective(NOW)
        }

        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            viewModel.analyzeConfirmedPdf(listOf("First confirmed section", "Second confirmed section"), "content://test.pdf")
        }
        val state = awaitState(viewModel)

        assertTrue("Unexpected analysis state: $state", state is AnalysisState.DocumentResult)
        val result = state as AnalysisState.DocumentResult
        assertEquals(2, calls)
        assertEquals(2, result.itemIds.size)
        assertTrue(result.draftIds.isEmpty())
        assertEquals(setOf("PDF item 1", "PDF item 2"), result.itemIds.mapNotNull(items::get).map { it.title }.toSet())
        assertEquals(2L, countRows("item"))
    }

    @Test
    fun confirmedPdfChunksUseFullContextAndDoNotWriteUntilAllChunksAnalyze() {
        val clock = FixedClock(NOW)
        val existing = db.insertOrThrow("item", null, android.content.ContentValues().apply {
            put("type", "memo")
            put("title", "Existing agenda item")
            put("due", "2028-01-01T00:00:00.000Z")
            put("created_at", "2027-01-01T00:00:00.000Z")
        })
        profiles.insert("Existing profile fact", 0.9, "test", null, NOW, profileKey = "confirmed")
        profiles.insert("Unrelated private detail", 0.9, "test", null, NOW)
        var calls = 0
        val coordinator = AnalysisCoordinator(items, profiles, object : LlmClient {
            override suspend fun complete(system: String, user: String, timeoutMs: Long): String {
                calls++
                val prompt = user
                val effectiveJson = prompt.substringAfter("【当前有效日程】\n").substringAfter('\n').substringBefore('\n')
                val effective = org.json.JSONArray(effectiveJson)
                assertEquals(1, effective.length())
                assertEquals(existing, effective.getJSONObject(0).getLong("id"))
                assertTrue(prompt.contains("Existing profile fact"))
                assertTrue(!prompt.contains("Unrelated private detail"))
                assertTrue(prompt.contains("Confirmed page $calls"))
                if (calls == 1) {
                    return """{"action":"create","confidence":0.9,"reason":"PDF","title":"First chunk","due_text":"2027-05-01T14:00:00.000Z","type":"schedule"}"""
                }
                throw IllegalStateException("second chunk failed")
            }
        }, clock)
        val viewModel = InputViewModel(coordinator, DecisionApplier(items, events, drafts, helper, clock)) {
            items.queryEffective(NOW)
        }

        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            viewModel.analyzeConfirmedPdf(listOf("Confirmed page 1", "Confirmed page 2"), "content://test.pdf")
        }
        val state = awaitState(viewModel)

        assertTrue("Unexpected analysis state: $state", state is AnalysisState.Error)
        assertEquals(2, calls)
        assertEquals(1L, countRows("item"))
        assertEquals(0L, countRows("draft"))
        assertEquals(0L, countRows("audit_log"))
        db.rawQuery("SELECT use_count FROM profile LIMIT 1", null).use {
            assertTrue(it.moveToFirst())
            assertEquals(0L, it.getLong(0))
        }
    }

    @Test
    fun confirmedDocumentAnalysisUsesEditedTextAndSharedContext() {
        val clock = FixedClock(NOW)
        val existing = db.insertOrThrow("item", null, android.content.ContentValues().apply {
            put("type", "memo")
            put("title", "Existing agenda item")
            put("due", "2028-01-01T00:00:00.000Z")
            put("created_at", "2027-01-01T00:00:00.000Z")
        })
        profiles.insert("Existing profile fact", 0.9, "test", null, NOW, profileKey = "confirmed")
        profiles.insert("Unrelated private detail", 0.9, "test", null, NOW)
        val confirmedText = "Confirmed and edited meeting notes"
        val documentUri = "content://test.documents/private.docx"
        val coordinator = AnalysisCoordinator(items, profiles, object : LlmClient {
            override suspend fun complete(system: String, user: String, timeoutMs: Long): String {
                val effective = org.json.JSONArray(user.substringAfter(AnalysisPrompt.EFFECTIVE_SECTION).substringAfter('\n').substringBefore('\n'))
                assertEquals(existing, effective.getJSONObject(0).getLong("id"))
                assertTrue(user.contains("Existing profile fact"))
                assertTrue(!user.contains("Unrelated private detail"))
                assertEquals(confirmedText, user.substringAfter("正文：\n"))
                assertTrue(!user.contains(documentUri))
                return """{"action":"create","confidence":0.9,"reason":"meeting","title":"Document meeting","due_text":"2027-05-01T14:00:00.000Z","type":"schedule"}"""
            }
        }, clock)
        val viewModel = InputViewModel(coordinator, DecisionApplier(items, events, drafts, helper, clock)) {
            items.queryEffective(NOW)
        }

        assertEquals(1L, countRows("item"))
        assertEquals(0L, countRows("audit_log"))
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            viewModel.analyzeConfirmedDocument(confirmedText, documentUri)
        }
        val state = awaitState(viewModel)

        assertTrue("Unexpected analysis state: $state", state is AnalysisState.Success)
        assertEquals("Document meeting", items.get((state as AnalysisState.Success).itemIds.single())?.title)
        assertEquals(2L, countRows("item"))
    }

    @Test
    fun ignoreDecisionCreatesAuditOnly() {
        val viewModel = viewModelFor("""{"action":"ignore","confidence":0.9,"reason":"广告"}""")

        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            viewModel.analyzeText("特价广告")
        }
        val state = awaitState(viewModel)

        assertTrue("ignore 是可观察终态（今日忽略可见的数据入口）", state is AnalysisState.Ignored)
        assertEquals(0L, countRows("item"))
        assertEquals(0L, countRows("draft"))
        assertEquals(1L, countRows("audit_log"))
    }

    @Test
    fun lowConfidenceDecisionCreatesDraftOnly() {
        val viewModel = viewModelFor("""{"action":"create","confidence":0.3,"reason":"低置信度","title":"可能的事"}""")

        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            viewModel.analyzeText("可能有事")
        }
        val state = awaitState(viewModel)

        assertTrue("终态=$state", state is AnalysisState.Draft)
        assertEquals(0L, countRows("item"))
        assertEquals(1L, countRows("draft"))
        val draft = drafts.listPending().single()
        assertEquals("可能有事", draft.rawContent)
        assertTrue(draft.proposedJson.contains("可能的事"))
        assertTrue(draft.reason.contains("置信度 0.3"))
    }

    @Test
    fun inexactAlarmWarningIsPersistentInApp() {
        val preferences = context.getSharedPreferences("reminder_fallback", Context.MODE_PRIVATE)
        preferences.edit().clear().commit()
        try {
            com.example.qqaihelper.reminder.ReminderFallbackStore(context).markInexact()
            ActivityScenario.launch(HomeActivity::class.java).use { scenario ->
                InstrumentationRegistry.getInstrumentation().waitForIdleSync()
                scenario.onActivity { activity ->
                    val warning = activity.findViewById<android.widget.TextView>(R.id.reminderFallbackWarning)
                    assertEquals(android.view.View.VISIBLE, warning.visibility)
                    assertEquals(activity.getString(R.string.reminder_inexact_persistent), warning.text.toString())
                }
            }
        } finally {
            preferences.edit().clear().commit()
        }
    }

    private fun awaitChatReady(scenario: ActivityScenario<HomeActivity>) {
        // An idle UI queue does not mean the IO coroutine has opened the conversation DB.
        val deadline = android.os.SystemClock.elapsedRealtime() + 5000
        while (android.os.SystemClock.elapsedRealtime() < deadline) {
            var ready = false
            scenario.onActivity { activity ->
                ready = activity.findViewById<MaterialButton>(R.id.chatSendButton)?.isEnabled == true
            }
            if (ready) return
            Thread.sleep(20)
        }
        throw AssertionError("Chat did not finish loading the conversation")
    }

    @Test
    fun failedCloudTurnRemainsInConversationForEditing() {
        org.junit.Assume.assumeTrue(context.packageName == "com.github.liuchip.notify.automation")
        val prefs = context.getSharedPreferences(AiOptionsActivity.PREFS_NAME, Context.MODE_PRIVATE)
        val keys = listOf(AiOptionsActivity.KEY_API_URL, AiOptionsActivity.KEY_API_KEY, AiOptionsActivity.KEY_MODEL_NAME,
            ModelCredentials.SEALED)
        val local = AiOptionsActivity.KEY_LOCAL_MODEL_ENABLED
        val saved = prefs.all.filterKeys { it in keys || it == local }
        val text = "近期交周报"
        val conversationStore = ConversationStore(context)
        try {
            // Drop the connection at a private loopback endpoint without changing device connectivity.
            ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).use { server ->
                server.soTimeout = 5000
                try {
                    check(prefs.edit().putBoolean(local, false)
                        .putString(AiOptionsActivity.KEY_API_URL, "http://127.0.0.1:${server.localPort}/qa")
                        .putString(AiOptionsActivity.KEY_API_KEY, "qa-only")
                        .remove(ModelCredentials.SEALED)
                        .putString(AiOptionsActivity.KEY_MODEL_NAME, "qa").commit())
                    ActivityScenario.launch(HomeActivity::class.java).use { scenario ->
                        scenario.onActivity { activity ->
                            activity.findViewById<com.google.android.material.bottomnavigation.BottomNavigationView>(R.id.bottomNav)
                                .selectedItemId = R.id.chat
                        }
                        awaitChatReady(scenario)
                        scenario.onActivity { activity ->
                            activity.findViewById<TextInputEditText>(R.id.chatComposer).setText(text)
                            assertTrue(activity.findViewById<MaterialButton>(R.id.chatSendButton).performClick())
                        }
                        server.accept().use { connection ->
                            connection.soTimeout = 5000
                            assertTrue(connection.getInputStream().read() >= 0)
                        }

                        val deadline = android.os.SystemClock.elapsedRealtime() + 5000
                        var failedTurn: List<com.example.qqaihelper.data.ConversationMessage> = emptyList()
                        while (android.os.SystemClock.elapsedRealtime() < deadline) {
                            val session = conversationStore.latestSession()
                            val messages = session?.let { conversationStore.messages(it.id) }.orEmpty()
                            if (messages.any { it.role == ConversationStore.ROLE_ASSISTANT && it.complete && "模型请求失败" in it.events }) {
                                failedTurn = messages
                                break
                            }
                            Thread.sleep(25)
                        }
                        assertTrue("Expected persisted failed assistant turn", failedTurn.isNotEmpty())
                        assertEquals(text, failedTurn.first { it.role == ConversationStore.ROLE_USER }.content)
                        assertTrue(failedTurn.last().events.contains("模型请求失败"))
                        scenario.onActivity { activity ->
                            assertEquals(2, activity.findViewById<RecyclerView>(R.id.chatMessageList).adapter?.itemCount)
                            assertEquals("", activity.findViewById<TextInputEditText>(R.id.chatComposer).text.toString())
                            assertTrue(activity.findViewById<MaterialButton>(R.id.chatSendButton).isEnabled)
                        }
                        assertEquals(0L, countRows("item"))
                        assertEquals(0L, countRows("draft"))
                    }
                } finally {
                    check(prefs.edit().apply {
                        keys.forEach { putString(it, saved[it] as String?) }
                        if (local in saved) putBoolean(local, saved[local] as Boolean) else remove(local)
                    }.commit())
                }
            }
        } finally {
            conversationStore.close()
        }
    }

    @Test
    fun blankChatSendDoesNotCreateMessage() {
        ActivityScenario.launch(HomeActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                activity.findViewById<com.google.android.material.bottomnavigation.BottomNavigationView>(R.id.bottomNav)
                    .selectedItemId = R.id.chat
            }
            awaitChatReady(scenario)
            scenario.onActivity { activity ->
                val list = activity.findViewById<RecyclerView>(R.id.chatMessageList)
                assertEquals(0, list.adapter?.itemCount)
                assertTrue(activity.findViewById<MaterialButton>(R.id.chatSendButton).performClick())
                assertEquals(0, list.adapter?.itemCount)
            }
        }
    }

    @Test
    fun realCompletionCheckboxCancelsAlarmAndReminderRecord() {
        val graph = HomeActivity.graphFor(context)
        val request = AnalysisRequest(InputSource.TEXT, "完成测试", null, null, null)
        val decision = Decision(
            Action.CREATE, null, 0.99, "真实 checkbox", "完成后取消闹钟",
            ScheduleTime.iso(System.currentTimeMillis() + TimeUnit.HOURS.toMillis(3)),
            ItemType.TASK, null, null
        )
        val itemId = graph.decisionApplier.apply(
            request, decision, graph.items.queryEffective(graph.clock.now())
        ).itemIds.single()
        assertNotNull(pendingAlarm(itemId))
        ActivityScenario.launch(HomeActivity::class.java).use { scenario ->
            awaitAllFilterCard(scenario)
            scenario.onActivity { activity ->
                val list = activity.findViewById<RecyclerView>(R.id.scheduleList)
                assertEquals("真实生产条目应先显示在日程页", 1, list.adapter?.itemCount)
                val itemHolder = requireNotNull(list.findViewHolderForAdapterPosition(0))
                // CheckBox.performClick() 不切换 checked；必须真实改变状态才触发监听器。
                itemHolder.itemView.findViewById<android.widget.CheckBox>(R.id.scheduleItemDone).isChecked = true
            }
            val deadline = System.currentTimeMillis() + 10_000
            while (System.currentTimeMillis() < deadline) {
                if (graph.items.get(itemId)?.done == true && pendingAlarm(itemId) == null) break
                Thread.sleep(50)
            }
            assertTrue(graph.items.get(itemId)!!.done)
            assertNull("完成真实 checkbox 必须取消 PendingIntent", pendingAlarm(itemId))
            graph.helper.readableDatabase.rawQuery("SELECT 1 FROM reminder WHERE item_id = ?", arrayOf(itemId.toString())).use {
                assertTrue("完成真实 checkbox 必须删除 reminder 记录", !it.moveToFirst())
            }
        }
    }

    @Test
    fun productionCreateSchedulesRealAlarmAndScheduleButtonUndoesIt() {
        // Scheduling and undo exercise the alarm, without publishing a notification or changing permissions.
        val graph = HomeActivity.graphFor(context)
        val request = AnalysisRequest(InputSource.TEXT, "下周提交材料", null, null, null)
        val decision = Decision(
            Action.CREATE, null, 0.95, "真实生产组合根", "提交材料",
            ScheduleTime.iso(System.currentTimeMillis() + TimeUnit.DAYS.toMillis(7)),
            ItemType.TASK, null, null
        )
        val itemId = graph.decisionApplier.apply(
            request, decision, graph.items.queryEffective(graph.clock.now())
        ).itemIds.single()

        assertNotNull("AppGraph 的真实 ReminderScheduler 应注册 Alarm", pendingAlarm(itemId))

        ActivityScenario.launch(HomeActivity::class.java).use { scenario ->
            awaitAllFilterCard(scenario)
            scenario.onActivity { activity ->
                activity.supportFragmentManager.fragments.filterIsInstance<ScheduleFragment>().single()
                assertEquals(1, activity.findViewById<RecyclerView>(R.id.scheduleList).adapter?.itemCount)
                // 触发当前页面真实按钮绑定的监听器，而不是直接调用撤销仓库。
                // 该模拟器的 Espresso 坐标注入不会调用此 MaterialButton 的 OnClickListener。
                assertTrue(
                    "页面撤销按钮必须成功分发点击",
                    activity.run {
                        findViewById<android.view.View>(R.id.homeMore).performClick()
                        val manager = supportFragmentManager.findFragmentById(R.id.fragmentContainer)!!.childFragmentManager
                        manager.executePendingTransactions()
                        val sheet = manager.fragments.filterIsInstance<com.example.qqaihelper.ui.ScheduleActionsSheet>().single()
                        sheet.requireView().findViewById<android.view.View>(R.id.scheduleUndoAi).performClick()
                    }
                )
            }
            awaitScheduleUndo(itemId)
        }

        assertNull("Schedule 按钮撤销必须取消本批闹钟", pendingAlarm(itemId))
        assertNotNull("Schedule 按钮撤销必须软删 item", graph.items.get(itemId)?.deletedAt)
        assertTrue("撤销后列表数据源不应再返回该 item", graph.items.queryEffective(graph.clock.now()).none { it.id == itemId })
    }

    private fun awaitAllFilterCard(scenario: ActivityScenario<HomeActivity>) {
        scenario.onActivity { it.findViewById<android.view.View>(R.id.filterAll).performClick() }
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
        while (System.nanoTime() < deadline) {
            var bound = false
            scenario.onActivity { activity ->
                val list = activity.findViewById<RecyclerView>(R.id.scheduleList)
                bound = list.findViewHolderForAdapterPosition(0) != null
            }
            if (bound) return
            Thread.sleep(50)
        }
        error("The All filter did not bind the saved item")
    }

    private fun awaitScheduleUndo(itemId: Long) {
        val deadline = System.currentTimeMillis() + 10_000L
        while (System.currentTimeMillis() < deadline) {
            if (graphContainsNoItem(itemId)) return
            Thread.sleep(20)
        }
        throw AssertionError(
            "撤销后 Schedule 列表未在 10 秒内移除 item $itemId，" +
                "deletedAt=${HomeActivity.graphFor(context).items.get(itemId)?.deletedAt}，" +
                "alarm=${pendingAlarm(itemId) != null}"
        )
    }

    private fun graphContainsNoItem(itemId: Long): Boolean {
        var rendered = false
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        instrumentation.runOnMainSync {
            val activity = instrumentation.runCatching {
                androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry.getInstance()
                    .getActivitiesInStage(androidx.test.runner.lifecycle.Stage.RESUMED)
                    .filterIsInstance<HomeActivity>().singleOrNull()
            }.getOrNull()
            val list = activity?.findViewById<RecyclerView>(R.id.scheduleList)
            rendered = list?.adapter?.let { adapter ->
                adapter.itemCount == 0 && activity.findViewById<android.view.View>(R.id.scheduleEmpty).isShown
            } == true
        }
        return rendered && HomeActivity.graphFor(context).items.get(itemId)?.deletedAt != null
    }

    private fun pendingAlarm(itemId: Long): PendingIntent? = PendingIntent.getBroadcast(
        context,
        itemId.hashCode(),
        Intent(ReminderScheduler.ACTION_REMINDER)
            .setPackage(context.packageName)
            .setClass(context, com.example.qqaihelper.reminder.ReminderReceiver::class.java)
            .setData(android.net.Uri.parse("notify://deadline/$itemId"))
            .putExtra(ReminderScheduler.EXTRA_ITEM_ID, itemId),
        PendingIntent.FLAG_NO_CREATE or PendingIntent.FLAG_IMMUTABLE
    )

    private fun viewModelFor(reply: String): InputViewModel {
        val clock = FixedClock(NOW)
        val coordinator = AnalysisCoordinator(items, profiles, FakeLlmClient(reply), clock)
        val applier = DecisionApplier(items, events, drafts, helper, clock)
        return InputViewModel(coordinator, applier) { items.queryEffective(NOW) }
    }

    private fun awaitState(viewModel: InputViewModel): AnalysisState {
        val latch = CountDownLatch(1)
        var terminal: AnalysisState? = null
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            viewModel.state.observeForever { state ->
                if (state !is AnalysisState.Idle && state !is AnalysisState.Loading) {
                    terminal = state
                    latch.countDown()
                }
            }
        }
        assertTrue("分析结果未及时发布", latch.await(10, TimeUnit.SECONDS))
        return terminal!!
    }

    private fun countRows(table: String): Long =
        db.rawQuery("SELECT COUNT(*) FROM $table", null).use {
            it.moveToFirst()
            it.getLong(0)
        }

    private class FixedClock(private val epochMs: Long) : Clock {
        override fun now(): Long = epochMs
    }

    private class FakeLlmClient(private val reply: String) : LlmClient {
        override suspend fun complete(system: String, user: String, timeoutMs: Long): String = reply
    }

    private companion object {
        const val NOW = 1_800_000_000_000L
    }
}
