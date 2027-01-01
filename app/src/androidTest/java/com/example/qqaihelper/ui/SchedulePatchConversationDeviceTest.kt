package com.example.qqaihelper.ui

import android.content.Context
import android.graphics.Bitmap
import android.os.SystemClock
import androidx.test.core.app.ActivityScenario
import androidx.test.espresso.Espresso.onView
import androidx.test.espresso.action.ViewActions.click
import androidx.test.espresso.action.ViewActions.closeSoftKeyboard
import androidx.test.espresso.action.ViewActions.replaceText
import androidx.test.espresso.assertion.ViewAssertions.matches
import androidx.test.espresso.matcher.RootMatchers.isDialog
import androidx.test.espresso.matcher.ViewMatchers.hasDescendant
import androidx.test.espresso.matcher.ViewMatchers.isCompletelyDisplayed
import androidx.test.espresso.matcher.ViewMatchers.isDisplayed
import androidx.test.espresso.matcher.ViewMatchers.isEnabled
import androidx.test.espresso.matcher.ViewMatchers.isRoot
import androidx.test.espresso.matcher.ViewMatchers.withId
import androidx.test.espresso.matcher.ViewMatchers.withText
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.example.qqaihelper.AiOptionsActivity
import com.example.qqaihelper.HomeActivity
import com.example.qqaihelper.LocaleHelper
import com.example.qqaihelper.R
import com.example.qqaihelper.agent.ChatCapability
import com.example.qqaihelper.agent.ChatToolPolicy
import com.example.qqaihelper.agent.ScheduleChange
import com.example.qqaihelper.agent.ScheduleReview
import com.example.qqaihelper.ai.ModelServices
import com.example.qqaihelper.ai.ProviderCapabilities
import com.example.qqaihelper.data.Item
import com.example.qqaihelper.data.ItemType
import com.example.qqaihelper.data.ScheduleDbHelper
import com.example.qqaihelper.data.ScheduleTime
import com.example.qqaihelper.reminder.ReminderNotifier
import com.example.qqaihelper.reminder.ReminderScheduler
import com.example.qqaihelper.reminder.ReminderStore
import com.google.android.material.bottomsheet.BottomSheetDialog
import java.time.LocalDate
import java.time.ZoneId
import java.util.concurrent.TimeUnit
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.hamcrest.CoreMatchers.allOf
import org.hamcrest.CoreMatchers.containsString
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SchedulePatchConversationDeviceTest {
    private val runner = InstrumentationRegistry.getInstrumentation()
    private val context = runner.targetContext
    private val prefs get() = context.getSharedPreferences(AiOptionsActivity.PREFS_NAME, Context.MODE_PRIVATE)
    private val graph by lazy { HomeActivity.graphFor(context) }
    private val policy by lazy { ChatToolPolicy(context) }
    private val zone = ZoneId.systemDefault()
    private val tomorrow = LocalDate.now(zone).plusDays(1)
    private lateinit var server: MockWebServer
    private lateinit var vm: ConversationViewModel
    private var language = LocaleHelper.LANG_SYSTEM
    private var previous = emptyMap<ChatCapability, Boolean>()
    private var itemId = 0L

    @Before fun setup() {
        assumeTrue(context.packageName == "com.github.liuchip.notify.automation")
        assumeTrue(ReminderNotifier.canNotify(context))
        resetData()
        server = MockWebServer().also { it.start() }
        runner.runOnMainSync {
            language = LocaleHelper.getCurrentLanguage()
            LocaleHelper.setLanguage(context, LocaleHelper.LANG_ZH)
        }
        val services = ModelServices(context)
        check(services.save(services.defaultId, "课题组", server.url("/v1").toString(), "", "notify-chat",
            false, true, ProviderCapabilities(toolCalling = true, streaming = false), null, null, null))
        previous = listOf(ChatCapability.EDIT, ChatCapability.REMINDERS).associateWith(policy::enabled)
        previous.keys.forEach { policy.setEnabled(it, true) }
    }

    @After fun cleanup() {
        if (!::server.isInitialized) return
        runner.runOnMainSync { LocaleHelper.setLanguage(context, language) }
        if (::vm.isInitialized && vm.state.value.sending) {
            runner.runOnMainSync { vm.cancelGeneration() }
            await { !vm.state.value.sending }
        }
        if (itemId != 0L) ReminderScheduler(context).cancel(itemId)
        previous.forEach { (group, enabled) -> policy.setEnabled(group, enabled) }
        server.shutdown()
        resetData()
    }

    private fun resetData() {
        HomeActivity.resetGraphForTests()
        context.deleteDatabase(ScheduleDbHelper.DATABASE_NAME)
        context.deleteDatabase("agent_conversations.db")
        prefs.edit().clear().commit()
    }

    private fun at(hour: Int, minute: Int) =
        ScheduleTime.iso(tomorrow.atTime(hour, minute).atZone(zone).toInstant().toEpochMilli())

    @Test fun approvingTheProposedMeetingAndReminderSendsTheCommittedReceiptToTheModel() {
        val title = "课程设计答辩会"
        val label = "带好答辩材料"
        val prompt = "把明天下午三点的课程设计答辩会改到四点，原来的提醒也改到提前十分钟。"
        val answer = "答辩会已改到明天 16:00，提醒时间是 15:50。"
        val now = System.currentTimeMillis()
        val meeting = Item(
            id = 0, type = ItemType.SCHEDULE, eventId = null, title = title,
            due = at(15, 0), dueInferred = false, dueRaw = null, rrule = null, nextOccurrence = null,
            done = false, content = "教学楼 302", sourceItems = null, mergedInto = null, deletedAt = null,
            sourceApp = null, sourceSender = null, importance = null, aiCreated = false,
            createdAt = ScheduleTime.iso(now), updatedAt = null,
        )
        itemId = graph.items.create(meeting, now, listOf(ReminderStore.Spec(at(14, 50), label)))
        ReminderScheduler(context).reconcile(itemId)
        val db = graph.helper.readableDatabase
        val original = ReminderStore.list(db, itemId)
        val oldId = original.single { it.explicit }.id
        val reminder = JSONObject().put("action", "update").put("reminder_id", oldId).put("minutes_before", 10)
        val args = JSONObject().put("item_id", itemId).put("start_time", "16:00")
            .put("reminders", JSONArray().put(reminder))
        val call = JSONObject().put("id", "patch-meeting").put("type", "function")
            .put("function", JSONObject().put("name", "update_schedule").put("arguments", args.toString()))
        enqueue(JSONObject().put("tool_calls", JSONArray().put(call)), "tool_calls")
        enqueue(JSONObject().put("content", answer), "stop")

        ActivityScenario.launch(HomeActivity::class.java).use { scenario ->
            onView(withId(R.id.chat)).perform(click())
            scenario.onActivity { vm = ChatRuntime.viewModel(it) }
            await { !vm.state.value.loading }
            onView(withId(R.id.chatComposer)).perform(replaceText(prompt), closeSoftKeyboard())
            onView(withId(R.id.chatSendButton)).check(matches(isEnabled())).perform(click())
            await { vm.approval.value != null || !vm.state.value.sending }
            assertEquals("修改事项和提醒？", vm.approval.value?.title)
            val review = onView(isRoot()).inRoot(isDialog())
            for (part in listOf("修改事项和提醒？", title, "15:00  →  16:00", "14:50  →  15:50", "提前 10 分钟", label, "拒绝", "仅允许本次")) {
                review.check(matches(hasDescendant(allOf(isDisplayed(), withText(containsString(part))))))
            }
            assertEquals(at(15, 0), graph.items.get(itemId)?.dueAt)
            assertEquals(original, ReminderStore.list(db, itemId))
            assertEquals(1, server.requestCount)
            val first = nextRequest()
            assertEquals(prompt, first.getJSONArray("messages").lastMessage().getString("content"))
            val tools = first.getJSONArray("tools")
            assertTrue((0 until tools.length()).any {
                tools.getJSONObject(it).getJSONObject("function").getString("name") == "update_schedule"
            })
            captureReviewIfRequested()
            onView(withText("仅允许本次")).inRoot(isDialog()).perform(click())
            await { !vm.state.value.sending }
            onView(withText(containsString(answer))).check(matches(isDisplayed()))
            assertEquals(at(16, 0), graph.items.get(itemId)?.dueAt)
            assertEquals("canceled", ReminderStore.get(db, oldId)?.status)
            val saved = ReminderStore.list(db, itemId).single { it.explicit && it.status == "scheduled" }
            assertEquals(at(15, 50), saved.triggerAt)
            assertEquals(label, saved.label)
            val result = nextRequest().getJSONArray("messages").lastMessage()
            assertEquals("tool", result.getString("role"))
            assertEquals("patch-meeting", result.getString("tool_call_id"))
            val receipt = JSONObject(result.getString("content"))
            assertEquals("updated", receipt.getString("status"))
            assertEquals(itemId, receipt.getLong("item_id"))
            assertEquals(oldId, receipt.getJSONArray("canceled_ids").getLong(0))
            assertEquals(saved.id, receipt.getLong("reminder_id"))
            assertEquals(saved.triggerAt, receipt.getString("trigger_at"))
            assertEquals(2, server.requestCount)
        }
    }

    @Test fun extendedReviewScrollsIndependentlyOfTheDecisionButtons() {
        val changes = List(14) { ScheduleChange("提醒 ${it + 1}", "次日 08:30", "前一天 18:30") }
        val decisions = mutableListOf<Boolean>()
        ActivityScenario.launch(HomeActivity::class.java).use { scenario ->
            runner.waitForIdleSync()
            lateinit var dialog: BottomSheetDialog
            scenario.onActivity {
                val fragment = checkNotNull(it.supportFragmentManager.findFragmentById(R.id.fragmentContainer))
                dialog = fragment.showScheduleReview(ScheduleReview("修改本地提醒？", "社团招新", 3L, changes)) {
                    decisions.add(it)
                    dialog.dismiss()
                }
            }
            val decline = onView(withId(android.R.id.button2)).inRoot(isDialog())
            val approve = onView(withId(android.R.id.button1)).inRoot(isDialog())
            decline.check(matches(isCompletelyDisplayed()))
            approve.check(matches(isCompletelyDisplayed()))
            scenario.onActivity {
                val scroll = checkNotNull(dialog.findViewById<androidx.core.widget.NestedScrollView>(R.id.scheduleReviewScroll))
                assertTrue(scroll.canScrollVertically(1))
                scroll.scrollTo(0, scroll.getChildAt(0).height)
            }
            onView(withText("提醒 14")).inRoot(isDialog()).check(matches(isCompletelyDisplayed()))
            approve.check(matches(isCompletelyDisplayed()))
            decline.check(matches(isCompletelyDisplayed())).perform(click())
            assertEquals(listOf(false), decisions)
        }
    }

    private fun enqueue(message: JSONObject, finish: String) {
        val choice = JSONObject().put("message", message.put("role", "assistant")).put("finish_reason", finish)
        server.enqueue(MockResponse().setHeader("Content-Type", "application/json")
            .setBody(JSONObject().put("choices", JSONArray().put(choice)).toString()))
    }

    private fun nextRequest(): JSONObject {
        val request = checkNotNull(server.takeRequest(5, TimeUnit.SECONDS))
        assertEquals("/v1/chat/completions", request.path)
        assertNull(request.getHeader("Authorization"))
        return JSONObject(request.body.readUtf8())
    }

    private fun JSONArray.lastMessage() = getJSONObject(length() - 1)

    private fun captureReviewIfRequested() {
        if (InstrumentationRegistry.getArguments().getString("captureReview") != "true") return
        runner.waitForIdleSync()
        runner.uiAutomation.waitForIdle(400, 5_000)
        val screen = checkNotNull(runner.uiAutomation.takeScreenshot())
        try {
            context.openFileOutput("patch-review.png", Context.MODE_PRIVATE).use {
                check(screen.compress(Bitmap.CompressFormat.PNG, 100, it))
            }
        } finally {
            screen.recycle()
        }
    }

    private fun await(condition: () -> Boolean) {
        val end = SystemClock.elapsedRealtime() + 15_000
        while (!condition() && SystemClock.elapsedRealtime() < end) SystemClock.sleep(50)
        assertTrue("Timed out waiting for the conversation", condition())
        runner.waitForIdleSync()
    }
}
