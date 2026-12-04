package com.q43b.tgflip

import android.app.Activity
import android.app.Application
import android.content.Context
import android.os.Bundle
import android.os.Handler
import android.os.Looper

// Settings > Chats > Quiet reading (2.0; off by default). On: what the app did before 2.0, people see
// nothing of my reading: a chat is marked read only with F1 "Mark as read", nobody sees me typing or
// recording, and the app doesn't make me online. Off (as Telegram's own apps): opening a chat marks it
// read, the chat says when I type, and I'm online while the app is on screen (Telegram sends "typing"
// only to accounts that are online, so with this on I don't see others typing either).
// Since 2.0's release only in the owner's personal dev builds (BuildConfig.QUIET_READING, see
// build.gradle.kts): Telegram's API terms (1.4) forbid hiding online, typing and read status, so every
// published build behaves like Telegram's own apps, whatever was saved before.
object QuietReading {
    private const val KEY = "quiet_reading"

    val available get() = BuildConfig.QUIET_READING

    fun isOn(context: Context) = available && prefs(context).getBoolean(KEY, false)

    fun save(context: Context, on: Boolean) {
        prefs(context).edit().putBoolean(KEY, on).apply()
        Online.update(context)
    }

    private fun prefs(context: Context) = context.getSharedPreferences("settings", Context.MODE_PRIVATE)
}

// Online while a screen of the app is shown and Quiet reading is off. Direct accounts tell TDLib (which
// tells Telegram); a server account's live connection says it (x-online), and the server keeps that
// account online while such an app is connected.
object Online {
    private val main = Handler(Looper.getMainLooper())
    private var started = 0
    private var told: Boolean? = null
    private lateinit var app: Application

    fun install(app: Application) {
        this.app = app
        app.registerActivityLifecycleCallbacks(object : Application.ActivityLifecycleCallbacks {
            override fun onActivityStarted(activity: Activity) {
                started++
                update(app)
            }

            // Going from one screen to the next stops the old one after the new one started; a moment's
            // wait keeps that from flickering offline
            override fun onActivityStopped(activity: Activity) {
                started--
                main.postDelayed({ update(app) }, 1000)
            }

            override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) {}
            override fun onActivityResumed(activity: Activity) {}
            override fun onActivityPaused(activity: Activity) {}
            override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) {}
            override fun onActivityDestroyed(activity: Activity) {}
        })
    }

    fun wanted(context: Context) = started > 0 && !QuietReading.isOn(context)

    // force: tell again (TDLib just started, or the account changed)
    fun update(context: Context, force: Boolean = false) {
        val wanted = wanted(context)
        if (!force && wanted == told) return
        told = wanted
        DirectModes.available?.setOnline(context, wanted)
    }
}
