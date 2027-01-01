package com.example.qqaihelper.ui

import android.content.Context
import android.graphics.Bitmap
import android.os.SystemClock
import android.widget.TextView
import androidx.test.core.app.ActivityScenario
import androidx.test.espresso.Espresso.onView
import androidx.test.espresso.action.ViewActions.click
import androidx.test.espresso.action.ViewActions.closeSoftKeyboard
import androidx.test.espresso.action.ViewActions.replaceText
import androidx.test.espresso.assertion.ViewAssertions.matches
import androidx.test.espresso.matcher.RootMatchers.isDialog
import androidx.test.espresso.matcher.ViewMatchers.hasDescendant
import androidx.test.espresso.matcher.ViewMatchers.isDisplayed
import androidx.test.espresso.matcher.ViewMatchers.isEnabled
import androidx.test.espresso.matcher.ViewMatchers.withId
import androidx.test.espresso.matcher.ViewMatchers.withText
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.example.qqaihelper.HomeActivity
import com.example.qqaihelper.LocaleHelper
import com.example.qqaihelper.R
import org.hamcrest.Matchers.allOf
import org.hamcrest.Matchers.not
import org.junit.After
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ChatHeaderDeviceTest {
    private val runner = InstrumentationRegistry.getInstrumentation()
    private val context = runner.targetContext
    private val args = InstrumentationRegistry.getArguments()
    private val language = args.getString("headerLanguage") ?: LocaleHelper.LANG_ZH
    private var originalLanguage: String? = null

    @Before fun prepare() {
        assumeTrue(context.packageName == "com.github.liuchip.notify.automation")
        HomeActivity.resetGraphForTests()
        runner.runOnMainSync {
            originalLanguage = LocaleHelper.getCurrentLanguage()
            LocaleHelper.setLanguage(context, language)
        }
    }

    @After fun restore() {
        val original = originalLanguage ?: return
        runner.runOnMainSync { LocaleHelper.setLanguage(context, original) }
        HomeActivity.resetGraphForTests()
    }

    private fun row(id: Int) = onView(withId(id))
    private fun dialog(id: Int) = row(id).inRoot(isDialog())

    private fun awaitSession(
        model: ConversationViewModel,
        ready: (ConversationViewModel.State) -> Boolean = { true }
    ): String {
        val deadline = SystemClock.elapsedRealtime() + 5_000
        while (SystemClock.elapsedRealtime() < deadline) {
            val state = model.state.value
            if (!state.loading && state.sessionId != null && ready(state)) {
                runner.waitForIdleSync()
                return requireNotNull(state.sessionId)
            }
            SystemClock.sleep(30)
        }
        error("Conversation did not settle: ${model.state.value.error}")
    }

    private fun capture(name: String) {
        if (args.getString("captureHeader") != "true") return
        runner.waitForIdleSync()
        runner.uiAutomation.waitForIdle(400, 5_000)
        val bitmap = checkNotNull(runner.uiAutomation.takeScreenshot())
        try {
            context.openFileOutput("$name.png", Context.MODE_PRIVATE).use {
                check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it))
            }
        } finally { bitmap.recycle() }
    }

    @Test fun renameThenCreateAndReopenKeepsTitleAndDraft() {
        ActivityScenario.launch(HomeActivity::class.java).use { scenario ->
            row(R.id.chat).perform(click())
            lateinit var model: ConversationViewModel
            scenario.onActivity { model = ChatRuntime.viewModel(it) }
            val initial = awaitSession(model)
            row(R.id.chatNewButton).perform(click())
            val current = awaitSession(model) { it.sessionId != initial }
            val english = language == LocaleHelper.LANG_EN
            val base = if (english) "Weekend plans" else "周末安排"
            val draft = if (english) "What do I need for the hike?" else "周六去徒步要带些什么？"
            val titles = model.state.value.sessions.map { it.title }.toSet()
            val title = generateSequence(1) { it + 1 }.map { if (it == 1) base else "$base ($it)" }
                .first { it !in titles }
            lateinit var original: String
            scenario.onActivity { original = it.findViewById<TextView>(R.id.chatSessionTitle).text.toString() }
            capture("chat-header")

            row(R.id.chatComposer).perform(replaceText(draft), closeSoftKeyboard())
            row(R.id.chatRenameButton).perform(click())
            capture("chat-rename-focus")
            dialog(R.id.chatRenameInput).check(matches(allOf(isDisplayed(), withText(original))))
            dialog(R.id.chatRenameInput).perform(replaceText("   "), closeSoftKeyboard())
            dialog(android.R.id.button1).check(matches(not(isEnabled())))
            dialog(R.id.chatRenameInput).perform(replaceText(title), closeSoftKeyboard())
            dialog(android.R.id.button2).perform(click())
            row(R.id.chatSessionTitle).check(matches(withText(original)))
            row(R.id.chatComposer).check(matches(withText(draft)))

            row(R.id.chatRenameButton).perform(click())
            dialog(R.id.chatRenameInput).perform(replaceText(title))
            capture("chat-rename")
            dialog(R.id.chatRenameInput).check(matches(isDisplayed())).check { view, error ->
                if (error != null) throw error
                val field = view as TextView
                val minimum = field.resources.getDimensionPixelSize(R.dimen.notify_touch_target_min)
                check(field.height >= maxOf(minimum, field.lineHeight)) { "Title input clipped to ${field.height}px" }
            }.perform(closeSoftKeyboard())
            capture("chat-rename-closed")
            scenario.recreate()
            dialog(R.id.chatRenameInput).check(matches(withText(title))).perform(closeSoftKeyboard())
            dialog(android.R.id.button1).check(matches(isEnabled())).perform(click())
            awaitSession(model) { state ->
                state.sessionId == current && state.sessions.any { it.id == current && it.title == title }
            }
            row(R.id.chatSessionTitle).check(matches(allOf(isDisplayed(), withText(title))))
            row(R.id.chatComposer).check(matches(withText(draft)))
            capture("chat-renamed")

            row(R.id.chatNewButton).perform(click())
            awaitSession(model) { it.sessionId != current }
            row(R.id.chatComposer).check(matches(withText("")))
            row(R.id.chatHistoryButton).perform(click())
            onView(allOf(withId(R.id.historyOpen), hasDescendant(withText(title))))
                .inRoot(isDialog()).perform(click())
            awaitSession(model) { it.sessionId == current }
            row(R.id.chatSessionTitle).check(matches(withText(title)))
            row(R.id.chatComposer).check(matches(withText(draft)))
        }
    }
}
