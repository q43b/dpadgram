package com.q43b.tgflip

import android.app.Activity
import android.content.Context
import android.content.Intent
import org.drinkless.tdlib.TdApi

// Voice calls for Direct accounts (docs/calls-plan.md). Their sound needs tgcalls + WebRTC (18 MB) and
// hasn't been heard yet (Telegram's voice relays are blocked from Russia), so since 2.0 they ship in dev
// builds only (app/src/debug: Calls, CallActivity, CallEngine, CallService, CallFeatureImpl). The rest
// of the app reaches them through this interface: CallFeatures.available is null in release builds,
// where an incoming call shows as an "answer on another device" alert, as in Server mode.
interface CallFeature {
    fun init(context: Context)
    fun onUpdate(update: TdApi.Object)

    // The call screen, for the ringing notification
    fun screen(context: Context): Intent

    fun call(activity: Activity, userId: Long)
    fun callLine(context: Context): String?
    fun openCall(activity: Activity)
    fun listenCalls(listener: () -> Unit)
    fun unlistenCalls(listener: () -> Unit)
}

object CallFeatures {
    val available: CallFeature? by lazy {
        runCatching {
            Class.forName("com.q43b.tgflip.CallFeatureImpl").getField("INSTANCE").get(null) as CallFeature
        }.getOrNull()
    }
}
