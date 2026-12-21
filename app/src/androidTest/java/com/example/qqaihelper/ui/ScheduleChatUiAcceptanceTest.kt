package com.example.qqaihelper.ui

import android.content.Context
import android.widget.DatePicker
import android.widget.TimePicker
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.espresso.Espresso.onView
import androidx.test.espresso.action.ViewActions.click
import androidx.test.espresso.action.ViewActions.closeSoftKeyboard
import androidx.test.espresso.action.ViewActions.replaceText
import androidx.test.espresso.assertion.ViewAssertions.matches
import androidx.test.espresso.matcher.ViewMatchers.isDisplayed
import androidx.test.espresso.matcher.ViewMatchers.withId
import androidx.test.espresso.matcher.ViewMatchers.withText
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.example.qqaihelper.AiOptionsActivity
import com.example.qqaihelper.ai.ModelCredentials
import com.example.qqaihelper.HomeActivity
import com.example.qqaihelper.R
import com.example.qqaihelper.data.ScheduleDbHelper
import com.example.qqaihelper.ui.HomeActivityTestAccess.openScheduleTab
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.concurrent.TimeUnit
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.hamcrest.CoreMatchers.containsString
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ScheduleChatUiAcceptanceTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private lateinit var server: MockWebServer
    private lateinit var prefs: android.content.SharedPreferences
    private val original = mutableMapOf<String, Any?>()
    private val zone get() = ZoneId.systemDefault()

    @Before fun setUp() {
        // The setup resets databases. Never run it on a release or manual acceptance install.
        assumeTrue(context.packageName == "com.github.liuchip.notify.automation")
        HomeActivity.resetGraphForTests()
        context.deleteDatabase(ScheduleDbHelper.DATABASE_NAME)
        context.deleteDatabase("agent_conversations.db")
        server = MockWebServer().also { it.start() }
        prefs = context.getSharedPreferences(AiOptionsActivity.PREFS_NAME, Context.MODE_PRIVATE)
        listOf(AiOptionsActivity.KEY_API_URL, AiOptionsActivity.KEY_API_KEY, AiOptionsActivity.KEY_MODEL_NAME,
            AiOptionsActivity.KEY_LOCAL_MODEL_ENABLED, ModelCredentials.SEALED)
            .forEach { key -> original[key] = prefs.all[key] }
        prefs.edit().remove(ModelCredentials.SEALED)
            .putString(AiOptionsActivity.KEY_API_URL, server.url("/v1").toString())
            .putString(AiOptionsActivity.KEY_API_KEY, "test-only-not-a-real-secret")
            .putString(AiOptionsActivity.KEY_MODEL_NAME, "test-model")
            .putBoolean(AiOptionsActivity.KEY_LOCAL_MODEL_ENABLED, false)
            .commit()
    }

    @After fun tearDown() {
        if (!::prefs.isInitialized) return
        HomeActivity.resetGraphForTests()
        val edit = prefs.edit()
        original.forEach { (key, value) ->
            when (value) {
                is String -> edit.putString(key, value)
                is Boolean -> edit.putBoolean(key, value)
                is Int -> edit.putInt(key, value)
                is Long -> edit.putLong(key, value)
                else -> edit.remove(key)
            }
        }
        edit.commit()
        server.shutdown()
    }

    @Test fun sendingChineseMeetingWritesItAndScheduleTabShowsTheSavedItem() {
        val localDate = LocalDate.of(2099, 12, 16)
        val localStart = localDate.atTime(17, 0).atZone(zone).toInstant()
        val due = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'")
            .withZone(ZoneId.of("UTC")).format(localStart)
        val args = org.json.JSONObject.quote("""{"title":"UI 验收会议","start_date":"2099-12-16","start_time":"17:00"}""")
        server.enqueue(MockResponse().setHeader("Content-Type", "text/event-stream").setBody(
            """data: {"choices":[{"delta":{"tool_calls":[{"index":0,"id":"call-ui","type":"function","function":{"name":"create_schedule","arguments":$args}}]},"finish_reason":"tool_calls"}]}""" +
                "\n\ndata: [DONE]\n\n"))
        server.enqueue(stream("已添加到日程：UI 验收会议"))

        ActivityScenario.launch(HomeActivity::class.java).use {
            onView(withId(R.id.chat)).perform(click())
            onView(withId(R.id.chatComposer)).check(matches(isDisplayed()))
                .perform(replaceText("2099年12月16日晚上5点开会"))
            onView(withId(R.id.chatSendButton)).perform(click())
            awaitUi {
                onView(withText(containsString("已添加到日程：UI 验收会议"))).check(matches(isDisplayed()))
            }
            val graph = HomeActivity.graphFor(context)
            val saved = graph.items.search("UI 验收会议").single()
            assertEquals(due, saved.due)
            val request = server.takeRequest(5, TimeUnit.SECONDS)
            assertNotNull(request)
            assertEquals("/v1/chat/completions", request!!.path)
            val payload = org.json.JSONObject(request.body.readUtf8())
            assertEquals("auto", payload.getString("tool_choice"))
            assertEquals("create_schedule", payload.getJSONArray("tools").getJSONObject(0).getJSONObject("function").getString("name"))
            val followUp = checkNotNull(server.takeRequest(5, TimeUnit.SECONDS))
            val messages = org.json.JSONObject(followUp.body.readUtf8()).getJSONArray("messages")
            val result = messages.getJSONObject(messages.length() - 1)
            assertEquals("tool", result.getString("role"))
            assertEquals("call-ui", result.getString("tool_call_id"))
            assertEquals("created", org.json.JSONObject(result.getString("content")).getString("status"))
            assertEquals(null, server.takeRequest(500, TimeUnit.MILLISECONDS))

            onView(withId(R.id.schedule)).perform(click())
            awaitUi { onView(withText("UI 验收会议")).check(matches(isDisplayed())) }
            onView(withText(containsString("2099"))).check(matches(isDisplayed()))
        }
    }

    @Test fun rejectedChatRequestShowsHttpStatusWithoutLeakingResponseOrClaimingSuccess() {
        server.enqueue(MockResponse().setResponseCode(404).setBody("private-response"))
        ActivityScenario.launch(HomeActivity::class.java).use {
            onView(withId(R.id.chat)).perform(click())
            onView(withId(R.id.chatComposer)).perform(replaceText("明天17:00开会"))
            onView(withId(R.id.chatSendButton)).perform(click())
            awaitUi { onView(withText(containsString("HTTP 404"))).check(matches(isDisplayed())) }
            val store = com.example.qqaihelper.data.ConversationStore(context)
            try {
                val reply = store.messages(checkNotNull(store.latestSession()).id).last()
                assertTrue(reply.content.contains("未写入"))
                assertTrue(!reply.content.contains("private-response"))
                assertTrue(reply.events.none { it.contains("完成结构化分析") || it.contains("已写入") })
            } finally {
                store.close()
            }
            assertTrue(HomeActivity.graphFor(context).items.search("开会").isEmpty())
        }
    }

    @Test fun scheduleNewButtonOpensAndSavesAVisibleScheduleItem() {
        val title = "UI 新建按钮验收"
        ActivityScenario.launch(HomeActivity::class.java).use {
            openScheduleTab()
            onView(withId(R.id.scheduleCreateEvent)).perform(click())
            awaitUi { onView(withId(R.id.itemEditTitle)).check(matches(isDisplayed())) }
            onView(withId(R.id.itemEditHeading)).check(matches(withText(R.string.item_create_heading)))
            onView(withId(R.id.itemEditTitle)).perform(replaceText(title), closeSoftKeyboard())

            onView(withId(R.id.itemEditDate)).perform(click())
            onView(androidx.test.espresso.matcher.ViewMatchers.withClassName(org.hamcrest.CoreMatchers.`is`(DatePicker::class.java.name))).perform(object : androidx.test.espresso.ViewAction {
                override fun getConstraints() = androidx.test.espresso.matcher.ViewMatchers.isAssignableFrom(DatePicker::class.java)
                override fun getDescription() = "select a future schedule date"
                override fun perform(uiController: androidx.test.espresso.UiController, view: android.view.View) {
                    (view as DatePicker).updateDate(2099, 5, 16)
                }
            })
            onView(withId(android.R.id.button1)).perform(click())

            onView(withId(R.id.itemEditTime)).perform(click())
            onView(androidx.test.espresso.matcher.ViewMatchers.withClassName(org.hamcrest.CoreMatchers.`is`(TimePicker::class.java.name))).perform(object : androidx.test.espresso.ViewAction {
                override fun getConstraints() = androidx.test.espresso.matcher.ViewMatchers.isAssignableFrom(TimePicker::class.java)
                override fun getDescription() = "select 17:00"
                override fun perform(uiController: androidx.test.espresso.UiController, view: android.view.View) {
                    (view as TimePicker).hour = 17
                    view.minute = 0
                }
            })
            onView(withId(android.R.id.button1)).perform(click())
            androidx.test.espresso.Espresso.closeSoftKeyboard()
            onView(withId(R.id.itemEditSave)).check(matches(isDisplayed())).perform(click())

            val graph = HomeActivity.graphFor(context)
            awaitUi { assertNotNull(graph.items.search(title).singleOrNull()) }
            val saved = graph.items.search(title).single()
            val expected = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'")
                .withZone(ZoneId.of("UTC"))
                .format(LocalDate.of(2099, 6, 16).atTime(17, 0).atZone(zone).toInstant())
            assertEquals(expected, saved.due)
        }
        ActivityScenario.launch(HomeActivity::class.java).use {
            openScheduleTab()
            awaitUi { onView(withText(title)).check(matches(isDisplayed())) }
        }
    }

    private fun stream(content: String) = MockResponse()
        .setHeader("Content-Type", "text/event-stream")
        .setBody("data: {\"choices\":[{\"delta\":{\"content\":${org.json.JSONObject.quote(content)}}}]}\n\ndata: [DONE]\n\n")

    private fun awaitUi(assertion: () -> Unit) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(20)
        var last: Throwable? = null
        while (System.nanoTime() < deadline) {
            try {
                assertion()
                return
            } catch (e: Throwable) {
                last = e
                Thread.sleep(120)
            }
        }
        throw AssertionError("UI condition not met", last)
    }
}

/** Keeps tab navigation in this test explicit without relying on navigation menu position. */
private object HomeActivityTestAccess {
    fun openScheduleTab() = onView(withId(R.id.schedule)).perform(click())
}
