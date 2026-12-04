package com.q43b.tgflip

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaRecorder
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import org.drinkless.tdlib.TdApi
import org.webrtc.ContextUtils
import org.webrtc.audio.JavaAudioDeviceModule
import java.io.File

// The voice of one call (docs/calls-plan.md, step 3): Telegram's tgcalls with WebRTC, in libtgflipcalls.so
// (android/tgcalls/build.sh, our glue in android/tgcalls/src). Started when TDLib says the call is Ready,
// fed the signalling TDLib brings, stopped when the call ends. Sound: WebRTC's Java audio module
// (microphone as a voice call, the phone's echo cancelling), the earpiece by default, Speaker on request.
// Its callbacks come on tgcalls' threads and are handed to the main thread.
class CallEngine(private val context: Context, private val listener: Listener) {
    interface Listener {
        fun onState(state: State)
        fun onSignaling(data: ByteArray)
        fun onStopped()
    }

    // tgcalls' states, in its order
    enum class State { WAIT_INIT, WAIT_INIT_ACK, ESTABLISHED, FAILED, RECONNECTING }

    private val main = Handler(Looper.getMainLooper())
    private var handle = 0L
    private var done = false
    @Volatile private var lastState: State? = null
    private var audioDevice: JavaAudioDeviceModule? = null
    private var focus: AudioFocusRequest? = null
    private val audio = context.getSystemService(AudioManager::class.java)

    var muted = false
        set(value) { field = value; if (handle != 0L) nativeSetMute(handle, value) }

    var speaker = false
        set(value) { field = value; @Suppress("DEPRECATION") audio.isSpeakerphoneOn = value }

    // False when the call couldn't be started (the reason is in the log)
    fun start(ready: TdApi.CallStateReady, outgoing: Boolean): Boolean {
        if (!available) return false
        val app = context.applicationContext
        ContextUtils.initialize(app)
        val device = JavaAudioDeviceModule.builder(app)
            .setAudioSource(MediaRecorder.AudioSource.VOICE_COMMUNICATION)
            .setUseHardwareAcousticEchoCanceler(true)
            .setUseHardwareNoiseSuppressor(true)
            .createAudioDeviceModule()
        audioDevice = device
        startAudio()
        val servers = ready.servers
        val log = File(app.filesDir, "calls").apply { mkdirs() }.resolve("last_call.log")
        handle = nativeStart(
            ready.protocol.libraryVersions.firstOrNull() ?: "", ready.encryptionKey, outgoing, ready.allowP2p,
            ready.protocol.maxLayer, ready.customParameters ?: "",
            LongArray(servers.size) { servers[it].id },
            Array(servers.size) { servers[it].ipAddress ?: "" },
            Array(servers.size) { servers[it].ipv6Address ?: "" },
            IntArray(servers.size) { servers[it].port },
            BooleanArray(servers.size) { servers[it].type is TdApi.CallServerTypeTelegramReflector },
            Array(servers.size) { (servers[it].type as? TdApi.CallServerTypeTelegramReflector)?.peerTag },
            BooleanArray(servers.size) { (servers[it].type as? TdApi.CallServerTypeTelegramReflector)?.isTcp == true },
            Array(servers.size) { (servers[it].type as? TdApi.CallServerTypeWebrtc)?.username ?: "" },
            Array(servers.size) { (servers[it].type as? TdApi.CallServerTypeWebrtc)?.password ?: "" },
            BooleanArray(servers.size) { (servers[it].type as? TdApi.CallServerTypeWebrtc)?.supportsTurn == true },
            BooleanArray(servers.size) { (servers[it].type as? TdApi.CallServerTypeWebrtc)?.supportsStun == true },
            device, log.path,
        )
        if (handle == 0L) {
            Log.i(TAG, "tgcalls refused version ${ready.protocol.libraryVersions.joinToString()}")
            release()
            return false
        }
        if (muted) nativeSetMute(handle, true)
        return true
    }

    fun receiveSignaling(data: ByteArray) {
        if (handle != 0L) nativeReceiveSignaling(handle, data)
    }

    // Ends the voice; onStopped follows
    fun stop() {
        if (handle != 0L) nativeStop(handle)
        // If the library doesn't report back, the microphone and the call mode are let go anyway
        main.postDelayed({ stopped() }, if (handle != 0L) 3000L else 0L)
    }

    // A voice call: the phone's call mode (earpiece, call volume), and the sound to ourselves
    private fun startAudio() {
        audio.mode = AudioManager.MODE_IN_COMMUNICATION
        @Suppress("DEPRECATION")
        audio.isSpeakerphoneOn = speaker
        if (Build.VERSION.SDK_INT >= 26) {
            val request = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
                .setAudioAttributes(AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
                .build()
            focus = request
            audio.requestAudioFocus(request)
        }
    }

    private fun release() {
        if (handle != 0L) nativeRelease(handle)
        handle = 0L
        audioDevice?.release()
        audioDevice = null
        focus?.let { if (Build.VERSION.SDK_INT >= 26) audio.abandonAudioFocusRequest(it) }
        focus = null
        @Suppress("DEPRECATION")
        audio.isSpeakerphoneOn = false
        audio.mode = AudioManager.MODE_NORMAL
    }

    // Called from the library (tgcalls' threads)
    @Suppress("unused")
    private fun onState(state: Int) {
        val s = State.entries.getOrNull(state) ?: return
        // tgcalls repeats FAILED every second until it's stopped: pass on changes only
        if (s == lastState) return
        lastState = s
        Log.i(TAG, "Voice: $s")
        main.post { listener.onState(s) }
    }

    @Suppress("unused")
    private fun onSignalBars(bars: Int) {}

    @Suppress("unused")
    // The library finds these by name and signature (void): keep them returning Unit, not main.post's Boolean
    private fun onSignaling(data: ByteArray) {
        main.post { listener.onSignaling(data) }
    }

    @Suppress("unused")
    private fun onStopped(debugLog: String) {
        main.post { stopped() }
    }

    // Once only: from the library, or from stop()'s safety timeout
    private fun stopped() {
        if (done) return
        done = true
        release()
        listener.onStopped()
    }

    private external fun nativeStart(
        version: String, key: ByteArray, outgoing: Boolean, allowP2p: Boolean, maxLayer: Int, customParameters: String,
        ids: LongArray, ipv4: Array<String>, ipv6: Array<String>, ports: IntArray, reflector: BooleanArray,
        tags: Array<ByteArray?>, tcp: BooleanArray, users: Array<String>, passwords: Array<String>,
        turn: BooleanArray, stun: BooleanArray, audioDevice: Any, logPath: String,
    ): Long
    private external fun nativeReceiveSignaling(handle: Long, data: ByteArray)
    private external fun nativeSetMute(handle: Long, mute: Boolean)
    private external fun nativeStop(handle: Long)
    private external fun nativeRelease(handle: Long)

    companion object {
        private const val TAG = "TGFlipCalls"

        // The library is in this build (dev builds after android/tgcalls/build.sh)
        val available: Boolean by lazy {
            runCatching { System.loadLibrary("tgflipcalls"); true }
                .onSuccess { Log.i(TAG, "Call library loaded: ${nativeVersions().joinToString()}, layer ${nativeMaxLayer()}") }
                .onFailure { Log.i(TAG, "No call library: ${it.message}") }
                .getOrDefault(false)
        }

        // What we offer Telegram: tgcalls' own versions and layer
        fun versions(): Array<String> = if (available) nativeVersions() else emptyArray()
        fun maxLayer(): Int = if (available) nativeMaxLayer() else 92

        @JvmStatic private external fun nativeVersions(): Array<String>
        @JvmStatic private external fun nativeMaxLayer(): Int
    }
}
