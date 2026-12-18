package com.example.qqaihelper.tools

import android.content.Context

/** Persistent, global opt-in for importing third-party tools. It is not a code-safety scanner. */
class ThirdPartyToolPolicy(context: Context) {
    private val preferences = context.applicationContext.getSharedPreferences(
        PREFERENCES_NAME,
        Context.MODE_PRIVATE,
    )

    fun isEnabled(): Boolean = synchronized(POLICY_LOCK) {
        preferences.getBoolean(KEY_ENABLED, false)
    }

    /** Atomically admits a process start with the opt-in check, or refuses it after opt-out. */
    internal fun <T> startIfEnabled(extension: String, start: () -> T): T = synchronized(POLICY_LOCK) {
        if (!preferences.getBoolean(KEY_ENABLED, false)) {
            throw DocumentToolUnavailableException(extension)
        }
        start()
    }

    fun requiresEnableWarning(): Boolean =
        preferences.getInt(KEY_ACKNOWLEDGED_WARNING_VERSION, 0) < CURRENT_WARNING_VERSION

    /** Call only after the user confirms the complete risk warning. */
    fun enableAfterAcknowledgement() = synchronized(POLICY_LOCK) {
        preferences.edit()
            .putBoolean(KEY_ENABLED, true)
            .putInt(KEY_ACKNOWLEDGED_WARNING_VERSION, CURRENT_WARNING_VERSION)
            .apply()
    }

    fun disable() = synchronized(POLICY_LOCK) {
        preferences.edit().putBoolean(KEY_ENABLED, false).apply()
    }

    private companion object {
        val POLICY_LOCK = Any()
        const val PREFERENCES_NAME = "third_party_tool_policy"
        const val KEY_ENABLED = "enabled"
        const val KEY_ACKNOWLEDGED_WARNING_VERSION = "acknowledged_warning_version"
        const val CURRENT_WARNING_VERSION = 1
    }
}
