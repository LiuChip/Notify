package com.example.qqaihelper.ui

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.app.NotificationManagerCompat
import androidx.core.view.updateLayoutParams
import com.example.qqaihelper.BaseActivity
import com.example.qqaihelper.R
import com.example.qqaihelper.security.CapabilityPolicy
import com.example.qqaihelper.security.SystemAccess
import com.google.android.material.appbar.MaterialToolbar
import com.google.android.material.button.MaterialButton
import com.google.android.material.snackbar.Snackbar

/** Grant each permission explicitly. System settings can change while this screen is paused. */
class PermissionCenterActivity : BaseActivity() {
    private val access by lazy { CapabilityPolicy.android(this) }
    private val appUri by lazy { Uri.parse("package:$packageName") }
    private val runtimePermissions = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { result ->
        renderStatuses()
        if (result.values.any { !it }) {
            Snackbar.make(findViewById(R.id.permissionToolbar), R.string.permission_denied_hint, Snackbar.LENGTH_LONG)
                .setAction(R.string.permission_open_app_settings) { openSettings(appSettings()) }
                .show()
        }
    }

    private data class PermissionRow(
        val type: SystemAccess,
        val label: Int,
        val status: TextView,
        val action: MaterialButton
    )

    private val rows = mutableListOf<PermissionRow>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_permission_center)
        title = getString(R.string.permission_center_title)
        findViewById<MaterialToolbar>(R.id.permissionToolbar).setNavigationOnClickListener { finish() }

        with(findViewById<LinearLayout>(R.id.permissionAlerts)) {
            addPermission(SystemAccess.POST_NOTIFICATIONS, R.string.permission_notification_label,
                R.string.permission_use_post, R.id.notificationPermissionStatus, R.id.requestNotificationPermission)
            addPermission(SystemAccess.LISTENER, R.string.permission_listener_label,
                R.string.permission_use_listener, R.id.notificationListenerStatus, R.id.openNotificationListenerSettings)
            addPermission(SystemAccess.EXACT_ALARM, R.string.permission_alarm_label,
                R.string.permission_use_alarm, R.id.exactAlarmStatus, R.id.openExactAlarmSettings)
        }
        with(findViewById<LinearLayout>(R.id.permissionInput)) {
            addPermission(SystemAccess.MICROPHONE, R.string.permission_microphone_label,
                R.string.permission_use_microphone, R.id.microphonePermissionStatus, R.id.requestMicrophonePermission)
            addPermission(SystemAccess.CALENDAR, R.string.permission_calendar_label,
                R.string.permission_use_calendar, R.id.calendarPermissionStatus, R.id.requestCalendarPermission)
            addPermission(SystemAccess.OVERLAY, R.string.permission_overlay_label,
                R.string.permission_use_overlay, R.id.overlayPermissionStatus, R.id.openOverlaySettings)
        }
    }

    private fun LinearLayout.addPermission(type: SystemAccess, label: Int, purpose: Int, statusId: Int, actionId: Int) {
        val row = layoutInflater.inflate(R.layout.row_permission_detail, this, false) as LinearLayout
        val status = row.findViewById<TextView>(R.id.permissionStatus).apply { id = statusId }
        val action = row.findViewById<MaterialButton>(R.id.permissionAction).apply {
            id = actionId
            setOnClickListener { manage(type) }
        }
        row.findViewById<TextView>(R.id.permissionPurpose).setText(purpose)
        val config = resources.configuration
        if (config.fontScale >= 1.5f || config.screenWidthDp / config.fontScale < 280) {
            row.orientation = LinearLayout.VERTICAL
            row.findViewById<View>(R.id.permissionText).updateLayoutParams<LinearLayout.LayoutParams> {
                width = ViewGroup.LayoutParams.MATCH_PARENT
                weight = 0f
            }
            action.maxWidth = Int.MAX_VALUE
            action.updateLayoutParams<LinearLayout.LayoutParams> { gravity = Gravity.END }
        }
        row.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        row.setOnClickListener { action.performClick() }
        rows += PermissionRow(type, label, status, action)
        addView(row)
    }

    override fun onResume() {
        super.onResume()
        renderStatuses()
    }

    private fun renderStatuses() {
        rows.forEach { (type, label, status, action) ->
            val automatic = type == SystemAccess.EXACT_ALARM && Build.VERSION.SDK_INT < Build.VERSION_CODES.S
            val granted = access.system(type) && (type != SystemAccess.POST_NOTIFICATIONS ||
                NotificationManagerCompat.from(this).areNotificationsEnabled())
            status.text = getString(when {
                automatic -> R.string.permission_status_unavailable
                granted -> R.string.permission_status_granted
                else -> R.string.permission_status_missing
            }, getString(label))
            action.setText(when {
                automatic -> R.string.permission_auto
                granted -> R.string.permission_manage
                else -> R.string.permission_enable
            })
            action.contentDescription = "${getString(label)} · ${action.text}"
        }
    }

    private fun manage(type: SystemAccess) {
        when (type) {
            SystemAccess.POST_NOTIFICATIONS -> {
                if (Build.VERSION.SDK_INT >= 33 && !access.system(type)) {
                    runtimePermissions.launch(arrayOf(Manifest.permission.POST_NOTIFICATIONS))
                } else {
                    openSettings(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, packageName))
                }
            }
            SystemAccess.MICROPHONE -> if (access.system(type)) openSettings(appSettings())
                else runtimePermissions.launch(arrayOf(Manifest.permission.RECORD_AUDIO))
            SystemAccess.CALENDAR -> if (access.system(type)) openSettings(appSettings())
                else runtimePermissions.launch(arrayOf(Manifest.permission.READ_CALENDAR, Manifest.permission.WRITE_CALENDAR))
            SystemAccess.LISTENER -> openSettings(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
            SystemAccess.EXACT_ALARM -> {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    openSettings(Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, appUri))
                } else {
                    val message = getString(R.string.permission_status_unavailable, getString(R.string.permission_alarm_label))
                    Snackbar.make(findViewById(R.id.permissionToolbar), message, Snackbar.LENGTH_SHORT).show()
                }
            }
            SystemAccess.OVERLAY -> openSettings(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, appUri))
        }
    }

    private fun appSettings() = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, appUri)

    private fun openSettings(intent: Intent) {
        try {
            startActivity(intent)
            return
        } catch (_: ActivityNotFoundException) {
            // Some Android variants omit individual special-access screens.
        } catch (_: SecurityException) {
            // The device policy may also restrict these screens.
        }
        if (intent.action != Settings.ACTION_APPLICATION_DETAILS_SETTINGS) {
            openSettings(appSettings())
        } else {
            Snackbar.make(findViewById(R.id.permissionToolbar), R.string.permission_open_settings_failed, Snackbar.LENGTH_LONG).show()
        }
    }
}
