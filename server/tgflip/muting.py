"""Muted chats (2.0). Only a chat's own setting counts: a chat that follows the account's default isn't marked,
even where that default is off (many people turn group notifications off; then every group would show muted)."""
import datetime
import time

from telethon import functions, types

from tgflip.account import client

FOREVER = 2**31 - 1  # Telegram's "muted forever"


def until_of(value):
    """mute_until as a Unix time, or None when not set."""
    if value is None:
        return None
    if isinstance(value, datetime.datetime):
        return value.timestamp()
    return float(value)


def muted_now(until):
    return bool(until and until > time.time())


def is_muted(dialog):
    settings = getattr(dialog.dialog, "notify_settings", None)
    return muted_now(until_of(getattr(settings, "mute_until", None)))


async def set_muted(chat_id, seconds):
    """seconds: 0 = unmute, below 0 = forever, else for that long."""
    until = 0 if seconds == 0 else FOREVER if seconds < 0 else int(time.time()) + seconds
    peer = await client.get_input_entity(chat_id)
    await client(functions.account.UpdateNotifySettingsRequest(
        peer=types.InputNotifyPeer(peer), settings=types.InputPeerNotifySettings(mute_until=until)))
