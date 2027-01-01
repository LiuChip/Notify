package com.example.qqaihelper.ui

import android.content.Context
import android.graphics.Bitmap
import androidx.appcompat.app.AppCompatDelegate
import androidx.test.espresso.matcher.ViewMatchers.withTagValue
import androidx.test.core.app.ActivityScenario
import androidx.test.espresso.Espresso.onView
import androidx.test.espresso.Espresso.pressBack
import androidx.test.espresso.action.ViewActions.click
import androidx.test.espresso.action.ViewActions.closeSoftKeyboard
import androidx.test.espresso.action.ViewActions.replaceText
import androidx.test.espresso.action.ViewActions.scrollTo
import androidx.test.espresso.assertion.ViewAssertions.matches
import androidx.test.espresso.matcher.RootMatchers.isDialog
import androidx.test.espresso.matcher.ViewMatchers.isChecked
import androidx.test.espresso.matcher.ViewMatchers.hasDescendant
import androidx.test.espresso.matcher.ViewMatchers.isDisplayed
import androidx.test.espresso.matcher.ViewMatchers.withId
import androidx.test.espresso.matcher.ViewMatchers.withText
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.example.qqaihelper.HomeActivity
import com.example.qqaihelper.BuildConfig
import com.example.qqaihelper.LocaleHelper
import com.example.qqaihelper.R
import org.hamcrest.Matchers.not
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SettingsHubDeviceTest {
    private val runner = InstrumentationRegistry.getInstrumentation()
    private val context = runner.targetContext
    private val args = InstrumentationRegistry.getArguments()
    private val preferences get() = context.getSharedPreferences("app_settings", Context.MODE_PRIVATE)
    private var language: String? = null
    private var previous = emptyMap<String, Any?>()

    @Before fun prepare() {
        assumeTrue(context.packageName == "com.github.liuchip.notify.automation")
        HomeActivity.resetGraphForTests()
        previous = preferences.all.filterKeys { it.startsWith("schedule_") }
        runner.runOnMainSync {
            language = LocaleHelper.getCurrentLanguage()
            LocaleHelper.setLanguage(context, args.getString("settingsLanguage") ?: LocaleHelper.LANG_ZH)
        }
    }

    @After fun restore() {
        val original = language ?: return
        runner.runOnMainSync { LocaleHelper.setLanguage(context, original) }
        val edit = preferences.edit()
        for (key in listOf("schedule_enabled", "schedule_start", "schedule_end")) {
            when (val value = previous[key]) {
                is String -> edit.putString(key, value)
                is Boolean -> edit.putBoolean(key, value)
                else -> edit.remove(key)
            }
        }
        edit.commit()
        HomeActivity.resetGraphForTests()
    }

    private fun capture(name: String) {
        if (args.getString("captureSettings") != "true") return
        runner.waitForIdleSync()
        runner.uiAutomation.waitForIdle(400, 5_000)
        val bitmap = checkNotNull(runner.uiAutomation.takeScreenshot())
        try {
            context.openFileOutput("$name.png", Context.MODE_PRIVATE).use {
                check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it))
            }
        } finally { bitmap.recycle() }
    }

    private fun row(id: Int) = onView(withId(id))
    private fun open(id: Int) = row(id).perform(scrollTo(), click())
    private fun sheet(id: Int) = row(id).inRoot(isDialog())
    private fun search(query: String) = row(R.id.settingsSearch).perform(scrollTo(), replaceText(query), closeSoftKeyboard())

    @Test fun aboutListsInstalledVersionAndSourceInOneSearchableGroup() {
        ActivityScenario.launch(HomeActivity::class.java).use { scenario ->
            row(R.id.settings).perform(click())
            row(R.id.sourceCodeButton).perform(scrollTo())
            capture("settings-about")
            var query = ""
            scenario.onActivity { query = it.getString(R.string.about_title) }
            search(query)
            row(R.id.checkUpdatesButton).perform(scrollTo())
                .check(matches(hasDescendant(withText(BuildConfig.VERSION_NAME))))
                .check(matches(hasDescendant(withText(R.string.about_updates))))
            row(R.id.sourceCodeButton).perform(scrollTo())
                .check(matches(hasDescendant(withText(R.string.about_code))))
            row(R.id.profileSettingsButton).check(matches(not(isDisplayed())))
            capture("settings-about-search")
        }
    }

    @Test fun workspacePermissionReturnsToSameConversationAndManualInputComesBack() {
        val policy = context.getSharedPreferences("chat_tools", Context.MODE_PRIVATE)
        val saved = policy.all["list_files"] as? Boolean
        policy.edit().putBoolean("list_files", false).commit()
        try {
            ActivityScenario.launch(HomeActivity::class.java).use { scenario ->
                row(R.id.chat).perform(click())
                lateinit var model: ConversationViewModel
                scenario.onActivity { model = ChatRuntime.viewModel(it) }
                val deadline = android.os.SystemClock.elapsedRealtime() + 5_000
                while (model.state.value.loading && android.os.SystemClock.elapsedRealtime() < deadline) {
                    Thread.sleep(20)
                }
                val id = requireNotNull(model.state.value.sessionId)
                row(R.id.chatAttachmentButton).perform(click())
                sheet(R.id.attachWorkspace).perform(click())
                sheet(R.id.workspaceGrant).check(matches(isDisplayed()))
                capture("workspace-closed")
                sheet(R.id.workspaceGrant).perform(scrollTo(), click())
                onView(withTagValue(org.hamcrest.Matchers.equalTo<Any>("permission-FILES")))
                    .inRoot(isDialog()).perform(scrollTo(), click())
                onView(withText(scenarioTitle(scenario, R.string.tools_save_changes))).inRoot(isDialog()).perform(scrollTo(), click())
                sheet(R.id.workspaceImport).check(matches(isDisplayed()))
                capture("workspace")
                pressBack()
                assertEquals(id, model.state.value.sessionId)
                row(R.id.chatAttachmentButton).perform(click())
                sheet(R.id.attachInput).perform(click())
                row(R.id.manualInputToolbar).check(matches(isDisplayed()))
                capture("manual-input")
                pressBack()
                row(R.id.chatAttachmentButton).check(matches(isDisplayed()))
                assertEquals(id, model.state.value.sessionId)
            }
        } finally {
            val editor = policy.edit()
            if (saved == null) editor.remove("list_files") else editor.putBoolean("list_files", saved)
            editor.commit()
        }
    }

    @Test fun themeAndLanguageChangesKeepTheSettingsTab() {
        val mode = AppCompatDelegate.getDefaultNightMode()
        val saved = preferences.all["appearance"] as? Int
        try {
            ActivityScenario.launch(HomeActivity::class.java).use { scenario ->
                row(R.id.settings).perform(click())
                open(R.id.appearanceSettingsButton)
                onView(withText(scenarioTitle(scenario, R.string.hub_dark))).inRoot(isDialog()).perform(click())
                row(R.id.appearanceSettingsButton).check(matches(isDisplayed()))
                assertEquals(AppCompatDelegate.MODE_NIGHT_YES, preferences.getInt("appearance", 0))
                open(R.id.languageSettingsButton)
                onView(withText("English")).inRoot(isDialog()).perform(click())
                row(R.id.languageSettingsButton).check(matches(isDisplayed()))
                onView(withText("Personal & general")).check(matches(isDisplayed()))
                open(R.id.languageSettingsButton)
                onView(withText("简体中文")).inRoot(isDialog()).perform(click())
                onView(withText("个人与通用")).check(matches(isDisplayed()))
            }
        } finally {
            val editor = preferences.edit()
            if (saved == null) editor.remove("appearance") else editor.putInt("appearance", saved)
            editor.commit()
            runner.runOnMainSync { AppCompatDelegate.setDefaultNightMode(mode) }
        }
    }

    @Test fun searchSurvivesSubpageRotationAndTabSwitch() {
        ActivityScenario.launch(HomeActivity::class.java).use { scenario ->
            row(R.id.settings).perform(click())
            capture("settings")
            search("no-such-setting")
            row(R.id.settingsNoMatch).check(matches(isDisplayed()))
            search("API")
            row(R.id.profileSettingsButton).check(matches(not(isDisplayed())))
            row(R.id.modelEndpointSettingsButton).check(matches(isDisplayed()))
            scenario.recreate()
            row(R.id.settingsSearch).check(matches(withText("API")))
            row(R.id.tools).perform(click())
            capture("tools")
            open(R.id.toolsImportButton)
            row(R.id.toolsImportPanel).check(matches(isDisplayed()))
            capture("tool-import")
            open(R.id.toolsImportSecurityButton)
            row(R.id.securityToolbar).check(matches(isDisplayed()))
            capture("tool-security")
            pressBack()
            row(R.id.toolsImportPanel).check(matches(isDisplayed()))
            row(R.id.settings).perform(click())
            row(R.id.settingsSearch).check(matches(withText("API")))
            pressBack()
            row(R.id.settingsSearch).check(matches(withText("")))
            val permission = scenarioTitle(scenario, R.string.hub_access)
            search(permission)
            capture("settings-search")
            open(R.id.permissionCenterButton)
            row(R.id.permissionToolbar).check(matches(isDisplayed()))
            capture("permissions")
            pressBack()
            row(R.id.settingsSearch).check(matches(withText(permission)))
        }
    }

    private fun scenarioTitle(scenario: ActivityScenario<HomeActivity>, id: Int): String {
        lateinit var title: String
        scenario.onActivity { title = it.getString(id) }
        return title
    }

    @Test fun overnightWindowCancelAndSaveAreSeparateAndSurviveRotation() {
        preferences.edit().putBoolean("schedule_enabled", false)
            .putString("schedule_start", "22:00").putString("schedule_end", "07:00").commit()
        ActivityScenario.launch(HomeActivity::class.java).use { scenario ->
            row(R.id.settings).perform(click())
            open(R.id.serviceWindowSettingsButton)
            sheet(R.id.analysisLimited).perform(click())
            pressBack()
            assertFalse(preferences.getBoolean("schedule_enabled", true))
            open(R.id.serviceWindowSettingsButton)
            sheet(R.id.analysisLimited).perform(click())
            scenario.recreate()
            sheet(R.id.analysisLimited).check(matches(isChecked()))
            sheet(R.id.analysisEndTime).check(matches(isDisplayed()))
            capture("settings-hours")
            sheet(R.id.analysisSave).perform(click())
            assertTrue(preferences.getBoolean("schedule_enabled", false))
            scenario.onActivity {
                assertEquals("22:00 – " + it.getString(R.string.hub_tomorrow, "07:00"), AnalysisHoursSheet.summary(it))
            }
        }
    }

    @Test fun diagnosticAndDataPagesReturnToTheOriginalList() {
        ActivityScenario.launch(HomeActivity::class.java).use {
            row(R.id.settings).perform(click())
            for ((id, child, photo) in listOf(
                Triple(R.id.localModelSettingsButton, R.id.hubPageTitle, "local-model"),
                Triple(R.id.captureRulesSettingsButton, R.id.captureListenEnabled, "capture-rules"),
                Triple(R.id.notificationHistoryButton, R.id.notificationHistoryToolbar, "notification-history"),
                Triple(R.id.draftInboxSettingsButton, R.id.draftInboxToolbar, "draft-inbox"),
                Triple(R.id.icalExchangeButton, R.id.dataPageToolbar, "icalendar"),
                Triple(R.id.backgroundSettingsButton, R.id.hubPageTitle, "background"),
                Triple(R.id.logViewerButton, R.id.hubPageTitle, "logs")
            )) {
                open(id)
                row(child).check(matches(isDisplayed()))
                if (id == R.id.logViewerButton) {
                    row(R.id.btnClearLog).perform(click())
                    sheet(android.R.id.button2).perform(click())
                } else capture(photo)
                pressBack()
                row(id).check(matches(isDisplayed()))
            }
            capture("settings-data")
        }
    }
}
