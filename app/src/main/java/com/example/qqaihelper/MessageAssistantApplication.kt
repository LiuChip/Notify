package com.example.qqaihelper

import android.app.Application
import androidx.core.content.edit
import com.example.qqaihelper.ai.ModelCredentials

class MessageAssistantApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        ModelCredentials.migrateOnStartup(this)
        // Also run when a service starts the process before any activity is opened.
        val prefs = getSharedPreferences("app_settings", MODE_PRIVATE)
        if (prefs.contains("webhook_enabled") || prefs.contains("webhook_port") || prefs.contains("webhook_token")) {
            prefs.edit {
                remove("webhook_enabled")
                remove("webhook_port")
                remove("webhook_token")
            }
        }
    }
}
