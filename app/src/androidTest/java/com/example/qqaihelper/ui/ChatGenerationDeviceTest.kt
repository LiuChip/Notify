package com.example.qqaihelper.ui

import android.app.Activity
import android.app.NotificationManager
import android.content.Context
import android.os.SystemClock
import android.widget.EditText
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import com.example.qqaihelper.AiOptionsActivity
import com.example.qqaihelper.HomeActivity
import com.example.qqaihelper.R
import com.example.qqaihelper.agent.AgentRunStore
import com.example.qqaihelper.ai.ModelServices
import com.example.qqaihelper.ai.ProviderCapabilities
import com.google.android.material.bottomnavigation.BottomNavigationView
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** Exercise real Android service starts and notification PendingIntents in the automation app. */
@RunWith(AndroidJUnit4::class)
class ChatGenerationDeviceTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val notifications get() = context.getSystemService(NotificationManager::class.java)
    private val server = MockWebServer()
    private val gate = CountDownLatch(1)
    private lateinit var vm: ConversationViewModel
    private val prefs get() = context.getSharedPreferences(AiOptionsActivity.PREFS_NAME, 0)
    private val automation get() = context.packageName == "com.github.liuchip.notify.automation"

    @Before fun setup() {
        assumeTrue(automation)
        HomeActivity.resetGraphForTests()
        context.deleteDatabase("agent_conversations.db")
        prefs.edit().clear().commit()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                gate.await(25, TimeUnit.SECONDS)
                return MockResponse().setBody("""{"choices":[{"message":{"content":"finished"},"finish_reason":"stop"}]}""")
            }
        }
        server.start()
        val services = ModelServices(context)
        check(services.save(services.defaultId, "device", server.url("/v1").toString(), "", "local",
            false, true, ProviderCapabilities(streaming = false), null, null, null))
    }

    @After fun cleanup() {
        if (!automation) return
        gate.countDown()
        if (::vm.isInitialized) {
            vm.cancelGeneration()
            await { !vm.state.value.sending }
        }
        server.shutdown()
        prefs.edit().clear().commit()
        HomeActivity.resetGraphForTests()
    }

    private fun startChat(scenario: ActivityScenario<HomeActivity>) {
        scenario.onActivity { activity ->
            activity.findViewById<BottomNavigationView>(R.id.bottomNav).selectedItemId = R.id.chat
            vm = ChatRuntime.viewModel(activity)
        }
        await { !vm.state.value.loading }
    }

    private fun progress() = notifications.activeNotifications.firstOrNull {
        it.notification.channelId == "chat_generation"
    }?.notification

    // A notification may deliver onNewIntent or open a new Home above an unsaved editor.
    // Observe the foreground activity without relying on the original scenario being resumed.
    private inline fun <reified T : Activity> awaitResumed(crossinline ready: (T) -> Boolean = { true }): T {
        val runner = InstrumentationRegistry.getInstrumentation()
        val monitor = ActivityLifecycleMonitorRegistry.getInstance()
        var activity: T? = null
        await {
            runner.runOnMainSync {
                activity = monitor.getActivitiesInStage(Stage.RESUMED).filterIsInstance<T>().firstOrNull { ready(it) }
            }
            activity != null
        }
        runner.waitForIdleSync()
        return checkNotNull(activity)
    }

    @Test fun backgroundReplySurvivesTabRotationAndNotificationReturn() {
        assumeTrue(notifications.areNotificationsEnabled())
        ActivityScenario.launch(HomeActivity::class.java).use { scenario ->
            startChat(scenario)
            scenario.onActivity { assertTrue(vm.send("private question")) }
            await { server.requestCount == 1 && progress() != null }
            val notification = checkNotNull(progress())
            assertFalse(notification.extras.toString().contains("private question"))
            scenario.onActivity { it.findViewById<BottomNavigationView>(R.id.bottomNav).selectedItemId = R.id.settings }
            scenario.recreate()
            scenario.moveToState(Lifecycle.State.CREATED)
            assertTrue(vm.state.value.sending)
            notification.contentIntent.send()
            // ActivityScenario.state cannot be queried during STARTED -> RESUMED.
            awaitResumed<HomeActivity>()
            scenario.onActivity {
                assertSame(vm, ChatRuntime.viewModel(it))
                assertEquals(R.id.chat, it.findViewById<BottomNavigationView>(R.id.bottomNav).selectedItemId)
            }
            gate.countDown()
            await { !vm.state.value.sending && progress() == null }
            assertEquals("finished", vm.state.value.messages.last().content)
            assertEquals(1, server.requestCount)
        }
    }

    @Test fun openingChatNotificationPreservesAnUnsavedScheduleEditorOnBack() {
        assumeTrue(notifications.areNotificationsEnabled())
        val runner = InstrumentationRegistry.getInstrumentation()
        val title = "答辩材料（尚未保存）"
        ActivityScenario.launch(HomeActivity::class.java).use { scenario ->
            startChat(scenario)
            scenario.onActivity { assertTrue(vm.send("keep editor")) }
            await { server.requestCount == 1 && progress() != null }
            scenario.onActivity {
                it.findViewById<BottomNavigationView>(R.id.bottomNav).selectedItemId = R.id.schedule
                it.startActivity(ItemEditActivity.createIntent(it, 0L))
            }
            val editor = awaitResumed<ItemEditActivity> {
                it.findViewById<EditText>(R.id.itemEditTitle).let { field -> field.isShown && field.isEnabled }
            }
            try {
                runner.runOnMainSync { editor.findViewById<EditText>(R.id.itemEditTitle).setText(title) }
                checkNotNull(progress()).contentIntent.send()
                val chat = awaitResumed<HomeActivity>()
                runner.runOnMainSync {
                    assertEquals(R.id.chat, chat.findViewById<BottomNavigationView>(R.id.bottomNav).selectedItemId)
                    assertSame(vm, ChatRuntime.viewModel(chat))
                    assertTrue(vm.state.value.sending)
                    chat.onBackPressedDispatcher.onBackPressed()
                }
                val restored = awaitResumed<ItemEditActivity>()
                runner.runOnMainSync {
                    assertEquals(title, restored.findViewById<EditText>(R.id.itemEditTitle).text.toString())
                }
                assertEquals(1, server.requestCount)
            } finally {
                runner.runOnMainSync { if (!editor.isDestroyed) editor.finish() }
                gate.countDown()
                await { !vm.state.value.sending && progress() == null }
            }
        }
    }

    @Test fun activityCanBeClosedAndReopenedAndOldStopCannotCancelANewerTurn() {
        assumeTrue(notifications.areNotificationsEnabled())
        val first = ActivityScenario.launch(HomeActivity::class.java)
        first.use {
            startChat(it)
            it.onActivity { assertTrue(vm.send("first")) }
            await { server.requestCount == 1 && progress() != null }
        }
        val old = checkNotNull(progress()).actions.single().actionIntent
        ActivityScenario.launch(HomeActivity::class.java).use { second ->
            second.onActivity {
                assertSame(vm, ChatRuntime.viewModel(it))
                vm.cancelGeneration()
            }
            await { !vm.state.value.sending && progress() == null }
            second.onActivity { assertTrue(vm.send("second")) }
            await { server.requestCount == 2 && progress() != null }
            val stop = checkNotNull(progress()).actions.single().actionIntent
            assertNotEquals(old, stop)
            old.send()
            androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().waitForIdleSync()
            assertTrue(vm.state.value.sending)
            stop.send()
            await { !vm.state.value.sending && progress() == null }
            val runs = HomeActivity.graphFor(context).agentRuns.listForSession(checkNotNull(vm.state.value.sessionId))
            assertEquals(2, runs.size)
            assertTrue(runs.all { it.status == AgentRunStore.Status.CANCELLED })
            assertTrue(vm.state.value.messages.all { it.complete })
        }
    }

    @Test fun immediateStopLeavesNoUnfinishedAssistantOrReplayedWrite() {
        ActivityScenario.launch(HomeActivity::class.java).use { scenario ->
            startChat(scenario)
            scenario.onActivity {
                assertTrue(vm.send("cancel before request"))
                vm.cancelGeneration()
            }
            await { !vm.state.value.sending && progress() == null }
            val messages = vm.state.value.messages
            assertEquals(2, messages.size)
            assertTrue(messages.last().complete)
            assertEquals(0, server.requestCount)
        }
    }

    private fun await(done: () -> Boolean) {
        val end = SystemClock.elapsedRealtime() + 10000
        while (!done() && SystemClock.elapsedRealtime() < end) Thread.sleep(40)
        assertTrue("Timed out waiting for generation or notification state", done())
    }
}
