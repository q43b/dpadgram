package com.q43b.tgflip

import android.widget.TextView

// Updates the bar from connection_bar.xml to match the live connection state,
// with the connection mode in use, e.g. "Connected · VPN".
fun TextView.showConnection(state: LiveConnection.Status) {
    val p = Themes.current(context).palette(context)
    val (text, color) = when (state) {
        LiveConnection.Status.CONNECTING -> R.string.conn_connecting to p.connecting
        LiveConnection.Status.CONNECTED -> R.string.conn_connected to p.connected
        LiveConnection.Status.OFFLINE -> R.string.conn_offline to p.offline
    }
    show(text, color)
}

// The active mode has no server address, so there is nothing to connect to
fun TextView.showNoServer() = show(R.string.conn_no_server, Themes.current(context).palette(context).offline)

// color: from the theme's palette (connecting / connected / offline)
private fun TextView.show(text: Int, color: Int) {
    // A Direct mode account reaches Telegram itself, so the server's connection mode says nothing there
    val mode = if (Profiles.current(context).direct) context.getString(R.string.conn_direct)
    else context.getString(ServerSettings(context).getMode().shortLabel)
    setText("${context.getString(text)} · $mode")
    setBackgroundColor(color)
}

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
