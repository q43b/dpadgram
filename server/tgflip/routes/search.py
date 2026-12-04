"""Search (2.0): chats by name, and messages in all chats or in one chat (or topic)."""
from typing import Optional

from fastapi import HTTPException
from telethon import errors, functions, types, utils

from tgflip.account import client
from tgflip.api import api
from tgflip.messages import (GENERAL_TOPIC, custom_emoji_ids, learn_custom_emoji, message_json, photo_id_of,
                             topic_of)
from tgflip.routes.chats import chat_json, dialogs_by_ids
from tgflip.telegram import bad_request, recovering

MAX_RESULTS = 50


def found_chat_json(entity):
    """A chat found by search that isn't in my chat list (a public group or channel, or a person I
    haven't written to): the /chats keys, no last message, and public = not joined (groups and
    channels; a person has no "joined")."""
    is_person = isinstance(entity, types.User)
    return {"id": utils.get_peer_id(entity), "name": utils.get_display_name(entity), "unread": 0,
            "forum": bool(getattr(entity, "forum", False)), "last": None, "photo": photo_id_of(entity),
            "public": not is_person and bool(getattr(entity, "left", True)), "muted": False, "draft": None, "archived": False}


# @username (2.0, links and mentions in messages): the person, group or channel, as found_chat_json plus
# user (a person: the app opens their profile) and, for a chat of mine, its unread; 404 when nobody has it
@api.get("/resolve/{username}")
@recovering
async def resolve_username(username: str):
    username = username.strip().lstrip("@")
    try:
        entity = await client.get_entity(username)
    except (ValueError, errors.UsernameInvalidError, errors.UsernameNotOccupiedError):
        raise HTTPException(404, "No one has this username")
    except errors.RPCError as e:
        bad_request(e)
    found = found_chat_json(entity)
    found["user"] = isinstance(entity, types.User)
    return found


# My contacts (2.0, for starting a chat), by name; each as found_chat_json (a person's id is their chat's id)
@api.get("/contacts")
@recovering
async def get_contacts():
    try:
        r = await client(functions.contacts.GetContactsRequest(hash=0))
    except errors.RPCError as e:
        bad_request(e)
    people = [u for u in getattr(r, "users", []) if isinstance(u, types.User) and not u.is_self and not u.deleted]
    people.sort(key=lambda u: utils.get_display_name(u).lower())
    return [found_chat_json(u) for u in people]


# My chats and contacts whose name matches first (as in /chats, newest activity first), then public
# groups, channels and people on Telegram. Telegram finds nothing for very short queries.
@api.get("/search_chats")
@recovering
async def search_chats(q: str, limit: int = 20):
    q = q.strip()
    if not q:
        return []
    try:
        r = await client(functions.contacts.SearchRequest(q=q, limit=min(limit, MAX_RESULTS)))
    except errors.QueryTooShortError:
        return []
    except errors.RPCError as e:
        bad_request(e)
    entities = {utils.get_peer_id(x): x for x in [*r.users, *r.chats]}
    mine = [utils.get_peer_id(p) for p in r.my_results]
    dialogs = await dialogs_by_ids(mine)
    result = [await chat_json(d) for d in dialogs]
    shown = {c["id"] for c in result}
    for peer in [*r.my_results, *r.results]:
        peer_id = utils.get_peer_id(peer)
        if peer_id in shown or peer_id not in entities:
            continue
        shown.add(peer_id)
        result.append(found_chat_json(entities[peer_id]))
    return result


# Messages that contain q, newest first: in one chat (chat_id; topic_id for a forum topic, General =
# the messages that belong to no other topic) or in all chats. Each comes with its chat
# ({id, name, photo, forum, ...} as in /chats, without last), so a hit can be opened.
@api.get("/search_messages")
@recovering
async def search_messages(q: str, limit: int = 30, chat_id: Optional[int] = None, topic_id: Optional[int] = None):
    q = q.strip()
    if not q:
        return []
    limit = min(limit, MAX_RESULTS)
    reply_to = topic_id if topic_id not in (None, GENERAL_TOPIC) else None
    try:
        found = [m async for m in client.iter_messages(chat_id, search=q, limit=limit, reply_to=reply_to)]
    except ValueError:
        return []  # a chat this account can't see
    except errors.RPCError as e:
        bad_request(e)
    if topic_id == GENERAL_TOPIC:
        found = [m for m in found if topic_of(m) is None]
    await learn_custom_emoji([i for m in found for i in custom_emoji_ids(getattr(m, "reactions", None))])
    hits = []
    for m in found:
        chat = m.chat or await m.get_chat()
        if chat is None:
            continue
        hits.append({"chat": found_chat_json(chat) | {"public": False}, "message": message_json(m)})
    return hits
