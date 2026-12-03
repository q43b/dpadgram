# Notifications (plan, 2026-12-03)

Message notifications while no TG Flip screen is open. The owner won't use it (it costs battery, and the
Kyocera's connection is unreliable anyway), but it should be there for other people who use the app:
**opt-in, off by default**.

## Why it can't be done the usual way

Telegram apps are normally woken by Google's push service (FCM). That needs Google Play services on the
phone (the Kyocera and many feature phones have none) and Telegram pushes only to the push keys the
app registered, which an app with the user's own api_id can't really set up. So TG Flip has to keep its
own connection open: a **foreground service** (a process Android keeps alive in exchange for a
permanent notification).

## What already helps

- `Tdlib` is an `object` for the whole process: closing a screen doesn't stop TDLib or the built-in
  tg-ws-proxy (`WsProxy`), only switching accounts does. Keeping the *process* alive keeps both running.
- TDLib reconnects by itself and has its own notification system (it follows the user's mute
  settings, groups by chat, and removes a notification when the chat is read on another device).

## Shape

Direct mode only (Server mode works only on the home network, see "Later"). Everything lives in
`app/src/debug/` with the rest of Direct mode until 2.0; the main app reaches it through `DirectMode`.

- **Setting**: 💬 Chats > "Notifications: Off / On" (prefs `notifications`; one switch for the app, it
  follows whichever account is current). Turning it on explains the cost in one dialog
  ("keeps a connection open; uses more battery") and asks for what Android needs (below).
- **`NotificationService`** (foreground service, type `specialUse`: `dataSync` is limited to 6 hours a
  day from Android 15, and the app targets 37): starts TDLib for the current Direct account
  (`DirectModes.available.backend`), shows the permanent notification "TG Flip · Connected /
  Connecting… / Waiting for network" from `Tdlib.connection`, and stops when the setting goes off or
  the current account isn't Direct. Started by `TGFlipApp` when the setting is on, and after a reboot
  (`BOOT_COMPLETED` receiver).
- **Message notifications** from TDLib's notification API (`notification_group_count_max` option ->
  `UpdateNotificationGroup` / `UpdateActiveNotifications` / `UpdateHavePendingNotifications`), one
  Android notification per chat with the last few messages (`MessagingStyle`), texts made by
  `MessageFormat` like the chat list's preview. Channels: Private chats, Groups, Channels, Calls
  (each person then sets sound and vibration in the phone's settings); **vibration off by default**.
  Tapping opens `ChatActivity` for that chat (its `EXTRA_*`). Nothing is marked read by a notification.
- **What Android needs**: `POST_NOTIFICATIONS` (asked on Android 13+), `FOREGROUND_SERVICE` +
  `FOREGROUND_SERVICE_SPECIAL_USE`, `RECEIVE_BOOT_COMPLETED`, and the battery optimisation exemption
  (`REQUEST_IGNORE_BATTERY_OPTIMIZATIONS`, asked once; without it Doze delays everything on most
  phones). Some makers (Kyocera too, probably) have their own app killer: the dialog says where to
  allow it, as far as we can tell.

## Steps

1. Setting + service + permanent notification with the connection state; nothing else. Check on the
   Kyocera: screen off, flip closed, an hour; does TDLib stay connected (log), is the proxy still up.
2. Message notifications through TDLib's API; tap opens the chat; channels without vibration.
3. Staying alive: network changes (`SetNetworkType` on Wi-Fi/mobile switches, the proxy restarted if
   its relays are dead), the battery exemption, the reboot receiver.
4. Incoming calls (`call_ringing`) as a notification too, since the alert dialog only works with a
   screen open.
5. Measure one night with it on (battery %, data used) and write the numbers here, so the setting's
   warning is honest.

## How it is built (steps 1-3, 2026-12-03; dev builds)

- `BackgroundConnection` (main): the setting (prefs `notifications`), and `apply` starts or stops the
  service to match it and the current account (`DirectMode.keepConnected`); called by `TGFlipApp`,
  the chat list's `onStart` (e.g. just logged in) and the account switch. The row is 💬 Chats >
  "Notifications: On/Off"; turning it on shows the cost, asks for POST_NOTIFICATIONS (Android 13+) and
  the battery exemption.
- `ConnectionService` (debug): foreground service, type `specialUse`, `START_STICKY`; its notification
  (channel `connection`, low importance, no sound or vibration) shows the state from `Tdlib`. Logs
  with the tag `Notifications` (`adb logcat -s Notifications`).
- `TdlibNotifications` (debug): TDLib's `notification_group_count_max` 10 / `notification_group_size_max`
  5 once logged in (0 when the service stops); a group = one Android notification (id 1000 + group id,
  `InboxStyle` lines from `MessageFormat.preview`, the chat list's words); channels `private`, `groups`,
  `channels`, `calls`, default importance, vibration off; `UpdateActiveNotifications` shown silently,
  a sound only for added non-silent ones; tap = chat list + the chat (a forum: its topics).
- `KeepAlive` (debug): an alarm (`setAndAllowWhileIdle`, 4 min; Doze makes it 9+) wakes the phone, a
  30 s wake lock, `TestNetwork` (logged "Check: Telegram answered in N ms"); the default network's
  changes go to TDLib as `SetNetworkType` (it reconnects). Found on the Kyocera before it: a message
  sent while asleep came 9 s after the screen came on, yet others came while asleep.
- Incoming calls (step 4): `UpdateCall` (pending, not mine) -> a notification in the channel
  `ringing` ("Incoming calls", high importance so it pops up, no vibration), the in-app alert's words
  ("X is calling. Answer on another device."), id 3000 + call id % 1000, gone when the call leaves
  "pending"; tap opens the chat. Ended with `CallDiscardReasonMissed` -> "☎ Missed call" in the
  channel `calls` ("Missed calls"; id 4000 + call id % 1000). TDLib's own calls groups are left out:
  they only showed a second "call" notification while it rang and vanished with it (seen on the
  Kyocera). Answering calls in the app is for later (2.1 maybe).
- Watchdog (`ConnectionService`): logged in but not connected for 60 s, or a wake-up check without an
  answer, -> `KeepAlive.restart`: the built-in proxy starts over (`CfAddress.forget()`, a new
  `WsProxy`, `applyProxy`) and TDLib reconnects (`SetNetworkType`), at most every 90 s. Also on a
  network change and on Android's "allowed again" (`onBlockedStatusChanged`). Why: after an update the
  Kyocera blocks the app's network until its prompt is answered, without Android reporting it, and
  TDLib then sat at "Connecting…" with long retry waits until the process was restarted.
- Connection log (owner, 2026-12-03): `ConnectionLog` (main) keeps the last 500 lines and a `phase`;
  `ConnectionSteps` (debug) feeds it from TDLib's connection state, the built-in proxy's lines
  (`WsProxy`'s sink) and the background connection (checks, network changes, watchdog). The
  connection bar (`ConnectionBar.kt`) shows the phase for a Direct account while not connected
  ("Connecting… · Direct · reaching Telegram (a relay failed, trying another)") and opens the log
  (`opensLog`): Up from the list's first row in the chat list and topics, then OK (marked "▶ … · OK:
  log"), or a tap (also the chat header's dot). Direct: `LogActivity` in phone mode ("Connection log:
  this phone", redrawn at most every 300 ms); Server: the server's Live logs. Also a "Connection log"
  row in Under the hood on Direct accounts.
- `BootReceiver` (debug): `BOOT_COMPLETED` and `MY_PACKAGE_REPLACED` call `apply`, so the service also
  comes back after an update.
- Checked on the Kyocera: notifications in the right channel, Android's record says sound and no
  vibration; the service survives the app being swiped away and restarts after an update; the checks
  every 4 minutes with the screen off ("Telegram answered in 312 ms", "455 ms").
- Kyocera: after every install or update it asks whether the app may use the network, and until that
  is answered the app has none (the proxy fails with UnknownHostException on every relay name). `ping`
  from adb's shell never resolves names on this phone, so it proves nothing.

## Later

- **Server mode**: the same service holding the `/ws` live connection. The server's live events don't
  say whether a chat is muted, so the server would need to add that (a `muted` field, or a lean
  notification event). Only useful while the phone is on the home network, as long as remote access
  stays shelved.
- A Reply action in the notification (with the flip phone's keys this may not be worth it).
