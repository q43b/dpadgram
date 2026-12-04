"""Joining and leaving (2.0): a public group or channel, invite links (t.me/+..., t.me/joinchat/...), leaving
a group or channel, and blocking a person."""
from fastapi import HTTPException
from telethon import errors, functions, types, utils

from tgflip.account import client
from tgflip.api import api
from tgflip.bodies import BlockBody, ChatBody, InviteBody
from tgflip.routes.search import found_chat_json
from tgflip.telegram import bad_request, recovering


# A public group or channel I'm looking at without being in it
@api.post("/join")
@recovering
async def join_chat(body: ChatBody):
    try:
        entity = await client.get_entity(body.chat_id)
        await client(functions.channels.JoinChannelRequest(entity))
    except ValueError:
        raise HTTPException(status_code=404, detail="Chat not found")
    except errors.RPCError as e:
        bad_request(e)
    return {"ok": True}


def _invite_error(e):
    if isinstance(e, (errors.InviteHashExpiredError, errors.InviteHashInvalidError, errors.InviteHashEmptyError)):
        raise HTTPException(status_code=404, detail="This invite link doesn't work any more")
    bad_request(e)


# What an invite link leads to: {chat} when I'm in it already (or may peek in), else {title, members, channel,
# request_needed} for asking first
@api.get("/invite/{hash}")
@recovering
async def check_invite(hash: str):
    try:
        invite = await client(functions.messages.CheckChatInviteRequest(hash=hash))
    except errors.RPCError as e:
        _invite_error(e)
    if isinstance(invite, (types.ChatInviteAlready, types.ChatInvitePeek)):
        found = found_chat_json(invite.chat)
        found["public"] = isinstance(invite, types.ChatInvitePeek)
        return {"chat": found}
    return {"chat": None, "title": invite.title, "members": invite.participants_count,
            "channel": bool(invite.broadcast), "request_needed": bool(invite.request_needed)}


# Join through an invite link: {chat}, or {requested: true} where an admin has to let me in first
@api.post("/join_invite")
@recovering
async def join_invite(body: InviteBody):
    try:
        updates = await client(functions.messages.ImportChatInviteRequest(hash=body.hash))
    except errors.InviteRequestSentError:
        return {"chat": None, "requested": True}
    except errors.UserAlreadyParticipantError:
        invite = await client(functions.messages.CheckChatInviteRequest(hash=body.hash))
        return {"chat": found_chat_json(invite.chat) if hasattr(invite, "chat") else None, "requested": False}
    except errors.RPCError as e:
        _invite_error(e)
    chats = getattr(updates, "chats", [])
    found = found_chat_json(chats[0]) if chats else None
    if found:
        found["public"] = False
    return {"chat": found, "requested": False}


# Leave a group or channel (it goes from my chat list, as in Telegram's apps)
@api.post("/leave")
@recovering
async def leave_chat(body: ChatBody):
    if body.chat_id > 0:
        raise HTTPException(status_code=400, detail="That is a person, not a group")
    try:
        await client.delete_dialog(body.chat_id)
    except ValueError:
        raise HTTPException(status_code=404, detail="Chat not found")
    except errors.RPCError as e:
        bad_request(e)
    return {"ok": True}


@api.post("/block")
@recovering
async def block_person(body: BlockBody):
    try:
        user = await client.get_input_entity(body.user_id)
        request = functions.contacts.BlockRequest if body.blocked else functions.contacts.UnblockRequest
        await client(request(id=user))
    except ValueError:
        raise HTTPException(status_code=404, detail="User not found")
    except errors.RPCError as e:
        bad_request(e)
    return {"ok": True}
