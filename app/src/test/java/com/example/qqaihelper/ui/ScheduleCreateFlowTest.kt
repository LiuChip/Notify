package com.example.qqaihelper.ui

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.example.qqaihelper.HomeActivity
import com.example.qqaihelper.R
import com.example.qqaihelper.data.ScheduleDbHelper
import com.example.qqaihelper.data.inTransaction
import com.example.qqaihelper.reminder.ReminderRecoveryStore
import java.util.concurrent.TimeUnit
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(org.robolectric.RobolectricTestRunner::class)
@Config(sdk = [35])
class ScheduleCreateFlowTest {
    private lateinit var context: Context

    @Before fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        HomeActivity.resetGraphForTests()
        context.deleteDatabase(ScheduleDbHelper.DATABASE_NAME)
    }

    @After fun tearDown() {
        HomeActivity.resetGraphForTests()
        context.deleteDatabase(ScheduleDbHelper.DATABASE_NAME)
    }

    @Test fun scheduleRetryIsOnlyVisibleWhileReminderSyncIsPending() {
        // Prevent the cold-start worker from racing this manually triggered retry.
        kotlinx.coroutines.runBlocking { HomeActivity.graphFor(context).ensureColdStart() }
        val controller = Robolectric.buildActivity(HomeActivity::class.java).setup()
        try {
            val activity = controller.get()
            val db = HomeActivity.graphFor(context).helper.writableDatabase
            await { activity.findViewById<android.view.View>(R.id.reminderRetry) != null }
            val retry = activity.findViewById<android.view.View>(R.id.reminderRetry)
            assertEquals(android.view.View.GONE, retry.visibility)
            // An already removed item can still have an outstanding platform cancellation.
            db.inTransaction { ReminderRecoveryStore.recordRestore(db, setOf(991L)) }
            assertEquals(false, ReminderRecoveryStore.drain(db, 991L) { error("platform busy") })
            await { retry.visibility == android.view.View.VISIBLE && retry.isEnabled }
            retry.performClick()
            await { retry.visibility == android.view.View.GONE && retry.isEnabled }
            assertEquals(false, ReminderRecoveryStore.hasPending(db))
        } finally {
            controller.destroy()
        }
    }

    @Test fun newButtonOpensQuickTaskThenOffersFullEditorWithoutCreatingAnEmptyGroup() {
        val controller = Robolectric.buildActivity(HomeActivity::class.java).setup()
        try {
            val activity = controller.get()
            assertEquals(R.id.schedule, activity.findViewById<com.google.android.material.bottomnavigation.BottomNavigationView>(
                R.id.bottomNav
            ).selectedItemId)
            await { activity.findViewById<android.view.View>(R.id.scheduleCreateEvent) != null }
            activity.findViewById<android.view.View>(R.id.scheduleCreateEvent).performClick()

            val schedule = activity.supportFragmentManager.fragments.filterIsInstance<ScheduleFragment>().single()
            val sheet = schedule.childFragmentManager.fragments.filterIsInstance<QuickItemSheet>().single()
            val full = sheet.requireView().findViewById<android.view.View>(R.id.quickFullEdit)
            await { full.isEnabled }
            full.performClick()
            val opened = requireNotNull(shadowOf(activity).nextStartedActivity)
            assertEquals(ItemEditActivity::class.java.name, opened.component?.className)
            assertEquals(0L, opened.getLongExtra(ItemEditActivity.EXTRA_ITEM_ID, -1L))
            assertEquals(0, HomeActivity.graphFor(context).events.listWithSummary().size)
        } finally {
            controller.destroy()
        }
    }

    private fun await(condition: () -> Boolean) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
        do {
            shadowOf(android.os.Looper.getMainLooper()).idle()
            if (condition()) return
            Thread.yield()
        } while (System.nanoTime() < deadline)
        throw AssertionError("Schedule page did not become ready")
    }
}
