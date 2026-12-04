package com.q43b.tgflip

import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.util.Log

// Keeps a call's voice going with the screen off, the flip closed or another app on top
// (docs/calls-plan.md): Android lets only a foreground service use the microphone in the background.
// Started when the voice starts (Calls), stopped when it has stopped; its notification is the
// "In a call with Anna" one, which brings the call screen back.
class CallService : Service() {
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val notification = Calls.ongoing(this)
        runCatching {
            if (Build.VERSION.SDK_INT >= 30) startForeground(Calls.ONGOING_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
            else startForeground(Calls.ONGOING_ID, notification)
        }.onFailure { Log.i("TGFlipCalls", "Couldn't keep the call in the foreground: ${it.message}") }
        return START_NOT_STICKY
    }

    companion object {
        fun start(context: Context) {
            val intent = Intent(context, CallService::class.java)
            runCatching {
                if (Build.VERSION.SDK_INT >= 26) context.startForegroundService(intent) else context.startService(intent)
            }
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, CallService::class.java))
        }
    }
}
