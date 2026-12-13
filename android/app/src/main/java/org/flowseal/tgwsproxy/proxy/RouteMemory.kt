package org.flowseal.tgwsproxy.proxy

import org.json.JSONObject

/**
 * Dpadgram addition (not upstream): what worked last time, per network, so a new start tries that
 * first instead of finding it out again. On MTS mobile data a cold start paid ~15 s per connection
 * for the direct WebSocket (Telegram's addresses are dropped there) before the Cloudflare relays,
 * then picked a relay domain at random, some of them dead on that network.
 *
 * Remembered per network ([networkKey], given by the app: Wi-Fi by its router, mobile data by the
 * operator): whether the direct WebSocket works, the relay domain that worked, and the borrowed
 * Cloudflare address that passed [CfAddress]'s check. Kept in [store] (the app's preferences) and
 * in memory. A remembered failure is only a hint: the WebSocket pool keeps trying in the
 * background and a success there clears it.
 */
object RouteMemory {
    interface Store {
        fun read(key: String): String?
        fun write(key: String, value: String)
    }

    @Volatile var store: Store? = null
    @Volatile var networkKey: () -> String = { "default" }

    private val cache = HashMap<String, JSONObject>()

    private fun entry(): Pair<String, JSONObject> {
        val net = runCatching { networkKey() }.getOrDefault("default")
        synchronized(cache) {
            val e = cache.getOrPut(net) {
                runCatching { store?.read(net)?.let(::JSONObject) }.getOrNull() ?: JSONObject()
            }
            return net to e
        }
    }

    private fun change(what: String, block: (JSONObject) -> Boolean) {
        val (net, e) = entry()
        val text = synchronized(cache) {
            if (!block(e)) return
            e.put("at", System.currentTimeMillis())
            e.toString()
        }
        runCatching { store?.write(net, text) }
        ProxyLog.i("Remembered for $net: $what")
    }

    /** True when the direct WebSocket failed on this network last time it was tried. */
    fun wsFailedHere(): Boolean = entry().second.let { synchronized(cache) { it.has("ws") && !it.optBoolean("ws") } }

    fun noteWs(works: Boolean) = change(if (works) "direct WebSocket works" else "direct WebSocket fails") { e ->
        if (e.has("ws") && e.optBoolean("ws") == works) false else { e.put("ws", works); true }
    }

    fun cfDomain(): String? = entry().second.let { synchronized(cache) { it.optString("cf").ifEmpty { null } } }

    fun noteCfDomain(domain: String) = change("relay domain works") { e ->
        if (e.optString("cf") == domain) false else { e.put("cf", domain); true }
    }

    fun cfAddress(): String? = entry().second.let { synchronized(cache) { it.optString("addr").ifEmpty { null } } }

    fun noteCfAddress(address: String) = change("Cloudflare address $address passes") { e ->
        if (e.optString("addr") == address) false else { e.put("addr", address); true }
    }
}
