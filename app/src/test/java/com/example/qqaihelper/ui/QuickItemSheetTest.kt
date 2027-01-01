package com.example.qqaihelper.ui

import android.app.DatePickerDialog
import android.app.TimePickerDialog
import android.content.Context
import android.content.DialogInterface
import android.os.Looper
import android.view.View
import android.widget.EditText
import android.widget.TextView
import androidx.core.os.bundleOf
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ApplicationProvider
import com.example.qqaihelper.HomeActivity
import com.example.qqaihelper.R
import com.example.qqaihelper.data.ItemType
import com.example.qqaihelper.data.ScheduleDbHelper
import com.example.qqaihelper.data.ScheduleTime
import com.example.qqaihelper.reminder.ReminderStore
import java.util.concurrent.TimeUnit
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class QuickItemSheetTest {
    private val context get() = ApplicationProvider.getApplicationContext<Context>()
    private val graph get() = HomeActivity.graphFor(context)

    @Before fun setUp() = clearDatabase()
    @After fun tearDown() = clearDatabase()

    private fun clearDatabase() {
        HomeActivity.resetGraphForTests()
        context.deleteDatabase(ScheduleDbHelper.DATABASE_NAME)
    }

    @Test fun quickSaveUsesTheSelectedEventAndBothReminderTimesOnlyOnce() {
        Robolectric.buildActivity(HomeActivity::class.java).setup().use { controller ->
            val home = controller.get()
            val now = graph.clock.now()
            val event = graph.events.createManual("课程设计", null, null, now)
            val saved = mutableListOf<Long>()
            home.supportFragmentManager.setFragmentResultListener(QuickItemSheet.SAVED, home) { _, data ->
                saved.add(data.getLong(ItemEditActivity.EXTRA_ITEM_ID))
            }
            val sheet = open(home, event)
            val root = sheet.requireView()
            assertTrue(root.findViewById<TextView>(R.id.quickGroup).text.contains("课程设计"))
            root.findViewById<EditText>(R.id.quickTitle).setText("  交开题报告  ")
            val save = root.findViewById<View>(R.id.quickSave)
            save.performClick()
            await { root.findViewById<TextView>(R.id.quickStatus).text == home.getString(R.string.item_edit_reminder_required) }
            assertTrue(saved.isEmpty())

            val due = now + TimeUnit.DAYS.toMillis(1)
            val reminder = now + TimeUnit.HOURS.toMillis(1)
            sheet.pick(due, false)
            sheet.pick(reminder, true)
            save.performClick()
            save.performClick()
            await { saved.isNotEmpty() && !sheet.isAdded }
            val item = requireNotNull(graph.items.get(saved.single()))
            assertEquals(ItemType.TASK, item.type)
            assertEquals(event, item.eventId)
            assertEquals("交开题报告", item.title)
            assertEquals(ScheduleTime.iso(due), item.dueAt)
            val alarms = ReminderStore.list(graph.helper.readableDatabase, item.id)
            assertEquals(ScheduleTime.iso(reminder), alarms.single { it.explicit }.triggerAt)
            assertEquals(ScheduleTime.iso(due), alarms.single { !it.explicit }.triggerAt)
        }
    }

    @Test fun switchingToTheFullEditorCarriesTheUnsavedDraftAndDoesNotPersistIt() {
        Robolectric.buildActivity(HomeActivity::class.java).setup().use { controller ->
            val home = controller.get()
            val now = graph.clock.now()
            val event = graph.events.createManual("社团招新", null, null, now)
            val sheet = open(home, event)
            val title = "领取设备"
            sheet.requireView().findViewById<EditText>(R.id.quickTitle).setText(title)
            val due = now + 7_200_000
            val reminder = now + 3_600_000
            sheet.pick(due, false)
            sheet.pick(reminder, true)
            sheet.requireView().findViewById<View>(R.id.quickFullEdit).performClick()
            val intent = requireNotNull(shadowOf(home).nextStartedActivity)
            assertEquals(ItemEditActivity::class.java.name, intent.component?.className)
            Robolectric.buildActivity(ItemEditActivity::class.java, intent).setup().use { full ->
                await { full.get().findViewById<EditText>(R.id.itemEditTitle).text.toString() == title }
                val state = ViewModelProvider(full.get())[ItemEditViewModel::class.java].state.value
                assertEquals(
                    ItemEditViewModel.Draft(title, ItemType.TASK, due, false, event, "", reminder),
                    state.draft,
                )
            }
            assertTrue(graph.items.search(title, null, null).isEmpty())
        }
    }

    @Test fun quickDraftSurvivesRotationAndClearingTheDeadlineKeepsTheReminder() {
        Robolectric.buildActivity(HomeActivity::class.java).setup().use { controller ->
            val sheet = open(controller.get(), null)
            sheet.requireView().findViewById<EditText>(R.id.quickTitle).setText("Call back")
            val now = graph.clock.now()
            sheet.pick(now + 7_200_000, false)
            sheet.pick(now + 3_600_000, true)
            await { sheet.requireView().findViewById<View>(R.id.quickClearDue).visibility == View.VISIBLE }
            sheet.requireView().findViewById<View>(R.id.quickClearDue).performClick()
            controller.recreate()
            val restored = controller.get().supportFragmentManager.fragments.filterIsInstance<QuickItemSheet>().single()
            await { restored.requireView().findViewById<EditText>(R.id.quickTitle).text.toString() == "Call back" }
            assertEquals(View.GONE, restored.requireView().findViewById<View>(R.id.quickClearDue).visibility)
            assertEquals(View.VISIBLE, restored.requireView().findViewById<View>(R.id.quickClearReminder).visibility)
        }
    }

    @Test fun cancelingTimeAfterChoosingADateLeavesTheOriginalDeadlineIntact() {
        Robolectric.buildActivity(HomeActivity::class.java).setup().use { controller ->
            val sheet = open(controller.get(), null)
            val original = graph.clock.now() + TimeUnit.DAYS.toMillis(1)
            sheet.pick(original, false)
            val due = sheet.requireView().findViewById<View>(R.id.quickDue)
            due.performClick()
            fun picker() = sheet.childFragmentManager.fragments.filterIsInstance<QuickDateTimeDialog>()
                .singleOrNull()?.dialog
            val dateDialog = picker() as DatePickerDialog
            dateDialog.datePicker.updateDate(2099, 3, 5)
            dateDialog.getButton(DialogInterface.BUTTON_POSITIVE).performClick()
            await { picker() is TimePickerDialog }
            requireNotNull(picker()).cancel()
            await { picker() == null }
            assertEquals(original, ViewModelProvider(sheet)[ItemEditViewModel::class.java].state.value.draft?.due)
        }
    }

    private fun open(home: HomeActivity, event: Long?): QuickItemSheet {
        val manager = home.supportFragmentManager
        QuickItemSheet.show(manager, event, null)
        QuickItemSheet.show(manager, event, null)
        val sheet = manager.fragments.filterIsInstance<QuickItemSheet>().single()
        await { sheet.requireView().findViewById<View>(R.id.quickTitle).isEnabled }
        return sheet
    }

    private fun QuickItemSheet.pick(millis: Long, reminder: Boolean) {
        childFragmentManager.setFragmentResult(
            QuickDateTimeDialog.RESULT,
            bundleOf(QuickDateTimeDialog.TIME to millis, QuickDateTimeDialog.REMINDER to reminder),
        )
    }

    private fun await(condition: () -> Boolean) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(8)
        do {
            shadowOf(Looper.getMainLooper()).idle()
            if (condition()) return
            Thread.sleep(10)
        } while (System.nanoTime() < deadline)
        throw AssertionError("Quick task editor did not reach expected state")
    }
}
