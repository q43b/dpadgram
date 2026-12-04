package com.q43b.tgflip

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import androidx.core.app.NotificationCompat
import org.drinkless.tdlib.TdApi

// Voice calls of a Direct account (docs/calls-plan.md, step 1: ringing, calling, declining, hanging
// up; the voice itself comes with tgcalls in step 3). TDLib does the signalling: it tells every
// change of a call as UpdateCall, and this keeps the one call that matters (ringing, being set up or
// going on) for CallActivity. Updates come on TDLib's thread and are handed to the main thread.
object Calls {
    private const val TAG = "TGFlipCalls"
    private val main = Handler(Looper.getMainLooper())

    // The protocol we offer: tgcalls' own versions and layer (CallEngine); without the library (a build
    // made without android/tgcalls/build.sh) the versions today's official apps offer, and no voice
    private val PROTOCOL get() = if (CallEngine.available)
        TdApi.CallProtocol(true, true, 65, CallEngine.maxLayer(), CallEngine.versions())
    else TdApi.CallProtocol(true, true, 65, 92, arrayOf("11.0.0", "10.0.0", "9.0.0", "8.0.0", "7.0.0"))

    // The voice part is in this build: calls can be answered and talked in
    val canTalk get() = CallEngine.available

    // The voice of the current call (step 3), while it runs; its state for the screen
    private var engine: CallEngine? = null
    var voice: CallEngine.State? = null
        private set
    private val pendingSignaling = mutableListOf<ByteArray>()  // arrived before the voice started
    var muted = false
        set(value) { field = value; engine?.muted = value; notifyListeners() }
    var speaker = false
        set(value) { field = value; engine?.speaker = value; notifyListeners() }

    var call: TdApi.Call? = null
        private set
    var name: String = ""
        private set
    private var readyAt = 0L  // when it became Ready (talking), for the duration; 0 = not yet
    private var appContext: Context? = null

    private val listeners = mutableSetOf<() -> Unit>()
    fun listen(listener: () -> Unit) { listeners += listener }
    fun unlisten(listener: () -> Unit) { listeners -= listener }

    fun init(context: Context) { appContext = context.applicationContext }

    // From TDLib's thread (Tdlib.start)
    fun onUpdate(update: TdApi.Object) {
        when (update) {
            is TdApi.UpdateCall -> {
                val name = TdlibJson.userName(TdlibJson.users[update.call.userId])
                main.post { changed(update.call, name) }
            }
            // The other side's tgcalls talking to ours, through Telegram
            is TdApi.UpdateNewCallSignalingData -> main.post {
                if (call?.id != update.callId) return@post
                val e = engine
                if (e != null) e.receiveSignaling(update.data) else pendingSignaling += update.data
            }
        }
    }

    private fun notifyListeners() = listeners.toList().forEach { it() }

    private fun changed(c: TdApi.Call, userName: String) {
        val current = call
        // Another call while one is going on: TDLib tells the other side we're busy; nothing to show
        if (current != null && current.id != c.id && !ended(current)) return
        val fresh = current?.id != c.id
        call = c
        name = userName
        if (fresh) {
            readyAt = 0
            voice = null
            pendingSignaling.clear()
            muted = false
            speaker = false
        }
        // Without the voice part the time counts from Ready; with it, from when the voice connected
        if (c.state is TdApi.CallStateReady && readyAt == 0L && !canTalk) readyAt = SystemClock.elapsedRealtime()
        val ready = c.state as? TdApi.CallStateReady
        if (ready != null && engine == null && canTalk && voice == null) startVoice(c, ready)
        if (ended(c) || c.state is TdApi.CallStateHangingUp) engine?.stop()
        Log.i(TAG, "Call ${c.id} (${if (c.isOutgoing) "out" else "in"}): ${c.state.javaClass.simpleName}")
        val context = appContext
        if (context != null) {
            // A new call (mine, or someone calling): the call screen comes up (an Android 10 phone lets an app
            // do that only while it's on screen; in the background the ringing notification brings it,
            // TdlibNotifications)
            if (fresh && c.state is TdApi.CallStatePending) {
                runCatching { context.startActivity(CallActivity.intent(context).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
            }
            ongoingNotification(context)
        }
        notifyListeners()
    }

    private fun startVoice(c: TdApi.Call, ready: TdApi.CallStateReady) {
        val context = appContext ?: return
        voice = CallEngine.State.WAIT_INIT
        var self: CallEngine? = null
        val e = CallEngine(context, object : CallEngine.Listener {
            override fun onState(state: CallEngine.State) {
                if (call?.id != c.id) return
                voice = state
                if (state == CallEngine.State.ESTABLISHED && readyAt == 0L) readyAt = SystemClock.elapsedRealtime()
                // The voice couldn't connect (or was lost for good): end the call as disconnected
                if (state == CallEngine.State.FAILED) {
                    discard(disconnected = true)
                    self?.stop()
                }
                notifyListeners()
            }

            override fun onSignaling(data: ByteArray) {
                Tdlib.send(TdApi.SendCallSignalingData(c.id, data))
            }

            override fun onStopped() {
                if (engine === self) engine = null
                CallService.stop(context)
            }
        })
        self = e
        e.muted = muted
        e.speaker = speaker
        if (!e.start(ready, c.isOutgoing)) {
            voice = CallEngine.State.FAILED
            discard(disconnected = true)
            return
        }
        engine = e
        CallService.start(context)
        pendingSignaling.forEach(e::receiveSignaling)
        pendingSignaling.clear()
    }

    private fun discard(disconnected: Boolean) {
        val c = call ?: return
        if (ended(c)) return
        Tdlib.send(TdApi.DiscardCall(c.id, disconnected, "", talkingSeconds() ?: 0, false, 0))
    }

    fun ended(c: TdApi.Call? = call) = c == null || c.state is TdApi.CallStateDiscarded || c.state is TdApi.CallStateError

    fun ringingIn(c: TdApi.Call? = call) = c != null && !c.isOutgoing && c.state is TdApi.CallStatePending

    // Seconds since the two sides were connected, or null before that
    fun talkingSeconds(): Int? = if (readyAt == 0L) null else ((SystemClock.elapsedRealtime() - readyAt) / 1000).toInt()

    // The four emoji both sides see: equal on both phones = nobody in between
    fun emojis(): List<String> = (call?.state as? TdApi.CallStateReady)?.emojis?.toList().orEmpty()

    // Calls this person. The answer (or the reason it can't, e.g. their privacy settings) comes back on
    // the main thread; the call itself then arrives as UpdateCall.
    fun start(userId: Long, onError: (String) -> Unit) {
        if (!ended()) return onError("busy")
        Tdlib.sendRaw(TdApi.CreateCall(userId, PROTOCOL, false)) { r ->
            if (r is TdApi.Error) main.post { onError(r.message) }
        }
    }

    fun accept() {
        val c = call ?: return
        if (!canTalk || !ringingIn(c)) return
        Tdlib.send(TdApi.AcceptCall(c.id, PROTOCOL))
    }

    // Decline a ringing call or hang up: TDLib tells the other side and reports Discarded
    fun hangUp() {
        val c = call ?: return
        if (ended(c)) return
        discard(disconnected = false)
    }

    // While a call is being made or going on and its screen isn't open: a notification that brings the
    // screen back ("Back to the app" from the call screen). Gone when it ends.
    var screenOpen = false
        set(value) { field = value; appContext?.let(::ongoingNotification) }

    private fun ongoingNotification(context: Context) {
        val manager = context.getSystemService(NotificationManager::class.java)
        val c = call
        if (c == null || ended(c) || ringingIn(c) || screenOpen) {
            manager.cancel(ONGOING_ID)
            return
        }
        runCatching { manager.notify(ONGOING_ID, ongoing(context)) }
    }

    // "☎ In a call with Anna": also CallService's own while the voice runs
    fun ongoing(context: Context): android.app.Notification {
        val manager = context.getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= 26) {
            manager.createNotificationChannel(NotificationChannel(CHANNEL_ONGOING,
                context.getString(R.string.call_channel_ongoing), NotificationManager.IMPORTANCE_LOW))
        }
        val open = PendingIntent.getActivity(context, ONGOING_ID, CallActivity.intent(context).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        return NotificationCompat.Builder(context, CHANNEL_ONGOING)
            .setSmallIcon(android.R.drawable.stat_sys_phone_call)
            .setContentTitle(context.getString(R.string.call_ongoing, name.ifEmpty { context.getString(R.string.someone) }))
            .setContentText(context.getString(R.string.call_ongoing_tap))
            .setCategory(NotificationCompat.CATEGORY_CALL)
            .setOngoing(true)
            .setSilent(true)
            .setContentIntent(open)
            .build()
    }

    private const val CHANNEL_ONGOING = "call_ongoing"
    const val ONGOING_ID = 5000
}
