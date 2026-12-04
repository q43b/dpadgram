package com.q43b.tgflip

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import org.drinkless.tdlib.TdApi

// Notifications, step 1 (docs/notifications-plan.md): keeps the app's process, and with it TDLib and
// the built-in tg-ws-proxy (both live for the whole process), running with no screen open. Android
// allows that only for a foreground service, which must show a notification: here a quiet one (no
// sound, no vibration) with the connection state. Started and stopped by BackgroundConnection.
class ConnectionService : Service() {
    private var shown: Int? = null  // the text on the notification now
    private var enabled = false  // TDLib was asked for notifications since it last logged in
    private val onChange: () -> Unit = { update() }
    private lateinit var keepAlive: KeepAlive
    private var foreground = false  // startForeground was called

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        makeChannel(this)
        TdlibNotifications.start(this)
        Tdlib.listen(onChange)
        keepAlive = KeepAlive(this)
        keepAlive.start()
        main.postDelayed(watchdog, WATCHDOG_MS)
    }

    // Logged in but not connected for a minute: the connection starts over (KeepAlive.restart). Runs
    // only while the phone is awake; asleep, the wake-up checks do the same.
    private val main = android.os.Handler(android.os.Looper.getMainLooper())
    private var notConnectedSince = 0L  // 0 = connected (or not logged in, where waiting is right)
    private val watchdog: Runnable = object : Runnable {
        override fun run() {
            val since = notConnectedSince
            if (since != 0L && android.os.SystemClock.elapsedRealtime() - since >= WATCHDOG_MS) {
                keepAlive.restart("not connected for ${(android.os.SystemClock.elapsedRealtime() - since) / 1000} s")
            }
            main.postDelayed(this, WATCHDOG_MS / 2)
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == KeepAlive.ACTION_PING) {
            keepAlive.ping()
            if (foreground) return START_STICKY  // else the alarm started it again: the whole start below
        }
        foreground = true
        shown = null
        val type = if (Build.VERSION.SDK_INT >= 34) ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE else 0
        ServiceCompat.startForeground(this, NOTIFICATION_ID, notification(state()), type)
        Tdlib.start(this, Profiles.currentId(this))  // nothing happens when it already runs for this account
        update()
        return START_STICKY  // killed for memory: Android starts it again when it can
    }

    override fun onDestroy() {
        Tdlib.unlisten(onChange)
        main.removeCallbacks(watchdog)
        keepAlive.stop()
        TdlibNotifications.stop()
        ConnectionSteps.note("Stopped keeping the connection in the background")
        super.onDestroy()
    }

    // What the notification says, from TDLib's login and connection state
    private fun state(): Int = when {
        !Tdlib.running -> R.string.connection_service_stopped
        Tdlib.auth != null && Tdlib.auth !is TdApi.AuthorizationStateReady -> R.string.connection_service_logged_out
        else -> when (Tdlib.connection) {
            is TdApi.ConnectionStateReady -> R.string.connection_service_connected
            is TdApi.ConnectionStateWaitingForNetwork -> R.string.connection_service_no_network
            is TdApi.ConnectionStateUpdating -> R.string.connection_service_updating
            else -> R.string.connection_service_connecting
        }
    }

    private fun update() {
        // Logged in (also after TDLib started again): TDLib is asked for notifications
        val ready = Tdlib.auth is TdApi.AuthorizationStateReady
        if (ready && !enabled) TdlibNotifications.enable()
        enabled = ready
        val now = state()
        val connected = now == R.string.connection_service_connected || now == R.string.connection_service_updating
        notConnectedSince = when {
            !ready || connected -> 0L
            notConnectedSince == 0L -> android.os.SystemClock.elapsedRealtime()
            else -> notConnectedSince
        }
        if (now == shown) return
        shown = now
        Log.i(TAG, "Connection: ${getString(now)}")  // for testing: adb logcat -s Notifications
        getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, notification(now))
    }

    private fun notification(text: Int) = NotificationCompat.Builder(this, CHANNEL)
        .setSmallIcon(android.R.drawable.stat_notify_chat)
        .setContentTitle(getString(R.string.app_name))
        .setContentText(getString(text))
        .setOngoing(true)
        .setOnlyAlertOnce(true)
        .setSilent(true)
        .setShowWhen(false)
        .setPriority(NotificationCompat.PRIORITY_LOW)
        .setContentIntent(PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE,
        ))
        .build()

    companion object {
        private const val TAG = "Notifications"
        private const val CHANNEL = "connection"
        private const val NOTIFICATION_ID = 1
        private const val WATCHDOG_MS = 60 * 1000L

        fun start(context: Context) {
            ContextCompat.startForegroundService(context, Intent(context, ConnectionService::class.java))
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, ConnectionService::class.java))
        }

        // Low importance: an icon in the status bar, never a sound or a vibration (owner: the
        // Kyocera's vibration is loud). Android keeps a channel's first settings, so this is set once.
        private fun makeChannel(context: Context) {
            if (Build.VERSION.SDK_INT < 26) return
            val channel = NotificationChannel(CHANNEL, context.getString(R.string.connection_service_channel), NotificationManager.IMPORTANCE_LOW)
            channel.enableVibration(false)
            channel.vibrationPattern = null
            channel.setSound(null, null)
            channel.setShowBadge(false)
            context.getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
        }
    }
}
