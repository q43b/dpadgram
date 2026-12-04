package com.q43b.tgflip

import org.json.JSONObject

// One row from GET /chats. Telegram ids can be larger than Int, so id is a Long.
// forum = a group split into topics; it opens a topic list instead of messages.
// last = the newest message, for the preview line (in a forum: of any topic).
// photo = id of the current profile photo (changes with the photo), null without one.
data class Chat(
    val id: Long,
    val name: String,
    val unread: Int,
    val forum: Boolean,
    val last: LastMessage? = null,
    val photo: String? = null,
    // Found by search (2.0): a public group or channel I haven't joined
    val public: Boolean = false,
    // Muted (2.0): shown with 🔇, its unread not counted in folder totals
    val muted: Boolean = false,
    // Saved Messages: Telegram doesn't let it be muted
    val self: Boolean = false,
    // What I left unsent there (2.0), shown in the list in place of the last message
    val draft: String? = null,
    // In Telegram's archive (2.0)
    val archived: Boolean = false,
) {
    // Same keys as the server sends, so saved chats read back with fromJson
    fun toJson(): JSONObject = JSONObject()
        .put("id", id).put("name", name).put("unread", unread).put("forum", forum)
        .put("last", last?.toJson() ?: JSONObject.NULL)
        .put("photo", photo ?: JSONObject.NULL)
        .put("muted", muted)
        .put("self", self)
        .put("draft", draft ?: JSONObject.NULL)
        .put("archived", archived)

    companion object {
        fun fromJson(json: JSONObject) = Chat(
            id = json.getLong("id"),
            name = if (json.isNull("name")) "" else json.getString("name"),
            unread = json.getInt("unread"),
            forum = json.optBoolean("forum"),
            last = json.optJSONObject("last")?.let(LastMessage::fromJson),
            photo = if (json.isNull("photo")) null else json.getString("photo"),
            public = json.optBoolean("public"),
            muted = json.optBoolean("muted"),
            self = json.optBoolean("self"),
            archived = json.optBoolean("archived"),
            draft = if (json.isNull("draft")) null else json.getString("draft").takeIf { it.isNotEmpty() },
        )
    }
}

// kind: "text", "media" (no text, e.g. a file), "photo" / "video" / "file" (text = the caption), "round", "sticker" (text = its emoji), "voice" (details in voice), "call" (details in call)
// or "event" (joined, pinned, ...). sender: who wrote it, only for other people's
// messages in groups.
data class LastMessage(
    val text: String,
    val out: Boolean,
    val date: String,
    val sender: String?,
    val kind: String,
    val call: CallInfo? = null,
    val voice: VoiceInfo? = null,
    val file: FileInfo? = null,
    val service: String? = null,
    val action: ServiceAction? = null,
) {
    fun toJson(): JSONObject = JSONObject()
        .put("text", text).put("out", out).put("date", date)
        .put("sender", sender ?: JSONObject.NULL).put("kind", kind)
        .put("call", call?.toJson() ?: JSONObject.NULL)
        .put("voice", voice?.toJson() ?: JSONObject.NULL)
        .put("file", file?.toJson() ?: JSONObject.NULL)
        .put("service", service ?: JSONObject.NULL)
        .put("action", action?.toJson() ?: JSONObject.NULL)

    companion object {
        fun fromJson(json: JSONObject) = LastMessage(
            text = json.optString("text"),
            out = json.optBoolean("out"),
            date = json.optString("date"),
            sender = if (json.isNull("sender")) null else json.getString("sender"),
            kind = json.optString("kind", "text"),
            call = json.optJSONObject("call")?.let(CallInfo::fromJson),
            voice = json.optJSONObject("voice")?.let(VoiceInfo::fromJson),
            file = json.optJSONObject("file")?.let(FileInfo::fromJson),
            service = if (json.isNull("service")) null else json.getString("service"),
            action = json.optJSONObject("action")?.let(ServiceAction::fromJson),
        )
    }
}

// An invite link (2.0): chat = I'm in it already (or may look in); else what it is, so I can ask to join
data class Invite(val chat: Chat?, val title: String, val members: Int, val channel: Boolean, val requestNeeded: Boolean) {
    companion object {
        fun fromJson(json: JSONObject) = Invite(
            chat = json.optJSONObject("chat")?.let(Chat::fromJson),
            title = json.optString("title"),
            members = json.optInt("members"),
            channel = json.optBoolean("channel"),
            requestNeeded = json.optBoolean("request_needed"),
        )
    }
}

// Who has a @username (server: /resolve): their chat (a person's id is their private chat's id) and
// whether it is a person (then the app opens their profile)
data class Resolved(val chat: Chat, val user: Boolean)

// A message found by search, with the chat it is in (server: /search_messages)
data class SearchHit(val chat: Chat, val message: Message) {
    companion object {
        fun fromJson(json: JSONObject) =
            SearchHit(Chat.fromJson(json.getJSONObject("chat")), Message.fromJson(json.getJSONObject("message")))
    }
}
