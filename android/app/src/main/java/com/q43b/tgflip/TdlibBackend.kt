package com.q43b.tgflip

import android.os.Handler
import android.os.Looper
import org.drinkless.tdlib.TdApi
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

// Direct mode's Backend (2.0 step 4): the same questions the screens ask our server, answered by TDLib
// on the phone, in the same models (built from the same JSON by TdlibJson). Like ApiClient, every call
// blocks until it has an answer, so screens call it from background threads; failures are IOExceptions.
// Animated stickers are made on the phone (StickerAnimator).
class TdlibBackend : Backend {
    override val hasServer get() = true

    private fun call(function: TdApi.Function<*>) = Tdlib.callBlocking(function)

    private fun notYet(what: String): Nothing = throw IOException("Direct mode can't $what yet")

    // A person I never wrote to has no chat in TDLib yet (opened from contacts, a profile or a mention):
    // their private chat is made then, as Telegram's apps do (a person's chat id is their user id)
    private fun chat(chatId: Long): TdApi.Chat =
        TdlibJson.chats[chatId] ?: try {
            call(TdApi.GetChat(chatId)) as TdApi.Chat
        } catch (e: TdlibException) {
            if (chatId <= 0) throw e
            call(TdApi.CreatePrivateChat(chatId, false)) as TdApi.Chat
        }.also { TdlibJson.chats[chatId] = it }

    private fun user(userId: Long): TdApi.User? =
        TdlibJson.users[userId] ?: runCatching { call(TdApi.GetUser(userId)) as TdApi.User }.getOrNull()

    private fun message(chatId: Long, messageId: Long) =
        call(TdApi.GetMessage(chatId, TdlibJson.tdId(messageId))) as TdApi.Message

    // General (and no topic) means no topic mark, as with the server's reply_target
    private fun topicOf(topicId: Long?): TdApi.MessageTopic? =
        topicId?.takeIf { it != Topic.GENERAL_ID }?.let { TdApi.MessageTopicForum(it.toInt()) }

    // ---- live events: our server's /ws, here TDLib's updates (TdlibLive) ----

    // Open = TDLib is connected to Telegram; when that connection drops, onDropped, and the caller opens
    // again (LiveConnection's reconnect), which waits until TDLib is connected again. So screens refetch
    // after every reconnect, as with the server.
    override fun openEvents(listener: LiveListener): LiveStream {
        val main = Handler(Looper.getMainLooper())
        val forward: (JSONObject) -> Unit = { listener.onEvent(it) }
        var open = false
        var closed = false
        lateinit var watch: () -> Unit
        fun close() {
            closed = true
            TdlibLive.listeners.remove(forward)
            Tdlib.unlisten(watch)
        }
        watch = {
            val ready = Tdlib.connection is TdApi.ConnectionStateReady
            if (!closed && ready && !open) {
                open = true
                TdlibLive.listeners.add(forward)
                listener.onOpen()
            } else if (!closed && open && !ready) {
                close()
                listener.onDropped()
            }
        }
        main.post {
            Tdlib.listen(watch)
            watch()
        }
        return object : LiveStream {
            override fun close() {
                main.post { close() }
            }
        }
    }

    // ---- chats and topics (routes/chats.py) ----

    // TDLib keeps the chat list in order itself; it loads more from Telegram when asked to
    override fun getChats(limit: Int, archived: Boolean): List<Chat> {
        val list: TdApi.ChatList = if (archived) TdApi.ChatListArchive() else TdApi.ChatListMain()
        var ids = (call(TdApi.GetChats(list, limit)) as TdApi.Chats).chatIds
        var tries = 0
        while (ids.size < limit && tries++ < 5) {
            try {
                call(TdApi.LoadChats(list, limit))
            } catch (e: TdlibException) {
                if (e.code == 404) break  // all chats are loaded
                throw e
            }
            ids = (call(TdApi.GetChats(list, limit)) as TdApi.Chats).chatIds
        }
        return ids.map { Chat.fromJson(chatJson(chat(it))) }
    }

    // A forum's own unread count is stale in Telegram (it doesn't go down as topics are read one by
    // one), so, as the server does, a forum's unread is the sum of its topics', remembered for 60 s or
    // until something happens there (TdlibLive forgets it)
    private fun chatJson(c: TdApi.Chat): JSONObject {
        val json = TdlibJson.chatJson(c)
        if (TdlibJson.isForum(c)) forumUnread(c.id)?.let { json.put("unread", it) }
        return json
    }

    private fun forumUnread(chatId: Long): Int? {
        TdlibLive.forumUnread[chatId]?.let { (at, count) -> if (System.currentTimeMillis() - at < FORUM_UNREAD_MS) return count }
        val count = runCatching {
            (call(TdApi.GetForumTopics(chatId, "", 0, 0, 0, 100)) as TdApi.ForumTopics).topics.sumOf { it.unreadCount }
        }.getOrNull() ?: return null
        TdlibLive.forumUnread[chatId] = System.currentTimeMillis() to count
        return count
    }

    // An app folder's chats, newest activity first; unknown ones are left out, like the server's
    override fun getChatsByIds(ids: Collection<Long>): List<Chat> =
        ids.mapNotNull { id -> runCatching { chat(id) }.getOrNull() }
            .sortedByDescending { it.lastMessage?.date ?: 0 }
            .map { Chat.fromJson(chatJson(it)) }

    // A forum's topics in Telegram's order (pinned first, then by activity); General keeps id 1
    override fun getTopics(chatId: Long, limit: Int): List<Topic> {
        chat(chatId)
        val found = call(TdApi.GetForumTopics(chatId, "", 0, 0, 0, limit)) as TdApi.ForumTopics
        return found.topics.map { Topic.fromJson(TdlibJson.topicJson(it)) }
    }

    // The newest messages of a chat or a topic, oldest first. TDLib may answer a page in pieces.
    override fun getMessages(chatId: Long, topicId: Long?, limit: Int): List<Message> {
        chat(chatId)
        val found = mutableListOf<TdApi.Message>()
        var from = 0L
        var tries = 0
        while (found.size < limit && tries++ < 10) {
            val page = if (topicId == null) TdApi.GetChatHistory(chatId, from, 0, limit - found.size, false)
            else TdApi.GetForumTopicHistory(chatId, topicId.toInt(), from, 0, limit - found.size)
            val batch = (call(page) as TdApi.Messages).messages
            if (batch.isEmpty()) break
            found += batch
            from = batch.last().id
        }
        return found.take(limit).reversed().map { Message.fromJson(TdlibJson.messageJson(it)) }
    }

    // The pinned messages, newest first (routes/chats.py /pinned)
    override fun getPinned(chatId: Long, topicId: Long?): List<Message> {
        chat(chatId)
        val found = call(TdApi.SearchChatMessages(chatId, topicOf(topicId), "", null, 0, 0, 50,
            TdApi.SearchMessagesFilterPinned())) as TdApi.FoundChatMessages
        return found.messages.map { Message.fromJson(TdlibJson.messageJson(it)) }
    }

    // ---- writing ----

    // Sent once Telegram has it: TDLib answers with a temporary message first, then says which real
    // message it became (TdlibLive); the real id is what the app gets, as from the server
    override fun sendMessage(chatId: Long, topicId: Long?, text: String, replyToId: Long?): Long {
        chat(chatId)
        val reply = replyToId?.let { TdApi.InputMessageReplyToMessage(TdlibJson.tdId(it), null, 0, "") }
        return sendAndWait(TdApi.SendMessage(chatId, topicOf(topicId), reply, null, null, plainText(text)))
    }

    private fun plainText(text: String) = TdApi.InputMessageText(TdApi.FormattedText(text, emptyArray()), null, false)

    // Into a forum it lands in General, as from the server
    override fun forwardMessage(fromChatId: Long, messageId: Long, toChatId: Long): Long {
        chat(toChatId)
        return sendAndWait(TdApi.ForwardMessages(toChatId, null, fromChatId, longArrayOf(TdlibJson.tdId(messageId)), null, false, false))
    }

    // onUploading: with the temporary message, on TDLib's thread (where a file's progress watch is set up
    // before TDLib can report any)
    private fun sendAndWait(function: TdApi.Function<*>, onUploading: ((TdApi.Message) -> Unit)? = null): Long {
        val started = CountDownLatch(1)
        var sent: TdlibLive.Sent? = null
        var refused: String? = null
        // The waiting slot is made on TDLib's thread, before it can report the real message
        Tdlib.sendRaw(function) { r ->
            when (r) {
                is TdApi.Message -> {
                    sent = TdlibLive.Sent().also { TdlibLive.sending[r.id] = it }
                    onUploading?.invoke(r)
                }
                // Forwarding answers with a list (of one, here)
                is TdApi.Messages -> r.messages.firstOrNull()?.let { m -> sent = TdlibLive.Sent().also { TdlibLive.sending[m.id] = it } }
                is TdApi.Error -> refused = r.message
            }
            started.countDown()
        }
        if (!started.await(30, TimeUnit.SECONDS)) throw IOException("Telegram didn't answer in time")
        refused?.let { throw IOException(it) }
        val waiting = sent ?: throw IOException("Not sent")
        if (!waiting.done.await(120, TimeUnit.SECONDS)) throw IOException("Telegram didn't confirm the message in time")
        waiting.error?.let { throw IOException(it) }
        return TdlibJson.appId(waiting.message!!.id)
    }

    override fun editMessage(chatId: Long, messageId: Long, text: String) {
        call(TdApi.EditMessageText(chatId, TdlibJson.tdId(messageId), null, plainText(text)))
    }

    // TDLib knows what Telegram allows for this message (the server works it out from the rules)
    override fun getDeleteOptions(chatId: Long, messageId: Long): DeleteOptions {
        val p = call(TdApi.GetMessageProperties(chatId, TdlibJson.tdId(messageId))) as TdApi.MessageProperties
        return DeleteOptions(p.canBeDeletedOnlyForSelf, p.canBeDeletedForAllUsers)
    }

    override fun deleteMessage(chatId: Long, messageId: Long, forEveryone: Boolean) {
        call(TdApi.DeleteMessages(chatId, longArrayOf(TdlibJson.tdId(messageId)), forEveryone))
    }

    // Everything up to the newest message read (a read receipt, so only when the user asks)
    override fun markRead(chatId: Long, topicId: Long?) {
        if (topicId == null) {
            val last = chat(chatId).lastMessage?.id ?: return
            call(TdApi.ViewMessages(chatId, longArrayOf(last), TdApi.MessageSourceChatHistory(), true))
            return
        }
        val topic = call(TdApi.GetForumTopic(chatId, topicId.toInt())) as TdApi.ForumTopic
        val last = topic.lastMessage?.id ?: return
        call(TdApi.ViewMessages(chatId, longArrayOf(last), TdApi.MessageSourceForumTopicHistory(), true))
    }

    // Quietly, like the server; in a private chat for both of us unless asked otherwise
    override fun pin(chatId: Long, messageId: Long, unpin: Boolean, both: Boolean) {
        if (unpin) call(TdApi.UnpinChatMessage(chatId, TdlibJson.tdId(messageId)))
        else call(TdApi.PinChatMessage(chatId, TdlibJson.tdId(messageId), true, !both))
    }

    override fun chatShown(chatId: Long, shown: Boolean) {
        Tdlib.send(if (shown) TdApi.OpenChat(chatId) else TdApi.CloseChat(chatId))
    }

    // I'm typing or recording a voice message, or stopped (routes/chats.py /typing)
    override fun setArchived(chatId: Long, archived: Boolean) {
        chat(chatId)
        call(TdApi.AddChatToList(chatId, if (archived) TdApi.ChatListArchive() else TdApi.ChatListMain()))
    }

    override fun getDraft(chatId: Long, topicId: Long?): String? {
        val topic = topicOf(topicId) as? TdApi.MessageTopicForum
            ?: return TdlibJson.draftText((call(TdApi.GetChat(chatId)) as TdApi.Chat).draftMessage)
        val found = call(TdApi.GetForumTopic(chatId, topic.forumTopicId)) as TdApi.ForumTopic
        return TdlibJson.draftText(found.draftMessage)
    }

    override fun saveDraft(chatId: Long, topicId: Long?, text: String) {
        val draft = if (text.isEmpty()) null else TdApi.DraftMessage(null, 0,
            TdApi.DraftMessageContentText(TdApi.FormattedText(text, emptyArray()), null), 0, null)
        call(TdApi.SetChatDraftMessage(chatId, topicOf(topicId), draft))
    }

    override fun muteChat(chatId: Long, seconds: Int) {
        val settings = chat(chatId).notificationSettings
        settings.useDefaultMuteFor = false
        settings.muteFor = if (seconds < 0) Int.MAX_VALUE else seconds
        call(TdApi.SetChatNotificationSettings(chatId, settings))
    }

    override fun sendTyping(chatId: Long, topicId: Long?, action: String) {
        val chatAction = when (action) {
            "voice" -> TdApi.ChatActionRecordingVoiceNote()
            "cancel" -> TdApi.ChatActionCancel()
            else -> TdApi.ChatActionTyping()
        }
        call(TdApi.SendChatAction(chatId, topicOf(topicId), "", chatAction))
    }

        // ---- search (routes/search.py) ----

    // My chats first (those TDLib already knows, then Telegram's own search of them), then public groups,
    // channels and people; public = a group or channel I'm not in (not in any of my chat lists)
    override fun searchChats(query: String, limit: Int): List<Chat> {
        val q = query.trim()
        if (q.isEmpty()) return emptyList()
        val ids = LinkedHashSet<Long>()
        ids += (call(TdApi.SearchChats(q, null, limit)) as TdApi.Chats).chatIds.toList()
        runCatching { ids += (call(TdApi.SearchChatsOnServer(q, null, limit)) as TdApi.Chats).chatIds.toList() }
        // Telegram refuses very short public searches: then only my own chats
        runCatching { ids += (call(TdApi.SearchPublicChats(q, null)) as TdApi.Chats).chatIds.toList() }
        return ids.take(limit).mapNotNull { id ->
            val c = runCatching { chat(id) }.getOrNull() ?: return@mapNotNull null
            val json = chatJson(c)
            if (c.positions.isEmpty() && !TdlibJson.isPrivate(c)) json.put("public", true)
            Chat.fromJson(json)
        }
    }

    override fun joinChat(chatId: Long) {
        chat(chatId)
        if (call(TdApi.JoinChat(chatId)) is TdApi.ChatJoinResultDeclined) throw IOException("Declined")
    }

    private fun inviteLink(hash: String) = "https://t.me/+$hash"

    override fun checkInvite(hash: String): Invite? {
        val info = try {
            call(TdApi.CheckChatInviteLink(inviteLink(hash))) as TdApi.ChatInviteLinkInfo
        } catch (e: TdlibException) {
            return null  // INVITE_HASH_EXPIRED, INVITE_HASH_INVALID
        }
        val chat = info.chatId.takeIf { it != 0L }?.let { id ->
            val c = chat(id)
            val json = chatJson(c)
            if (c.positions.isEmpty()) json.put("public", true)
            Chat.fromJson(json)
        }
        return Invite(chat, info.title, info.memberCount, info.type is TdApi.InviteLinkChatTypeChannel, info.createsJoinRequest)
    }

    override fun joinInvite(hash: String): Chat? {
        // TDLib answers with how it went: joined (the chat's id), or asked (an admin or the group's bot decides)
        val result = try {
            call(TdApi.JoinChatByInviteLink(inviteLink(hash)))
        } catch (e: TdlibException) {
            if (e.message?.contains("INVITE_REQUEST_SENT") == true) return null
            throw e
        }
        return when (result) {
            is TdApi.ChatJoinResultSuccess -> {
                TdlibJson.chats.remove(result.chatId)  // its positions changed: read it fresh
                Chat.fromJson(chatJson(chat(result.chatId)))
            }
            is TdApi.ChatJoinResultDeclined -> throw IOException("Declined")
            else -> null  // request sent, or the group's bot will decide
        }
    }

    override fun leaveChat(chatId: Long) {
        chat(chatId)
        call(TdApi.LeaveChat(chatId))
        runCatching { call(TdApi.DeleteChatHistory(chatId, true, false)) }  // off the chat list, as Telegram's apps do
    }

    override fun setBlocked(userId: Long, blocked: Boolean) {
        call(TdApi.SetMessageSenderBlockList(TdApi.MessageSenderUser(userId), if (blocked) TdApi.BlockListMain() else null))
    }

    override fun getContacts(): List<Chat> {
        val ids = (call(TdApi.GetContacts()) as TdApi.Users).userIds
        return ids.toList().mapNotNull { id ->
            val c = runCatching { call(TdApi.CreatePrivateChat(id, true)) as TdApi.Chat }.getOrNull() ?: return@mapNotNull null
            TdlibJson.chats.putIfAbsent(c.id, c)
            Chat.fromJson(TdlibJson.chatJson(c))
        }.sortedBy { it.name.lowercase() }
    }

    override fun resolveUsername(username: String): Resolved? {
        val c = try {
            call(TdApi.SearchPublicChat(username.removePrefix("@"))) as TdApi.Chat
        } catch (e: TdlibException) {
            return null  // USERNAME_NOT_OCCUPIED, USERNAME_INVALID
        }
        val json = chatJson(c)
        if (c.positions.isEmpty() && !TdlibJson.isPrivate(c)) json.put("public", true)
        return Resolved(Chat.fromJson(json), TdlibJson.isPrivate(c))
    }

    // Newest first; in one chat or topic (General: the messages of no other topic), else in all chats
    override fun searchMessages(query: String, chatId: Long?, topicId: Long?, limit: Int): List<SearchHit> {
        val q = query.trim()
        if (q.isEmpty()) return emptyList()
        val found = if (chatId != null) {
            chat(chatId)
            val messages = (call(TdApi.SearchChatMessages(chatId, topicOf(topicId), q, null, 0, 0, limit, null))
                as TdApi.FoundChatMessages).messages
            if (topicId == Topic.GENERAL_ID) messages.filter { TdlibJson.topicOf(it) == null } else messages.toList()
        } else {
            (call(TdApi.SearchMessages(TdApi.ChatListMain(), q, "", limit, null, null, 0, 0)) as TdApi.FoundMessages)
                .messages.toList()
        }
        return found.mapNotNull { m ->
            val c = runCatching { chat(m.chatId) }.getOrNull() ?: return@mapNotNull null
            SearchHit(Chat.fromJson(TdlibJson.chatJson(c)), Message.fromJson(TdlibJson.messageJson(m)))
        }
    }

    // The answers' positions; empty takes my vote back. The poll as it is now.
    override fun vote(chatId: Long, messageId: Long, options: List<Int>): PollInfo {
        call(TdApi.SetPollAnswer(chatId, TdlibJson.tdId(messageId), options.toIntArray()))
        val poll = TdlibJson.pollOf(message(chatId, messageId)) ?: throw IOException("Not a poll")
        return PollInfo.fromJson(poll)
    }

    // ---- reactions (routes/reactions.py) ----

    // The plain emoji reactions I may use in this chat, my most used first: TDLib's list for the chat's
    // newest message (top, recent, then popular), Premium-only ones left out
    override fun getReactions(chatId: Long): List<String> {
        val last = chat(chatId).lastMessage?.id ?: return emptyList()
        val r = call(TdApi.GetMessageAvailableReactions(chatId, last, 8)) as TdApi.AvailableReactions
        if (r.areTags) return emptyList()  // Saved Messages: tags, a Premium thing (the server says the same)
        return (r.topReactions + r.recentReactions + r.popularReactions)
            .filter { !it.needsPremium }
            .mapNotNull { (it.type as? TdApi.ReactionTypeEmoji)?.emoji }
            .distinct()
    }

    // One reaction of mine at a time, replacing any I had; null takes mine back. The reactions as they are now.
    override fun react(chatId: Long, messageId: Long, emoji: String?): List<Reaction>? {
        val types: Array<TdApi.ReactionType> = if (emoji.isNullOrEmpty()) emptyArray() else arrayOf(TdApi.ReactionTypeEmoji(emoji))
        call(TdApi.SetMessageReactions(chatId, TdlibJson.tdId(messageId), types, false))
        return Reaction.listFromJson(TdlibJson.reactionsOf(message(chatId, messageId)))
    }

    // Who read my message in a small group: (name, ISO date) each; Telegram's refusal as an IOException
    override fun getReadBy(chatId: Long, messageId: Long): List<Pair<String, String?>> {
        val v = call(TdApi.GetMessageViewers(chatId, TdlibJson.tdId(messageId))) as TdApi.MessageViewers
        return v.viewers.map { viewer ->
            TdlibJson.userName(user(viewer.userId)).ifEmpty { viewer.userId.toString() } to
                viewer.viewDate.takeIf { it > 0 }?.let(TdlibJson::date)
        }
    }

    // ---- people and groups ----

    override fun getProfile(userId: Long): Profile {
        val u = user(userId) ?: throw IOException("Not found")
        val json = TdlibJson.profileJson(u)
        runCatching { call(TdApi.GetUserFullInfo(userId)) as TdApi.UserFullInfo }.getOrNull()?.let { full ->
            json.put("blocked", full.blockList != null)
            full.bio?.text?.takeIf { it.isNotEmpty() }?.let { json.put("bio", it) }
        }
        return Profile.fromJson(json)
    }

    // A group's or channel's info and members (routes/chats.py /group); channels hide their members
    override fun getGroup(chatId: Long, members: Int): Group {
        val c = chat(chatId)
        val json = JSONObject().put("id", chatId).put("name", c.title).put("photo", TdlibJson.photoIdOf(c) ?: JSONObject.NULL)
        when (val type = c.type) {
            is TdApi.ChatTypeSupergroup -> {
                val info = call(TdApi.GetSupergroupFullInfo(type.supergroupId)) as TdApi.SupergroupFullInfo
                json.put("channel", type.isChannel).put("total", info.memberCount)
                    .put("description", info.description.takeIf { it.isNotEmpty() } ?: JSONObject.NULL)
                    .put("username", TdlibJson.supergroups[type.supergroupId]?.usernames?.activeUsernames?.firstOrNull() ?: JSONObject.NULL)
                if (type.isChannel || !info.canGetMembers) {
                    json.put("members", JSONObject.NULL).put("partial", false)
                } else {
                    val found = call(TdApi.GetSupergroupMembers(type.supergroupId, TdApi.SupergroupMembersFilterRecent(), 0,
                        members.coerceIn(1, 200))) as TdApi.ChatMembers
                    val list = found.members.mapNotNull(TdlibJson::memberJson)
                    json.put("members", JSONArray(list))
                        .put("partial", list.size < members && list.size < info.memberCount)
                }
            }
            is TdApi.ChatTypeBasicGroup -> {
                val info = call(TdApi.GetBasicGroupFullInfo(type.basicGroupId)) as TdApi.BasicGroupFullInfo
                val list = info.members.mapNotNull(TdlibJson::memberJson)
                json.put("channel", false).put("total", list.size)
                    .put("description", info.description.takeIf { it.isNotEmpty() } ?: JSONObject.NULL)
                    .put("members", JSONArray(list.take(members))).put("partial", false)
            }
            else -> throw IOException("Not a group")
        }
        return Group.fromJson(json)
    }

    // A chat's (or person's) small profile photo, 160 px as Telegram keeps it; the loader scales it.
    // A person may have no chat with me yet (a group member): then their own profile photo.
    override fun getPhoto(chatId: Long, photoId: String, size: Int): ByteArray? {
        val file = runCatching { chat(chatId).photo?.small }.getOrNull()
            ?: user(chatId)?.profilePhoto?.small ?: return null
        val done = call(TdApi.DownloadFile(file.id, 1, 0, 0, true)) as TdApi.File
        return done.local?.path?.takeIf { done.local.isDownloadingCompleted }?.let { File(it).readBytes() }
    }

    // ---- media (routes/media.py; TdlibMedia) ----

    // A photo fitted to the phone's screen, from the smallest of Telegram's sizes that still fills it
    override fun getImage(chatId: Long, messageId: Long): ByteArray {
        val size = TdlibMedia.screenSize(TdlibMedia.photoOf(message(chatId, messageId)))
        return TdlibMedia.fitJpeg(TdlibMedia.bytes(size.photo), 480, 854)
    }

    // The biggest size Telegram keeps, unchanged, for saving on the phone
    override fun getFullImage(chatId: Long, messageId: Long): ByteArray {
        val photo = TdlibMedia.photoOf(message(chatId, messageId))
        return TdlibMedia.bytes(photo.sizes.maxBy { it.width.toLong() * it.height }.photo)
    }

    // The OGG/Opus file as Telegram keeps it
    override fun getVoice(chatId: Long, messageId: Long): ByteArray =
        TdlibMedia.bytes(TdlibMedia.voiceOf(message(chatId, messageId)))

    // A video, round video or GIF (VIDEO), or a file sent as a document (FILE), whole
    override fun download(kind: Download.Kind, chatId: Long, messageId: Long): Download {
        val m = message(chatId, messageId)
        return TdlibDownload(if (kind == Download.Kind.VIDEO) TdlibMedia.videoOf(m) else TdlibMedia.documentOf(m))
    }

    // A GIF's or video's still picture: Telegram's own preview when it is a picture. Some GIFs only have
    // a short video as their preview: then its first frame, or (no preview at all) the GIF's own.
    override fun getThumb(chatId: Long, messageId: Long, size: Int): ByteArray? {
        val m = message(chatId, messageId)
        val thumb = TdlibMedia.thumbnailOf(m)
        val format = thumb?.format
        if (format is TdApi.ThumbnailFormatJpeg || format is TdApi.ThumbnailFormatPng || format is TdApi.ThumbnailFormatWebp) {
            return TdlibMedia.fitJpeg(TdlibMedia.bytes(thumb.file), size, size)
        }
        val video = when {
            format is TdApi.ThumbnailFormatMpeg4 -> thumb.file
            m.content is TdApi.MessageAnimation -> (m.content as TdApi.MessageAnimation).animation.animation
                .takeIf { TdlibMedia.size(it) in 1..MAX_GIF_FOR_PICTURE }
            else -> null
        } ?: return null
        return TdlibMedia.firstFrame(video)?.let { TdlibMedia.fitJpeg(it, size, size) }
    }

    private fun caption(text: String) = TdApi.FormattedText(text, emptyArray())

    private fun replyTo(replyToId: Long?) = replyToId?.let { TdApi.InputMessageReplyToMessage(TdlibJson.tdId(it), null, 0, "") }

    // Progress of the file inside the message being sent; onSent once it is all with Telegram
    private fun watchUpload(onProgress: (Long, Long) -> Unit, onSent: () -> Unit): (TdApi.Message) -> Unit = { temp ->
        TdlibMedia.uploadOf(temp.content)?.let { file ->
            var told = false
            TdlibMedia.watchers[file.id] = { f ->
                onProgress(f.remote.uploadedSize, TdlibMedia.size(f))
                if (f.remote.isUploadingCompleted && !told) {
                    told = true
                    TdlibMedia.watchers.remove(f.id)
                    onSent()
                }
            }
        }
    }

    private companion object {
        const val FORUM_UNREAD_MS = 60_000L
        const val MAX_GIF_FOR_PICTURE = 10L * 1024 * 1024  // a GIF downloaded only for its first frame
    }

    override fun sendPhoto(chatId: Long, topicId: Long?, photo: ByteArray, mimeType: String, caption: String, replyToId: Long?): Long {
        chat(chatId)
        val ext = when (mimeType) { "image/png" -> "png"; "image/webp" -> "webp"; else -> "jpg" }
        val temp = TdlibMedia.tempFile("photo.$ext").apply { writeBytes(photo) }
        try {
            val (w, h) = TdlibMedia.pictureSize(temp)
            val input = TdApi.InputPhoto(TdApi.InputFileLocal(temp.path), null, null, IntArray(0), w, h)
            return sendAndWait(TdApi.SendMessage(chatId, topicOf(topicId), replyTo(replyToId), null, null,
                TdApi.InputMessagePhoto(input, caption(caption), false, null, false)))
        } finally {
            TdlibMedia.drop(temp)
        }
    }

    override fun sendVoice(chatId: Long, topicId: Long?, audio: ByteArray, seconds: Int, replyToId: Long?): Long {
        chat(chatId)
        val temp = TdlibMedia.tempFile("voice.ogg").apply { writeBytes(audio) }
        try {
            val input = TdApi.InputVoiceNote(TdApi.InputFileLocal(temp.path), seconds, ByteArray(0))
            return sendAndWait(TdApi.SendMessage(chatId, topicOf(topicId), replyTo(replyToId), null, null,
                TdApi.InputMessageVoiceNote(input, caption(""), null)))
        } finally {
            TdlibMedia.drop(temp)
        }
    }

    // Stays a document whatever its type, as with the server's force_document
    override fun sendFile(chatId: Long, topicId: Long?, file: FileSender.Prepared, openFile: () -> InputStream, caption: String, replyToId: Long?, onProgress: (Long, Long) -> Unit, onSent: () -> Unit): Long {
        chat(chatId)
        val temp = TdlibMedia.copyTo(openFile(), TdlibMedia.tempFile(file.name))
        try {
            val input = TdApi.InputDocument(TdApi.InputFileLocal(temp.path), null, true)
            return sendAndWait(TdApi.SendMessage(chatId, topicOf(topicId), replyTo(replyToId), null, null,
                TdApi.InputMessageDocument(input, caption(caption))), watchUpload(onProgress, onSent))
        } finally {
            TdlibMedia.drop(temp)
        }
    }

    // With what the phone read from it (length, size, the first frame as preview), as for the server
    override fun sendVideo(chatId: Long, topicId: Long?, video: VideoSender.Prepared, openVideo: () -> InputStream, caption: String, replyToId: Long?, onProgress: (Long, Long) -> Unit, onSent: () -> Unit): Long {
        chat(chatId)
        val temp = TdlibMedia.copyTo(openVideo(), TdlibMedia.tempFile("video.mp4"))
        val thumbFile = if (video.thumb.isEmpty()) null else File(temp.parentFile, "preview.jpg").apply { writeBytes(video.thumb) }
        try {
            val thumb = thumbFile?.let {
                val (w, h) = TdlibMedia.pictureSize(it)
                TdApi.InputThumbnail(TdApi.InputFileLocal(it.path), w, h)
            }
            val input = TdApi.InputVideo(TdApi.InputFileLocal(temp.path), thumb, null, 0, IntArray(0),
                video.seconds, video.width, video.height, true)
            return sendAndWait(TdApi.SendMessage(chatId, topicOf(topicId), replyTo(replyToId), null, null,
                TdApi.InputMessageVideo(input, caption(caption), false, null, false)), watchUpload(onProgress, onSent))
        } finally {
            thumbFile?.delete()
            TdlibMedia.drop(temp)
        }
    }

    // ---- stickers (routes/stickers.py; TdlibStickers) ----

    // A sticker seen before, else from its message, else (no message) a custom emoji by its id
    private fun sticker(id: Long, chatId: Long?, messageId: Long?): TdApi.Sticker? {
        TdlibStickers.known[id]?.let { return it }
        if (chatId != null && messageId != null) {
            (runCatching { message(chatId, messageId) }.getOrNull()?.content as? TdApi.MessageSticker)
                ?.let { return TdlibStickers.remember(it.sticker) }
        }
        val emoji = runCatching { call(TdApi.GetCustomEmojiStickers(longArrayOf(id))) as TdApi.Stickers }.getOrNull()
        return emoji?.stickers?.firstOrNull()?.let(TdlibStickers::remember)
    }

    private fun stickerList(stickers: Array<TdApi.Sticker>): List<StickerInfo> =
        stickers.map { StickerInfo.fromJson(TdlibStickers.json(it)) }

    // A still picture, or with animated = true an animated WebP made on the phone (StickerAnimator) for
    // animated and video stickers; the still when that can't be made, as from the server
    override fun getSticker(id: Long, size: Int, chatId: Long?, messageId: Long?, animated: Boolean): ByteArray? {
        val s = sticker(id, chatId, messageId) ?: return null
        val px = size.coerceIn(32, 512)
        if (animated) StickerAnimator.animated(s, px)?.let { return it }
        return TdlibStickers.still(s, px)
    }

    override fun getStickerPacks(): List<StickerPack> {
        val sets = call(TdApi.GetInstalledStickerSets(TdApi.StickerTypeRegular())) as TdApi.StickerSets
        return sets.sets.map { StickerPack(it.id.toString(), it.title, it.size) }
    }

    // "recent", "faved", "local" (local favourites) or a pack's id
    override fun getStickerPack(pack: String): List<StickerInfo> = when (pack) {
        "recent" -> stickerList((call(TdApi.GetRecentStickers(false)) as TdApi.Stickers).stickers)
        "faved" -> stickerList((call(TdApi.GetFavoriteStickers()) as TdApi.Stickers).stickers)
        "local" -> localFavorites()
        else -> stickerList((call(TdApi.GetStickerSet(pack.toLongOrNull() ?: throw IOException("No such pack"))) as TdApi.StickerSet).stickers)
    }

    // Each pack asked once; stickers whose pack is gone drop out
    private fun localFavorites(): List<StickerInfo> {
        val settings = Tdlib.currentSettings ?: return emptyList()
        val list = TdlibStickers.localList(settings)
        val packs = list.map { it.second }.distinct().associateWith { setId ->
            runCatching { (call(TdApi.GetStickerSet(setId)) as TdApi.StickerSet).stickers }.getOrNull()
        }
        return list.mapNotNull { (id, setId) -> packs[setId]?.firstOrNull { it.id == id } }
            .map { StickerInfo.fromJson(TdlibStickers.json(it)) }
    }

    override fun getStickerPackOf(stickerId: Long, chatId: Long, messageId: Long): Pair<PackInfo, List<StickerInfo>> {
        val s = sticker(stickerId, chatId, messageId) ?: throw IOException("Unknown sticker")
        if (s.setId == 0L) throw IOException("This sticker isn't in a pack")
        val set = call(TdApi.GetStickerSet(s.setId)) as TdApi.StickerSet
        return PackInfo(set.id.toString(), set.title, set.isInstalled && !set.isArchived) to stickerList(set.stickers)
    }

    // Telegram's Favorites (5 without Premium; Telegram decides)
    override fun faveSticker(stickerId: Long, unfave: Boolean) {
        val s = sticker(stickerId, null, null) ?: throw IOException("Unknown sticker")
        val file = TdApi.InputFileId(s.sticker.id)
        call(if (unfave) TdApi.RemoveFavoriteSticker(file) else TdApi.AddFavoriteSticker(file))
    }

    override fun localFavorite(stickerId: Long, remove: Boolean) {
        val settings = Tdlib.currentSettings ?: throw IOException("Direct mode isn't connected")
        val list = TdlibStickers.localList(settings).filter { it.first != stickerId }
        if (remove) {
            TdlibStickers.saveLocal(settings, list)
            return
        }
        val s = sticker(stickerId, null, null) ?: throw IOException("Unknown sticker")
        if (s.setId == 0L) TdlibStickers.noPack()
        TdlibStickers.saveLocal(settings, listOf(s.id to s.setId) + list)
    }

    override fun installStickerPack(packId: String) {
        call(TdApi.ChangeStickerSet(packId.toLongOrNull() ?: throw IOException("No such pack"), true, false))
    }

    // Stickers the app has seen (in a chat or a pack), as with the server
    override fun sendSticker(chatId: Long, topicId: Long?, stickerId: Long, replyToId: Long?): Long {
        chat(chatId)
        val s = sticker(stickerId, null, null) ?: throw IOException("Unknown sticker: open its pack again")
        val input = TdApi.InputSticker(TdApi.InputFileId(s.sticker.id), null, s.width, s.height)
        return sendAndWait(TdApi.SendMessage(chatId, topicOf(topicId), replyTo(replyToId), null, null,
            TdApi.InputMessageSticker(input, s.emoji)))
    }
}
