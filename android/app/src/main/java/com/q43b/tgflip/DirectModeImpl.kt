package com.q43b.tgflip

import android.app.Activity
import android.content.Context
import org.drinkless.tdlib.TdApi

// Direct mode as the main app sees it (DirectMode.kt)
object DirectModeImpl : DirectMode {
    override fun openSetup(activity: Activity) = DirectSetupActivity.start(activity)

    override fun isLoggedIn(context: Context, profileId: String) = DirectSettings(context, profileId).loggedIn

    override fun backend(context: Context): Backend {
        Tdlib.start(context, Profiles.currentId(context))
        return TdlibBackend()
    }

    override val animatesStickers get() = StickerAnimator.available

    override fun forget(context: Context, profileId: String) = Tdlib.forget(context, profileId)

    override fun keepConnected(context: Context, on: Boolean) =
        if (on) ConnectionService.start(context) else ConnectionService.stop(context)

    override fun setOnline(context: Context, online: Boolean) {
        if (Profiles.current(context).direct) Tdlib.send(TdApi.SetOption("online", TdApi.OptionValueBoolean(online)))
    }

    // Calls ship in dev builds only (CallFeature.kt); in release builds there are none to make or show
    override fun callLine(context: Context) = CallFeatures.available?.callLine(context)
    override fun openCall(activity: Activity) { CallFeatures.available?.openCall(activity) }
    override fun listenCalls(listener: () -> Unit) { CallFeatures.available?.listenCalls(listener) }
    override fun unlistenCalls(listener: () -> Unit) { CallFeatures.available?.unlistenCalls(listener) }
    override fun call(activity: Activity, userId: Long) { CallFeatures.available?.call(activity, userId) }
}
