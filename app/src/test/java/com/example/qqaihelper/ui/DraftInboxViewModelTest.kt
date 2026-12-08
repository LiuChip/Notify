package com.example.qqaihelper.ui

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.example.qqaihelper.data.DraftRepository
import com.example.qqaihelper.data.ScheduleDbHelper
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class DraftInboxViewModelTest {
    private lateinit var helper: ScheduleDbHelper
    private lateinit var repository: DraftRepository

    @Before fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        helper = ScheduleDbHelper(context)
        repository = DraftRepository(helper)
    }

    @After fun tearDown() = helper.close()

    @Test fun acceptOnlyMarksDraftReviewedAndNeverCreatesScheduleItems() {
        val draftId = repository.insertDraft("notification", "raw notification", "{\"title\":\"review me\"}", "low confidence", 1_800_000_000_000)
        val viewModel = DraftInboxViewModel(repository)

        viewModel.accept(draftId)

        assertTrue(repository.listPending().isEmpty())
        assertEquals(0, helper.readableDatabase.rawQuery("SELECT id FROM item", null).use { it.count })
        assertEquals(1, helper.readableDatabase.rawQuery("SELECT id FROM draft WHERE id=$draftId AND status='approved'", null).use { it.count })
    }

    @Test fun dismissRemovesDraftFromPendingInboxWithoutApplyingIt() {
        val draftId = repository.insertDraft("notification", "raw", "{}", "review", 1_800_000_000_000)
        val viewModel = DraftInboxViewModel(repository)

        viewModel.dismiss(draftId)

        assertTrue(repository.listPending().isEmpty())
        assertEquals(0, helper.readableDatabase.rawQuery("SELECT id FROM item", null).use { it.count })
        assertEquals(1, helper.readableDatabase.rawQuery("SELECT id FROM draft WHERE id=$draftId AND status='rejected'", null).use { it.count })
    }
}
