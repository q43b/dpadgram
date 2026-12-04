package com.q43b.tgflip

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

// Notifications, step 3: after the phone starts (or Dpadgram is updated), the connection comes back by
// itself when the setting is on. Starting the app's process already runs TGFlipApp, which does the same;
// this says it on purpose.
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == Intent.ACTION_BOOT_COMPLETED || intent.action == Intent.ACTION_MY_PACKAGE_REPLACED) {
            BackgroundConnection.apply(context)
        }
    }
}
