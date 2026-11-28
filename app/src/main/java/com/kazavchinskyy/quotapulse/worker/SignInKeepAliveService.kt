package com.kazavchinskyy.quotapulse.worker

import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import com.kazavchinskyy.quotapulse.R

/**
 * Keeps the app unfrozen and online while the user signs in to Google in the browser.
 * Android freezes cached apps and blocks their network, so the loopback redirect to
 * 127.0.0.1 would hang and the code exchange would fail.
 */
class SignInKeepAliveService : Service() {

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val notification = NotificationCompat.Builder(this, RenewalReminderWorker.CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_launcher_foreground)
            .setContentTitle("Google sign-in")
            .setContentText("QuotaPulse is waiting for the browser")
            .setOngoing(true)
            .build()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SHORT_SERVICE)
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
        return START_NOT_STICKY
    }

    override fun onTimeout(startId: Int) = stopSelf()

    companion object {
        private const val NOTIFICATION_ID = 4242

        fun start(context: Context) {
            context.startForegroundService(Intent(context, SignInKeepAliveService::class.java))
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, SignInKeepAliveService::class.java))
        }
    }
}
