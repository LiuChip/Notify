package com.example.qqaihelper.ui

import android.content.Context
import android.graphics.Bitmap
import android.os.SystemClock
import androidx.test.core.app.ActivityScenario
import androidx.test.espresso.Espresso.onView
import androidx.test.espresso.Espresso.pressBack
import androidx.test.espresso.action.ViewActions.click
import androidx.test.espresso.action.ViewActions.closeSoftKeyboard
import androidx.test.espresso.action.ViewActions.replaceText
import androidx.test.espresso.assertion.ViewAssertions.matches
import androidx.test.espresso.matcher.RootMatchers.isDialog
import androidx.test.espresso.matcher.ViewMatchers.isDisplayed
import androidx.test.espresso.matcher.ViewMatchers.isEnabled
import androidx.test.espresso.matcher.ViewMatchers.withId
import androidx.test.espresso.matcher.ViewMatchers.withText
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.example.qqaihelper.AiOptionsActivity
import com.example.qqaihelper.HomeActivity
import com.example.qqaihelper.LocaleHelper
import com.example.qqaihelper.R
import com.example.qqaihelper.ai.ModelServices
import com.example.qqaihelper.ai.ProviderCapabilities
import com.example.qqaihelper.data.Item
import com.example.qqaihelper.data.ItemType
import com.example.qqaihelper.data.ScheduleDbHelper
import com.example.qqaihelper.data.ScheduleTime
import com.example.qqaihelper.reminder.ReminderScheduler
import java.util.concurrent.TimeUnit
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.hamcrest.CoreMatchers.not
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
class OrganizeReviewDeviceTest {
    private val runner = InstrumentationRegistry.getInstrumentation()
    private val context = runner.targetContext
    private val graph by lazy { HomeActivity.graphFor(context) }
    private lateinit var server: MockWebServer
    private val items = mutableListOf<Long>()
    private val now = System.currentTimeMillis()
    private var language = LocaleHelper.LANG_SYSTEM
    private var course = 0L
    private var club = 0L
    private val titles = listOf("准备答辩材料", "提交课程报告", "确认招新摊位")

    @Before fun setup() {
        assumeTrue(context.packageName == "com.github.liuchip.notify.automation")
        reset()
        server = MockWebServer().also { it.start() }
        runner.runOnMainSync {
            language = LocaleHelper.getCurrentLanguage()
            LocaleHelper.setLanguage(context, LocaleHelper.LANG_ZH)
        }
        val services = ModelServices(context)
        check(services.save(services.defaultId, "课题组", server.url("/v1").toString(), "", "notify-chat",
            false, true, ProviderCapabilities(toolCalling = true, streaming = false), null, null, null))
        course = graph.events.createManual("课程设计", null, null, now)
        club = graph.events.createManual("社团招新", null, null, now)
        for ((index, title) in titles.withIndex()) {
            val due = ScheduleTime.iso(now + 86_400_000L * (index + 1))
            items += graph.items.create(Item(
                id = 0, type = ItemType.TASK, eventId = null, title = title, due = due,
                dueInferred = false, dueRaw = null, rrule = null, nextOccurrence = null,
                done = false, content = "", sourceItems = null, mergedInto = null, deletedAt = null,
                sourceApp = null, sourceSender = null, importance = null, aiCreated = false,
                createdAt = ScheduleTime.iso(now), updatedAt = null,
            ), now)
        }
    }

    private fun reset() {
        HomeActivity.resetGraphForTests()
        context.deleteDatabase(ScheduleDbHelper.DATABASE_NAME)
        context.deleteDatabase("agent_conversations.db")
        context.getSharedPreferences(AiOptionsActivity.PREFS_NAME, Context.MODE_PRIVATE).edit().clear().commit()
    }

    @After fun cleanup() {
        if (!::server.isInitialized) return
        runner.runOnMainSync { LocaleHelper.setLanguage(context, language) }
        items.forEach(ReminderScheduler(context)::cancel)
        server.shutdown()
        reset()
    }

    private fun suggest(delay: Long) {
        for ((index, item) in items.withIndex()) {
            val target = if (index < 2) course else club
            reply("""{"tool":"attach_item","args":{"item_id":$item,"event_id":$target}}""", if (index == 0) delay else 0)
        }
        reply("""{"final":"preview-ready"}""", 0)
    }

    private fun reply(message: String, delay: Long) {
        val choice = JSONObject().put("message", JSONObject().put("role", "assistant").put("content", message))
        server.enqueue(MockResponse().setHeader("Content-Type", "application/json")
            .setBody(JSONObject().put("choices", JSONArray().put(choice)).toString())
            .setBodyDelay(delay, TimeUnit.MILLISECONDS))
    }

    private fun await(block: () -> Boolean) {
        val end = SystemClock.elapsedRealtime() + 18_000
        while (!block() && SystemClock.elapsedRealtime() < end) SystemClock.sleep(50)
        assertTrue("Organizer did not reach the expected state after ${server.requestCount} requests", block())
        runner.waitForIdleSync()
    }

    private fun capture(name: String) {
        if (InstrumentationRegistry.getArguments().getString("captureOrganizer") != "true") return
        runner.waitForIdleSync()
        runner.uiAutomation.waitForIdle(400, 5_000)
        val screen = checkNotNull(runner.uiAutomation.takeScreenshot())
        try {
            context.openFileOutput("$name.png", Context.MODE_PRIVATE).use {
                check(screen.compress(Bitmap.CompressFormat.PNG, 100, it))
            }
        } finally { screen.recycle() }
    }

    private fun dialog(id: Int) = onView(withId(id)).inRoot(isDialog())
    private fun row(index: Int) = onView(withText(titles[index])).inRoot(isDialog())

    @Test fun chatProposalSurvivesMinimizeNewChatAndRotationThenAppliesOnlyTwoRows() {
        suggest(2300)
        ActivityScenario.launch(HomeActivity::class.java).use { scenario ->
            lateinit var organizer: OrganizeViewModel
            lateinit var chat: ConversationViewModel
            onView(withId(R.id.chat)).perform(click())
            scenario.onActivity {
                organizer = OrganizeViewModel.shared(it)
                chat = ChatRuntime.viewModel(it)
            }
            await { !chat.state.value.loading }
            onView(withId(R.id.chatAttachmentButton)).perform(click())
            dialog(R.id.attachOrganize).perform(click())
            dialog(R.id.organizeRequest).perform(replaceText("把课程设计和社团招新的事项分开"), closeSoftKeyboard())
            capture("organize-input")
            dialog(R.id.organizePrimary).perform(click())
            await { server.requestCount > 0 }
            dialog(R.id.organizePrimary).check(matches(withText("收起"))).perform(click())
            onView(withId(R.id.chatNewButton)).perform(click())
            await { organizer.state.value.stage == OrganizeViewModel.Stage.REVIEW }
            onView(withId(R.id.organizePending)).perform(click())
            dialog(R.id.organizePrimary).check(matches(withText("确认移动 3 项")))
            row(2).perform(click())
            row(1).perform(click())
            row(0).perform(click())
            dialog(R.id.organizePrimary).check(matches(not(isEnabled())))
            row(0).perform(click())
            row(1).perform(click())
            scenario.recreate()
            dialog(R.id.organizePrimary).check(matches(withText("确认移动 2 项")))
            capture("organize-review")
            items.forEach { assertNull(graph.items.get(it)?.eventId) }
            dialog(R.id.organizePrimary).perform(click())
            await { organizer.state.value.notice == OrganizeViewModel.Notice.APPLIED }
            assertEquals(listOf(course, course, null), items.map { graph.items.get(it)?.eventId })
            assertEquals(4, server.requestCount)
            dialog(R.id.organizeUndo).perform(click())
            await { organizer.state.value.notice == OrganizeViewModel.Notice.UNDONE }
            items.forEach { assertNull(graph.items.get(it)?.eventId) }
        }
    }

    @Test fun editsAfterPreviewOnlyMarkConflictsAndDoNotRerunTheModel() {
        suggest(0)
        ActivityScenario.launch(HomeActivity::class.java).use { scenario ->
            lateinit var organizer: OrganizeViewModel
            scenario.onActivity {
                organizer = OrganizeViewModel.shared(it)
                val fragment = checkNotNull(it.supportFragmentManager.findFragmentById(R.id.fragmentContainer))
                OrganizeDialogFragment.show(fragment.childFragmentManager)
            }
            dialog(R.id.organizeRequest).perform(replaceText("按课程和社团分组"), closeSoftKeyboard())
            dialog(R.id.organizePrimary).perform(click())
            await { organizer.state.value.stage == OrganizeViewModel.Stage.REVIEW }
            row(2).perform(click())
            pressBack()
            val original = checkNotNull(graph.items.get(items[0]))
            graph.items.update(original.copy(title = "改过的答辩材料"), System.currentTimeMillis())
            onView(withId(R.id.organizePending)).perform(click())
            await { organizer.state.value.conflicts == setOf(1) }
            onView(withText("已更改")).inRoot(isDialog()).check(matches(isDisplayed()))
            dialog(R.id.organizePrimary).check(matches(not(isEnabled())))
            capture("organize-conflict")
            row(0).perform(click())
            dialog(R.id.organizePrimary).check(matches(withText("确认移动 1 项"))).perform(click())
            await { organizer.state.value.notice == OrganizeViewModel.Notice.APPLIED }
            assertEquals(listOf(null, course, null), items.map { graph.items.get(it)?.eventId })
            assertEquals("改过的答辩材料", graph.items.get(items[0])?.title)
            assertEquals(4, server.requestCount)
        }
    }
}
