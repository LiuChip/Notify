package com.example.qqaihelper.data

import android.content.Context
import android.os.Looper
import android.widget.Spinner
import androidx.lifecycle.SavedStateHandle
import androidx.test.core.app.ApplicationProvider
import com.example.qqaihelper.HomeActivity
import com.example.qqaihelper.R
import com.example.qqaihelper.ui.ItemEditActivity
import com.example.qqaihelper.ui.ItemEditViewModel
import com.example.qqaihelper.ui.toItemDraftBundle
import com.example.qqaihelper.ui.toItemEditDraft
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.SQLiteMode
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@SQLiteMode(SQLiteMode.Mode.NATIVE)
class ItemGroupEditTest {
    private lateinit var graph: AppGraph
    private lateinit var context: Context
    private val now get() = graph.clock.now()
    private fun event(name: String) = graph.events.createManual(name, null, null, now)

    @Before fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        HomeActivity.resetGraphForTests()
        context.deleteDatabase(ScheduleDbHelper.DATABASE_NAME)
        graph = HomeActivity.graphFor(context)
    }

    @After fun tearDown() {
        HomeActivity.resetGraphForTests()
        context.deleteDatabase(ScheduleDbHelper.DATABASE_NAME)
    }

    @Test fun selectedActiveGroupSurvivesRecreationAndArchivedGroupsAreExcluded() {
        val group = event("Coursework")
        graph.events.archive(event("Closed"), now)
        val intent = ItemEditActivity.createIntent(context, 0L, eventId = group)
        val controller = Robolectric.buildActivity(ItemEditActivity::class.java, intent).setup()
        try {
            fun spinner(): Spinner = controller.get().findViewById(R.id.itemEditEvent)
            await { spinner().selectedItem == "Coursework" }
            assertEquals(2, spinner().count)
            controller.recreate()
            await { spinner().selectedItem == "Coursework" }
            assertEquals(2, spinner().count)
        } finally {
            controller.destroy()
        }
    }

    @Test fun eventAndReminderSurviveQuickDraftHandoffAndSingleSave() {
        val group = event("Coursework")
        val draft = ItemEditViewModel.Draft(
            "Submit report", ItemType.TASK, now + 86_400_000, false, group, "PDF", now + 60_000, "ONCE",
        )
        val initial = draft.toItemDraftBundle().toItemEditDraft()
        assertEquals(draft, initial)
        val editor = ItemEditViewModel(graph, 0L, SavedStateHandle(), initialDraft = initial)
        await { editor.state.value.draft != null }
        assertEquals(draft, editor.state.value.draft)
        editor.save()
        editor.save()
        await { editor.state.value.saved || editor.state.value.error != null }
        assertEquals(null, editor.state.value.error)
        val saved = graph.items.search("Submit report").single()
        assertEquals(group, saved.eventId)
        assertEquals("PDF", saved.content)
        val reminders = com.example.qqaihelper.reminder.ReminderStore.list(graph.helper.readableDatabase, saved.id)
        assertEquals(true, reminders.any { it.triggerAt == ScheduleTime.iso(requireNotNull(draft.reminderAt)) })
    }

    @Test fun archivedTargetCannotHideNewItemAndUserCanChooseUngroupedInstead() {
        val group = event("Coursework")
        val editor = ItemEditViewModel(graph, 0L, SavedStateHandle(), initialEventId = group)
        await { editor.state.value.draft != null }
        editor.setTitle("Group test")
        editor.setDue(now + 86_400_000)
        graph.events.archive(group, now)
        editor.save()
        await { !editor.state.value.saving }
        assertEquals(ItemEditViewModel.Error.EVENT, editor.state.value.error)
        assertEquals(0, graph.items.search("Group test").size)
        editor.setEvent(null)
        editor.save()
        await { !editor.state.value.saving }
        assertEquals(null, graph.items.search("Group test").single().eventId)
    }

    @Test fun undoOfAGroupChangePreservesOtherSavedEditsAndStaleGroupsCannotBeSelected() {
        val source = event("Coursework")
        val destination = event("Student club")
        val newItem = ItemEditViewModel(graph, 0L, SavedStateHandle(), initialEventId = source)
        await { newItem.state.value.draft != null }
        newItem.setTitle("Meeting")
        newItem.setDue(now + 86_400_000)
        newItem.save()
        await { !newItem.state.value.saving }
        val id = checkNotNull(newItem.state.value.savedItemId)
        val editor = ItemEditViewModel(graph, id, SavedStateHandle())
        await { editor.state.value.draft != null }
        editor.setTitle("Team meeting")
        editor.setEvent(destination)
        graph.events.archive(destination, now)
        editor.save()
        await { !editor.state.value.saving }
        assertEquals(ItemEditViewModel.Error.EVENT, editor.state.value.error)
        assertEquals("Meeting", graph.items.get(id)?.title)
        assertEquals(source, graph.items.get(id)?.eventId)
        graph.events.unarchive(destination, now)
        editor.save()
        await { !editor.state.value.saving }
        assertEquals(destination, graph.items.get(id)?.eventId)
        val move = checkNotNull(editor.state.value.savedMove)
        graph.events.undoMove(mapOf(id to move.from), move.to, now)
        assertEquals(source, graph.items.get(id)?.eventId)
        assertEquals("Team meeting", graph.items.get(id)?.title)
        val detach = ItemEditViewModel(graph, id, SavedStateHandle())
        await { detach.state.value.draft != null }
        detach.setEvent(null)
        detach.save()
        await { !detach.state.value.saving }
        assertEquals(ItemEditViewModel.EventMove(source, null), detach.state.value.savedMove)
        assertEquals(null, graph.items.get(id)?.eventId)
    }

    private fun await(condition: () -> Boolean) {
        val end = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
        do {
            shadowOf(Looper.getMainLooper()).idle()
            if (condition()) return
            Thread.sleep(10)
        } while (System.nanoTime() < end)
        throw AssertionError("Item group editor did not settle")
    }
}
