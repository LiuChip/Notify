package com.example.qqaihelper.reminder

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.example.qqaihelper.HomeActivity
import com.example.qqaihelper.R
import com.example.qqaihelper.data.Item

/** Creates the reminder channel and posts task notifications. */
object ReminderNotifier {
    const val CHANNEL_ID = "schedule_reminders"

    fun createChannel(context: Context) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                context.getString(R.string.reminder_channel_title),
                NotificationManager.IMPORTANCE_HIGH
            ).apply { description = context.getString(R.string.reminder_channel_description) }
            context.getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
        }
    }

    fun canNotify(context: Context): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) return false
        if (!NotificationManagerCompat.from(context).areNotificationsEnabled()) return false
        val channel = context.getSystemService(NotificationManager::class.java).getNotificationChannel(CHANNEL_ID)
        return channel?.importance != NotificationManager.IMPORTANCE_NONE
    }

    fun showReminder(
        context: Context, item: Item, reminderId: Long, triggerAt: Long, label: String?,
        onlyAlertOnce: Boolean = false,
    ) {
        if (!canNotify(context)) return
        createChannel(context)
        val snooze = PendingIntent.getBroadcast(
            context, reminderId.hashCode(),
            Intent(context, ReminderReceiver::class.java).apply {
                action = ReminderScheduler.ACTION_SNOOZE
                data = Uri.parse("notify://snooze/$reminderId/$triggerAt")
                putExtra(ReminderScheduler.EXTRA_ITEM_ID, item.id)
                putExtra(ReminderScheduler.EXTRA_REMINDER_ID, reminderId)
                putExtra(ReminderScheduler.EXTRA_TRIGGER_AT, triggerAt)
            },
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_ONE_SHOT
        )
        val openSchedule = PendingIntent.getActivity(
            context,
            item.id.hashCode(),
            Intent(context, HomeActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val notification = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle(item.title)
            .setContentText(label ?: item.content ?: context.getString(R.string.reminder_default_content))
            .addAction(0, context.getString(R.string.reminder_snooze, ReminderStore.SNOOZE_MINUTES), snooze)
            .setContentIntent(openSchedule)
            .setOnlyAlertOnce(onlyAlertOnce)
            .setAutoCancel(true)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .build()
        try {
            NotificationManagerCompat.from(context).notify(item.id.hashCode(), notification)
        } catch (_: SecurityException) {
            // Notification permission can be revoked after canNotify() returns.
        }
    }

    fun showInexactFallback(context: Context) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) return
        createChannel(context)
        val notification = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle(context.getString(R.string.reminder_inexact_title))
            .setContentText(context.getString(R.string.reminder_inexact_message))
            .setAutoCancel(true)
            .setOnlyAlertOnce(true)
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .build()
        try {
            NotificationManagerCompat.from(context).notify(INEXACT_NOTIFICATION_ID, notification)
        } catch (_: SecurityException) {
            // Notification permission can be revoked after the check above.
        }
    }

    private const val INEXACT_NOTIFICATION_ID = 0x52494e58
}
