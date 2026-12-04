package com.q43b.tgflip

import android.app.Activity
import android.os.Handler
import android.os.Looper
import android.view.KeyEvent
import android.view.View
import android.widget.ListView
import android.widget.TextView

// The bar from call_bar.xml: while a call goes on (Direct accounts, Calling), "☎ In a call with Anna ·
// 0:12" under the connection bar of the chat list and topics, and under a chat's header. OK or a tap
// returns to the call screen. On the d-pad it sits between the list and the connection bar: Up from the
// list's first row comes here first, Up again goes on to the connection bar (where there is one), Down
// goes back to the list. Updated every second while shown, and when the call changes.
fun TextView.followsCall(activity: Activity, list: ListView) {
    val direct = DirectModes.available ?: return
    val main = Handler(Looper.getMainLooper())
    val connection = activity.findViewById<View?>(R.id.connection)?.takeIf { it.isFocusable }
    isFocusable = true
    fun redraw() {
        val line = direct.callLine(context)
        if (line == null) {
            if (hasFocus()) { list.requestFocus() }
            visibility = View.GONE
            return
        }
        visibility = View.VISIBLE
        text = if (isFocused) "▶ $line · ${context.getString(R.string.call_bar_ok)}" else line
        setBackgroundColor(Themes.current(context).palette(context).connected)
    }
    val tick = object : Runnable {
        override fun run() {
            redraw()
            main.removeCallbacks(this)
            if (visibility == View.VISIBLE) main.postDelayed(this, 1000)
        }
    }
    val onChange: () -> Unit = { main.post(tick) }
    setOnClickListener { direct.openCall(activity) }
    setOnKeyListener { _, keyCode, event ->
        when (keyCode) {
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER -> {
                if (event.action == KeyEvent.ACTION_UP) direct.openCall(activity)
                true
            }
            KeyEvent.KEYCODE_DPAD_DOWN -> {
                if (event.action == KeyEvent.ACTION_DOWN) {
                    list.requestFocus()  // back to the row it came from (the first one)
                    if (list.selectedItemPosition < 0) list.setSelection(0)
                }
                true
            }
            KeyEvent.KEYCODE_DPAD_UP -> {
                if (event.action == KeyEvent.ACTION_DOWN) connection?.requestFocus()
                true
            }
            else -> false
        }
    }
    setOnFocusChangeListener { _, _ -> redraw() }
    // Up from the list's first row: here while shown, else wherever it went before
    (list as? WrapListView)?.let { wrap ->
        val before = wrap.onUpFromTop
        wrap.onUpFromTop = {
            when {
                visibility == View.VISIBLE -> requestFocus()
                before != null -> before()
                else -> wrap.setSelection(wrap.count - 1)
            }
        }
    }
    addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
        override fun onViewAttachedToWindow(v: View) { direct.listenCalls(onChange); main.post(tick) }
        override fun onViewDetachedFromWindow(v: View) { direct.unlistenCalls(onChange); main.removeCallbacks(tick) }
    })
    if (isAttachedToWindow) { direct.listenCalls(onChange); main.post(tick) }
}
