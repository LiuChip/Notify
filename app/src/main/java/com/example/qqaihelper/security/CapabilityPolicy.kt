package com.example.qqaihelper.security

import android.Manifest
import android.app.AlarmManager
import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings
import com.example.qqaihelper.QQNotificationListener
import com.example.qqaihelper.agent.ChatCapability
import com.example.qqaihelper.tools.ThirdPartyToolPolicy
import com.example.qqaihelper.tools.ToolRepository

internal enum class SystemAccess { MICROPHONE, CALENDAR, POST_NOTIFICATIONS, LISTENER, EXACT_ALARM, OVERLAY }
internal enum class AppAccess { NOTIFICATION_CAPTURE, THIRD_PARTY_TOOLS }

/** All sources are live checks. Granting Android access never grants an Agent capability. */
internal class CapabilityPolicy(
    val system: (SystemAccess) -> Boolean,
    val app: (AppAccess) -> Boolean,
    val agent: (ChatCapability) -> Boolean,
) {
    fun captureAllowed() = app(AppAccess.NOTIFICATION_CAPTURE) && system(SystemAccess.LISTENER)

    fun chatAllowed(tool: String): Boolean {
        val group = ChatCapability.byName[tool] ?: return false
        if (!agent(group)) return false
        if ((tool == "run_tool" || tool == "import_tool") && !agent(ChatCapability.FILES)) return false
        return tool !in PACKAGE_CHANGES || app(AppAccess.THIRD_PARTY_TOOLS)
    }

    fun documentAllowed(tool: ToolRepository.Tool, approved: (Long) -> Boolean): Boolean =
        tool.status == ToolRepository.STATUS_NORMAL &&
            (tool.builtin || (app(AppAccess.THIRD_PARTY_TOOLS) && approved(tool.id)))

    companion object {
        val PACKAGE_CHANGES = setOf("create_tool", "import_tool", "update_tool")

        fun android(context: Context): CapabilityPolicy {
            val ctx = context.applicationContext
            val chat = ctx.getSharedPreferences("chat_tools", Context.MODE_PRIVATE)
            val prefs = ctx.getSharedPreferences("app_settings", Context.MODE_PRIVATE)
            val thirdParty = ThirdPartyToolPolicy(ctx)
            fun granted(name: String) = ctx.checkSelfPermission(name) == PackageManager.PERMISSION_GRANTED
            return CapabilityPolicy(
                system = { access ->
                    when (access) {
                        SystemAccess.MICROPHONE -> granted(Manifest.permission.RECORD_AUDIO)
                        SystemAccess.CALENDAR -> granted(Manifest.permission.READ_CALENDAR) && granted(Manifest.permission.WRITE_CALENDAR)
                        SystemAccess.POST_NOTIFICATIONS -> Build.VERSION.SDK_INT < 33 || granted(Manifest.permission.POST_NOTIFICATIONS)
                        SystemAccess.LISTENER -> {
                            val component = ComponentName(ctx, QQNotificationListener::class.java)
                            Settings.Secure.getString(ctx.contentResolver, "enabled_notification_listeners")
                                .orEmpty().split(':').any { ComponentName.unflattenFromString(it) == component }
                        }
                        SystemAccess.EXACT_ALARM -> Build.VERSION.SDK_INT < Build.VERSION_CODES.S ||
                            ctx.getSystemService(AlarmManager::class.java)?.canScheduleExactAlarms() == true
                        SystemAccess.OVERLAY -> Settings.canDrawOverlays(ctx)
                    }
                },
                app = { access ->
                    when (access) {
                        AppAccess.NOTIFICATION_CAPTURE -> prefs.getBoolean("service_enabled", true)
                        AppAccess.THIRD_PARTY_TOOLS -> thirdParty.isEnabled()
                    }
                },
                agent = { group -> chat.getBoolean(group.tools.first(), group == ChatCapability.CREATE) },
            )
        }
    }
}
