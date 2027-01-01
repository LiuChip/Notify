package com.example.qqaihelper.ui

import android.content.Context
import android.database.DatabaseUtils
import android.graphics.Bitmap
import android.os.SystemClock
import androidx.test.core.app.ActivityScenario
import androidx.test.espresso.Espresso.onView
import androidx.test.espresso.Espresso.pressBack
import androidx.test.espresso.action.ViewActions.click
import androidx.test.espresso.action.ViewActions.closeSoftKeyboard
import androidx.test.espresso.action.ViewActions.replaceText
import androidx.test.espresso.action.ViewActions.scrollTo
import androidx.test.espresso.assertion.ViewAssertions.matches
import androidx.test.espresso.matcher.RootMatchers.isDialog
import androidx.test.espresso.matcher.ViewMatchers.isDisplayed
import androidx.test.espresso.matcher.ViewMatchers.isEnabled
import androidx.test.espresso.matcher.ViewMatchers.withId
import androidx.test.espresso.matcher.ViewMatchers.withText
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.example.qqaihelper.HomeActivity
import com.example.qqaihelper.LocaleHelper
import com.example.qqaihelper.R
import com.example.qqaihelper.data.ScheduleDbHelper
import org.hamcrest.Matchers.not
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class QuickStartDeviceTest {
    private val runner = InstrumentationRegistry.getInstrumentation()
    private val context = runner.targetContext
    private val args = InstrumentationRegistry.getArguments()
    private val language = args.getString("guideLanguage") ?: LocaleHelper.LANG_ZH
    private val preferences get() = context.getSharedPreferences("quick_start", Context.MODE_PRIVATE)
    private var originalLanguage: String? = null

    @Before fun prepare() {
        assumeTrue(context.packageName == "com.github.liuchip.notify.automation")
        HomeActivity.resetGraphForTests()
        context.deleteDatabase(ScheduleDbHelper.DATABASE_NAME)
        preferences.edit().clear().commit()
        runner.runOnMainSync {
            originalLanguage = LocaleHelper.getCurrentLanguage()
            LocaleHelper.setLanguage(context, language)
        }
    }

    @After fun restore() {
        val original = originalLanguage ?: return
        runner.runOnMainSync { LocaleHelper.setLanguage(context, original) }
        preferences.edit().clear().commit()
        HomeActivity.resetGraphForTests()
    }

    private fun row(id: Int) = onView(withId(id))
    private fun sheet(id: Int) = row(id).inRoot(isDialog())

    private fun awaitUi(assertion: () -> Unit) {
        val deadline = SystemClock.elapsedRealtime() + 8_000
        while (true) {
            try {
                assertion()
                return
            } catch (failure: AssertionError) {
                if (SystemClock.elapsedRealtime() >= deadline) throw failure
                SystemClock.sleep(60)
            }
        }
    }

    private fun capture(name: String) {
        if (args.getString("captureGuide") != "true") return
        runner.waitForIdleSync()
        runner.uiAutomation.waitForIdle(400, 5_000)
        val bitmap = checkNotNull(runner.uiAutomation.takeScreenshot())
        try {
            context.openFileOutput("$name.png", Context.MODE_PRIVATE).use {
                check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it))
            }
        } finally { bitmap.recycle() }
    }

    @Test fun emptyHomeOffersTheRealEditorAndBackDoesNotCreateAnItem() {
        ActivityScenario.launch(HomeActivity::class.java).use {
            awaitUi { row(R.id.homeQuickStart).check(matches(isDisplayed())) }
            capture("guide-home")
            row(R.id.homeQuickStart).perform(click())
            sheet(R.id.quickStartSheet).check(matches(isDisplayed()))
            capture("guide")
            sheet(R.id.guideCreateAction).perform(scrollTo(), click())
            awaitUi { sheet(R.id.quickTitle).check(matches(isEnabled())) }
            sheet(R.id.quickTitle).perform(replaceText("Draft"), closeSoftKeyboard())
            pressBack()
            val db = HomeActivity.graphFor(context).helper.readableDatabase
            assertEquals(0L, DatabaseUtils.queryNumEntries(db, "item"))
        }
    }

    @Test fun dismissPersistsAndSearchableGuideRestoresTheExpandedChatTask() {
        ActivityScenario.launch(HomeActivity::class.java).use { scenario ->
            awaitUi { row(R.id.homeQuickStart).check(matches(isDisplayed())) }
            row(R.id.homeQuickStartDismiss).perform(click())
            row(R.id.homeQuickStart).check(matches(not(isDisplayed())))
            scenario.recreate()
            awaitUi { row(R.id.scheduleEmpty).check(matches(withText(R.string.home_today_empty))) }
            row(R.id.homeQuickStart).check(matches(not(isDisplayed())))

            row(R.id.settings).perform(click())
            val query = if (language == LocaleHelper.LANG_EN) "Quick start" else "快速上手"
            row(R.id.settingsSearch).perform(scrollTo(), replaceText(query), closeSoftKeyboard())
            row(R.id.quickStartSettingsButton).perform(scrollTo(), click())
            sheet(R.id.guideClose).perform(click())
            row(R.id.settingsSearch).check(matches(withText(query)))
            row(R.id.quickStartSettingsButton).perform(scrollTo(), click())
            sheet(R.id.guideTaskChat).perform(scrollTo(), click())
            sheet(R.id.guideModelsAction).perform(scrollTo()).check(matches(isDisplayed()))
            sheet(R.id.guideChatAction).perform(scrollTo()).check(matches(isDisplayed()))
            capture("guide-chat")
            scenario.recreate()
            sheet(R.id.guideChatAction).perform(scrollTo(), click())
            row(R.id.chatComposer).check(matches(isDisplayed()))
            scenario.onActivity { assertFalse(ChatRuntime.viewModel(it).state.value.sending) }
        }
    }
}
