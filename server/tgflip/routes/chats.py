"""Chats, topics, messages, profiles and groups: listing, sending, editing, deleting,
forwarding, marking as read.
"""
import itertools
import time
from datetime import datetime, timezone
from fastapi import HTTPException
from typing import Optional
from telethon import errors, functions, types, utils
from telethon.client.dialogs import _dialog_message_key
from telethon.tl import custom

from tgflip.account import client
from tgflip.api import api
from tgflip.bodies import ArchiveBody, DeleteBody, DraftBody, EditBody, ForwardBody, MuteBody, PinBody, SendBody, TypingBody, VoteBody
from tgflip.muting import is_muted, set_muted
from tgflip.messages import GENERAL_TOPIC, draft_text, status_json, call_of, custom_emoji_ids, file_of, message_json, poll_of, read_mark, read_outbox_max_id, custom_emoji_of, forget_forum_unread, forum_unread, get_forum_topics, image_of, is_edited, last_message_preview, learn_custom_emoji, photo_id_of, reactions_of, reply_of, reply_target, round_of, sender_id_of, sender_name, sticker_of, topic_messages, video_of, voice_of
from tgflip.telegram import bad_request, can_delete_others, get_telegram_config, is_cluster_error, recovering


async def chat_json(dialog):
    forum = bool(getattr(dialog.entity, "forum", False))  # a group split into topics
    return {
        "id": dialog.id,
        "name": dialog.name,
        "unread": await forum_unread(dialog) if forum else dialog.unread_count,
        "forum": forum,
        "last": last_message_preview(dialog.message),
        "photo": photo_id_of(dialog.entity),
        "muted": is_muted(dialog),
        "draft": draft_text(getattr(dialog.dialog, "draft", None)),
        "archived": getattr(dialog.dialog, "folder_id", None) == ARCHIVE_FOLDER,
        "self": bool(getattr(dialog.entity, "is_self", False)),  # Saved Messages
    }


async def dialogs_by_ids(chat_ids):
    """The chats with these ids, newest activity first, built like iter_dialogs builds
    its own (custom.Dialog), from one GetPeerDialogs request. Chats this account can't
    resolve (left, or never seen) are skipped."""
    peers = []
    for chat_id in chat_ids:
        try:
            peers.append(types.InputDialogPeer(await client.get_input_entity(chat_id)))
        except ValueError:
            pass
    if not peers:
        return []
    r = await client(functions.messages.GetPeerDialogsRequest(peers=peers))
    entities = {
        utils.get_peer_id(x): x
        for x in itertools.chain(r.users, r.chats)
        if not isinstance(x, (types.UserEmpty, types.ChatEmpty))
    }
    messages = {}
    for m in r.messages:
        m._finish_init(client, entities, None)  # as iter_dialogs does
        messages[_dialog_message_key(m.peer_id, m.id)] = m
    dialogs = [
        custom.Dialog(client, d, entities, messages.get(_dialog_message_key(d.peer, d.top_message)))
        for d in r.dialogs
        if utils.get_peer_id(d.peer) in entities
    ]
    oldest = datetime.min.replace(tzinfo=timezone.utc)
    return sorted(dialogs, key=lambda d: d.date or oldest, reverse=True)


ARCHIVE_FOLDER = 1  # Telegram's archive; 0 is the main list


# ids: comma-separated chat ids (an app folder); then only those chats, ignoring limit. archived (2.0): the
# archive instead of the main list (before 2.0 the list had both mixed, as Telethon gives them by default)
@api.get("/chats")
@recovering
async def get_chats(limit: int = 20, ids: Optional[str] = None, archived: bool = False):
    if ids is not None:
        try:
            wanted = [int(i) for i in ids.split(",") if i.strip()]
        except ValueError:
            raise HTTPException(status_code=400, detail="ids must be comma-separated numbers")
        return [await chat_json(d) for d in await dialogs_by_ids(wanted)]
    folder = ARCHIVE_FOLDER if archived else 0
    return [await chat_json(d) async for d in client.iter_dialogs(limit=limit, folder=folder)]


async def full_user(user):
    """Telegram's full info on a person (2.0: their bio, whether I blocked them); one more request, best
    effort (None when refused)."""
    try:
        return (await client(functions.users.GetFullUserRequest(user))).full_user
    except errors.RPCError:
        return None


# A person's profile. username and phone are null when not set or hidden by their privacy
# settings. Asks Telegram each time, so it shows what is visible right now.
@api.get("/profile/{user_id}")
@recovering
async def get_profile(user_id: int):
    try:
        user = await client.get_entity(user_id)
    except ValueError:
        raise HTTPException(status_code=404, detail="User not found")
    except errors.RPCError as e:
        bad_request(e)
    if not isinstance(user, types.User):
        raise HTTPException(status_code=404, detail="Not a person")
    full = await full_user(user)
    # Collectible usernames come as a list; the first active one is the main one
    username = user.username or next((u.username for u in user.usernames or [] if u.active), None)
    return {
        "id": user.id,
        "name": utils.get_display_name(user),
        "username": username,
        "phone": f"+{user.phone}" if user.phone else None,
        "photo": photo_id_of(user),
        "bot": bool(user.bot),
        "status": status_json(user.status),  # since 2.0
        "blocked": bool(full and full.blocked),  # since 2.0
        "bio": (full.about or None) if full else None,  # since 2.0
    }


MAX_MEMBERS = 500  # per request; the app asks for more a page at a time


def member_role(participant):
    """"owner", "admin" or None, for both kinds of groups (Chat* in small old-style groups)."""
    if isinstance(participant, (types.ChannelParticipantCreator, types.ChatParticipantCreator)):
        return "owner"
    if isinstance(participant, (types.ChannelParticipantAdmin, types.ChatParticipantAdmin)):
        return "admin"
    return None


# A group's (or channel's) info and its first `members` members, as Telegram lists them
# (recently active first). total is the real member count. members is null where
# Telegram refuses the list (channels, unless I'm an admin); partial is true where a
# group hides its members, and Telegram then lists only some of them (the admins).
@api.get("/group/{chat_id}")
@recovering
async def get_group(chat_id: int, members: int = 50):
    try:
        entity = await client.get_entity(chat_id)
    except ValueError:
        raise HTTPException(status_code=404, detail="Chat not found")
    except errors.RPCError as e:
        bad_request(e)
    if isinstance(entity, types.User):
        raise HTTPException(status_code=404, detail="Not a group")
    info = {
        "id": chat_id,
        "name": utils.get_display_name(entity),
        "photo": photo_id_of(entity),
        "channel": bool(getattr(entity, "broadcast", False)),
        "total": getattr(entity, "participants_count", None),
        "username": getattr(entity, "username", None)
        or next((u.username for u in getattr(entity, "usernames", None) or [] if u.active), None),  # since 2.0
        "description": None,  # since 2.0
        "members": None,
        "partial": False,
    }
    # Supergroups and channels: the real count comes only with the full info (where members
    # are hidden, the member list counts just the few it shows)
    if isinstance(entity, types.Channel):
        try:
            full = (await client(functions.channels.GetFullChannelRequest(entity))).full_chat
            info["total"] = full.participants_count
            info["description"] = full.about or None
        except errors.RPCError as e:
            bad_request(e)
    else:
        try:
            info["description"] = (await client(functions.messages.GetFullChatRequest(entity.id))).full_chat.about or None
        except errors.RPCError:
            pass
    limit = max(1, min(members, MAX_MEMBERS))
    try:
        found = await client.get_participants(entity, limit=limit)
    except errors.RPCError as e:
        if is_cluster_error(e):
            raise
        return info  # Telegram refuses the list
    if info["total"] is None:
        info["total"] = found.total
    # Fewer than asked for and fewer than there are: Telegram shows only some
    info["partial"] = len(found) < min(limit, info["total"])
    info["members"] = [
        {"id": u.id, "name": utils.get_display_name(u) or "Deleted account", "photo": photo_id_of(u),
         "role": member_role(getattr(u, "participant", None)), "bot": bool(u.bot)}
        for u in found
    ]
    return info


@api.get("/topics/{chat_id}")
@recovering
async def get_topics(chat_id: int, limit: int = 50):
    try:
        topics = await get_forum_topics(await client.get_input_entity(chat_id), limit)
    except ValueError:
        raise HTTPException(status_code=404, detail="Chat not found")
    except errors.RPCError as e:
        bad_request(e)
    return [{"id": t.id, "title": t.title, "unread": t.unread_count} for t in topics]


@api.get("/messages/{chat_id}")
@recovering
async def get_messages(chat_id: int, limit: int = 20, topic_id: Optional[int] = None):
    try:
        found = await topic_messages(chat_id, topic_id, limit)
    except ValueError:
        raise HTTPException(status_code=404, detail="Chat not found")
    except errors.RPCError as e:
        bad_request(e)
    await learn_custom_emoji([i for m in found for i in custom_emoji_ids(getattr(m, "reactions", None))])
    # Whether the other person has read my messages: one more question, only when there are any
    outbox = await read_outbox_max_id(chat_id) if any(m.out for m in found) else None
    return list(reversed([message_json(m, outbox=outbox) for m in found]))


# The pinned messages of a chat (or of one topic), newest first (since 1.9.0)
@api.get("/pinned/{chat_id}")
@recovering
async def get_pinned(chat_id: int, limit: int = 50, topic_id: Optional[int] = None):
    try:
        found = [m async for m in client.iter_messages(chat_id, limit=min(limit, 100), reply_to=topic_id,
                                                       filter=types.InputMessagesFilterPinned())]
    except ValueError:
        raise HTTPException(status_code=404, detail="Chat not found")
    except errors.RPCError as e:
        bad_request(e)
    await learn_custom_emoji([i for m in found for i in custom_emoji_ids(getattr(m, "reactions", None))])
    return [message_json(m) for m in found]


# Pin or unpin a message (since 1.9.0). both: in a private chat, for the other person too (Telegram's
# pm_oneside is the opposite). Pinned quietly (no notification), as the app has no notifications either.
@api.post("/pin")
@recovering
async def pin(body: PinBody):
    try:
        if body.unpin:
            await client.unpin_message(body.chat_id, body.message_id)
        else:
            await client.pin_message(body.chat_id, body.message_id, notify=False, pm_oneside=not body.both)
    except ValueError:
        raise HTTPException(status_code=404, detail="Chat not found")
    except errors.RPCError as e:
        bad_request(e)
    return {"ok": True}


# Vote in a poll (since 1.9.0): options are the answers' positions; [] takes my vote back. Answers with
# the poll as it is now.
@api.post("/vote")
@recovering
async def vote(body: VoteBody):
    try:
        message = await client.get_messages(body.chat_id, ids=body.message_id)
        if message is None or poll_of(message) is None:
            raise HTTPException(status_code=404, detail="No such poll")
        answers = message.media.poll.answers
        if any(i < 0 or i >= len(answers) for i in body.options):
            raise HTTPException(status_code=400, detail="No such answer")
        await client(functions.messages.SendVoteRequest(
            peer=await client.get_input_entity(body.chat_id), msg_id=body.message_id,
            options=[answers[i].option for i in body.options]))
        message = await client.get_messages(body.chat_id, ids=body.message_id)
    except ValueError:
        raise HTTPException(status_code=404, detail="Chat not found")
    except errors.RPCError as e:
        bad_request(e)
    return {"poll": poll_of(message)}


# Who has read one of my messages in a group (Telegram only tells for small groups and recent
# messages: otherwise it answers with an error, which goes back as a 400 with its own words).
@api.get("/read_by/{chat_id}/{message_id}")
@recovering
async def get_read_by(chat_id: int, message_id: int):
    try:
        peer = await client.get_input_entity(chat_id)
        readers = await client(functions.messages.GetMessageReadParticipantsRequest(peer=peer, msg_id=message_id))
    except ValueError:
        raise HTTPException(status_code=404, detail="Chat not found")
    except errors.RPCError as e:
        bad_request(e)
    people = []
    for r in readers:
        try:
            who = await client.get_entity(r.user_id)
            name = getattr(who, "first_name", None) or getattr(who, "title", None) or str(r.user_id)
        except (ValueError, errors.RPCError) as e:
            if is_cluster_error(e):
                raise
            name = str(r.user_id)
        people.append({"id": r.user_id, "name": name, "date": r.date.isoformat() if r.date else None})
    return {"readers": people}


@api.post("/send")
@recovering
async def send(body: SendBody):
    msg = await client.send_message(body.chat_id, body.text,
                                    reply_to=reply_target(body.topic_id, body.reply_to_id))
    return {"id": msg.id}


# Tell the chat I'm typing or recording a voice message (2.0); the app repeats it every few seconds while
# that lasts (Telegram shows it for about 6 s) and sends "cancel" when it stops early
SEND_ACTIONS = {"typing": types.SendMessageTypingAction, "voice": types.SendMessageRecordAudioAction,
                "cancel": types.SendMessageCancelAction}


@api.post("/typing")
@recovering
async def send_typing(body: TypingBody):
    action = SEND_ACTIONS.get(body.action)
    if action is None:
        raise HTTPException(status_code=400, detail="Unknown action")
    top = body.topic_id if body.topic_id not in (None, GENERAL_TOPIC) else None
    try:
        await client(functions.messages.SetTypingRequest(peer=body.chat_id, action=action(), top_msg_id=top))
    except ValueError:
        raise HTTPException(status_code=404, detail="Chat not found")
    except errors.RPCError as e:
        bad_request(e)
    return {"ok": True}


@api.post("/read/{chat_id}")
@recovering
async def mark_read(chat_id: int, topic_id: Optional[int] = None):
    try:
        if topic_id is None:
            await client.send_read_acknowledge(chat_id)
        else:
            # Topics are read one at a time, up to their newest message
            newest = await topic_messages(chat_id, topic_id, 1)
            if newest:
                await client(functions.messages.ReadDiscussionRequest(
                    peer=await client.get_input_entity(chat_id),
                    msg_id=topic_id,
                    read_max_id=newest[0].id,
                ))
    except ValueError:
        raise HTTPException(status_code=404, detail="Chat not found")
    except errors.RPCError as e:
        bad_request(e)
    forget_forum_unread(chat_id)  # after the read, so the next count sees it
    return {"ok": True}


@api.get("/delete_options/{chat_id}/{message_id}")
@recovering
async def delete_options(chat_id: int, message_id: int):
    """Which deletes Telegram allows for this message: {for_me, for_everyone}.

    Limits come from Telegram's config (seconds):
    - private chats: revoke_pm_time_limit; the other person's messages too only
      if revoke_pm_inbox is set
    - basic groups: revoke_time_limit for own messages; admins any time
    - supergroups/channels: deletion is always for everyone (channels.deleteMessages
      has no "for me" option); own messages, or anyone's for admins
    """
    try:
        entity = await client.get_entity(chat_id)
        msg = await client.get_messages(entity, ids=message_id)
        config = await get_telegram_config()
    except ValueError:
        raise HTTPException(status_code=404, detail="Chat not found")
    except errors.RPCError as e:
        bad_request(e)
    if msg is None:
        raise HTTPException(status_code=404, detail="Message not found")
    age = time.time() - msg.date.timestamp()

    if isinstance(entity, types.User):
        if entity.is_self:  # Saved Messages: nobody else to delete it for
            return {"for_me": True, "for_everyone": False}
        everyone = age < config.revoke_pm_time_limit and (msg.out or bool(config.revoke_pm_inbox))
        return {"for_me": True, "for_everyone": everyone}
    if isinstance(entity, types.Chat):  # basic group
        everyone = (msg.out and age < config.revoke_time_limit) or can_delete_others(entity)
        return {"for_me": True, "for_everyone": everyone}
    return {"for_me": False, "for_everyone": msg.out or can_delete_others(entity)}


@api.post("/delete")
@recovering
async def delete(body: DeleteBody):
    try:
        await client.delete_messages(body.chat_id, [body.message_id], revoke=body.revoke)
    except ValueError:
        raise HTTPException(status_code=404, detail="Chat not found")
    except errors.RPCError as e:
        bad_request(e)
    return {"ok": True}


@api.post("/edit")
@recovering
async def edit(body: EditBody):
    try:
        await client.edit_message(body.chat_id, body.message_id, body.text)
    except errors.MessageNotModifiedError:
        pass  # same text as before: nothing to do, not a failure
    except ValueError:
        raise HTTPException(status_code=404, detail="Chat not found")
    except errors.RPCError as e:
        bad_request(e)  # e.g. MESSAGE_EDIT_TIME_EXPIRED: too old to edit
    return {"ok": True}


@api.post("/forward")
@recovering
async def forward(body: ForwardBody):
    try:
        msg = await client.forward_messages(body.to_chat_id, body.message_id, from_peer=body.from_chat_id)
    except ValueError:
        raise HTTPException(status_code=404, detail="Chat not found")
    except errors.RPCError as e:
        bad_request(e)
    return {"id": msg.id}


# Mute a chat (2.0): seconds 0 = unmute, -1 = forever, else for that long. Telegram tells my other devices;
# the app redraws its own list from this answer.
@api.post("/mute")
@recovering
async def mute_chat(body: MuteBody):
    try:
        await set_muted(body.chat_id, body.seconds)
    except ValueError:
        raise HTTPException(status_code=404, detail="Chat not found")
    except errors.RPCError as e:
        bad_request(e)
    return {"ok": True}


# Drafts (2.0): what I left unsent in a chat or a topic, kept by Telegram for all my devices. General's
# draft is the chat's own.
def _topic(topic_id):
    return topic_id if topic_id not in (None, GENERAL_TOPIC) else None


@api.get("/draft/{chat_id}")
@recovering
async def get_draft(chat_id: int, topic_id: Optional[int] = None):
    topic = _topic(topic_id)
    try:
        if topic is not None:
            r = await client(functions.messages.GetForumTopicsByIDRequest(peer=chat_id, topics=[topic]))
            found = [t for t in r.topics if isinstance(t, types.ForumTopic)]
            return {"text": draft_text(found[0].draft) if found else None}
        dialogs = await dialogs_by_ids([chat_id])
    except ValueError:
        raise HTTPException(status_code=404, detail="Chat not found")
    except errors.RPCError as e:
        bad_request(e)
    return {"text": draft_text(getattr(dialogs[0].dialog, "draft", None)) if dialogs else None}


# Empty text clears the draft. Sending a message clears it on Telegram's side by itself.
@api.post("/draft")
@recovering
async def save_draft(body: DraftBody):
    topic = _topic(body.topic_id)
    reply_to = types.InputReplyToMessage(reply_to_msg_id=topic, top_msg_id=topic) if topic is not None else None
    try:
        await client(functions.messages.SaveDraftRequest(peer=body.chat_id, message=body.text, reply_to=reply_to))
    except ValueError:
        raise HTTPException(status_code=404, detail="Chat not found")
    except errors.RPCError as e:
        bad_request(e)
    return {"ok": True}


# Archive a chat or take it back out (2.0). Telegram itself takes an unmuted chat out again when a message
# comes there.
@api.post("/archive")
@recovering
async def archive_chat(body: ArchiveBody):
    try:
        peer = await client.get_input_entity(body.chat_id)
        await client(functions.folders.EditPeerFoldersRequest(folder_peers=[
            types.InputFolderPeer(peer=peer, folder_id=ARCHIVE_FOLDER if body.archived else 0)]))
    except ValueError:
        raise HTTPException(status_code=404, detail="Chat not found")
    except errors.RPCError as e:
        bad_request(e)
    return {"ok": True}
