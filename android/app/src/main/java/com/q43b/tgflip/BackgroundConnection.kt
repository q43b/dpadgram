package com.q43b.tgflip

import android.content.Context

// "Notifications" (docs/notifications-plan.md): while on, a Direct account stays connected with no
// screen open (a foreground service in dev builds, DirectMode.keepConnected), so notifications can
// come. Off by default: it costs battery. One switch for the app; it follows the current account.
object BackgroundConnection {
    private const val KEY = "notifications"

    // Only where it can work: dev builds (Direct mode) for now
    val available get() = DirectModes.available != null

    fun isOn(context: Context) = prefs(context).getBoolean(KEY, false)

    fun save(context: Context, on: Boolean) {
        prefs(context).edit().putBoolean(KEY, on).apply()
        apply(context)
    }

    // Starts or stops the service to match the setting and the current account
    fun apply(context: Context) {
        val direct = DirectModes.available ?: return
        val wanted = isOn(context) && Profiles.current(context).direct && direct.isLoggedIn(context, Profiles.currentId(context))
        runCatching { direct.keepConnected(context, wanted) }
    }

    private fun prefs(context: Context) = context.getSharedPreferences("settings", Context.MODE_PRIVATE)
}
