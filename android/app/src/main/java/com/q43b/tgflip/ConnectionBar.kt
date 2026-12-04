package com.q43b.tgflip

import android.app.Activity
import android.view.KeyEvent
import android.view.View
import android.widget.ListView
import android.widget.TextView

// Updates the bar from connection_bar.xml to match the live connection state,
// with the connection mode in use, e.g. "Connected · VPN". A Direct account adds what its connection
// is doing while not connected (ConnectionLog.phase): "Connecting… · Direct · reaching Telegram (a
// relay failed, trying another)".
fun TextView.showConnection(state: LiveConnection.Status) {
    setTag(R.id.connection, Runnable { showConnection(state) })  // drawn again on focus and phase changes
    val p = Themes.current(context).palette(context)
    val (text, color) = when (state) {
        LiveConnection.Status.CONNECTING -> R.string.conn_connecting to p.connecting
        LiveConnection.Status.CONNECTED -> R.string.conn_connected to p.connected
        LiveConnection.Status.OFFLINE -> R.string.conn_offline to p.offline
    }
    val detail = if (state != LiveConnection.Status.CONNECTED && Profiles.current(context).direct) ConnectionLog.phase else null
    show(text, color, detail)
}

// The active mode has no server address, so there is nothing to connect to
fun TextView.showNoServer() {
    setTag(R.id.connection, Runnable { showNoServer() })
    show(R.string.conn_no_server, Themes.current(context).palette(context).offline, null)
}

// color: from the theme's palette (connecting / connected / offline). Focused (opensLog), it says so
// with a marker in front and what OK does at the end: the theme's focus frame would hide its color.
private fun TextView.show(text: Int, color: Int, detail: String?) {
    // A Direct mode account reaches Telegram itself, so the server's connection mode says nothing there
    val mode = if (Profiles.current(context).direct) context.getString(R.string.conn_direct)
    else context.getString(ServerSettings(context).getMode().shortLabel)
    val line = StringBuilder()
    if (isFocused) line.append("▶ ")
    line.append(context.getString(text)).append(" · ").append(mode)
    if (detail != null) line.append(" · ").append(detail)
    if (isFocused) line.append(" · ").append(context.getString(R.string.conn_ok_log))
    setText(line)
    setBackgroundColor(color)
}

// The bar opens the connection log (the phone's for a Direct account, the server's Live logs for a
// Server one): a tap, or on the d-pad Up from the list's first row, then OK; Down goes back to the
// list. While shown it follows ConnectionLog's phase.
fun TextView.opensLog(activity: Activity, list: ListView) {
    isFocusable = true
    setOnClickListener { openConnectionLog(activity) }
    setOnKeyListener { _, keyCode, event ->
        when {
            (keyCode == KeyEvent.KEYCODE_DPAD_CENTER || keyCode == KeyEvent.KEYCODE_ENTER) -> {
                if (event.action == KeyEvent.ACTION_UP) openConnectionLog(activity)
                true
            }
            keyCode == KeyEvent.KEYCODE_DPAD_DOWN -> {
                if (event.action == KeyEvent.ACTION_DOWN) {
                    // The call bar first, when a call goes on (CallBar.kt)
                    val callBar = activity.findViewById<View?>(R.id.call_bar)
                    if (callBar?.visibility == View.VISIBLE) callBar.requestFocus()
                    else {
                        list.requestFocus()
                        list.setSelection(0)
                    }
                }
                true
            }
            else -> false
        }
    }
    setOnFocusChangeListener { _, _ -> redrawBar() }
    (list as? WrapListView)?.onUpFromTop = { requestFocus() }
    val onPhase: (Boolean) -> Unit = { phaseChanged -> if (phaseChanged) post { redrawBar() } }
    addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
        override fun onViewAttachedToWindow(v: View) = ConnectionLog.listen(onPhase)
        override fun onViewDetachedFromWindow(v: View) = ConnectionLog.unlisten(onPhase)
    })
    if (isAttachedToWindow) ConnectionLog.listen(onPhase)
}

private fun TextView.redrawBar() = (getTag(R.id.connection) as? Runnable)?.run()

fun openConnectionLog(activity: Activity) = LogActivity.start(activity, phone = Profiles.current(activity).direct)

// The chat screen's header (since 2.0): no bar, just "● Direct" on the right of the title, the dot in
// the state's color from the palette (connecting / connected / offline), the words saying it when not
// connected ("● Connecting · Direct")
fun TextView.showConnectionDot(state: LiveConnection.Status) {
    val p = Themes.current(context).palette(context)
    when (state) {
        LiveConnection.Status.CONNECTING -> dot(p.connecting, R.string.conn_connecting)
        LiveConnection.Status.CONNECTED -> dot(p.connected, null)
        LiveConnection.Status.OFFLINE -> dot(p.offline, R.string.conn_offline)
    }
}

fun TextView.showNoServerDot() = dot(Themes.current(context).palette(context).offline, R.string.conn_no_server)

private fun TextView.dot(color: Int, words: Int?) {
    val mode = if (Profiles.current(context).direct) context.getString(R.string.conn_direct)
    else context.getString(ServerSettings(context).getMode().shortLabel)
    val line = android.text.SpannableStringBuilder("● ")
    line.setSpan(android.text.style.ForegroundColorSpan(color), 0, 1, 0)
    if (words != null) line.append(context.getString(words)).append(" · ")
    line.append(mode)
    text = line
}
