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
import com.example.memory.ActivityHistoryManager
import com.example.memory.RafelMemoryDatabase
import com.example.phone.PhoneControlManager
import com.example.voice.RafelLogger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/**
 * BroadcastReceiver for recurring daily Scheduled Tasks (e.g., Morning Briefing, scheduled check-ins, routines).
 * Automatically reschedules the next day's alarm when [EXTRA_TASK_IS_DAILY] is true.
 */
class TaskAlarmReceiver : BroadcastReceiver() {

    companion object {
        const val CHANNEL_ID = "RAFEL_SCHEDULED_TASKS_CHANNEL"
        const val EXTRA_TASK_ID = "extra_task_id"
        const val EXTRA_TASK_TITLE = "extra_task_title"
        const val EXTRA_TASK_ACTION_TYPE = "extra_task_action_type"
        const val EXTRA_TASK_PAYLOAD = "extra_task_payload"
        const val EXTRA_TASK_IS_DAILY = "extra_task_is_daily"
    }

    override fun onReceive(context: Context, intent: Intent?) {
        val taskId = intent?.getLongExtra(EXTRA_TASK_ID, -1L) ?: -1L
        val title = intent?.getStringExtra(EXTRA_TASK_TITLE)?.trim().orEmpty().ifBlank { "Rafel Scheduled Task" }
        val actionType = intent?.getStringExtra(EXTRA_TASK_ACTION_TYPE)?.trim().orEmpty().ifBlank { "briefing" }
        val payload = intent?.getStringExtra(EXTRA_TASK_PAYLOAD)?.trim().orEmpty()
        val isDaily = intent?.getBooleanExtra(EXTRA_TASK_IS_DAILY, true) ?: true

        ensureChannel(context)

        val pendingResult = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                val body = when (actionType.lowercase()) {
                    "briefing" -> PhoneControlManager(context.applicationContext).getDailyBriefing()
                    "routine" -> {
                        val routineName = payload.ifBlank { "good_morning" }
                        RoutineEngine(context.applicationContext, PhoneControlManager(context.applicationContext))
                            .runRoutine(routineName)
                    }
                    else -> payload.ifBlank { title }
                }

                postTaskNotification(context, taskId, title, body)
                ActivityHistoryManager.getInstance(context.applicationContext)
                    .recordToolExecutionAsync("scheduledTask", "SUCCESS", title)

                if (taskId > 0L) {
                    val dao = RafelMemoryDatabase.getInstance(context.applicationContext).memoryDao()
                    val now = System.currentTimeMillis()
                    dao.markScheduledTaskTriggered(taskId, now)
                    val task = dao.getScheduledTaskById(taskId)
                    if (task != null && task.isEnabled && (isDaily || task.isDaily)) {
                        // Reschedule for tomorrow (+60s offset so it always picks next day cleanly)
                        ReminderScheduler(context.applicationContext)
                            .scheduleTaskAlarm(task, nowMillis = now + 60_000L)
                    }
                }
            } catch (e: Exception) {
                RafelLogger.logError("TaskAlarmReceiver execution error", e)
            } finally {
                pendingResult.finish()
            }
        }
    }

    private fun ensureChannel(context: Context) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val manager = context.getSystemService(NotificationManager::class.java) ?: return
            if (manager.getNotificationChannel(CHANNEL_ID) == null) {
                val channel = NotificationChannel(
                    CHANNEL_ID,
                    "Rafel Scheduled Tasks",
                    NotificationManager.IMPORTANCE_HIGH
                ).apply {
                    description = "Daily briefings and recurring scheduled tasks from Rafel"
                }
                manager.createNotificationChannel(channel)
            }
        }
    }

    private fun postTaskNotification(context: Context, taskId: Long, title: String, body: String) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val granted = ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
            if (!granted) return
        }

        val openIntent = PendingIntent.getActivity(
            context,
            (taskId.toInt().coerceAtLeast(1) + 42000),
            Intent(context, MainActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val notification = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.mipmap.ic_launcher_round)
            .setContentTitle(title)
            .setContentText(body.take(120))
            .setStyle(NotificationCompat.BigTextStyle().bigText(body.take(500)))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setAutoCancel(true)
            .setContentIntent(openIntent)
            .build()

        val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
        val notifId = if (taskId > 0L) (50000 + (taskId % 10000).toInt()) else 50999
        try {
            manager?.notify(notifId, notification)
        } catch (e: SecurityException) {
            RafelLogger.logError("Failed to post scheduled task notification", e)
        }
    }
}
