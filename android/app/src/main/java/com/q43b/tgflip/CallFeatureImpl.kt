package com.q43b.tgflip

import android.app.Activity
import android.content.Context
import org.drinkless.tdlib.TdApi

// Calls as the main app sees them (CallFeature.kt): found by name, so release builds, which don't
// have this file, have no calls
object CallFeatureImpl : CallFeature {
    override fun init(context: Context) = Calls.init(context)
    override fun onUpdate(update: TdApi.Object) = Calls.onUpdate(update)
    override fun screen(context: Context) = CallActivity.intent(context)

    override fun callLine(context: Context): String? {
        val c = Calls.call
        if (Calls.ended(c) || Calls.ringingIn(c)) return null
        val who = Calls.name.ifEmpty { context.getString(R.string.someone) }
        val time = Calls.talkingSeconds()?.let { MessageFormat.duration(it) } ?: context.getString(R.string.call_bar_connecting)
        return context.getString(R.string.call_bar, who, time)
    }

    override fun openCall(activity: Activity) = activity.startActivity(CallActivity.intent(activity))
    override fun listenCalls(listener: () -> Unit) = Calls.listen(listener)
    override fun unlistenCalls(listener: () -> Unit) = Calls.unlisten(listener)

    override fun call(activity: Activity, userId: Long) {
        Tdlib.start(activity, Profiles.currentId(activity))
        // Talking needs the microphone: asked first; the call starts with the next press
        if (Calls.canTalk && androidx.core.content.ContextCompat.checkSelfPermission(activity, android.Manifest.permission.RECORD_AUDIO)
            != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            androidx.core.app.ActivityCompat.requestPermissions(activity, arrayOf(android.Manifest.permission.RECORD_AUDIO), 0)
            android.widget.Toast.makeText(activity, R.string.call_allow_microphone, android.widget.Toast.LENGTH_LONG).show()
            return
        }
        CallActivity.call(activity, userId) { text ->
            android.widget.Toast.makeText(activity, text, android.widget.Toast.LENGTH_LONG).show()
        }
    }
}
