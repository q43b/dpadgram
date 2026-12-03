package com.q43b.tgflip

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Intent
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.PowerManager
import android.os.SystemClock
import org.drinkless.tdlib.TdApi

// Notifications, step 3 (docs/notifications-plan.md): keeping ConnectionService's connection fresh.
// While the phone sleeps its processor stops, and with it TDLib's timers, so a connection that died
// quietly (a Cloudflare relay dropping it, the mobile network forgetting it) went unnoticed until the
// screen came on (seen on the Kyocera: a message arrived 9 s after waking). So:
// - every few minutes an alarm wakes the phone; TDLib sends one small request to Telegram while a wake
//   lock keeps the phone awake, so a dead connection is noticed and made again;
// - a change of network (Wi-Fi, mobile data, none) is told to TDLib at once, which reconnects.
// Android stretches the alarm to at least 9 minutes while the phone is in deep sleep (Doze).
class KeepAlive(private val service: ConnectionService) {
    private val alarms = service.getSystemService(AlarmManager::class.java)
    private val connectivity = service.getSystemService(ConnectivityManager::class.java)
    private val wakeLock = service.getSystemService(PowerManager::class.java)
        .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "TGFlip:keepalive").apply { setReferenceCounted(false) }
    private var network: String? = null  // the network type last told to TDLib
    private var blocked: Boolean? = null  // Android blocks the app's network (null: not told yet)
    private val main = android.os.Handler(android.os.Looper.getMainLooper())

    private val ping = PendingIntent.getService(
        service, 0, Intent(service, ConnectionService::class.java).setAction(ACTION_PING),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    private val callback = object : ConnectivityManager.NetworkCallback() {
        override fun onCapabilitiesChanged(n: Network, caps: NetworkCapabilities) = changed(
            when {
                caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "wifi"
                caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> "mobile"
                else -> "other"
            }
        )

        override fun onLost(n: Network) = changed("none")

        // The app's network blocked or allowed again with the network itself unchanged (Android 10+;
        // e.g. the Kyocera's "may this app use the network?" after an update, or battery saving):
        // once allowed, TDLib reconnects at once instead of waiting out its backoff
        override fun onBlockedStatusChanged(n: Network, wasBlockedNow: Boolean) {
            val before = blocked
            blocked = wasBlockedNow
            if (before == null || before == wasBlockedNow) return  // the first report only says how it is
            ConnectionSteps.note(if (wasBlockedNow) "Network blocked for the app" else "Network allowed again")
            if (!wasBlockedNow) network?.let { reconnect(it) }
        }
    }

    fun start() {
        runCatching { connectivity.registerDefaultNetworkCallback(callback) }
        schedule()
    }

    fun stop() {
        runCatching { connectivity.unregisterNetworkCallback(callback) }
        alarms.cancel(ping)
        main.removeCallbacksAndMessages(null)
        if (wakeLock.isHeld) wakeLock.release()
    }

    // The alarm went off: one request to Telegram while the phone stays awake (at most WAKE_MS)
    fun ping() {
        schedule()
        wakeLock.acquire(WAKE_MS)
        val started = SystemClock.elapsedRealtime()
        if (!Tdlib.running) ConnectionSteps.note("Check: TDLib isn't running")
        // TDLib keeps a request while it has no connection: no answer at all is news too
        val answered = java.util.concurrent.atomic.AtomicBoolean(false)
        main.postDelayed({
            if (!answered.get()) restart("the check got no answer in ${WAKE_MS / 1000} s")
        }, WAKE_MS - 5000)
        Tdlib.sendRaw(TdApi.TestNetwork()) { r ->
            answered.set(true)
            val ms = SystemClock.elapsedRealtime() - started
            if (r is TdApi.Error) ConnectionSteps.note("Check: no answer after $ms ms (${r.message})")
            else ConnectionSteps.note("Check: Telegram answered in $ms ms")
            if (wakeLock.isHeld) wakeLock.release()
        }
    }

    private fun schedule() {
        alarms.setAndAllowWhileIdle(
            AlarmManager.ELAPSED_REALTIME_WAKEUP, SystemClock.elapsedRealtime() + INTERVAL_MS, ping,
        )
    }

    // The first one (when the service starts) is only noted: TDLib has just connected on that network
    private fun changed(type: String) {
        val before = network
        if (type == before) return
        network = type
        if (before == null) return
        ConnectionSteps.note("Network: $before -> $type")
        reconnect(type)
    }

    // Not connected for a while (ConnectionService's watchdog), or a check got no answer: the proxy and
    // TDLib's connections start over. Needed on the Kyocera, which blocks a freshly updated app's
    // network until its prompt is answered without Android reporting it (onBlockedStatusChanged
    // stays quiet), leaving TDLib waiting out long retry delays. At most once a minute and a half.
    fun restart(why: String) {
        val now = SystemClock.elapsedRealtime()
        if (now - lastRestart < RESTART_MIN_MS) return
        lastRestart = now
        ConnectionSteps.startingOver(why)
        reconnect(network ?: "other")
    }

    private var lastRestart = -RESTART_MIN_MS

    // Telling TDLib the network type makes it drop its connections and make new ones now. The built-in
    // proxy starts over too: its retry waits grew while the network was gone, and its borrowed
    // Cloudflare address may have been chosen (or not found) on the old network. Seen on the Kyocera:
    // started while blocked, it stayed "Connecting…" after the network came back, until restarted.
    private fun reconnect(type: String) {
        val proxy = Tdlib.currentSettings?.proxy
        if (proxy?.kind == DirectSettings.ProxyKind.WS) {
            org.flowseal.tgwsproxy.proxy.CfAddress.forget()
            WsProxy.stop()
            Tdlib.applyProxy(proxy)  // starts it again (new port and secret) and hands it to TDLib
        }
        Tdlib.send(TdApi.SetNetworkType(when (type) {
            "wifi" -> TdApi.NetworkTypeWiFi()
            "mobile" -> TdApi.NetworkTypeMobile()
            "none" -> TdApi.NetworkTypeNone()
            else -> TdApi.NetworkTypeOther()
        }))
    }

    companion object {
        const val ACTION_PING = "com.q43b.tgflip.KEEPALIVE_PING"
        private const val TAG = "Notifications"
        private const val INTERVAL_MS = 4 * 60 * 1000L
        private const val WAKE_MS = 30 * 1000L  // TDLib's request times out before that
        private const val RESTART_MIN_MS = 90 * 1000L
    }
}
