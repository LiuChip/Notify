package com.example.qqaihelper.ui

import android.content.Context
import android.net.Uri
import android.view.View
import androidx.appcompat.app.AlertDialog
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import com.example.qqaihelper.HomeActivity
import com.example.qqaihelper.R
import com.example.qqaihelper.data.IcalendarExchange
import com.example.qqaihelper.data.IcalendarExchange.Candidate
import com.example.qqaihelper.data.IcalendarRepository
import com.example.qqaihelper.data.ScheduleDbHelper
import com.google.android.material.checkbox.MaterialCheckBox
import java.io.File
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDialog

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class IcalendarActivityTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val file = File(context.cacheDir, "import-test.ics")
    private val entries = listOf(
        Candidate("choice-1", "First", "2028-04-05T12:00:00.000Z", null, false),
        Candidate("choice-2", "Second", "2028-04-06T12:00:00.000Z", null, false)
    )

    @Before fun setUp() {
        reset()
        // Robolectric can keep the native SQLite file open on Windows even after deleteDatabase.
        // Clear the schedule fixture via the very same connection used by the activity.
        val database = HomeActivity.graphFor(context).helper.writableDatabase
        database.delete("item", null, null)
        database.delete("event", null, null)
        assertEquals(0, repository().export().count)
    }

    @After fun reset() {
        HomeActivity.resetGraphForTests()
        context.deleteDatabase(ScheduleDbHelper.DATABASE_NAME)
        file.delete()
    }

    @Test fun canCancelReselectRotateAndImportOnlyCheckedEvents() {
        file.writeText(IcalendarExchange().encode(entries))
        ActivityScenario.launch(IcalendarActivity::class.java).use { scenario ->
            scenario.onActivity { it.model().inspect(Uri.fromFile(file)) }
            scenario.await { it.model().screens.value?.preview != null }
            scenario.onActivity { activity ->
                assertEquals(setOf(0, 1), activity.model().selected)
                assertTrue(activity.choice(0).isEnabled)
                assertTrue(activity.choice(1).isEnabled)
                val confirm = activity.findViewById<View>(R.id.icalConfirm)
                activity.choice(0).performClick()
                activity.choice(1).performClick()
                assertFalse(confirm.isEnabled)
                activity.choice(1).performClick()
                assertTrue(confirm.isEnabled)
                confirm.performClick()
                (ShadowDialog.getLatestDialog() as AlertDialog).getButton(AlertDialog.BUTTON_NEGATIVE).performClick()
                assertEquals(setOf(1), activity.model().selected)
            }
            assertEquals(0, repository().export().count)
            scenario.recreate()
            scenario.onActivity { activity ->
                assertEquals(setOf(1), activity.model().selected)
                assertFalse(activity.choice(0).isChecked)
                assertTrue(activity.choice(1).isChecked)
                activity.findViewById<View>(R.id.icalConfirm).performClick()
                (ShadowDialog.getLatestDialog() as AlertDialog).getButton(AlertDialog.BUTTON_POSITIVE).performClick()
            }
            scenario.await { it.model().screens.value?.message == R.string.ical_imported }
            scenario.onActivity { assertEquals(listOf(1), it.model().screens.value?.counts) }
            assertEquals(listOf("Second"), IcalendarExchange().preview(repository().export().body).map { it.title })
        }
    }

    @Test fun unreadableFileAndStalePreviewCanBeRetriedWithoutReselectingFile() {
        file.writeText("invalid")
        ActivityScenario.launch(IcalendarActivity::class.java).use { scenario ->
            scenario.onActivity { it.model().inspect(Uri.fromFile(file)) }
            scenario.await { it.model().screens.value?.message == R.string.ical_invalid }
            file.writeText(IcalendarExchange().encode(entries))
            scenario.onActivity { it.findViewById<View>(R.id.icalRetry).performClick() }
            scenario.await { it.model().screens.value?.preview != null }
            val repository = repository()
            val preview = file.inputStream().use(repository::preview)
            repository.commit(preview, setOf(0))
            scenario.onActivity { activity ->
                activity.choice(1).performClick()
                activity.model().commit()
            }
            scenario.await { it.model().screens.value?.message == R.string.data_calendar_refresh }
            scenario.onActivity { it.findViewById<View>(R.id.icalRetry).performClick() }
            scenario.await { it.model().screens.value?.preview?.rows?.first()?.state == IcalendarRepository.State.DUPLICATE }
            scenario.onActivity { activity ->
                assertFalse(activity.choice(0).isEnabled)
                assertFalse(activity.choice(1).isChecked)
                assertFalse(activity.findViewById<View>(R.id.icalConfirm).isEnabled)
            }
        }
    }

    private fun repository() = HomeActivity.graphFor(context).let { IcalendarRepository(it.helper, it.clock) }

    private fun IcalendarActivity.model() = ViewModelProvider(this)[IcalendarViewModel::class.java]

    private fun IcalendarActivity.choice(index: Int): MaterialCheckBox =
        checkNotNull(findViewById<View>(R.id.icalPreview).findViewWithTag<MaterialCheckBox>("ical-choice-$index"))

    private fun ActivityScenario<IcalendarActivity>.await(predicate: (IcalendarActivity) -> Boolean) {
        repeat(300) {
            var ready = false
            onActivity { ready = predicate(it) }
            if (ready) return
            Thread.sleep(10)
        }
        error("Calendar screen did not reach expected state")
    }
}
