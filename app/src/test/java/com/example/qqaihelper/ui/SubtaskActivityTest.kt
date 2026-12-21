package com.example.qqaihelper.ui

import android.content.Context
import android.content.Intent
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.CheckBox
import android.widget.EditText
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.core.view.descendants
import androidx.test.core.app.ApplicationProvider
import com.example.qqaihelper.HomeActivity
import com.example.qqaihelper.R
import com.example.qqaihelper.data.Item
import com.example.qqaihelper.data.ItemType
import com.example.qqaihelper.data.ScheduleDbHelper
import com.example.qqaihelper.data.ScheduleTime
import com.example.qqaihelper.data.SubtaskRepository
import com.example.qqaihelper.reminder.ReminderStore
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDialog

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class SubtaskActivityTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()

    @Before @After fun reset() {
        HomeActivity.resetGraphForTests()
        context.deleteDatabase(ScheduleDbHelper.DATABASE_NAME)
    }

    @Test fun reviewPreservesDraftsRejectsMissingTimesAndOnlyCreatesAfterConfirmation() {
        val graph = HomeActivity.graphFor(context)
        val now = graph.clock.now()
        val parentId = graph.items.create(
            Item(
                id = 0, eventId = null, type = ItemType.TASK, title = "Application", due = ScheduleTime.iso(now + 86_400_000L),
                dueInferred = false, dueRaw = null, nextOccurrence = null, rrule = null, done = false,
                content = null, sourceItems = null, mergedInto = null, deletedAt = null, sourceApp = null,
                sourceSender = null, importance = null, aiCreated = false, createdAt = ScheduleTime.iso(now), updatedAt = null,
            ),
            now, listOf(ReminderStore.Spec(ScheduleTime.iso(now + 3_600_000L))),
        )
        val repository = SubtaskRepository(graph.helper)
        val intent = Intent(context, SubtaskActivity::class.java).putExtra(SubtaskActivity.EXTRA_PARENT_ID, parentId)
        val controller = Robolectric.buildActivity(SubtaskActivity::class.java, intent).setup()
        try {
            fun click(id: Int) = controller.get().findViewById<View>(id).performClick()
            fun proposal() = controller.get().findViewById<ViewGroup>(R.id.subtasksProposalList).descendants
            fun toggle(label: Int) = proposal().filterIsInstance<CheckBox>().single { it.text == context.getString(label) }
            click(R.id.subtasksAdd)
            click(R.id.subtasksConfirm)
            assertEquals(context.getString(R.string.subtasks_invalid_title),
                controller.get().findViewById<TextView>(R.id.subtasksStatus).text.toString())
            proposal().filterIsInstance<EditText>().single().setText("Gather documents")
            assertFalse(toggle(R.string.subtasks_inherit_reminders).isChecked)
            toggle(R.string.subtasks_inherit_deadline).isChecked = false
            click(R.id.subtasksConfirm)
            assertEquals(context.getString(R.string.subtasks_missing_reminder),
                controller.get().findViewById<TextView>(R.id.subtasksStatus).text.toString())
            toggle(R.string.subtasks_inherit_reminders).isChecked = true
            controller.recreate()
            assertEquals("Gather documents", proposal().filterIsInstance<EditText>().single().text.toString())
            assertTrue(toggle(R.string.subtasks_inherit_reminders).isChecked)
            click(R.id.subtasksConfirm)
            val dialog = ShadowDialog.getLatestDialog() as AlertDialog
            assertTrue(repository.list(parentId).isEmpty())
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick()
            shadowOf(Looper.getMainLooper()).idle()
            val child = repository.list(parentId).single()
            assertEquals("Gather documents", child.title)
            assertEquals(null, child.dueAt)
            assertEquals(1, ReminderStore.list(graph.helper.readableDatabase, child.id).count { it.explicit })
            val done = controller.get().findViewById<ViewGroup>(R.id.subtasksChildren)
                .descendants.filterIsInstance<CheckBox>().single()
            assertTrue(done.contentDescription.toString().contains(child.title))
            done.performClick()
            assertEquals(1 to 1, repository.progress(parentId))
            assertTrue(controller.get().findViewById<TextView>(R.id.subtasksProgress)
                .contentDescription.toString().contains("1 / 1"))
        } finally {
            controller.destroy()
        }
    }
}
