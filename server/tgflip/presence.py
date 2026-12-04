"""Being online (2.0). Telegram sends "typing" only to accounts that are online, and Telegram's own apps are
online while they're on screen. An app connected over /ws says whether it wants that (x-online: 1; its
Quiet reading setting is off); while at least one such app of an account is connected, the server keeps
that account online, and sets it offline when the last one leaves. Older apps don't send the header and
are left as before (never online).
"""
import asyncio

from telethon import errors, functions

from tgflip.account import client

ONLINE_EVERY = 120  # seconds; Telegram counts an account online for about 5 minutes after each update

online_apps = {}  # account name -> the live connections that want it online
keepers = {}  # account name -> the task that keeps it online


def wants_online(ws):
    return ws.headers.get("x-online") == "1"


async def set_online(online):
    try:
        await client(functions.account.UpdateStatusRequest(offline=not online))
    except (errors.RPCError, ConnectionError, OSError):
        pass  # best effort: the next round (or the next app) tries again


async def keep_online(name):
    while online_apps.get(name):
        await set_online(True)
        await asyncio.sleep(ONLINE_EVERY)


def app_connected(acc, ws):
    """Runs in the connection's account context, so the task talks to that account's Telegram."""
    if not wants_online(ws) or not acc.real:
        return
    online_apps.setdefault(acc.name, set()).add(ws)
    task = keepers.get(acc.name)
    if task is None or task.done():
        keepers[acc.name] = asyncio.create_task(keep_online(acc.name))


async def app_left(acc, ws):
    apps = online_apps.get(acc.name)
    if not apps or ws not in apps:
        return
    apps.discard(ws)
    if apps:
        return
    task = keepers.pop(acc.name, None)
    if task is not None:
        task.cancel()
    await set_online(False)
