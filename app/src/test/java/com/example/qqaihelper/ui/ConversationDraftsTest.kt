package com.example.qqaihelper.ui

import android.app.Application
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.Looper
import android.view.View
import android.widget.EditText
import androidx.lifecycle.SavedStateHandle
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import com.example.qqaihelper.AiOptionsActivity
import com.example.qqaihelper.HomeActivity
import com.example.qqaihelper.R
import com.google.android.material.bottomnavigation.BottomNavigationView
import java.util.concurrent.TimeUnit
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ConversationDraftsTest {
    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val drafts = ConversationDrafts(app)

    @Before fun setUp() {
        app.getSharedPreferences(AiOptionsActivity.PREFS_NAME, 0).edit().clear().commit()
        app.getSharedPreferences("chat_drafts", 0).edit().clear().commit()
        app.deleteDatabase("agent_conversations.db")
    }

    @After fun close() {
        HomeActivity.resetGraphForTests()
        app.getSharedPreferences("chat_drafts", 0).edit().clear().commit()
        app.deleteDatabase("agent_conversations.db")
    }

    @Test fun loadingAndRestorationMergeUnboundInputExactlyOnce() {
        drafts.save("old", "draft\ntext")
        drafts.save("other", "other text")
        val savedState = SavedStateHandle()
        ConversationComposerState(savedState).waiting = "shared"
        val restored = ConversationComposerState(savedState)
        assertEquals("draft\ntext\nshared", restored.takeDraft("old", drafts))
        assertEquals("draft\ntext\nshared", restored.takeDraft("old", drafts))
        assertEquals("other text", restored.takeDraft("other", drafts))
        assertEquals("", restored.waiting)
        drafts.forget("old")
        assertEquals("", ConversationDrafts(app).read("old"))
        assertEquals("other text", ConversationDrafts(app).read("other"))
    }

    @Test fun draftsAreScopedAcrossChatChangesTabsRotationAndDeletion() {
        openChat().use { scenario ->
            lateinit var first: String
            lateinit var second: String
            lateinit var vm: ConversationViewModel
            scenario.onActivity { activity ->
                vm = ChatRuntime.viewModel(activity)
                await { !vm.state.value.loading }
                first = requireNotNull(vm.state.value.sessionId)
                activity.composer.setText("first draft")
                vm.newConversation()
                await { vm.state.value.sessionId != first }
                second = requireNotNull(vm.state.value.sessionId)
                assertEquals("", activity.composer.text.toString())
                activity.composer.setText("second draft")
                val tabs = activity.findViewById<BottomNavigationView>(R.id.bottomNav)
                tabs.selectedItemId = R.id.settings
                activity.supportFragmentManager.executePendingTransactions()
                tabs.selectedItemId = R.id.chat
                activity.supportFragmentManager.executePendingTransactions()
                assertSame(vm, ChatRuntime.viewModel(activity))
                assertEquals("second draft", activity.composer.text.toString())
                vm.selectConversation(first)
                await { vm.state.value.sessionId == first }
                assertEquals("first draft", activity.composer.text.toString())
            }
            scenario.recreate()
            scenario.onActivity { activity ->
                assertSame(vm, ChatRuntime.viewModel(activity))
                assertEquals("first draft", activity.composer.text.toString())
                vm.deleteConversation(first)
                await { vm.state.value.sessionId == second }
                assertEquals("", drafts.read(first))
                assertEquals("second draft", activity.composer.text.toString())
                vm.clearHistory()
                await { vm.state.value.sessionId != second }
                assertEquals("", drafts.read(second))
                assertEquals("", activity.composer.text.toString())
            }
        }
    }

    @Test fun rejectedSendKeepsDraftAndLatePickerCannotAttachToAnotherConversation() {
        openChat().use { scenario ->
            scenario.onActivity { activity ->
                val vm = ChatRuntime.viewModel(activity)
                await { !vm.state.value.loading }
                val original = checkNotNull(vm.state.value.sessionId)
                activity.composer.setText("unsent")
                activity.findViewById<View>(R.id.chatSendButton).performClick()
                assertFalse(vm.state.value.sending)
                assertEquals("unsent", activity.composer.text.toString())
                assertEquals("unsent", drafts.read(original))
                vm.newConversation()
                await { vm.state.value.sessionId != original }
                val uri = Uri.parse("content://samples/late")
                shadowOf(app.contentResolver).registerInputStream(uri, "private".byteInputStream())
                vm.attach(listOf(uri), expectedSession = original)
                await { !vm.state.value.importing }
                assertTrue(vm.state.value.pendingFiles.isEmpty())
                assertEquals("", activity.composer.text.toString())
                activity.composer.setText("edited")
                activity.supportFragmentManager.setFragmentResult(HomeActivity.SHARE_RESULT, Bundle().apply {
                    putString("text", "another share")
                })
                assertEquals("edited\nanother share", activity.composer.text.toString())
                assertEquals("unsent", drafts.read(original))
            }
        }
    }

    private val HomeActivity.composer: EditText get() = findViewById(R.id.chatComposer)

    private fun openChat(): ActivityScenario<HomeActivity> =
        ActivityScenario.launch(Intent(app, HomeActivity::class.java).apply {
            action = Intent.ACTION_SEND
            type = "text/plain"
            putExtra(Intent.EXTRA_TEXT, "incoming")
        })

    private fun await(done: () -> Boolean) {
        val until = System.nanoTime() + TimeUnit.SECONDS.toNanos(8)
        while (!done() && System.nanoTime() < until) {
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(10)
        }
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue("Conversation did not settle", done())
    }
}
