package com.q43b.tgflip

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.KeyEvent
import android.view.View
import android.view.WindowManager
import android.widget.ImageView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.activity.OnBackPressedCallback
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.drinkless.tdlib.TdApi

// The call screen of a Direct account (docs/calls-plan.md): the person, the call's state ("Calling…",
// "Ringing…", "0:12", "Call declined") and, once connected, the four key emoji. Shows whatever call Calls
// keeps. Keys: ringing for me: OK or CALL answers (from step 3, when there's a voice), F1 or Back
// declines; during a call: F1 hangs up, Back asks "End the call" / "Back to the app" (the call goes on,
// a notification brings this screen back). Closes by itself a moment after the call ended.
class CallActivity : AppCompatActivity() {
    private lateinit var photos: PhotoLoader
    private lateinit var photoView: ImageView
    private lateinit var nameView: TextView
    private lateinit var stateView: TextView
    private lateinit var emojiView: TextView
    private lateinit var hintView: TextView
    private lateinit var softKeys: SoftKeyBar
    private val main = Handler(Looper.getMainLooper())
    private var photoId: String? = null
    private var photoFor = 0L  // whose profile photo was asked for
    private var closing = false

    private val onChange: () -> Unit = { show() }
    private val tick = object : Runnable {
        override fun run() {
            show()
            main.postDelayed(this, 1000)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // A ringing call shows over the lock screen and wakes the screen
        if (Build.VERSION.SDK_INT >= 27) {
            setShowWhenLocked(true)
            setTurnScreenOn(true)
        } else {
            @Suppress("DEPRECATION")
            window.addFlags(WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON)
        }
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        enableEdgeToEdge()
        setContentView(R.layout.activity_call)
        ViewCompat.setOnApplyWindowInsetsListener(findViewById(R.id.main)) { v, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            v.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            insets
        }
        photoView = findViewById(R.id.call_photo)
        nameView = findViewById(R.id.call_name)
        stateView = findViewById(R.id.call_state)
        emojiView = findViewById(R.id.call_emojis)
        hintView = findViewById(R.id.call_hint)
        softKeys = SoftKeyBar(this)
        softKeys.onLeftTap { Calls.hangUp() }
        softKeys.onRightTap { showMenu() }
        photos = PhotoLoader(this, lifecycleScope, PhotoLoader.PROFILE_SIZE_DP) { showPhoto() }
        photos.api = runCatching { Backends.create(this) }.getOrNull()
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() = onBack()
        })
        show()
    }

    override fun onStart() {
        super.onStart()
        Calls.listen(onChange)
        Calls.screenOpen = true
        main.post(tick)
        show()
    }

    override fun onStop() {
        super.onStop()
        Calls.unlisten(onChange)
        Calls.screenOpen = false
        main.removeCallbacks(tick)
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        val call = Calls.call
        when {
            event.isLeftSoftKey() -> {
                if (event.repeatCount == 0) Calls.hangUp()
                return true
            }
            event.isOkKey() || keyCode == KeyEvent.KEYCODE_CALL -> {
                if (event.repeatCount == 0 && Calls.ringingIn(call)) answer()
                return true
            }
            event.isRightSoftKey() -> {
                if (event.repeatCount == 0 && !Calls.ended(call) && !Calls.ringingIn(call)) showMenu()
                return true
            }
        }
        return super.onKeyDown(keyCode, event)
    }

    // Answering needs the microphone: asked the first time (a refusal declines the call)
    private val askMicrophone = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        when {
            !granted -> {
                Toast.makeText(this, R.string.call_needs_microphone, Toast.LENGTH_LONG).show()
                Calls.hangUp()
            }
            Calls.ringingIn() -> Calls.accept()
        }
    }

    private fun hasMicrophone() =
        ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    private fun answer() {
        if (!Calls.canTalk) return
        if (hasMicrophone()) Calls.accept() else askMicrophone.launch(Manifest.permission.RECORD_AUDIO)
    }

    // F2 during a call: mute the microphone, the loudspeaker
    private fun showMenu() {
        if (!Calls.canTalk) return
        val items = listOf(
            getString(if (Calls.muted) R.string.call_unmute else R.string.call_mute),
            getString(if (Calls.speaker) R.string.call_earpiece else R.string.call_speaker),
        )
        MessageMenu.choose(this, getString(R.string.call_menu_title), items) { which ->
            when (which) {
                0 -> Calls.muted = !Calls.muted
                1 -> Calls.speaker = !Calls.speaker
            }
        }
    }

    // Ringing: Back declines. During a call: ask. After it: just close.
    private fun onBack() {
        val call = Calls.call
        when {
            Calls.ended(call) -> finish()
            Calls.ringingIn(call) -> Calls.hangUp()
            else -> MessageMenu.choose(this, getString(R.string.call_back_title),
                listOf(getString(R.string.call_back_end), getString(R.string.call_back_app))) { which ->
                if (which == 0) Calls.hangUp() else finish()
            }
        }
    }

    private fun show() {
        val call = Calls.call
        if (call == null) {
            finish()
            return
        }
        nameView.text = Calls.name.ifEmpty { getString(R.string.someone) }
        if (photoFor != call.userId) loadPhoto(call.userId)
        showPhoto()
        stateView.text = stateText(call)
        val emojis = Calls.emojis()
        emojiView.text = emojis.joinToString("  ")
        emojiView.visibility = if (emojis.isEmpty()) View.GONE else View.VISIBLE
        val hint = when {
            Calls.ringingIn(call) && !Calls.canTalk -> getString(R.string.call_no_answer_yet)
            Calls.ringingIn(call) -> getString(R.string.call_ok_answers)
            call.state is TdApi.CallStateReady && !Calls.canTalk -> getString(R.string.call_no_sound_yet)
            else -> null
        }
        hintView.text = hint
        hintView.visibility = if (hint == null) View.GONE else View.VISIBLE
        softKeys.setLeft(when {
            Calls.ended(call) -> null
            Calls.ringingIn(call) -> getString(R.string.call_decline)
            else -> getString(R.string.call_hang_up)
        })
        softKeys.setRight(if (Calls.canTalk && !Calls.ended(call) && !Calls.ringingIn(call)) getString(R.string.soft_key_menu) else null)
        if (Calls.ended(call) && !closing) {
            closing = true
            main.postDelayed({ if (!isFinishing) finish() }, CLOSE_AFTER_MS)
        }
    }

    private fun stateText(call: TdApi.Call): String = when (val state = call.state) {
        is TdApi.CallStatePending -> getString(when {
            !call.isOutgoing -> R.string.call_screen_incoming
            state.isReceived -> R.string.call_ringing
            else -> R.string.call_calling
        })
        is TdApi.CallStateExchangingKeys -> getString(R.string.call_exchanging_keys)
        is TdApi.CallStateReady -> when (Calls.voice) {
            CallEngine.State.RECONNECTING -> getString(R.string.call_reconnecting)
            CallEngine.State.FAILED -> getString(R.string.call_disconnected)
            else -> Calls.talkingSeconds()?.let { t ->
                MessageFormat.duration(t) + (if (Calls.muted) " · " + getString(R.string.call_muted) else "") +
                    (if (Calls.speaker) " · " + getString(R.string.call_on_speaker) else "")
            } ?: getString(R.string.call_connecting)
        }
        is TdApi.CallStateHangingUp -> getString(R.string.call_ending)
        is TdApi.CallStateDiscarded -> getString(when (state.reason) {
            is TdApi.CallDiscardReasonDeclined -> if (call.isOutgoing) R.string.call_screen_declined else R.string.call_you_declined
            is TdApi.CallDiscardReasonMissed -> if (call.isOutgoing) R.string.call_no_answer else R.string.call_screen_missed
            is TdApi.CallDiscardReasonDisconnected -> R.string.call_disconnected
            else -> R.string.call_ended
        })
        is TdApi.CallStateError -> getString(R.string.call_failed, state.error.message)
        else -> ""
    }

    // The profile photo id comes with the profile (the call only has the user id)
    private fun loadPhoto(userId: Long) {
        photoFor = userId
        photoId = null
        val api = photos.api ?: return
        lifecycleScope.launch {
            photoId = runCatching { withContext(Dispatchers.IO) { api.getProfile(userId) }.photo }.getOrNull()
            showPhoto()
        }
    }

    private fun showPhoto() {
        val call = Calls.call ?: return
        photoView.setImageDrawable(photos.drawable(call.userId, Calls.name, photoId))
    }

    companion object {
        private const val CLOSE_AFTER_MS = 2500L

        fun intent(context: Context) = Intent(context, CallActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP)

        // Calls this person; the screen opens when TDLib reports the new call (Calls). A refusal
        // (privacy, a bot, already in a call) is shown as a short note instead.
        fun call(context: Context, userId: Long, onError: (String) -> Unit) =
            Calls.start(userId) { reason -> onError(errorText(context, reason)) }

        private fun errorText(context: Context, reason: String) = when {
            reason == "busy" -> context.getString(R.string.call_already)
            reason.contains("PRIVACY", ignoreCase = true) -> context.getString(R.string.call_privacy)
            else -> context.getString(R.string.call_cant, reason)
        }
    }
}
