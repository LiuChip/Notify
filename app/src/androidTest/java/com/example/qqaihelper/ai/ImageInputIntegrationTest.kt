package com.example.qqaihelper.ai

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.example.qqaihelper.data.Clock
import com.example.qqaihelper.data.DraftRepository
import com.example.qqaihelper.data.EventRepository
import com.example.qqaihelper.data.ItemRepository
import com.example.qqaihelper.data.ProfileRepository
import com.example.qqaihelper.data.ScheduleDbHelper
import com.example.qqaihelper.input.ImageInputController
import com.example.qqaihelper.input.ImageTicket
import com.example.qqaihelper.input.ImageInputState
import com.example.qqaihelper.ui.AnalysisState
import com.example.qqaihelper.ui.InputViewModel
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ImageInputIntegrationTest {
    private lateinit var context: Context
    private lateinit var helper: ScheduleDbHelper
    private lateinit var db: SQLiteDatabase
    private lateinit var items: ItemRepository
    private lateinit var events: EventRepository
    private lateinit var drafts: DraftRepository
    private lateinit var profiles: ProfileRepository

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        context.deleteDatabase(ScheduleDbHelper.DATABASE_NAME)
        helper = ScheduleDbHelper(context)
        db = helper.writableDatabase
        items = ItemRepository(helper)
        events = EventRepository(helper)
        drafts = DraftRepository(helper)
        profiles = ProfileRepository(helper)
    }

    @After
    fun tearDown() {
        helper.close()
        context.deleteDatabase(ScheduleDbHelper.DATABASE_NAME)
    }

    @Test
    fun consentedImageEditedTextUsesSharedAnalysisAndPersistsItem() {
        val clock = FixedClock(NOW)
        db.execSQL("INSERT INTO item(type,title,due,created_at) VALUES('memo','Existing schedule context','2028-01-01T00:00:00.000Z','2027-01-01T00:00:00.000Z')")
        profiles.insert("Existing profile context", 0.9, "test", null, NOW)

        var recognizerCalls = 0
        var analysisCalls = 0
        val payload = ImagePayload("image/png", byteArrayOf(1, 2, 3))
        val confirmedText = "Edited text from the photographed invitation"
        val coordinator = AnalysisCoordinator(items, profiles, object : LlmClient {
            override suspend fun complete(system: String, user: String, timeoutMs: Long): String {
                analysisCalls++
                assertTrue(user.contains("Existing schedule context"))
                assertTrue(user.contains("Existing profile context"))
                assertTrue(user.contains(confirmedText))
                assertFalse(user.contains("Unreviewed OCR text"))
                return """{"action":"create","confidence":0.9,"reason":"invitation","title":"Image-derived appointment","due_text":"2027-05-01T14:00:00.000Z","type":"schedule"}"""
            }
        }, clock)
        val viewModel = InputViewModel(coordinator, DecisionApplier(items, events, drafts, helper, clock)) {
            items.queryEffective(NOW)
        }
        val endpoint = ImageEndpoint("https://image.example.test/v1/chat/completions", "test-key", "vision-test")
        val terminalState = java.util.concurrent.atomic.AtomicReference<AnalysisState?>(null)
        val mainObserverReady = CountDownLatch(1)
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            viewModel.state.observeForever { state ->
                if (state !is AnalysisState.Idle && state !is AnalysisState.Loading) {
                    terminalState.set(state)
                    mainObserverReady.countDown()
                }
            }
        }
        ImageInputController(
            recognizerFor = {
                ImageRecognizer { image ->
                    recognizerCalls++
                    assertEquals(payload.mimeType, image.mimeType)
                    assertTrue(payload.bytes.contentEquals(image.bytes))
                    // Recognition receives only the image payload, never schedule/profile context.
                    "Unreviewed OCR text"
                }
            },
            submitReviewedText = viewModel::tryAnalyzeText,
            dispatcher = Dispatchers.Unconfined,
        ).use { controller ->
            controller.select(endpoint) { payload }
            val consent = controller.state.value as ImageInputState.AwaitingConsent
            assertEquals(0, recognizerCalls)
            assertEquals(0, analysisCalls)
            assertEquals(1L, countRows("item"))

            controller.allowUpload(consent.ticket)
            val preview = controller.state.value as ImageInputState.Preview
            assertEquals("Unreviewed OCR text", preview.text)
            assertEquals(1, recognizerCalls)
            assertEquals(0, analysisCalls)
            assertEquals(1L, countRows("item"))

            InstrumentationRegistry.getInstrumentation().runOnMainSync {
                assertTrue(controller.confirmPreview(preview.ticket, confirmedText))
                assertFalse(controller.confirmPreview(preview.ticket, "duplicate submission"))
            }
        }

        assertTrue("Image-derived analysis did not finish", mainObserverReady.await(10, TimeUnit.SECONDS))
        val terminal = terminalState.get()!!
        assertTrue("Unexpected analysis state: $terminal", terminal is AnalysisState.Success)
        val id = (terminal as AnalysisState.Success).itemIds.single()
        assertEquals("Image-derived appointment", items.get(id)?.title)
        assertTrue(items.get(id)!!.aiCreated)
        assertEquals(2L, countRows("item"))
        assertEquals(1, analysisCalls)
        assertEquals(1, recognizerCalls)
    }

    private fun countRows(table: String): Long = db.rawQuery("SELECT COUNT(*) FROM $table", null).use {
        it.moveToFirst()
        it.getLong(0)
    }

    private fun awaitState(viewModel: InputViewModel): AnalysisState {
        val latch = CountDownLatch(1)
        var terminal: AnalysisState? = null
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            viewModel.state.observeForever { state ->
                if (state !is AnalysisState.Idle && state !is AnalysisState.Loading) {
                    terminal = state
                    latch.countDown()
                }
            }
        }
        assertTrue("Image-derived analysis did not finish", latch.await(10, TimeUnit.SECONDS))
        return terminal!!
    }

    private class FixedClock(private val epochMs: Long) : Clock {
        override fun now(): Long = epochMs
    }

    private companion object {
        const val NOW = 1_800_000_000_000L
    }
}
