package com.example.qqaihelper

import android.content.Context
import android.widget.EditText
import android.widget.Switch
import androidx.test.core.app.ApplicationProvider
import java.net.InetAddress
import java.net.ServerSocket
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class LegacySettingsTest {
    private val app = ApplicationProvider.getApplicationContext<MessageAssistantApplication>()
    private val prefs = app.getSharedPreferences("app_settings", Context.MODE_PRIVATE)

    @Test fun scheduleChangesStillPromptOnBackAndSaveOnlyTheSchedule() {
        val controller = Robolectric.buildActivity(SettingsActivity::class.java).setup()
        try {
            val activity = controller.get()
            activity.findViewById<Switch>(R.id.switchSchedule).isChecked = true
            activity.findViewById<EditText>(R.id.etStartTime).setText("08:00")
            activity.findViewById<EditText>(R.id.etEndTime).setText("18:00")
            activity.onBackPressedDispatcher.onBackPressed()
            assertFalse(activity.isFinishing)
            val dialog = org.robolectric.shadows.ShadowDialog.getLatestDialog()
            assertTrue(dialog.isShowing)
            dialog.cancel()
            activity.findViewById<android.view.View>(R.id.btnSaveSettings).performClick()
            assertTrue(activity.isFinishing)
            assertTrue(prefs.getBoolean("schedule_enabled", false))
            assertEquals("08:00", prefs.getString("schedule_start", null))
            assertEquals("18:00", prefs.getString("schedule_end", null))
            assertFalse(prefs.all.keys.any { it.startsWith("webhook_") })
        } finally {
            controller.pause().stop().destroy()
        }
    }

    @Test fun startupRemovesOnlyRetiredPreferencesEvenIfTheTokenIsTheOnlyKeyLeft() {
        prefs.edit().putBoolean("schedule_enabled", true)
            .putString("schedule_start", "08:00")
            .putString(AiOptionsActivity.KEY_LOCAL_MODEL_PORT, "8090")
            .putBoolean("service_enabled", false).apply()
        val retained = prefs.all
        prefs.edit().putBoolean("webhook_enabled", true)
            .putString("webhook_port", "8080").putString("webhook_token", "fixture").apply()
        app.onCreate()
        assertEquals(retained, prefs.all)
        prefs.edit().putString("webhook_token", "fixture").apply()
        app.onCreate()
        app.onCreate()
        assertEquals(retained, prefs.all)
    }

    @Test fun stalePreferencesCannotReopenTheRetiredPort() {
        val loopback = InetAddress.getByName("127.0.0.1")
        val port = ServerSocket(0, 1, loopback).use { it.localPort }
        prefs.edit().putBoolean("webhook_enabled", true)
            .putString("webhook_port", port.toString()).apply()
        val service = Robolectric.buildService(QQNotificationListener::class.java).create()
        try {
            ServerSocket(port, 1, loopback).use { assertEquals(port, it.localPort) }
            prefs.edit().putString("webhook_token", "changed").apply()
            ServerSocket(port, 1, loopback).use { assertEquals(port, it.localPort) }
        } finally {
            service.destroy()
        }
    }
}
