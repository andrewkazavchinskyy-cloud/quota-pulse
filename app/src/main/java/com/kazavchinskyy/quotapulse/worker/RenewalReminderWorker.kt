package com.kazavchinskyy.quotapulse.worker

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.kazavchinskyy.quotapulse.MainActivity
import com.kazavchinskyy.quotapulse.QuotaPulseApp
import com.kazavchinskyy.quotapulse.R
import com.kazavchinskyy.quotapulse.domain.RenewalCalculator
import java.time.LocalDate
import java.util.concurrent.TimeUnit

class RenewalReminderWorker(
    appContext: Context,
    params: WorkerParameters,
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val repo = (applicationContext as QuotaPulseApp).container.repository
        val accounts = repo.getAll()
        val prefs = applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val todayKey = LocalDate.now().toString()

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val granted = ContextCompat.checkSelfPermission(
                applicationContext,
                Manifest.permission.POST_NOTIFICATIONS,
            ) == PackageManager.PERMISSION_GRANTED
            if (!granted) return Result.success()
        }

        val manager = NotificationManagerCompat.from(applicationContext)
        accounts.forEach { account ->
            val days = RenewalCalculator.daysUntilRenewal(
                renewsAtEpochMillis = account.renewsAtEpochMillis,
                billingCycle = account.billingCycle,
                autoRenew = account.autoRenew,
            )
            if (days in 0L..account.reminderDaysBefore.toLong()) {
                val dedupKey = "${account.id}_$todayKey"
                if (prefs.getBoolean(dedupKey, false)) return@forEach

                val effectiveDate = RenewalCalculator.effectiveRenewalDate(
                    renewsAtEpochMillis = account.renewsAtEpochMillis,
                    billingCycle = account.billingCycle,
                    autoRenew = account.autoRenew,
                )
                val detail = RenewalCalculator.formatRenewalDetailed(days, effectiveDate, account.autoRenew)
                val title = "${account.label} (${account.scope.displayRu}) — скоро окончание"

                val openIntent = Intent(applicationContext, MainActivity::class.java).apply {
                    flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
                }
                val pendingIntent = PendingIntent.getActivity(
                    applicationContext,
                    account.id.hashCode(),
                    openIntent,
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
                )

                val notification = NotificationCompat.Builder(applicationContext, CHANNEL_ID)
                    .setSmallIcon(R.drawable.ic_launcher_foreground)
                    .setContentTitle(title)
                    .setContentText(detail)
                    .setPriority(NotificationCompat.PRIORITY_DEFAULT)
                    .setAutoCancel(true)
                    .setContentIntent(pendingIntent)
                    .build()

                manager.notify(account.id.hashCode(), notification)
                prefs.edit().putBoolean(dedupKey, true).apply()
            }
        }
        return Result.success()
    }

    companion object {
        const val CHANNEL_ID = "quota_pulse_renewals"
        private const val PREFS_NAME = "quota_pulse_reminder_dedup"
        private const val WORK_NAME = "quota_pulse_daily_renewals"

        fun createChannel(context: Context) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "Окончание и продление подписок",
                NotificationManager.IMPORTANCE_DEFAULT,
            ).apply {
                description = "Напоминания о приближающемся списании или завершении ИИ-подписок"
            }
            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            nm.createNotificationChannel(channel)
        }

        fun scheduleDaily(context: Context) {
            val request = PeriodicWorkRequestBuilder<RenewalReminderWorker>(12, TimeUnit.HOURS).build()
            WorkManager.getInstance(context).enqueueUniquePeriodicWork(
                WORK_NAME,
                ExistingPeriodicWorkPolicy.KEEP,
                request,
            )
        }
    }
}
