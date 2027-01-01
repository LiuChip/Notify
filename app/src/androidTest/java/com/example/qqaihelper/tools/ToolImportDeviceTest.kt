package com.example.qqaihelper.tools

import android.content.Context
import android.view.View
import android.widget.TextView
import androidx.core.content.FileProvider
import androidx.test.core.app.ActivityScenario
import androidx.test.espresso.Espresso.onView
import androidx.test.espresso.action.ViewActions.click
import androidx.test.espresso.assertion.ViewAssertions.matches
import androidx.test.espresso.matcher.ViewMatchers.isDisplayed
import androidx.test.espresso.matcher.ViewMatchers.withId
import androidx.test.espresso.matcher.ViewMatchers.withText
import androidx.test.platform.app.InstrumentationRegistry
import com.example.qqaihelper.HomeActivity
import com.example.qqaihelper.R
import com.example.qqaihelper.data.AppGraph
import com.example.qqaihelper.data.ScheduleDbHelper
import com.example.qqaihelper.ui.SecuritySettingsActivity
import com.google.android.material.bottomnavigation.BottomNavigationView
import java.io.File
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test

class ToolImportDeviceTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val policy = ThirdPartyToolPolicy(context)

    @Before fun onlyInAutomationPackage() {
        assumeTrue(context.packageName == "com.github.liuchip.notify.automation")
        policy.disable()
    }

    @Test fun disabledImportButtonsRemainUnavailableAfterCatalogLoads() {
        ActivityScenario.launch(HomeActivity::class.java).use { scenario ->
            scenario.onActivity { it.findViewById<BottomNavigationView>(R.id.bottomNav).selectedItemId = R.id.tools }
            onView(withId(R.id.toolsImportButton)).perform(click())
            onView(withId(R.id.toolsImportPanel)).check(matches(isDisplayed()))
            val deadline = android.os.SystemClock.elapsedRealtime() + 5_000
            var loaded = false
            while (!loaded && android.os.SystemClock.elapsedRealtime() < deadline) {
                InstrumentationRegistry.getInstrumentation().waitForIdleSync()
                scenario.onActivity { activity ->
                    val notice = activity.findViewById<TextView>(R.id.toolsImportNotice)
                    loaded = notice?.text == activity.getString(R.string.tools_import_disabled_notice)
                    if (loaded) {
                        assertFalse(activity.findViewById<View>(R.id.toolsImportFileButton).isEnabled)
                        assertFalse(activity.findViewById<View>(R.id.toolsImportUrlButton).isEnabled)
                    }
                }
                if (!loaded) Thread.sleep(25)
            }
            assertTrue(loaded)
        }
    }

    @Test fun warningRequiresExplicitAcknowledgement() {
        val preferences = context.getSharedPreferences("third_party_tool_policy", Context.MODE_PRIVATE)
        preferences.edit().remove("acknowledged_warning_version").commit()
        try {
            ActivityScenario.launch(SecuritySettingsActivity::class.java).use {
                onView(withId(R.id.thirdPartyToolsEnabled)).perform(click())
                onView(withText(R.string.third_party_tools_warning_message)).check(matches(isDisplayed()))
                onView(withId(android.R.id.button2)).perform(click())
                assertFalse(policy.isEnabled())
                assertTrue(policy.requiresEnableWarning())
                onView(withId(R.id.thirdPartyToolsEnabled)).perform(click())
                onView(withId(android.R.id.button1)).perform(click())
                assertTrue(policy.isEnabled())
                assertFalse(policy.requiresEnableWarning())
                onView(withId(R.id.thirdPartyToolsEnabled)).perform(click())
                assertFalse(policy.isEnabled())
            }
        } finally {
            policy.disable()
        }
    }

    @Test fun contentUriImportRequiresOptInAndOnlyStagesReviewedSource() {
        HomeActivity.resetGraphForTests()
        context.deleteDatabase(ScheduleDbHelper.DATABASE_NAME)
        val graph = AppGraph(context)
        val fixtures = File(context.filesDir, "qa-fixtures").apply { mkdirs() }
        val file = File.createTempFile("import-fixture-", ".zip", fixtures)
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
        val outside = File(context.dataDir, "qa-${UUID.randomUUID()}.py")
        fun archive(script: String) {
            ZipOutputStream(file.outputStream()).use { zip ->
                zip.putNextEntry(ZipEntry("manifest.json"))
                zip.write("""{"name":"Example","extensions":["course"],"description":"Demo","script":"reader.py"}""".toByteArray())
                zip.closeEntry()
                zip.putNextEntry(ZipEntry(script))
                zip.write("# local import fixture".toByteArray())
                zip.closeEntry()
            }
        }
        try {
            val importer = graph.toolImporter
            assertThrows(IllegalStateException::class.java) { importer.importFromUri(uri) }
            assertThrows(IllegalStateException::class.java) { importer.importFromUrl("https://example.invalid/tool.zip") }
            assertThrows(IllegalStateException::class.java) { importer.importFromAgent { error("Unexpected read") } }
            policy.enableAfterAcknowledgement()
            archive("../../${outside.name}")
            assertThrows(IllegalArgumentException::class.java) { importer.importFromUri(uri) }
            assertFalse(outside.exists())
            archive("reader.py")
            val tool = importer.importFromUri(uri)
            assertEquals(ToolRepository.STATUS_PENDING, tool.status)
            assertEquals("# local import fixture", graph.toolApprovalRepository.review(tool.id).source)
            assertTrue(File(context.cacheDir, "third-party-tool-import").listFiles().orEmpty().isEmpty())
        } finally {
            policy.disable()
            file.delete()
            graph.close()
            context.deleteDatabase(ScheduleDbHelper.DATABASE_NAME)
        }
    }
}
