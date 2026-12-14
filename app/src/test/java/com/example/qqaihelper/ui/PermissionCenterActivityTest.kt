package com.example.qqaihelper.ui

import com.example.qqaihelper.R
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class PermissionCenterActivityTest {
    @Test fun permissionCenterShowsRuntimeAndSpecialAccessActions() {
        Robolectric.buildActivity(PermissionCenterActivity::class.java).setup().use { controller ->
            val activity = controller.get()
            listOf(
                R.id.notificationPermissionStatus,
                R.id.microphonePermissionStatus,
                R.id.calendarPermissionStatus,
                R.id.notificationListenerStatus,
                R.id.exactAlarmStatus,
                R.id.overlayPermissionStatus,
            ).forEach { id -> assertNotNull(activity.findViewById<android.widget.TextView>(id)) }
            listOf(
                R.id.requestNotificationPermission,
                R.id.requestMicrophonePermission,
                R.id.requestCalendarPermission,
                R.id.openNotificationListenerSettings,
                R.id.openExactAlarmSettings,
                R.id.openOverlaySettings,
            ).forEach { id -> assertTrue(activity.findViewById<android.view.View>(id).isEnabled) }
        }
    }
}
