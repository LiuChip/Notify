package com.example.qqaihelper.ui

import android.Manifest
import android.provider.Settings
import android.widget.TextView
import com.example.qqaihelper.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class PermissionCenterActivityTest {
    @Test fun returningFromSettingsUpdatesTheStatusAndAction() {
        val app = shadowOf(RuntimeEnvironment.getApplication())
        app.denyPermissions(Manifest.permission.RECORD_AUDIO)
        Robolectric.buildActivity(PermissionCenterActivity::class.java).setup().use { controller ->
            val activity = controller.get()
            val action = activity.findViewById<TextView>(R.id.requestMicrophonePermission)
            val status = activity.findViewById<TextView>(R.id.microphonePermissionStatus)
            val label = activity.getString(R.string.permission_microphone_label)
            assertEquals(activity.getString(R.string.permission_enable), action.text.toString())
            assertEquals(activity.getString(R.string.permission_status_missing, label), status.text.toString())

            controller.pause()
            app.grantPermissions(Manifest.permission.RECORD_AUDIO)
            controller.resume()
            assertEquals(activity.getString(R.string.permission_manage), action.text.toString())
            assertEquals(activity.getString(R.string.permission_status_granted, label), status.text.toString())
            action.performClick()
            assertEquals(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, shadowOf(activity).nextStartedActivity.action)
        }
    }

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
