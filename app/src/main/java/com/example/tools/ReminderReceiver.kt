package com.example.tools

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.example.MainActivity
import com.example.R
import com.example.memory.RafelMemoryDatabase
import com.example.voice.RafelLogger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

class ReminderReceiver : BroadcastReceiver() {

    companion object {
        const val CHANNEL_ID = "RAFEL_REMINDER_CHANNEL"
        const val EXTRA_REMINDER_ID = "extra_reminder_id"
        const val EXTRA_REMINDER_TITLE = "extra_reminder_title"
    }

    override fun onReceive(context: Context, intent: Intent?) {
        val title = intent?.getStringExtra(EXTRA_REMINDER_TITLE)?.trim().orEmpty()
            .ifBlank { "Rafel Reminder" }
        val reminderId = intent?.getLongExtra(EXTRA_REMINDER_ID, -1L) ?: -1L

        ensureChannel(context)
        postReminderNotification(context, reminderId, title)

        if (reminderId > 0L) {
            val pendingResult = goAsync()
            CoroutineScope(Dispatchers.IO).launch {
                try {
                    RafelMemoryDatabase.getInstance(context.applicationContext)
                        .memoryDao()
                        .markReminderCompleted(reminderId)
                } catch (e: Exception) {
                    RafelLogger.logError("Failed to mark reminder completed", e)
                } finally {
                    pendingResult.finish()
                }
            }
        }
    }

    private fun ensureChannel(context: Context) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val manager = context.getSystemService(NotificationManager::class.java) ?: return
            val existing = manager.getNotificationChannel(CHANNEL_ID)
            if (existing == null) {
                val channel = NotificationChannel(
                    CHANNEL_ID,
                    "Rafel Reminders",
                    NotificationManager.IMPORTANCE_HIGH
                ).apply {
                    description = "Scheduled reminders and alerts from Rafel"
                }
                manager.createNotificationChannel(channel)
            }
        }
    }

    private fun postReminderNotification(context: Context, reminderId: Long, title: String) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val granted = ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
            if (!granted) {
                RafelLogger.logDiagnostic("Reminder notification skipped: POST_NOTIFICATIONS not granted")
                return
            }
        }

        val openIntent = PendingIntent.getActivity(
            context,
            reminderId.toInt().coerceAtLeast(2000),
            Intent(context, MainActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val notification = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.mipmap.ic_launcher_round)
            .setContentTitle("Rafel Reminder")
            .setContentText(title)
            .setStyle(NotificationCompat.BigTextStyle().bigText(title))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setAutoCancel(true)
            .setContentIntent(openIntent)
            .build()

        val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
        val notifId = if (reminderId > 0L) (30000 + (reminderId % 10000).toInt()) else (System.currentTimeMillis() % 10000).toInt() + 30000
        try {
            manager?.notify(notifId, notification)
        } catch (e: SecurityException) {
            RafelLogger.logError("Failed to post reminder notification", e)
        }
    }
}
