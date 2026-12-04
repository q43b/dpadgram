package com.q43b.tgflip

import android.content.Context
import android.os.Handler
import android.os.Looper
import org.json.JSONObject

// Online status and typing (2.0): what the chat header, the chat list and profiles show about people.

// A person's online status: online, last seen at a time, or Telegram's rough word for it ("recently",
// "week", "month", "long") when their privacy settings hide the time
data class UserStatus(val online: Boolean, val lastSeen: String?, val seen: String?) {
    companion object {
        fun fromJson(json: JSONObject?): UserStatus? = json?.let {
            UserStatus(
                online = it.optBoolean("online"),
                lastSeen = if (it.isNull("last_seen")) null else it.optString("last_seen"),
                seen = if (it.isNull("seen")) null else it.optString("seen"),
            )
        }
    }
}

object Presence {
    // "online", "last seen 14:05" (another day: "last seen Mon 14:05"), "last seen recently"…; null = nothing to say
    fun statusText(context: Context, status: UserStatus?): String? = when {
        status == null -> null
        status.online -> context.getString(R.string.status_online)
        status.lastSeen != null -> context.getString(R.string.status_last_seen, MessageFormat.time(status.lastSeen))
        status.seen == "recently" -> context.getString(R.string.status_recently)
        status.seen == "week" -> context.getString(R.string.status_week)
        status.seen == "month" -> context.getString(R.string.status_month)
        status.seen == "long" -> context.getString(R.string.status_long)
        else -> null
    }

    // What one person is doing: "typing…" (private chats), "Anna is typing…" (groups)
    private fun actionText(context: Context, action: String, name: String?): String {
        val words = when (action) {
            "voice" -> R.string.typing_voice
            "round" -> R.string.typing_round
            "video" -> R.string.typing_video
            "photo" -> R.string.typing_photo
            "file" -> R.string.typing_file
            "sticker" -> R.string.typing_sticker
            else -> R.string.typing_typing
        }
        val doing = context.getString(words)
        return if (name.isNullOrEmpty()) doing else context.getString(R.string.typing_someone, name, doing)
    }

    // Several people: "Anna and Mia are typing…", "3 people are typing…"
    fun typingText(context: Context, typers: List<Typer>, group: Boolean): String? = when {
        typers.isEmpty() -> null
        typers.size == 1 -> actionText(context, typers[0].action, if (group) typers[0].name else null)
        typers.size == 2 && typers.all { it.name != null } ->
            context.getString(R.string.typing_two, typers[0].name, typers[1].name)
        else -> context.getString(R.string.typing_many, typers.size)
    }
}

data class Typer(val userId: Long, val name: String?, val action: String, val until: Long)

// Who is typing where, from the live "typing" events. Telegram repeats an action every few seconds while it
// lasts, so each one is forgotten TYPING_MS after it last came (or at once on "cancel", or when that person's
// message arrives). onChange runs (on the main thread) whenever that changes.
class TypingTracker(private val onChange: () -> Unit) {
    private val main = Handler(Looper.getMainLooper())
    // (chat, topic) -> person -> what they're doing
    private val typing = mutableMapOf<Pair<Long, Long?>, MutableMap<Long, Typer>>()

    // A live event; true if it was a typing event
    fun onEvent(event: JSONObject): Boolean {
        if (event.optString("type") != "typing") return false
        val chatId = event.optLong("chat_id")
        val topicId = if (event.isNull("topic_id")) null else event.optLong("topic_id")
        val userId = event.optLong("user_id")
        val action = event.optString("action")
        val here = typing.getOrPut(chatId to topicId) { mutableMapOf() }
        if (action == "cancel") {
            here.remove(userId)
        } else {
            val until = System.currentTimeMillis() + TYPING_MS
            here[userId] = Typer(userId, if (event.isNull("name")) null else event.optString("name"), action, until)
            main.postDelayed(::expire, TYPING_MS + 100)
        }
        onChange()
        return true
    }

    // Their message came: they've stopped
    fun stopped(chatId: Long, userId: Long) {
        var changed = false
        typing.filterKeys { it.first == chatId }.values.forEach { if (it.remove(userId) != null) changed = true }
        if (changed) onChange()
    }

    // In one chat; topic: only that topic's (null = the whole chat, all topics together)
    fun typers(chatId: Long, topicId: Long? = null, wholeChat: Boolean = false): List<Typer> {
        val now = System.currentTimeMillis()
        return typing.filterKeys { it.first == chatId && (wholeChat || it.second == topicId) }
            .values.flatMap { it.values }.filter { it.until > now }.distinctBy { it.userId }
    }

    private fun expire() {
        val now = System.currentTimeMillis()
        var changed = false
        typing.values.forEach { people -> if (people.values.removeAll { it.until <= now }) changed = true }
        if (changed) onChange()
    }

    fun clear() {
        main.removeCallbacksAndMessages(null)
        typing.clear()
    }

    companion object {
        const val TYPING_MS = 6000L
    }
}
