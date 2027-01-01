package com.example.qqaihelper.ui

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.Uri
import android.os.IBinder
import androidx.annotation.MainThread
import androidx.core.app.NotificationCompat
import com.example.qqaihelper.HomeActivity
import com.example.qqaihelper.R
import java.util.UUID

/** User-initiated network transfers only. The running turn belongs to ChatRuntime. */
class ChatGenerationService : Service() {
    private var attached: Turn? = null
    private var attachedStartId = 0

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val turn = requested
        if (turn == null || !turn.matches(intent, START)) {
            // A late start must not tear down a newer notification.
            if (turn == null) stopSelf(startId)
            return START_NOT_STICKY
        }
        val live = turn.live()
        try {
            // Even a very fast reply can finish before Android delivers the start.
            // Satisfy the foreground deadline, then remove the notification immediately.
            val notification = notification(if (live) turn else null)
            if (android.os.Build.VERSION.SDK_INT >= 29) {
                startForeground(NOTIFICATION, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
            } else {
                startForeground(NOTIFICATION, notification)
            }
            attached = turn
            attachedStartId = startId
            turn.promoted = true
        } catch (_: RuntimeException) {
            // The system can revoke permission or deny promotion after accepting the launch.
            requested = null
            stopSelf()
            if (live) ChatRuntime.limited(turn.sessionId, turn.taskId)
            return START_NOT_STICKY
        }
        if (!live) {
            requested = null
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf(startId)
        }
        return START_NOT_STICKY
    }

    override fun onTimeout(startId: Int, fgsType: Int) {
        val turn = attached
        // A newer turn may already have replaced the timed-out start in this service.
        if (startId < attachedStartId || turn == null || requested !== turn) {
            stopSelf(startId)
            return
        }
        requested = null
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
        if (turn.live()) ChatRuntime.cancel(turn.sessionId, turn.taskId)
    }

    override fun onDestroy() {
        val turn = attached
        if (turn != null && requested === turn) {
            requested = null
            if (turn.live()) ChatRuntime.limited(turn.sessionId, turn.taskId)
        }
        stopForeground(STOP_FOREGROUND_REMOVE)
        super.onDestroy()
    }

    private fun notification(turn: Turn?): Notification {
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL, getString(R.string.generation_channel), NotificationManager.IMPORTANCE_LOW).apply {
                setSound(null, null)
                enableVibration(false)
                setShowBadge(false)
            },
        )
        // POST_NOTIFICATIONS controls drawer visibility, not eligibility for a foreground transfer.
        val builder = NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_chat_sparkles)
            .setContentTitle(getString(R.string.generation_title))
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setShowWhen(false)
            .setOngoing(true)
            .setProgress(0, 0, true)
        if (turn != null) {
            // Reuse Home only if it is already on top. An editor above Home may contain
            // unsaved changes, so keep that editor and its caller on the Back stack.
            val open = turn.intent(this, HomeActivity::class.java, OPEN).addFlags(
                Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP,
            )
            val stop = turn.intent(this, StopChatGenerationReceiver::class.java, STOP)
            builder.setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
                .setContentText(getString(R.string.generation_open))
                .setContentIntent(PendingIntent.getActivity(this, 0, open, PendingIntent.FLAG_IMMUTABLE))
                .addAction(R.drawable.ic_stop, getString(R.string.generation_stop), PendingIntent.getBroadcast(
                    this, 0, stop, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_ONE_SHOT,
                ))
        }
        return builder.build()
    }

    // PendingIntent identity ignores extras. A new opaque URI prevents old taps targeting later turns.
    private class Turn(val sessionId: String, val taskId: String) {
        val uri: Uri = Uri.parse("notify://chat-generation/" + UUID.randomUUID())
        var promoted = false
        var finished = false

        fun live(): Boolean = !finished && ChatRuntime.active(sessionId, taskId)

        fun intent(context: Context, target: Class<*>, action: String): Intent = Intent(context, target)
            .setAction(action).setData(uri)
            .putExtra(EXTRA_SESSION, sessionId)
            .putExtra(EXTRA_TASK, taskId)

        fun matches(intent: Intent?, action: String): Boolean =
            intent != null && intent.action == action && intent.data == uri &&
                intent.getStringExtra(EXTRA_SESSION) == sessionId && intent.getStringExtra(EXTRA_TASK) == taskId
    }

    companion object {
        const val EXTRA_SESSION = "generation_session"
        const val EXTRA_TASK = "generation_task"
        private const val START = "notify.chat.START"
        private const val OPEN = "notify.chat.OPEN"
        private const val STOP = "notify.chat.STOP"
        private const val CHANNEL = "chat_generation"
        private const val NOTIFICATION = 0x43484154

        // All ownership changes and service/receiver callbacks are serialized on the main thread.
        private var requested: Turn? = null

        @MainThread
        fun start(context: Context, sessionId: String, taskId: String, local: Boolean): Boolean {
            if (local || !ChatRuntime.active(sessionId, taskId)) return false
            val turn = Turn(sessionId, taskId)
            return try {
                val intent = turn.intent(context, ChatGenerationService::class.java, START)
                context.startForegroundService(intent) ?: return false
                requested = turn
                true
            } catch (_: IllegalStateException) {
                false
            } catch (_: SecurityException) {
                false
            }
        }

        @MainThread
        fun finish(context: Context, taskId: String) {
            val turn = requested ?: return
            if (turn.taskId != taskId) return
            turn.finished = true
            if (turn.promoted) {
                requested = null
                context.stopService(Intent(context, ChatGenerationService::class.java))
            }
        }

        @MainThread
        fun matches(intent: Intent?): Boolean =
            requested?.let { it.matches(intent, OPEN) && it.live() } == true

        @MainThread
        internal fun stopFromNotification(context: Context, intent: Intent?) {
            val turn = requested ?: return
            if (!turn.matches(intent, STOP) || !turn.live()) return
            finish(context, turn.taskId)
            ChatRuntime.cancel(turn.sessionId, turn.taskId)
        }
    }
}

/** A stale notification action never starts a new service or a new conversation. */
class StopChatGenerationReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        ChatGenerationService.stopFromNotification(context, intent)
    }
}
