package com.kitt.agent

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Keep the user-initiated local OAuth listener alive while the browser is open.
 * No credentials, callback URL or account information are passed via intents.
 */
class ChatGptLoginService : Service() {
    private val handler = Handler(Looper.getMainLooper())
    private val expire = Runnable { stopSelf() }

    companion object {
        private const val CHANNEL = "kitt_oauth"
        private const val NOTIFICATION = 1042
        private var startup: CompletableDeferred<Unit>? = null

        // Called on the main thread, while the activity is visible.
        internal suspend fun start(context: Context) {
            check(startup == null) { "OAuth service already requested" }
            val ready = CompletableDeferred<Unit>()
            startup = ready
            try {
                context.startForegroundService(Intent(context, ChatGptLoginService::class.java))
                if (withTimeoutOrNull(8_000L) { ready.await(); true } != true)
                    throw LoginFailure("CALLBACK_SERVICE_START_TIMEOUT")
            } catch (e: Exception) {
                stop(context)
                throw e
            }
        }

        internal fun stop(context: Context) {
            startup?.cancel()
            startup = null
            context.stopService(Intent(context, ChatGptLoginService::class.java))
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val ready = startup
        if (ready == null) {
            stopSelf()
            return START_NOT_STICKY
        }
        try {
            val manager = getSystemService(NotificationManager::class.java)
            manager.createNotificationChannel(NotificationChannel(
                CHANNEL, "Autenticação ChatGPT", NotificationManager.IMPORTANCE_LOW))
            val back = PendingIntent.getActivity(this, 0,
                Intent(this, MainActivity::class.java).addFlags(
                    Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
            val notification = Notification.Builder(this, CHANNEL)
                .setSmallIcon(android.R.drawable.ic_dialog_info)
                .setContentTitle("KITT Agent")
                .setContentText("Conclua a autorização no navegador e retorne ao KITT.")
                .setContentIntent(back)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setCategory(Notification.CATEGORY_SERVICE)
                .build()
            if (Build.VERSION.SDK_INT >= 34) {
                startForeground(NOTIFICATION, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
            } else {
                startForeground(NOTIFICATION, notification)
            }
            handler.removeCallbacks(expire)
            handler.postDelayed(expire, 660_000L)
            ready.complete(Unit)
        } catch (e: Exception) {
            ready.completeExceptionally(LoginFailure("CALLBACK_SERVICE_UNAVAILABLE"))
            stopSelf()
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        handler.removeCallbacks(expire)
        startup?.cancel()
        startup = null
        stopForeground(STOP_FOREGROUND_REMOVE)
        super.onDestroy()
    }
}
