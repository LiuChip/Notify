package com.example.qqaihelper.ui

import android.Manifest
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import com.example.qqaihelper.BaseActivity
import com.example.qqaihelper.security.CapabilityPolicy
import com.example.qqaihelper.security.SystemAccess
import com.example.qqaihelper.R
import com.google.android.material.appbar.MaterialToolbar
import com.google.android.material.snackbar.Snackbar

/** Explicit permission requests and deep links for Android-only special access controls. */
class PermissionCenterActivity : BaseActivity() {
    private val access by lazy { CapabilityPolicy.android(this) }
    private val runtimePermissions = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { result ->
        renderStatuses()
        if (result.values.any { !it }) showDeniedHint()
    }
    private val singlePermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        renderStatuses()
        if (!granted) showDeniedHint()
    }
    private val settingsResult = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        renderStatuses()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_permission_center)
        findViewById<MaterialToolbar>(R.id.permissionToolbar).apply {
            title = getString(R.string.permission_center_title)
            setNavigationOnClickListener { finish() }
        }
        findViewById<android.view.View>(R.id.requestNotificationPermission).setOnClickListener {
            if (Build.VERSION.SDK_INT >= 33) singlePermission.launch(Manifest.permission.POST_NOTIFICATIONS)
            else showStatusMessage(R.string.permission_status_unavailable, R.string.permission_notification_label)
        }
        findViewById<android.view.View>(R.id.requestMicrophonePermission).setOnClickListener {
            singlePermission.launch(Manifest.permission.RECORD_AUDIO)
        }
        findViewById<android.view.View>(R.id.requestCalendarPermission).setOnClickListener {
            runtimePermissions.launch(arrayOf(Manifest.permission.READ_CALENDAR, Manifest.permission.WRITE_CALENDAR))
        }
        findViewById<android.view.View>(R.id.openNotificationListenerSettings).setOnClickListener {
            openSettings(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
        }
        findViewById<android.view.View>(R.id.openExactAlarmSettings).setOnClickListener {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                openSettings(Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, Uri.parse("package:$packageName")))
            } else {
                showStatusMessage(R.string.permission_status_unavailable, R.string.permission_alarm_label)
            }
        }
        findViewById<android.view.View>(R.id.openOverlaySettings).setOnClickListener {
            openSettings(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
        }
        renderStatuses()
    }

    override fun onResume() {
        super.onResume()
        if (this::notificationStatus.isInitialized) renderStatuses()
    }

    private lateinit var notificationStatus: TextView
    private lateinit var microphoneStatus: TextView
    private lateinit var calendarStatus: TextView
    private lateinit var listenerStatus: TextView
    private lateinit var alarmStatus: TextView
    private lateinit var overlayStatus: TextView

    private fun renderStatuses() {
        notificationStatus = findViewById(R.id.notificationPermissionStatus)
        microphoneStatus = findViewById(R.id.microphonePermissionStatus)
        calendarStatus = findViewById(R.id.calendarPermissionStatus)
        listenerStatus = findViewById(R.id.notificationListenerStatus)
        alarmStatus = findViewById(R.id.exactAlarmStatus)
        overlayStatus = findViewById(R.id.overlayPermissionStatus)
        setRuntimeStatus(notificationStatus, R.string.permission_notification_label, access.system(SystemAccess.POST_NOTIFICATIONS))
        setRuntimeStatus(microphoneStatus, R.string.permission_microphone_label, access.system(SystemAccess.MICROPHONE))
        setRuntimeStatus(calendarStatus, R.string.permission_calendar_label, access.system(SystemAccess.CALENDAR))
        setSpecialStatus(listenerStatus, R.string.permission_listener_label, access.system(SystemAccess.LISTENER))
        setSpecialStatus(alarmStatus, R.string.permission_alarm_label, access.system(SystemAccess.EXACT_ALARM))
        setSpecialStatus(overlayStatus, R.string.permission_overlay_label, access.system(SystemAccess.OVERLAY))
    }

    private fun setRuntimeStatus(view: TextView, label: Int, granted: Boolean) {
        view.text = getString(if (granted) R.string.permission_status_granted else R.string.permission_status_missing, getString(label))
    }

    private fun setSpecialStatus(view: TextView, label: Int, granted: Boolean) {
        view.text = getString(if (granted) R.string.permission_status_granted else R.string.permission_status_missing, getString(label))
    }

    private fun showDeniedHint() {
        Snackbar.make(findViewById(R.id.permissionToolbar), R.string.permission_denied_hint, Snackbar.LENGTH_LONG)
            .setAction(R.string.permission_open_app_settings) {
                openSettings(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))
            }
            .show()
    }

    private fun openSettings(intent: Intent) {
        try {
            settingsResult.launch(intent)
        } catch (_: android.content.ActivityNotFoundException) {
            Snackbar.make(findViewById(R.id.permissionToolbar), R.string.permission_open_settings_failed, Snackbar.LENGTH_LONG).show()
        }
    }

    private fun showStatusMessage(message: Int, label: Int) {
        Snackbar.make(
            findViewById(R.id.permissionToolbar),
            getString(message, getString(label)),
            Snackbar.LENGTH_SHORT,
        ).show()
    }
}
