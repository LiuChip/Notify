package com.example.qqaihelper.ui

import android.content.Context
import android.os.Looper
import android.view.View
import android.widget.TextView
import androidx.test.core.app.ApplicationProvider
import com.example.qqaihelper.DraftInboxActivity
import com.example.qqaihelper.HomeActivity
import com.example.qqaihelper.R
import com.example.qqaihelper.data.ScheduleDbHelper
import java.util.concurrent.TimeUnit
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class NotificationHistoryDraftsTest {
    @Before
    @After
    fun resetGraph() {
        HomeActivity.resetGraphForTests()
        ApplicationProvider.getApplicationContext<Context>().deleteDatabase(ScheduleDbHelper.DATABASE_NAME)
    }

    @Test fun inboxIncludesNonNotificationDraftsAndRefreshesOnReturn() {
        val graph = HomeActivity.graphFor(ApplicationProvider.getApplicationContext<Context>())
        val first = graph.drafts.insertDraft("notification", "one", "{}", "review", 1_800_000_000_000L)
        val second = graph.drafts.insertDraft("chat", "two", "{}", "review", 1_800_000_000_100L)
        Robolectric.buildActivity(NotificationHistoryActivity::class.java).setup().use { controller ->
            val activity = controller.get()
            activity.awaitCount(2)
            activity.findViewById<View>(R.id.notificationHistoryDrafts).performClick()
            assertEquals(DraftInboxActivity::class.java.name, shadowOf(activity).nextStartedActivity.component?.className)
            controller.pause()
            graph.drafts.updateStatus(first, "rejected")
            controller.resume()
            activity.awaitCount(1)
            controller.pause()
            graph.drafts.updateStatus(second, "rejected")
            controller.resume()
            activity.awaitCount(0)
        }
    }

    private fun NotificationHistoryActivity.awaitCount(count: Int) {
        val expected = if (count == 0) getString(R.string.notification_history_no_pending)
            else getString(R.string.notification_history_pending, count)
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
        do {
            shadowOf(Looper.getMainLooper()).idleFor(20, TimeUnit.MILLISECONDS)
            if (findViewById<TextView>(R.id.notificationHistoryDraftCount)?.text?.toString() == expected) return
            Thread.sleep(10)
        } while (System.nanoTime() < deadline)
        assertEquals(expected, findViewById<TextView>(R.id.notificationHistoryDraftCount)?.text?.toString())
    }
}
