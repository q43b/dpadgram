package com.q43b.tgflip

import android.content.Context
import androidx.annotation.StringRes

// Settings > Appearance > Chat style (since 2.0, docs/chat-screen-v2-plan.md): how a chat's messages are
// drawn. TIDY: one message per row, names once per run, mine indented. BUBBLES (the default since the 2.0 release, owner): a 2000s
// phone's conversation view, others' messages in boxes on the left, mine on the right. INBOX: a 2005 SMS
// app, one cut line per message, OK opens it to read whole; writing takes the screen. A chat reads it
// when it opens.
object ChatStyle {
    enum class Style(val key: String, @StringRes val label: Int) {
        TIDY("tidy", R.string.chat_style_tidy),
        BUBBLES("bubbles", R.string.chat_style_bubbles),
        INBOX("inbox", R.string.chat_style_inbox),
    }

    private const val KEY = "chat_style"

    fun load(context: Context): Style =
        Style.entries.firstOrNull { it.key == prefs(context).getString(KEY, null) } ?: Style.BUBBLES

    fun save(context: Context, style: Style) = prefs(context).edit().putString(KEY, style.key).apply()

    private fun prefs(context: Context) = context.getSharedPreferences("settings", Context.MODE_PRIVATE)
}
