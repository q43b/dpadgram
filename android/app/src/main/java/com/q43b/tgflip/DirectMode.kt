package com.q43b.tgflip

import android.app.Activity
import android.content.Context

// Direct mode (2.0, docs/direct-mode-plan.md): an account that talks to Telegram itself through TDLib
// instead of through our server. Until 2.0 it lived in dev builds only and the app reached it through
// this interface; since 2.0 every build has it (DirectModeImpl), and the interface stays as its outline.
interface DirectMode {
    // The Direct account's own settings screen: api_id/api_hash, proxy, where media goes, log in/out
    fun openSetup(activity: Activity)

    // Did this account finish logging in to Telegram (as far as the phone remembers)?
    fun isLoggedIn(context: Context, profileId: String): Boolean

    // The Backend of a logged-in Direct account (starts TDLib for it when it isn't running)
    fun backend(context: Context): Backend

    // Animated and video stickers can be made to move on the phone (the Animated sticker setting)
    val animatesStickers: Boolean

    // The account is being removed from the phone: log out of Telegram and delete its TDLib folders
    fun forget(context: Context, profileId: String)

    // Keep the current account connected with no screen open (the Notifications setting), or stop that
    fun keepConnected(context: Context, on: Boolean)

    // Online or not (2.0, QuietReading.kt): tells Telegram, for the current account if it's a Direct one
    fun setOnline(context: Context, online: Boolean)

    // Voice call this person (docs/calls-plan.md): the call screen opens, or a short note says why not
    fun call(activity: Activity, userId: Long)

    // "☎ In a call with Anna · 0:12" while a call is being made or goes on (not while it only rings for
    // me, nor after it ended), else null; for the call bar (CallBar.kt), which returns with openCall
    fun callLine(context: Context): String?
    fun openCall(activity: Activity)
    fun listenCalls(listener: () -> Unit)
    fun unlistenCalls(listener: () -> Unit)
}

// Calls are for Direct accounts only, in dev builds (CallFeature.kt) (a Server account's PC can't carry the voice)
object Calling {
    fun available(context: Context) = CallFeatures.available != null && Profiles.current(context).direct

    fun call(activity: Activity, userId: Long) {
        if (available(activity)) DirectModes.available?.call(activity, userId)
    }
}

object DirectModes {
    val available: DirectMode? = DirectModeImpl
}
