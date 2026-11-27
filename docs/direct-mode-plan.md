# Direct mode: the app as a real Telegram client (plan for 2.0)

Owner (2026-11-13): the app should be able to skip our server and talk to Telegram itself, with
TDLib placed to the side so the app keeps talking "a language it already understands". Our server
stays as it is ("Server mode"); "Direct mode" is a second way to reach Telegram, picked per saved
account.

## Shape

```
screens (chat list, chat, viewer, stickers, ...)        unchanged, apart from how they get their backend
        |
     Backend  (interface: the 31 Telegram things the screens ask for, live events, downloads)
      /     \
ApiClient    TdlibBackend
(Server       (Direct mode: TDLib in the app, translating its objects into our Message, Chat,
 mode: HTTP    Reaction... and its updates into the same live events {type: "message", ...})
 + /ws)
```

- The models (`Message`, `Chat`, `Topic`, `Reaction`, `StickerInfo`...) and the live event JSON stay the
  contract. TdlibBackend's job is what the Python server does today: turn Telegram's objects into them.
- Things only a server has stay on `ApiClient` and its screens (Under the hood: server line, Live logs,
  Messages from the server, Modules; themes from the server; admin messages; the animated stickers
  capability). In Direct mode those screens say "server only".
- No HTTP server inside the app: it would add a hop, a port and JSON both ways for nothing.

## Proxies (owner, 2026-11-13)

Telegram is blocked where the owner lives, so Direct mode needs a way through, set per account:
- **Any MTProto proxy** the user enters: server, port, secret (TDLib `proxyTypeMtproto`).
- **SOCKS5** (server, port, optional user and password; TDLib `proxyTypeSocks5`): also the way in for
  a local proxy running on the phone.
- **The built-in tg-ws-proxy** (done 2026-11-27): "tg-ws-proxy (built in)" in the proxy list. The core
  of ihtfw/tg-ws-proxy-android (a Kotlin port of Flowseal/tg-ws-proxy, MIT) is copied into
  `app/src/debug/java/org/flowseal/tgwsproxy/` (license and source commit next to it; its update checker
  left out). `WsProxy.kt` starts it as a local MTProto proxy on 127.0.0.1:14430-14439 (not 1443, which a
  standalone app may hold) with a fresh random secret, and `Tdlib.applyProxy` points TDLib at it ("dd" +
  secret); it stops with TDLib or when another proxy is chosen. It reads the wanted data center from the
  connection's obfuscated start and carries it over WebSocket to `kws<N>.web.telegram.org`, with fallbacks
  (public Cloudflare relay domains, refreshed hourly from upstream's GitHub; then plain TCP). One change of
  ours: `WsPool.connectNow` on a pool miss (TDLib's first connections came before the pool was filled and
  went straight to the fallbacks, which hung for minutes where Cloudflare and TCP are blocked). Optional
  DC:IP list (upstream's fix when media doesn't load). Picking it shows a plain notice (experimental,
  third-party relays as a fallback, the media tip, credits). Worked on the Kyocera through the owner's
  network: every connection over WebSocket, no fallback needed.
- "No proxy" for places where Telegram isn't blocked.

## Steps

1. **The Backend interface** (done; no behaviour change): `Backend.kt` (interface, `LiveListener`,
   `LiveStream`, `Download`), `ApiClient : Backend`, `Backends.create(context)` instead of building
   `ApiClient` in every screen; live events and video/file downloads no longer hand OkHttp objects
   to the screens. Checked against Mockgram and the real server: everything as before.
2. **Spike** (done, results below): TDLib for Android (prebuilt or built with the NDK; the Kyocera's CPU architecture),
   loads in the app, connects through an MTProto proxy. Measure the APK size it adds.
3. **Account setup for Direct mode** (done, see "How it is built"): Settings, Network, Account gets "Server" or "Direct" per
   account; Direct asks for api_id and api_hash (the user's own, from my.telegram.org, like the
   server's .env), the proxy, then the login: phone number, code, two-step password, all built for
   the d-pad. Each Direct account has its own TDLib folder (the app's account switcher already gives
   each account its own folders).
4. **TdlibBackend, text** (done): chat list (with folders' chats by id), topics, messages, send, edit,
   delete, forward, mark as read, read marks, reactions, profiles and groups; live events.
5. **Media** (done): profile photos, photos, voice, video, round video, files (TDLib downloads files itself;
   the backend waits for each and hands over the bytes or the file, so screens stay as they are);
   sending all of them.
6. **Stickers** (done): still pictures (WebP), packs, favourites, sending; since 2026-11-27 animated and
   video stickers move, made on the phone by its own port of the server's module (see "Animated
   stickers on the phone" below).
7. **Proxy settings** (done): inside each Direct account's setup screen (MTProto, SOCKS5, none, and
   since 2026-11-27 the built-in tg-ws-proxy, see Proxies above).
8. **Before the release** (owner, 2026-11-27): a reimagined chat screen, a new more neutral default
   theme, then a new app icon.
9. **Release 2.0.**

## Spike results (step 2, 2026-11-13)
- The Kyocera is 32-bit ARM only (`armeabi-v7a`), 862 MB of RAM (a low-RAM device), 597 MB free in phone
  memory, plus a 29 GB SD card (10 GB free) mounted as removable ("portable") storage.
- TDLib has no official Android download, so it is built from source: `android/tdlib/build.sh`, run in
  WSL (Debian), pinned to TDLib 1.8.70 (commit c8828d5), NDK 23.2, OpenSSL 1.1.1w, armeabi-v7a only,
  Java interface, API 24, everything linked statically. The first build took about 45 minutes; the
  result (`android/tdlib/libs`, `android/tdlib/java`) is git-ignored.
- Only dev builds carry it for now (`sourceSets` "debug" in app/build.gradle.kts), with a test screen
  (`app/src/debug/.../TdlibSpikeActivity.kt`, Under the hood > "🧪 TDLib test (dev builds)"): api_id,
  api_hash, a `tg://proxy` / `tg://socks` link (also handed over with `adb shell am start ... --es`),
  start/stop, authorization and connection state, proxy ping, memory, storage. It never logs in.
- **Works**: TDLib loaded on the Kyocera and reached "connection ready" and "waiting for a phone number"
  through the owner's fake-TLS MTProto proxy (secret starting with `ee`).
- **Size**: `libtdjni.so` is 16 MB, stored uncompressed in the APK and used from there (minSdk 24 means
  no unpacked copy in phone memory). TdApi.java (5.5 MB of source) becomes a few MB of code. Expected
  release APK with TDLib: about 22-23 MB (1.9.0 is 4.9 MB), well under the owner's 60 MB line, so
  installing on the SD card is not needed (Android 10 only allows it on cards set up as phone memory).
- **Memory** while connected and idle (dev build): about 92 MB in use in total, of which TDLib's own
  memory (native heap) 14 MB and its library about 8 MB; the dev build's unshrunk code is 23 MB of it and
  shrinks in a release build. The phone had about 250 MB available meanwhile.
- **Storage** before any login: database 360 KB (phone memory), files nothing yet (SD card).
- Lesson: anything slow (here `Debug.getMemoryInfo`) must stay off the screen's thread; doing it every
  second there made Android show "not responding". TDLib itself runs on its own thread; Direct mode's
  screens get only finished results, like from the server today.

## How it is built (steps 3-6, 2026-11-13; dev builds only until 2.0)
All of Direct mode lives in `android/app/src/debug/` (with TDLib and the zxing QR library), so release
builds have none of it. The main app reaches it by name only: `DirectMode.kt` (interface: `openSetup`,
`isLoggedIn`, `backend`, `forget`) and `DirectModes.available`, which finds `DirectModeImpl` by
reflection and is null in release builds, where everything Direct mode adds hides.

- **Accounts** (step 3): `Profiles.Profile.direct` (`"kind": "direct"` in the saved list). Settings >
  Network > Account > Add asks "Through my TG Flip server" or "Directly from this phone"; Direct
  accounts show "(Direct)" and their Network screen shows "Direct mode settings and login…" instead of
  the server rows; the chat list opens that screen by itself (once per screen) while not logged in.
  `DirectSettings` (prefs `direct_<profile id>`): api_id, api_hash, proxy (kind none/MTProto/SOCKS5,
  server, port, secret or user/password; `parseLink` reads `tg://proxy`, `tg://socks`, `t.me/proxy`,
  `t.me/socks`), media on the SD card or phone, logged in, my name, local favourite stickers.
- **TDLib's lifecycle** (`Tdlib.kt`): one client for the current account. Updates arrive on TDLib's
  thread and are handled there (cache and live events, `TdlibLive`); only the login and connection
  state go to the main thread (`auth`, `connection`, `listen`). A restart (other account, new api or
  media folder) waits until the old client has closed (one client per database folder). Removing a
  Direct account (`forget`) logs out of Telegram first, then deletes its database, files and settings.
  `callBlocking` (30 s, longer for downloads) is how the backend asks; `sendRaw` answers on TDLib's thread.
- **Login** (`DirectSetupActivity`): rows Status, Connection, the action (Log in / Continue logging in /
  Cancel logging in / Log out / Connect), api_id, api_hash, a pointer to my.telegram.org, Proxy, Media
  files on. Each login step is a dialog that opens by itself: "Show a QR code" (drawn with zxing; scanned
  by Telegram on another phone in Settings > Devices > Link Desktop Device; redrawn when TDLib changes
  the link) or the phone number, then the code (with "Send the code by SMS instead" when Telegram
  offers another way), the two-step password (shown, hint in the title), email steps. A refusal shows
  Telegram's words and asks that step again. **The owner's login codes "sent to another device" never
  arrived (new api_id); the QR code worked.**
- **The backend** (step 4, `TdlibBackend`): implements every `Backend` call, blocking like `ApiClient`.
  `TdlibJson` is a port of the server's `messages.py` (function by function: `message_json`,
  `last_message_preview`, `chat_json`, `topic_of`, `reactions_list`, `sender_name`, `read_mark`...): it
  builds the server's JSON and the screens read it with the same `fromJson`. Ids: TDLib's message ids
  are Telegram's × 2^20; the app only ever sees Telegram's (`appId`/`tdId`). Chat ids are the same as
  Telethon's. Forum topic ids are Telegram's (General 1, no topic mark). The chat list comes from
  TDLib's own ordered list (`GetChats`, `LoadChats` until enough). Sending waits for TDLib's
  "sent" update and returns the real id. Delete options come from `GetMessageProperties`; reactions to
  choose from from the chat's newest message (top, recent, popular; none in Saved Messages without
  Premium). `Backends.create` gives a Direct account `TdlibBackend`; the chat list now uses it too.
  The connection bar says "Direct".
- **Live events** (`TdlibLive`): TDLib's updates become the server's events (`message`, `edited`,
  `deleted`, `read`, `read_outbox`, `reactions`, `pinned`, `poll`). Only real changes count: TDLib's
  "interaction info" also changes with every view count, so `reactions` goes out only when the
  reactions changed; `read` only when the unread count went down; `read_outbox` only when it moved on.
  `openEvents` is "open" while TDLib is connected, so screens refetch after reconnects as with the server.
- **Media** (step 5, `TdlibMedia`): TDLib downloads into its files folder; the backend hands the bytes
  or a copy to the screens, which keep them in the app's media cache as in Server mode, and then
  TDLib's copy is deleted (`DeleteFile`), so nothing is kept twice and the app's cache limits decide.
  Photos are fitted to 480×854 like the server's; GIF previews only when Telegram's is a picture.
  Sending copies the file into TDLib's folder (`sending/`), TDLib uploads it (progress through
  `UpdateFile`), the copy is deleted once sent. 100 MB limit as on the server.
- **Stickers** (step 6, `TdlibStickers`): every sticker shown is remembered by id (custom emoji also by
  their custom emoji id), so pictures and sending need no second look-up. Pictures are stills: static
  stickers as they are, animated and video ones as Telegram's still preview; with the "Animated" setting
  moving ones (`StickerAnimator`, below). Packs, Recent, Favorites, adding packs, sending as on the
  server; local favourites are kept on the phone per Direct account (`DirectSettings.localStickers`,
  `{id, set_id}`).
- **Animated stickers on the phone** (2026-11-27): `libtgflipanim.so` (1.3 MB), built in WSL by
  `android/stickeranim/build.sh` from rlottie (Lottie/TGS; built without its NEON helpers, whose GNU-style
  assembly the NDK's clang can't assemble), libvpx (VP9 decoder; NDK 23's GNU assembler, the last NDK with
  one) and libwebp, with our `stickeranim/src/tgflip_anim.cpp`: a port of `modules/animated` (FPS 20,
  4 s, quality 70, merged repeats, the size budget and slower rates), plus a small WebM reader that finds
  each frame's transparency (BlockAdditional id 1, a second VP9 stream, decoded on a second thread).
  Output: the same animated WebP the server sends, so the screens and their cache file names are unchanged.
  Differences from the server, measured on the Kyocera: WebP method 2 (4 took twice as long for ~6%
  smaller files), and an own box filter for scaling (libwebp's rescaler took 1.6 of a video sticker's 2 s):
  video stickers 3.2 s -> 1.1 s at 144 px, Lotties about 1-1.5 s; at most two conversions at once.
  `StickerAnimator.kt` (debug) loads it; `TdlibBackend.getSticker(animated = true)` uses it and falls
  back to the still; `DirectMode.animatesStickers` lets Settings choose Animated without a server.
  Checked on the PC against the server module with the same inputs (sizes, frames, timings to the ms,
  transparency) by a test program that includes the .cpp; fresh clones run build.sh once (libs/ is
  git-ignored), after TDLib's build.sh (it uses that NDK).
- **Background prep and one sticker cache** (2026-11-27, both modes): Settings > Media and Cache > "Get
  stickers ready in advance: Off / All my packs / Chosen packs" (+ a pack checklist; Recent and
  Favorites always) runs `StickerPrefetch` while the app is open, so stickers show at once later. Stickers
  are one cache folder for every account now (`MediaCache.folder("stickers")`: ids are the same in
  every account), so what Server mode fetched serves a Direct account too.
- **Small gaps closed** (2026-11-27): a forum's unread is the sum of its topics' (Telegram's own forum
  counter is stale, as the server found); a topic read on another device sends `read` (from
  `UpdateForumTopic`), which Server mode can't; a GIF whose preview is a video gets that video's first frame
  (or the GIF's own, up to 10 MB) as its still picture.
- **Incoming calls and Under the hood** (2026-11-27): `UpdateCall` becomes `call_ringing`/`call_ended`
  like the server's, so the call alert shows; Under the hood on a Direct account says there is no server
  and shows only the phone's own tools.
- **Bugs found on the way**: the chat list froze when every TDLib view-count change became a reactions
  event (fixed as above; the chat list now also refreshes at most once a second for any backend);
  and `LiveConnection` called its own `onEvent` forever on the main thread since step 1, which hit
  Server mode too (released as the 1.9.1 hotfix). How they were found: the phone's "not responding"
  reports (`adb bugreport`, `FS/data/anr/`) and `am_kill ... excessive cpu` in its log.

## Storage (owner, 2026-11-13)
- TDLib's **database** (chats, messages, settings; small, written all the time) stays in phone memory:
  a removed card must not damage it.
- Its **files** (photos, videos, voice, stickers, documents: the big part) go where the user chooses:
  phone or SD card (the app's own folder on the card, `getExternalFilesDirs`, no permission needed).
  A missing card falls back to phone memory with a note. The same choice can later hold Server mode's
  media cache too.
- As built (step 5): TDLib's copy of a file is deleted once the app has its own, so the app's existing
  cache settings decide what stays, as in Server mode. TDLib's files folder only holds files on their
  way in or out.
- Installing the app itself on the SD card: only if the app ever grows past about 60 MB (not expected).

## Not available in Direct mode (by nature)
Modules, Maintenance mode, the server cache, shared servers and admins, Live logs, Messages from the
server, hosted themes, local favourites
kept on the server (Direct mode keeps its own on the phone), Mockgram demo accounts.

## Risks and things to check
- Weak phone: TDLib is the C++ library the official Telegram X app uses, so it should be fine; its
  database lives on the phone.
- The Telegram login lives on the phone instead of the PC.
- api_id/api_hash: users enter their own; never ship the owner's in a public APK.
- Testing: the login needs the owner's phone number and code, so Direct mode is tested by the owner
  on the phone; step 1 can be checked fully on the PC.
