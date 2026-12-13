package com.q43b.tgflip

import android.util.Log
import org.drinkless.tdlib.TdApi

// Direct mode's side of ConnectionLog: lines from TDLib's connection state, the built-in proxy and the
// background connection, and the phase shown in the connection bar while not connected, made of
// TDLib's step plus, with the built-in proxy, what the proxy last did.
object ConnectionSteps {
    private const val TAG = "Notifications"

    @Volatile private var step: String? = null  // TDLib's (null = connected or not running)
    @Volatile private var proxyDetail: String? = null

    // The background connection and the watchdog (their lines also go to the phone's log)
    fun note(text: String) {
        Log.i(TAG, text)
        ConnectionLog.add(text)
    }

    fun connection(state: TdApi.ConnectionState?) {
        val words = when (state) {
            is TdApi.ConnectionStateWaitingForNetwork -> "waiting for network"
            is TdApi.ConnectionStateConnectingToProxy -> "reaching the proxy"
            is TdApi.ConnectionStateConnecting -> "reaching Telegram"
            is TdApi.ConnectionStateUpdating -> "catching up"
            is TdApi.ConnectionStateReady -> null
            else -> null
        }
        val line = "Telegram: " + (words ?: if (state is TdApi.ConnectionStateReady) "connected" else "stopped")
        Log.i(TAG, line)  // timing a connection from adb
        ConnectionLog.add(line)
        step = words
        if (state is TdApi.ConnectionStateReady) proxyDetail = null
        update()
    }

    // A line from the built-in proxy; the ones that say what it is trying become the detail
    fun proxy(message: String) {
        ConnectionLog.add("proxy: $message")
        val detail = when {
            "UnknownHostException" in message -> "names don't resolve: no internet for the app?"
            "CF relays via" in message -> "relay via " + message.substringAfter("CF relays via ").substringBefore(' ')
            "No borrowed CF address passed" in message -> "no Cloudflare address passed the check"
            "CF proxy failed" in message -> "a relay failed, trying another"
            "trying CF proxy" in message -> "trying a Cloudflare relay"
            "Listening on" in message -> "proxy started"
            else -> return
        }
        proxyDetail = detail
        update()
    }

    // The watchdog is starting the connection over
    fun startingOver(why: String) {
        note("Starting the connection over: $why")
        proxyDetail = "starting over"
        update()
    }

    private fun update() {
        val s = step
        val d = proxyDetail
        ConnectionLog.setPhase(when {
            s == null -> null
            d != null && s != "waiting for network" && s != "catching up" -> "$s ($d)"
            else -> s
        })
    }
}
