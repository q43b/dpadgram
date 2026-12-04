"""Turning Telegram's messages into what the apps get as JSON: replies, topics, calls, voice,
photos, videos, stickers, reactions, custom emoji, senders and previews.
"""
import os
import time
from telethon import errors, functions, types, utils

from tgflip.account import account, client
from tgflip.telegram import is_cluster_error


# Forum groups ("topics"): the General topic always has id 1, and its messages
# carry no topic mark at all, unlike messages in every other topic.
GENERAL_TOPIC = 1


# How far back to look when collecting General's messages: at least GENERAL_SCAN, and
# GENERAL_SCAN_PER_MESSAGE per requested message, so "load older messages" can go deeper
GENERAL_SCAN = 200


GENERAL_SCAN_PER_MESSAGE = 10


def topic_of(message):
    """Topic id of a message in a forum group, or None for General and ordinary chats."""
    r = message.reply_to
    if r is not None and getattr(r, "forum_topic", False):
        # A reply inside a topic points at the topic with reply_to_top_id
        return r.reply_to_top_id or r.reply_to_msg_id
    return None


def reply_of(message):
    """Id of the message this one replies to, or None.
    In a topic every message points at the topic; that alone is not a reply."""
    r = message.reply_to
    if not isinstance(r, types.MessageReplyHeader):
        return None
    if getattr(r, "forum_topic", False) and r.reply_to_top_id is None:
        return None
    return r.reply_to_msg_id


def is_edited(message):
    """Whether to show "(edited)". edit_hide marks edits Telegram says not to show."""
    return message.edit_date is not None and not message.edit_hide


# Why a call ended; Telegram stores calls as service messages with a MessageActionPhoneCall
CALL_REASONS = {
    types.PhoneCallDiscardReasonMissed: "missed",
    types.PhoneCallDiscardReasonBusy: "busy",
    types.PhoneCallDiscardReasonHangup: "hangup",
    types.PhoneCallDiscardReasonDisconnect: "disconnect",
}


def call_of(message):
    """For a call record: {video, reason, duration}; for anything else None.
    reason: missed / busy / hangup / disconnect, or None if unknown.
    duration: seconds talked, or None if the call was never answered."""
    action = getattr(message, "action", None)
    if not isinstance(action, types.MessageActionPhoneCall):
        return None
    return {
        "video": bool(action.video),
        "reason": CALL_REASONS.get(type(action.reason)),
        "duration": action.duration,
    }


def voice_of(message):
    """For a voice message: {duration} in seconds; for anything else None. The file itself
    comes from GET /voice (Telegram keeps voice messages as OGG/Opus)."""
    if getattr(message, "voice", None) is None:
        return None
    return {"duration": int(message.file.duration or 0)}


# Telegram's sizes of a photo that can be downloaded (not the tiny inline previews)
DOWNLOADABLE_SIZES = (types.PhotoSize, types.PhotoSizeProgressive, types.PhotoCachedSize)


def photo_sizes(message):
    """A photo message's downloadable sizes, smallest first; [] for anything else."""
    if not isinstance(message.media, types.MessageMediaPhoto) or not isinstance(message.photo, types.Photo):
        return []
    sizes = [s for s in message.photo.sizes if isinstance(s, DOWNLOADABLE_SIZES)]
    return sorted(sizes, key=lambda s: s.w * s.h)


def image_of(message):
    """For a photo: {w, h}, its full size in pixels; for anything else None. The picture
    itself comes from GET /image, shrunk to fit the phone's screen."""
    sizes = photo_sizes(message)
    if not sizes:
        return None
    return {"w": sizes[-1].w, "h": sizes[-1].h}


def video_of(message):
    """For a plain video: {duration, w, h, size} (seconds, pixels, bytes); None for anything
    else, round videos, GIFs and video stickers included (Telegram keeps GIFs as silent videos
    and video stickers as WebM videos). The file itself comes from GET /video."""
    document = getattr(message, "video", None)
    if document is None or getattr(message, "gif", None) is not None or getattr(message, "sticker", None) is not None:
        return None
    attr = next((a for a in document.attributes if isinstance(a, types.DocumentAttributeVideo)), None)
    if attr is None or attr.round_message:
        return None
    return {"duration": int(attr.duration or 0), "w": attr.w, "h": attr.h, "size": document.size}


def round_of(message):
    """For a round video ("video message"): {duration, size} (seconds, bytes); None for
    anything else. Square videos with a round flag; the file comes from GET /video too."""
    document = getattr(message, "video_note", None)
    if document is None:
        return None
    attr = next((a for a in document.attributes if isinstance(a, types.DocumentAttributeVideo)), None)
    return {"duration": int(attr.duration or 0) if attr else 0, "size": document.size}


def file_of(message):
    """For a file sent as a document (anything that isn't a voice message, video, round video,
    GIF or sticker): {name, ext, size, mime}; None for anything else. name is the file name
    the sender gave (may be empty), ext its extension with the dot (".docx", may be empty).
    The file itself comes from GET /file."""
    document = getattr(message, "document", None)
    if document is None or not isinstance(message.media, types.MessageMediaDocument):
        return None
    if (voice_of(message) is not None or video_of(message) is not None or round_of(message) is not None
            or getattr(message, "gif", None) is not None or getattr(message, "sticker", None) is not None):
        return None
    attr = next((a for a in document.attributes if isinstance(a, types.DocumentAttributeFilename)), None)
    name = attr.file_name if attr else ""
    return {"name": name, "ext": os.path.splitext(name)[1].lower(), "size": document.size, "mime": document.mime_type or ""}


async def read_outbox_max_id(chat_id):
    """In a private chat: the id up to which the other person has read my messages (my messages
    with a smaller or equal id are read). None where Telegram says nothing: groups and channels
    (the read state of a group needs GET /read_by, one message at a time), Saved Messages, and
    when the question fails (the marks are a nicety, they must never break the messages)."""
    try:
        peer = await client.get_input_entity(chat_id)
        if not isinstance(peer, types.InputPeerUser):
            return None
        result = await client(functions.messages.GetPeerDialogsRequest([types.InputDialogPeer(peer)]))
    except (ValueError, errors.RPCError) as e:
        if is_cluster_error(e):
            raise
        return None
    return result.dialogs[0].read_outbox_max_id if result.dialogs else None


def read_mark(message, outbox_max_id):
    """True / False: my message has / hasn't been read by the other person; None = unknown (not
    my message, or no read information for this chat)."""
    if not message.out or outbox_max_id is None:
        return None
    return message.id <= outbox_max_id


def gif_of(message):
    """For a GIF: {w, h, duration, size}; None for anything else. Telegram keeps GIFs as small
    silent MP4 videos; the file comes from GET /video, a still picture of it from GET /thumb."""
    document = getattr(message, "gif", None)
    if document is None or getattr(message, "sticker", None) is not None:
        return None
    attr = next((a for a in document.attributes if isinstance(a, types.DocumentAttributeVideo)), None)
    return {"w": attr.w if attr else 0, "h": attr.h if attr else 0,
            "duration": int(attr.duration or 0) if attr else 0, "size": document.size}


def contact_of(message):
    """A shared contact: {name, phone, user_id}; user_id is set when the person is on Telegram
    (the app opens their profile), phone may be empty. None for anything else."""
    media = getattr(message, "media", None)
    if not isinstance(media, types.MessageMediaContact):
        return None
    name = " ".join(x for x in (media.first_name, media.last_name) if x).strip()
    phone = media.phone_number or ""
    if phone and not phone.startswith("+"):
        phone = "+" + phone
    return {"name": name, "phone": phone, "user_id": media.user_id or None}


def location_of(message):
    """A shared place: {lat, lon, title, address, live}; title and address for a venue (else ""),
    live for a live location. None for anything else, or when the point is missing."""
    media = getattr(message, "media", None)
    title = address = ""
    live = False
    if isinstance(media, types.MessageMediaVenue):
        title, address = media.title or "", media.address or ""
    elif isinstance(media, types.MessageMediaGeoLive):
        live = True
    elif not isinstance(media, types.MessageMediaGeo):
        return None
    geo = media.geo
    if not isinstance(geo, types.GeoPoint):
        return None
    return {"lat": geo.lat, "lon": geo.long, "title": title, "address": address, "live": live}


def _plain(text):
    """Poll texts are TextWithEntities in newer layers, plain strings in older ones."""
    return getattr(text, "text", text) or ""


def poll_of(message):
    """For a poll: {question, answers: [{text, votes, chosen, correct}], total, closed, public,
    multiple, quiz, revoting, solution}; None for anything else. votes and total are None while
    Telegram doesn't show the results (usually until I vote, or until the poll closes). public:
    the voters are shown (not an anonymous poll); quiz: one answer is correct (shown once known);
    revoting: a vote can be taken back."""
    media = getattr(message, "media", None)
    if not isinstance(media, types.MessageMediaPoll):
        return None
    poll, results = media.poll, media.results
    counts = {r.option: r for r in ((results.results if results else None) or [])}
    answers = []
    for a in poll.answers:
        r = counts.get(a.option)
        answers.append({"text": _plain(a.text), "votes": r.voters if r is not None else None,
                        "chosen": bool(r is not None and r.chosen), "correct": bool(r is not None and r.correct)})
    return {"question": _plain(poll.question), "answers": answers,
            "total": results.total_voters if results is not None else None,
            "closed": bool(poll.closed), "public": bool(poll.public_voters), "multiple": bool(poll.multiple_choice),
            "quiz": bool(poll.quiz), "revoting": not getattr(poll, "revoting_disabled", False),
            "solution": (results.solution if results is not None else None) or None}


def service_of(message):
    """The kind of a service line ("X joined the group"...), None for anything someone wrote (call
    records have their own call_of). "pin" (since 1.9.0; its reply_to_id is the pinned message), and
    since 2.0: joined, added, left, removed, created, channel_created, title, photo, photo_removed,
    migrated, topic_created, topic_edited, screenshot, signed_up, video_chat, history_cleared,
    auto_delete, custom, other. The details are in action_of."""
    action = getattr(message, "action", None)
    if action is None or isinstance(action, types.MessageActionPhoneCall):
        return None
    if isinstance(action, types.MessageActionPinMessage):
        return "pin"
    if isinstance(action, types.MessageActionChatAddUser):
        return "joined" if list(action.users) == [message.sender_id] else "added"
    if isinstance(action, types.MessageActionChatDeleteUser):
        return "left" if action.user_id == message.sender_id else "removed"
    kinds = {
        types.MessageActionChatJoinedByLink: "joined", types.MessageActionChatJoinedByRequest: "joined",
        types.MessageActionChatCreate: "created", types.MessageActionChannelCreate: "channel_created",
        types.MessageActionChatEditTitle: "title", types.MessageActionChatEditPhoto: "photo",
        types.MessageActionChatDeletePhoto: "photo_removed", types.MessageActionChatMigrateTo: "migrated",
        types.MessageActionChannelMigrateFrom: "migrated", types.MessageActionTopicCreate: "topic_created",
        types.MessageActionTopicEdit: "topic_edited", types.MessageActionScreenshotTaken: "screenshot",
        types.MessageActionContactSignUp: "signed_up", types.MessageActionGroupCall: "video_chat",
        types.MessageActionHistoryClear: "history_cleared", types.MessageActionSetMessagesTTL: "auto_delete",
        types.MessageActionCustomAction: "custom",
    }
    return kinds.get(type(action), "other")


def _person_name(entity):
    return getattr(entity, "first_name", None) or getattr(entity, "title", None) or utils.get_display_name(entity) or None


def action_of(message):
    """A service line's details (since 2.0), None for other messages: {by, users, title, duration, text}.
    by = who did it (a channel's title for a channel; the app says "You" for mine); users = the people
    added or removed; title = a new group, channel or topic name; duration = seconds of an ended video
    chat (None while it runs); text = a bot's own words (custom). Telegram sends the people along."""
    kind = service_of(message)
    if kind is None:
        return None
    action = message.action
    sender = message.sender
    if sender is None and isinstance(message.peer_id, types.PeerChannel) and getattr(message, "post", False):
        sender = message.chat
    users = []
    if kind in ("added", "removed"):
        users = [_person_name(e) for e in (message.action_entities or []) if e is not None]
    return {"by": _person_name(sender) if sender is not None else None, "users": [u for u in users if u],
            "title": getattr(action, "title", None) or None,
            "duration": getattr(action, "duration", None) if kind == "video_chat" else None,
            "text": getattr(action, "message", None) if kind == "custom" else None}


def message_json(m, sender=None, outbox=None):
    """A message as the apps get it from /messages, /pinned and (with type, chat_id, topic_id added)
    the live events. sender: the writer when fetched separately (live events); outbox: the chat's
    read_outbox_max_id (see read_mark)."""
    return {"id": m.id, "text": m.raw_text or "", "out": m.out, "date": m.date.isoformat(),
            "reply_to_id": reply_of(m), "edited": is_edited(m), "call": call_of(m),
            "voice": voice_of(m), "image": image_of(m), "video": video_of(m),
            "round": round_of(m), "file": file_of(m), "gif": gif_of(m), "poll": poll_of(m),
            "contact": contact_of(m), "location": location_of(m),
            "pinned": bool(getattr(m, "pinned", False)), "service": service_of(m), "action": action_of(m),
            "read": read_mark(m, outbox), "reactions": reactions_of(m),
            "sticker": sticker_of(m), "custom_emoji": custom_emoji_of(m),
            "links": links_of(m), "sender": sender_name(m, sender), "sender_id": sender_id_of(m, sender)}


CUSTOM_EMOJI = "✦"  # for a custom emoji whose plain emoji isn't known (yet)


PAID_REACTION = "⭐"


# Every custom emoji (a small sticker) names the plain emoji it stands for, its "alt"; reactions
# only give the custom emoji's id. Learned from Telegram once per id and kept: they never change.
custom_emoji_alts = {}  # document id -> plain emoji


def custom_emoji_ids(reactions):
    if reactions is None:
        return []
    return [r.reaction.document_id for r in reactions.results if isinstance(r.reaction, types.ReactionCustomEmoji)]


async def learn_custom_emoji(ids):
    """Asks Telegram for the plain emoji of custom emoji not seen before (200 at a time, its
    limit). On failure they stay "✦"; only a broken connection is passed on (@recovering)."""
    missing = list({i for i in ids if i not in custom_emoji_alts})
    for start in range(0, len(missing), 200):
        try:
            documents = await client(functions.messages.GetCustomEmojiDocumentsRequest(
                document_id=missing[start:start + 200]))
        except errors.RPCError as e:
            if is_cluster_error(e):
                raise
            return
        for document in documents:
            if not isinstance(document, types.Document):
                continue  # DocumentEmpty: an id Telegram doesn't know
            account().sticker_documents[document.id] = document  # /sticker can draw it now
            alt = next((a.alt for a in document.attributes
                        if isinstance(a, types.DocumentAttributeCustomEmoji)), None)
            if alt:
                custom_emoji_alts[document.id] = alt


def reactions_list(reactions):
    """[{emoji, count, mine}] from Telegram's MessageReactions (or None), in Telegram's order.
    mine = I chose this reaction. custom_id = the custom emoji's id (its picture comes from
    /sticker), else None. Custom emoji show as their plain emoji when known (call
    learn_custom_emoji first), else "✦"; paid stars as "⭐". Each custom emoji keeps its own
    entry; the app adds up equal characters when it shows no pictures."""
    if reactions is None or not reactions.results:
        return []
    result = []
    for count in reactions.results:
        reaction = count.reaction
        custom_id = None
        if isinstance(reaction, types.ReactionEmoji):
            emoji = reaction.emoticon
        elif isinstance(reaction, types.ReactionCustomEmoji):
            emoji = custom_emoji_alts.get(reaction.document_id, CUSTOM_EMOJI)
            custom_id = reaction.document_id
        elif type(reaction).__name__ == "ReactionPaid":
            emoji = PAID_REACTION
        else:
            continue
        result.append({"emoji": emoji, "count": count.count, "mine": count.chosen_order is not None,
                       "custom_id": custom_id})
    return result


def reactions_of(message):
    return reactions_list(getattr(message, "reactions", None))


STICKER_KINDS = {"image/webp": "static", "application/x-tgsticker": "animated", "video/webm": "video"}


def sticker_json(document):
    """{id, emoji, kind} (kind static / animated / video) for a sticker document, which is
    remembered for GET /sticker (the picture) and POST /send_sticker."""
    account().sticker_documents[document.id] = document
    attr = next((a for a in document.attributes if isinstance(a, types.DocumentAttributeSticker)), None)
    return {
        "id": document.id,
        "emoji": (attr.alt if attr else "") or "",
        "kind": STICKER_KINDS.get(document.mime_type, "static"),
    }


def sticker_of(message):
    """For a sticker message: sticker_json; None otherwise."""
    document = getattr(message, "sticker", None)
    return None if document is None else sticker_json(document)


def custom_emoji_of(message):
    """[{offset, length, id}]: the custom emoji in the message's text (offset and length in
    UTF-16 units, as Telegram counts and as Kotlin strings index; the text holds each one's
    plain emoji there). Their pictures come from /sticker."""
    return [{"offset": e.offset, "length": e.length, "id": e.document_id}
            for e in (getattr(message, "entities", None) or [])
            if isinstance(e, types.MessageEntityCustomEmoji)]


def _utf16_slice(text, offset, length):
    data = text.encode("utf-16-le")
    return data[offset * 2:(offset + length) * 2].decode("utf-16-le", errors="replace")


def links_of(message):
    """[{offset, length, kind, value}] (2.0): what can be opened in the message's text, offsets in UTF-16
    units like custom_emoji. kind: "url" (value: the address; a hidden link's own address), "mention"
    (value: the username without @), "user" (value: the user's id, a mention of someone without a
    username), "email"."""
    text = message.raw_text or ""
    links = []
    for e in getattr(message, "entities", None) or []:
        shown = _utf16_slice(text, e.offset, e.length)
        if isinstance(e, types.MessageEntityUrl):
            kind, value = "url", shown
        elif isinstance(e, types.MessageEntityTextUrl):
            kind, value = "url", e.url
        elif isinstance(e, types.MessageEntityMention):
            kind, value = "mention", shown.lstrip("@")
        elif isinstance(e, types.MessageEntityMentionName):
            kind, value = "user", str(e.user_id)
        elif isinstance(e, types.MessageEntityEmail):
            kind, value = "email", shown
        else:
            continue
        links.append({"offset": e.offset, "length": e.length, "kind": kind, "value": value})
    return links


def sender_name(message, sender=None):
    """Who wrote a message, shown in groups: their first name (or a channel's title when a
    channel posts into a group). None for my own messages, private chats and channel posts,
    where it's clear anyway. Telegram sends the senders along with the messages, so this
    needs no extra requests; pass sender when it was fetched separately (live events)."""
    if message.out or message.is_private or getattr(message, "post", False):
        return None
    s = sender if sender is not None else message.sender
    return getattr(s, "first_name", None) or getattr(s, "title", None)


def sender_id_of(message, sender=None):
    """User id of who wrote a message, for opening their profile or a private chat with them
    from a group. Set exactly where sender_name is, and only for people (not channels)."""
    if sender_name(message, sender) is None:
        return None
    s = sender if sender is not None else message.sender
    return s.id if isinstance(s, types.User) else None


PREVIEW_LENGTH = 100  # the phone shows far less; no need to send whole messages


def last_message_preview(message):
    """The chat list's preview line: {text, out, date, sender, kind, call}, or None.

    It comes with the chat list itself (each dialog's last message, in a forum group the
    newest of any topic), so it costs no extra requests. kind: "text", "media" (no text,
    e.g. a sticker), "photo" and "video" (text is the caption), "round" (a round video
    message), "sticker" (text is its emoji), "voice" (details in voice, see voice_of), "call" (details in
    call, see call_of) or "event" (joined,
    pinned, ...). sender: who wrote it, only for other people's messages in groups;
    None in private chats and channel posts.
    """
    if message is None:
        return None
    call = call_of(message)
    voice = voice_of(message)
    if call is not None:
        text, kind = "", "call"
    elif voice is not None:
        text, kind = message.raw_text or "", "voice"
    elif image_of(message) is not None:
        text, kind = message.raw_text or "", "photo"
    elif video_of(message) is not None:
        text, kind = message.raw_text or "", "video"
    elif round_of(message) is not None:
        text, kind = "", "round"
    elif sticker_of(message) is not None:
        text, kind = sticker_of(message)["emoji"], "sticker"
    elif file_of(message) is not None:
        text, kind = message.raw_text or "", "file"
    elif gif_of(message) is not None:
        text, kind = message.raw_text or "", "gif"
    elif poll_of(message) is not None:
        text, kind = poll_of(message)["question"], "poll"
    elif contact_of(message) is not None:
        text, kind = contact_of(message)["name"], "contact"
    elif location_of(message) is not None:
        text, kind = location_of(message)["title"], "location"
    elif service_of(message) == "pin":
        text, kind = "", "pin"
    elif isinstance(message, types.MessageService):
        text, kind = "", "event"
    else:
        text = message.raw_text or ""
        kind = "text" if text else "media"
    return {
        "text": text[:PREVIEW_LENGTH],
        "out": message.out,
        "date": message.date.isoformat(),
        "sender": sender_name(message),
        "kind": kind,
        "call": call,
        "voice": voice,
        "file": file_of(message),
        "service": service_of(message),
        "action": action_of(message),
    }


async def topic_messages(chat_id, topic_id, limit):
    """Newest first. topic_id None = the whole chat (ordinary chats)."""
    if topic_id is None:
        return [m async for m in client.iter_messages(chat_id, limit=limit)]
    if topic_id != GENERAL_TOPIC:
        return [m async for m in client.iter_messages(chat_id, limit=limit, reply_to=topic_id)]
    # General: take the group's recent messages that belong to no other topic.
    # "Topic created" notices also carry no mark, so skip those.
    found = []
    scan = max(GENERAL_SCAN, limit * GENERAL_SCAN_PER_MESSAGE)
    async for m in client.iter_messages(chat_id, limit=scan):
        if topic_of(m) is None and not isinstance(m.action, types.MessageActionTopicCreate):
            found.append(m)
            if len(found) >= limit:
                break
    return found


def draft_text(draft):
    """A draft's text (2.0), or None when there is none."""
    if isinstance(draft, types.DraftMessage) and draft.message:
        return draft.message
    return None


async def get_forum_topics(peer, limit):
    result = await client(functions.messages.GetForumTopicsRequest(
        peer=peer, offset_date=None, offset_id=0, offset_topic=0, limit=limit,
    ))
    # Deleted topics come back as ForumTopicDeleted, which has no title or counts
    return [t for t in result.topics if isinstance(t, types.ForumTopic)]


# A forum group's own unread counter goes stale: reading topic by topic never clears it
# (it can say 47 while every topic is read). Like the official apps, add up the topics.
# That costs a request per forum, so remember totals and recount only after activity
# in that group (see forget_forum_unread) or after FORUM_UNREAD_TTL seconds.
FORUM_UNREAD_TTL = 60


async def forum_unread(dialog):
    cached = account().forum_unread_cache.get(dialog.id)
    if cached and time.monotonic() - cached[0] < FORUM_UNREAD_TTL:
        return cached[1]
    try:
        topics = await get_forum_topics(dialog.input_entity, 100)
    except errors.RPCError as e:
        if is_cluster_error(e):
            raise  # a broken connection: let @recovering on /chats reconnect and retry
        print(f"Could not count topics of {dialog.id}: {e}")
        return 0
    total = sum(t.unread_count for t in topics)
    account().forum_unread_cache[dialog.id] = (time.monotonic(), total)
    return total


def forget_forum_unread(chat_id):
    account().forum_unread_cache.pop(chat_id, None)


async def learn_live_custom_emoji(reactions):
    """For live events: a failure only leaves "✦", it never stops the event."""
    try:
        await learn_custom_emoji(custom_emoji_ids(reactions))
    except errors.RPCError:
        pass


def photo_id_of(entity):
    """Id of the chat's current profile photo as a string, or None without one.
    It changes when the photo does, so the app knows when its saved copy is stale."""
    photo = getattr(entity, "photo", None)
    pid = getattr(photo, "photo_id", None)  # the *Empty photo types have none
    return str(pid) if pid else None


def reply_target(topic_id, reply_to_id):
    """What a new message replies to. Replying to a topic's id is how Telegram files a
    message into that topic. General takes plain messages. A reply to a message stays in
    that message's topic."""
    if reply_to_id is not None:
        return reply_to_id
    if topic_id not in (None, GENERAL_TOPIC):
        return topic_id
    return None


# Online status (2.0): {online, last_seen, seen}. last_seen is set when Telegram tells the time; seen is its
# rough word otherwise ("recently", "week", "month", "long"), as people's privacy settings allow. None for
# no status at all (bots, some service accounts).
STATUS_SEEN = {types.UserStatusRecently: "recently", types.UserStatusLastWeek: "week",
               types.UserStatusLastMonth: "month", types.UserStatusEmpty: "long"}


def status_json(status):
    if isinstance(status, types.UserStatusOnline):
        return {"online": True, "last_seen": None, "seen": None}
    if isinstance(status, types.UserStatusOffline):
        return {"online": False, "last_seen": status.was_online.isoformat(), "seen": None}
    seen = STATUS_SEEN.get(type(status))
    return {"online": False, "last_seen": None, "seen": seen} if seen else None


# What someone is doing in a chat (2.0), by Telegram's action; actions not listed are left out
TYPING_ACTIONS = {
    types.SendMessageTypingAction: "typing",
    types.SendMessageRecordAudioAction: "voice", types.SendMessageUploadAudioAction: "voice",
    types.SendMessageRecordRoundAction: "round", types.SendMessageUploadRoundAction: "round",
    types.SendMessageRecordVideoAction: "video", types.SendMessageUploadVideoAction: "video",
    types.SendMessageUploadPhotoAction: "photo", types.SendMessageUploadDocumentAction: "file",
    types.SendMessageChooseStickerAction: "sticker",
    types.SendMessageCancelAction: "cancel",
}
