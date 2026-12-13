package com.q43b.tgflip

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.telephony.TelephonyManager
import android.util.Log
import org.drinkless.tdlib.TdApi
import org.flowseal.tgwsproxy.proxy.CfAddress
import org.flowseal.tgwsproxy.proxy.ProxyLog
import org.flowseal.tgwsproxy.proxy.ProxyServer
import org.flowseal.tgwsproxy.proxy.ProxySettings
import org.flowseal.tgwsproxy.proxy.RouteMemory
import java.io.IOException

// The built-in tg-ws-proxy (docs/direct-mode-plan.md, Proxies): for a Direct account whose proxy is
// "tg-ws-proxy", a local MTProto proxy runs inside the app (org.flowseal.tgwsproxy, a third-party MIT
// core) and TDLib connects to it on 127.0.0.1; it carries Telegram's traffic over WebSocket (looking
// like ordinary web traffic), falling back to Cloudflare-proxied domains or plain TCP when that fails.
// One at a time, with a fresh random secret each start; it runs while TDLib uses it.
object WsProxy {
    private val PORTS = 14430..14439  // not 1443, which a standalone tg-ws-proxy app may hold

    private var server: ProxyServer? = null
    private var runningFor: String? = null  // the DC:IP list it was started with

    // Where the proxy remembers what worked on each network (RouteMemory): the app's preferences, keyed by
    // the network: mobile data by its operator (MCC+MNC), Wi-Fi by its router's address
    fun init(context: Context) {
        if (RouteMemory.store != null) return
        val app = context.applicationContext
        val prefs = app.getSharedPreferences("ws_routes", Context.MODE_PRIVATE)
        RouteMemory.store = object : RouteMemory.Store {
            override fun read(key: String) = prefs.getString(key, null)
            override fun write(key: String, value: String) = prefs.edit().putString(key, value).apply()
        }
        val connectivity = app.getSystemService(ConnectivityManager::class.java)
        val telephony = app.getSystemService(TelephonyManager::class.java)
        RouteMemory.networkKey = {
            val net = connectivity.activeNetwork
            val caps = net?.let { connectivity.getNetworkCapabilities(it) }
            when {
                caps == null -> "none"
                caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) ->
                    "mobile:" + (telephony?.networkOperator?.ifEmpty { null } ?: "?")
                caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "wifi:" + (
                    connectivity.getLinkProperties(net)?.routes
                        ?.firstOrNull { it.isDefaultRoute && it.gateway != null }?.gateway?.hostAddress ?: "?")
                else -> "other"
            }
        }
    }

    // The DC:IP list as written in the settings ("2:149.154.167.220, 4:149.154.167.220"); empty = the default
    fun dcList(text: String): List<String> =
        text.split(',', ';', ' ', '\n').map { it.trim() }.filter { it.isNotEmpty() }.ifEmpty { ProxySettings.DEFAULT_DC_IPS }

    // Throws IllegalArgumentException naming a bad entry
    fun check(text: String) {
        ProxySettings.parseDcIpList(dcList(text))
    }

    // Running (started now if needed) with this DC:IP list: the proxy TDLib should use
    @Synchronized
    fun ensure(dcIps: String): TdApi.Proxy {
        val wanted = dcList(dcIps).joinToString(",")
        server?.takeIf { it.isRunning && runningFor == wanted }?.let { return proxyFor(it.settings) }
        stop()
        ProxyLog.sink = { level, message ->
            Log.i("WsProxy", "${level.name} $message")
            ConnectionSteps.proxy(message)  // the connection log screen and the bar's details
        }
        val redirects = ProxySettings.parseDcIpList(dcList(dcIps))
        var failure: IOException? = null
        for (port in PORTS) {
            val started = ProxyServer(ProxySettings(port = port, dcRedirects = redirects))
            try {
                started.start()
            } catch (e: IOException) {
                failure = e  // the port is taken: the next one
                continue
            }
            server = started
            runningFor = wanted
            Thread { CfAddress.get() }.start()  // the relay address check, before TDLib needs it
            return proxyFor(started.settings)
        }
        throw failure ?: IOException("No free port for the proxy")
    }

    @Synchronized
    fun stop() {
        server?.let { runCatching { it.stop() } }
        server = null
        runningFor = null
    }

    private fun proxyFor(settings: ProxySettings) =
        TdApi.Proxy(settings.host, settings.port, TdApi.ProxyTypeMtproto("dd" + settings.secretHex))
}
