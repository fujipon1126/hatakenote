package com.example.hatakenote.core.data.worker

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.hilt.work.HiltWorker
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.example.hatakenote.core.domain.model.Reminder
import com.example.hatakenote.core.domain.repository.AppSettingsRepository
import com.example.hatakenote.core.domain.repository.ReminderRepository
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import kotlinx.coroutines.flow.first
import kotlinx.datetime.Clock
import kotlinx.datetime.TimeZone
import kotlinx.datetime.daysUntil
import kotlinx.datetime.todayIn
import java.util.concurrent.TimeUnit

@HiltWorker
class ReminderNotificationWorker @AssistedInject constructor(
    @Assisted private val context: Context,
    @Assisted workerParams: WorkerParameters,
    private val reminderRepository: ReminderRepository,
    private val appSettingsRepository: AppSettingsRepository,
) : CoroutineWorker(context, workerParams) {

    override suspend fun doWork(): Result {
        createNotificationChannel()

        // 通知が許可されていない間は通知済みにしない（許可後に通知できるようにする）
        if (!NotificationManagerCompat.from(context).areNotificationsEnabled()) {
            return Result.success()
        }

        val today = Clock.System.todayIn(TimeZone.currentSystemDefault())
        val (notifyDaysBefore, reminders) = try {
            appSettingsRepository.getSettings().first().reminderNotifyDaysBefore to
                reminderRepository.getPending().first()
        } catch (_: Exception) {
            return Result.failure()
        }

        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val notified = prefs.getStringSet(KEY_NOTIFIED, emptySet()).orEmpty()
        val newlyNotified = mutableSetOf<String>()

        reminders.forEach { reminder ->
            val daysUntil = today.daysUntil(reminder.scheduledDate)
            // 事前通知（設定した日数前）と当日通知を、それぞれ1回だけ出す
            val stage = when {
                daysUntil <= 0 -> STAGE_DUE
                daysUntil <= notifyDaysBefore -> STAGE_ADVANCE
                else -> return@forEach
            }
            val key = "${reminder.id}:$stage"
            if (key in notified) return@forEach

            sendNotification(reminder, daysUntil)
            newlyNotified += key
        }

        if (newlyNotified.isNotEmpty()) {
            prefs.edit().putStringSet(KEY_NOTIFIED, notified + newlyNotified).apply()
        }

        return Result.success()
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "リマインダー通知",
                NotificationManager.IMPORTANCE_DEFAULT,
            ).apply {
                description = "畑ノートのリマインダー通知"
            }

            val notificationManager = context.getSystemService(NotificationManager::class.java)
            notificationManager.createNotificationChannel(channel)
        }
    }

    private fun sendNotification(reminder: Reminder, daysUntil: Int) {
        val reminderId = reminder.id
        val date = "${reminder.scheduledDate.monthNumber}/${reminder.scheduledDate.dayOfMonth}"
        val title = when {
            daysUntil > 0 -> "${reminder.title}（あと${daysUntil}日・$date）"
            daysUntil == 0 -> "${reminder.title}（今日）"
            else -> "${reminder.title}（予定日 $date）"
        }
        val message = reminder.message
        val notificationManager = context.getSystemService(NotificationManager::class.java)

        // アプリを開くIntentを作成
        val intent = context.packageManager.getLaunchIntentForPackage(context.packageName)?.apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK
        }

        val pendingIntent = intent?.let {
            PendingIntent.getActivity(
                context,
                reminderId.toInt(),
                it,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
        }

        val notification = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_popup_reminder)
            .setContentTitle(title)
            .setContentText(message)
            .setStyle(NotificationCompat.BigTextStyle().bigText(message))
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .setContentIntent(pendingIntent)
            .setAutoCancel(true)
            .build()

        notificationManager.notify(reminderId.toInt(), notification)
    }

    companion object {
        const val CHANNEL_ID = "reminder_channel"
        private const val WORK_NAME = "reminder_notification_work"
        private const val ONE_TIME_WORK_NAME = "reminder_notification_work_once"
        private const val PREFS_NAME = "reminder_notifications"
        private const val KEY_NOTIFIED = "notified"
        private const val STAGE_ADVANCE = "advance"
        private const val STAGE_DUE = "due"

        fun schedule(context: Context) {
            val workRequest = PeriodicWorkRequestBuilder<ReminderNotificationWorker>(
                repeatInterval = 1,
                repeatIntervalTimeUnit = TimeUnit.DAYS,
            ).build()

            WorkManager.getInstance(context).enqueueUniquePeriodicWork(
                WORK_NAME,
                ExistingPeriodicWorkPolicy.KEEP,
                workRequest,
            )
        }

        /** 次の定期実行を待たずに、いますぐ1回チェックする */
        fun runOnce(context: Context) {
            WorkManager.getInstance(context).enqueueUniqueWork(
                ONE_TIME_WORK_NAME,
                ExistingWorkPolicy.REPLACE,
                OneTimeWorkRequestBuilder<ReminderNotificationWorker>().build(),
            )
        }
    }
}
