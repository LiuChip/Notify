package com.example.qqaihelper.ui

import android.Manifest
import android.app.Application
import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.ComponentName
import android.content.ContextWrapper
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Looper
import androidx.fragment.app.FragmentActivity
import androidx.test.core.app.ApplicationProvider
import com.example.qqaihelper.HomeActivity
import java.util.concurrent.TimeUnit
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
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
class ChatGenerationServiceTest {
    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val host = Robolectric.buildActivity(FragmentActivity::class.java)
    private lateinit var model: ConversationViewModel
    private lateinit var session: String
    private var task: String? = null

    @Before fun open() {
        host.setup()
        model = ChatRuntime.viewModel(host.get())
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
        while (model.state.value.loading && System.nanoTime() < deadline) {
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(10)
        }
        session = checkNotNull(model.state.value.sessionId)
        shadowOf(app).clearStartedServices()
    }

    @After fun close() {
        if (::model.isInitialized) ChatRuntime.finish(model, task)
        host.pause().stop().destroy()
        HomeActivity.resetGraphForTests()
    }

    private fun begin(): Intent {
        task = checkNotNull(ChatRuntime.begin(model, session, local = false))
        return checkNotNull(shadowOf(app).nextStartedService)
    }

    private fun ChatGenerationService.promote(intent: Intent, startId: Int): Notification {
        assertEquals(Service.START_NOT_STICKY, onStartCommand(intent, 0, startId))
        return checkNotNull(shadowOf(this).lastForegroundNotification)
    }

    @Config(sdk = [26, 35])
    @Test fun silentProgressUsesImmutableIntentsAndDoesNotRequireDrawerPermission() {
        if (Build.VERSION.SDK_INT >= 33) shadowOf(app).denyPermissions(Manifest.permission.POST_NOTIFICATIONS)
        val launch = begin()
        val controller = Robolectric.buildService(ChatGenerationService::class.java).create()
        try {
            val service = controller.get()
            val notice = service.promote(launch, 1)
            if (Build.VERSION.SDK_INT >= 29) {
                assertEquals(ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC, service.foregroundServiceType)
            }
            val channel = app.getSystemService(NotificationManager::class.java).getNotificationChannel(notice.channelId)
            assertEquals(NotificationManager.IMPORTANCE_LOW, channel.importance)
            assertNull(channel.sound)
            assertFalse(channel.shouldVibrate())
            assertTrue(notice.flags and Notification.FLAG_ONGOING_EVENT != 0)
            val tap = shadowOf(notice.contentIntent)
            val stop = shadowOf(notice.actions.single().actionIntent)
            assertTrue(tap.flags and PendingIntent.FLAG_IMMUTABLE != 0)
            assertTrue(stop.flags and PendingIntent.FLAG_IMMUTABLE != 0)
            assertTrue(stop.flags and PendingIntent.FLAG_ONE_SHOT != 0)
            assertEquals(HomeActivity::class.java.name, tap.savedIntent.component?.className)
            assertTrue(tap.savedIntent.flags and Intent.FLAG_ACTIVITY_SINGLE_TOP != 0)
            assertEquals(0, tap.savedIntent.flags and (Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_CLEAR_TASK))
            assertEquals(StopChatGenerationReceiver::class.java.name, stop.savedIntent.component?.className)
            assertEquals(session, tap.savedIntent.getStringExtra(ChatGenerationService.EXTRA_SESSION))
            assertEquals(task, tap.savedIntent.getStringExtra(ChatGenerationService.EXTRA_TASK))
            assertTrue(ChatGenerationService.matches(tap.savedIntent))
            assertFalse(ChatGenerationService.matches(stop.savedIntent))
            assertFalse(ChatGenerationService.matches(Intent(tap.savedIntent).putExtra(ChatGenerationService.EXTRA_SESSION, "other")))
            assertFalse(ChatGenerationService.matches(Intent(tap.savedIntent).putExtra(ChatGenerationService.EXTRA_TASK, "other")))
            ChatRuntime.finish(model, task)
            assertFalse(ChatGenerationService.matches(tap.savedIntent))
            assertEquals(launch.component, shadowOf(app).nextStoppedService.component)
        } finally {
            controller.destroy()
        }
    }

    @Test fun lateStopFinishAndOpenCannotAffectTheNextTurnInTheSameConversation() {
        val controller = Robolectric.buildService(ChatGenerationService::class.java).create()
        try {
            val service = controller.get()
            val oldStart = begin()
            val first = service.promote(oldStart, 1)
            val oldTask = checkNotNull(task)
            ChatRuntime.finish(model, oldTask)
            val second = service.promote(begin(), 2)
            val tap = shadowOf(second.contentIntent).savedIntent
            assertNotEquals(first.contentIntent, second.contentIntent)
            assertNotEquals(first.actions.single().actionIntent, second.actions.single().actionIntent)
            assertFalse(ChatGenerationService.matches(shadowOf(first.contentIntent).savedIntent))
            val receiver = StopChatGenerationReceiver()
            receiver.onReceive(app, shadowOf(first.actions.single().actionIntent).savedIntent)
            ChatGenerationService.finish(app, oldTask)
            service.onTimeout(1, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
            service.onStartCommand(oldStart, 0, 3)
            assertTrue(ChatGenerationService.matches(tap))
            val stop = shadowOf(second.actions.single().actionIntent).savedIntent
            receiver.onReceive(app, Intent(stop).putExtra(ChatGenerationService.EXTRA_TASK, oldTask))
            assertTrue(ChatGenerationService.matches(tap))
            receiver.onReceive(app, stop)
            assertFalse(ChatGenerationService.matches(tap))
        } finally {
            controller.destroy()
        }
    }

    @Test fun staleAndLocalRequestsDoNotStartServicesAndLaunchRestrictionsReturnFalse() {
        assertFalse(ChatGenerationService.start(app, session, "missing", local = false))
        task = checkNotNull(ChatRuntime.begin(model, session, local = true))
        assertNull(shadowOf(app).nextStartedService)
        val blocked = object : ContextWrapper(app) {
            override fun startForegroundService(service: Intent): ComponentName? =
                throw IllegalStateException("not allowed in background")
        }
        assertFalse(ChatGenerationService.start(blocked, session, checkNotNull(task), local = false))
        assertFalse(ChatGenerationService.matches(null))
    }

    @Test fun aReplyFinishedBeforeDeliveryLeavesNoForegroundNotification() {
        val start = begin()
        ChatRuntime.finish(model, task)
        val controller = Robolectric.buildService(ChatGenerationService::class.java).create()
        try {
            val service = controller.get()
            service.onStartCommand(start, 0, 1)
            assertTrue(shadowOf(service).isForegroundStopped)
            assertTrue(shadowOf(service).isStoppedBySelf)
        } finally {
            controller.destroy()
        }
    }

    @Test fun refusedPromotionPreservesTheRunningTurnForTheInAppFallback() {
        val start = begin()
        val controller = Robolectric.buildService(ChatGenerationService::class.java).create()
        try {
            val service = controller.get()
            shadowOf(service).setThrowInStartForeground(SecurityException("restricted"))
            service.onStartCommand(start, 0, 1)
            assertTrue(shadowOf(service).isStoppedBySelf)
            assertTrue(ChatRuntime.active(session, checkNotNull(task)))
        } finally {
            controller.destroy()
        }
    }

    @Test fun dataSyncTimeoutRevokesTheNotificationAndStopsImmediately() {
        val start = begin()
        val controller = Robolectric.buildService(ChatGenerationService::class.java).create()
        try {
            val service = controller.get()
            val tap = shadowOf(service.promote(start, 1).contentIntent).savedIntent
            service.onTimeout(1, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
            assertTrue(shadowOf(service).isStoppedBySelf)
            assertTrue(shadowOf(service).isForegroundStopped)
            assertFalse(ChatGenerationService.matches(tap))
        } finally {
            controller.destroy()
        }
    }
}
