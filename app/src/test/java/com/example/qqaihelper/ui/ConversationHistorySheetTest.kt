package com.example.qqaihelper.ui

import android.content.Context
import android.os.Looper
import android.view.View
import android.widget.EditText
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.recyclerview.widget.RecyclerView
import androidx.test.core.app.ApplicationProvider
import com.example.qqaihelper.HomeActivity
import com.example.qqaihelper.R
import com.example.qqaihelper.data.ConversationSession
import com.example.qqaihelper.data.ConversationStore
import com.example.qqaihelper.data.ScheduleDbHelper
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.concurrent.TimeUnit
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
class ConversationHistorySheetTest {
    private val context get() = ApplicationProvider.getApplicationContext<Context>()

    @Before fun start() = reset()
    @After fun finish() = reset()

    private fun reset() {
        HomeActivity.resetGraphForTests()
        context.deleteDatabase("agent_conversations.db")
        context.deleteDatabase(ScheduleDbHelper.DATABASE_NAME)
    }

    @Test fun searchUsesTranslatedDefaultButNeverTranslatesAManualTitle() {
        val auto = ConversationSession("1", ConversationStore.DEFAULT_TITLE, 2)
        val manual = auto.copy(id = "2", customTitle = true)
        val state = ConversationViewModel.State(sessions = listOf(auto, manual))
        val zone = ZoneId.of("UTC")
        val english = historyRows(state, "new chat", zone, "New chat").single()
        assertEquals(auto.copy(title = "New chat"), english.session)
        assertEquals(manual, historyRows(state, manual.title, zone, "New chat").single().session)
    }

    @Test fun dayHeadersAreLocalAndRecomputedAfterFilteringAcrossFallBack() {
        val zone = ZoneId.of("America/New_York")
        val sessions = listOf(
            ConversationSession("1", "Other", Instant.parse("2026-11-01T06:30:00Z").toEpochMilli()),
            ConversationSession("2", "Lab", Instant.parse("2026-11-01T05:30:00Z").toEpochMilli()),
            ConversationSession("3", "LAB", Instant.parse("2026-11-01T03:59:59Z").toEpochMilli()),
        )
        val state = ConversationViewModel.State(sessions = sessions, sessionId = "2", loading = false)
        val day = LocalDate.of(2026, 11, 1)
        assertEquals(listOf(day, null, day.minusDays(1)), historyRows(state, "", zone).map { it.heading })
        val filtered = historyRows(state, "lab", zone)
        assertEquals(listOf(day, day.minusDays(1)), filtered.map { it.heading })
        assertEquals(listOf(true, false), filtered.map { it.current })
        assertTrue(filtered.all { it.enabled })
        val sending = state.copy(sending = true)
        assertEquals(R.string.chat_history_busy, sending.historyNotice())
        assertFalse(historyRows(sending, "", zone).any { it.enabled })
        assertFalse(historyRows(state.copy(importing = true), "", zone).any { it.enabled })
    }

    @Test @Config(qualifiers = "w320dp-h640dp-night")
    fun searchHidesClearAllAndSwitchesBySessionId() {
        val older = seed()
        Robolectric.buildActivity(HomeActivity::class.java).setup().use { owner ->
            val home = owner.get()
            val model = ChatRuntime.viewModel(home)
            await { !model.state.value.loading }
            val root = open(home)
            assertTrue(row(root, 0).findViewById<View>(R.id.historyOpen).isSelected)
            val search = root.findViewById<EditText>(R.id.historySearch)
            search.setText("none")
            assertEquals(View.VISIBLE, root.findViewById<View>(R.id.historyEmpty).visibility)
            assertEquals(View.GONE, root.findViewById<View>(R.id.historyClearAll).visibility)
            search.setText("  Alpha ")
            await { root.findViewById<RecyclerView>(R.id.historySessions).adapter?.itemCount == 1 }
            val match = row(root, 0)
            assertEquals("alpha", match.findViewById<TextView>(R.id.historySessionTitle).text.toString())
            assertEquals(View.VISIBLE, match.findViewById<View>(R.id.historyDay).visibility)
            match.findViewById<View>(R.id.historyOpen).performClick()
            await { model.state.value.sessionId == older }
            assertEquals(2, model.state.value.sessions.size)
        }
    }

    @Test fun deletingAndClearingRequireConfirmationAndKeepAUsableSession() {
        val older = seed()
        Robolectric.buildActivity(HomeActivity::class.java).setup().use { owner ->
            val home = owner.get()
            val model = ChatRuntime.viewModel(home)
            await { !model.state.value.loading }
            val active = model.state.value.sessionId
            val root = open(home)
            val old = row(root, 1)
            old.findViewById<View>(R.id.historyOpen).performLongClick()
            confirm(AlertDialog.BUTTON_NEGATIVE)
            assertEquals(2, model.state.value.sessions.size)
            old.findViewById<View>(R.id.historyDelete).performClick()
            confirm(AlertDialog.BUTTON_POSITIVE)
            await { model.state.value.sessions.none { it.id == older } }
            assertEquals(active, model.state.value.sessionId)
            val clear = open(home).findViewById<View>(R.id.historyClearAll)
            clear.performClick()
            confirm(AlertDialog.BUTTON_NEGATIVE)
            assertEquals(active, model.state.value.sessionId)
            clear.performClick()
            confirm(AlertDialog.BUTTON_POSITIVE)
            await { model.state.value.sessionId != active }
            assertEquals(1, model.state.value.sessions.size)
            assertTrue(model.state.value.messages.isEmpty())
        }
    }

    @Test fun aNewSessionInvalidatesAnOpenClearAllConfirmation() {
        seed()
        Robolectric.buildActivity(HomeActivity::class.java).setup().use { owner ->
            val home = owner.get()
            val model = ChatRuntime.viewModel(home)
            await { !model.state.value.loading }
            val root = open(home)
            root.findViewById<View>(R.id.historyClearAll).performClick()
            model.newConversation()
            await { model.state.value.sessions.size == 3 }
            confirm(AlertDialog.BUTTON_POSITIVE)
            assertTrue(home.supportFragmentManager.findFragmentByTag("history") is ConversationHistorySheet)
            assertEquals(3, model.state.value.sessions.size)
        }
    }

    private fun seed(): String {
        val store = ConversationStore(context)
        return try {
            val older = store.createSession(100L).id
            store.addMessage(older, "user", "alpha", now = 200L)
            store.addMessage(store.createSession(300L).id, "user", "beta", now = 400L)
            older
        } finally {
            store.close()
        }
    }

    private fun open(home: HomeActivity): View {
        val sheet = ConversationHistorySheet()
        sheet.showNow(home.supportFragmentManager, "history")
        val root = sheet.requireView()
        await { (root.findViewById<RecyclerView>(R.id.historySessions).adapter?.itemCount ?: 0) > 0 }
        return root
    }

    private fun row(root: View, index: Int): View {
        val list = root.findViewById<RecyclerView>(R.id.historySessions)
        val exact = View.MeasureSpec.makeMeasureSpec(900, View.MeasureSpec.EXACTLY)
        list.measure(exact, exact)
        list.layout(0, 0, 900, 900)
        return requireNotNull(list.findViewHolderForAdapterPosition(index)).itemView
    }

    private fun confirm(which: Int) {
        (ShadowDialog.getLatestDialog() as AlertDialog).getButton(which).performClick()
        shadowOf(Looper.getMainLooper()).idle()
    }

    private fun await(condition: () -> Boolean) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(8)
        do {
            shadowOf(Looper.getMainLooper()).idle()
            if (condition()) return
            Thread.sleep(10)
        } while (System.nanoTime() < deadline)
        throw AssertionError("Conversation history did not reach the expected state")
    }
}
