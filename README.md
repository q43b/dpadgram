# dpadgram

Dpadgram, an unofficial Telegram client for keypad phones. It uses the Telegram API and is part of the Telegram ecosystem, but it isn't made or endorsed by Telegram.

A personal, study-oriented project: use Telegram on an Android 10 flip phone with a d-pad, in a region where Telegram is blocked. The app can talk to Telegram itself (Direct mode, through a proxy built into the app), or through a Python server on my own PC (Server mode). Important: vibecoded with Claude!

Built step by step as a way to learn Git/GitHub, async Python, APIs, authentication, WebSockets, Android and Kotlin, and UI design under hardware constraints.

## Screenshots

| Chat list | A chat |
|---|---|
| ![Chat list](docs/screenshots/app-chat-list.png) | ![A chat](docs/screenshots/app-chat.png) |

Taken on the Kyocera flip phone with 2.0 "Plasma" in its default look: the Slate theme, dark, chat bubbles and 70% UI size. The chats are made up: they come from Mockgram, a server module that plays a pretend Telegram for demo accounts, so no real conversations are shown.

## Features

What the app (2.0 "Plasma") does:

- **Two ways to reach Telegram:** **Direct mode** talks to Telegram itself through TDLib (Telegram's own library), with no PC needed, through an MTProto or SOCKS5 proxy (save several and switch) or a built-in [tg-ws-proxy](https://github.com/Flowseal/tg-ws-proxy); on a Russian mobile network that blocks Telegram, the built-in proxy gets through by splitting its TLS hello and reaching Cloudflare through an address range the filter leaves alone. **Server mode** goes through a Dpadgram server on a home PC
- **Chats:** the chat list with profile photos, unread counts and a preview of the newest message ("typing…" and drafts too); Telegram's archive; muting; search across chats and messages, contacts, public groups and channels; folders of your own (with a total unread count, and the option to hide their chats from the main list); forum groups as a topic list; offline reading of the last chats and messages
- **Messages:** read and send, reply (with a quote of the original), edit, forward, delete (only the options Telegram allows), react, pin and unpin, drafts shared with your other devices, links and @mentions that open in the app, ✓✓ when the other person has read your message, "Request reads" in small groups, online status and "typing…"
- **A chat screen in three styles:** a tidy list, bubbles, or an inbox that opens one message at a time; day separators and a pinned message bar
- **Media:** photos (full screen with zoom, move and rotate; download the original), videos and round video messages, voice messages (play and record), files (open them or save them to the phone or the SD card, send any file), GIFs that play while their message is highlighted, polls and quizzes with voting, shared contacts and places. Media is sent optimized for a slow connection or as the original, your choice
- **Stickers:** pictures in the chat, still or moving (made on the phone in Direct mode; in Server mode the server's Animated stickers module makes them), a sticker picker with your recent, favorite and installed packs, local favourites with no limit, your own descriptions for data saver mode; custom emoji as small pictures in text and reactions
- **People and groups:** profiles with bio and status, group info with members, joining public groups and channels and invite links, leaving, blocking
- **Made for a keypad phone:** everything works with the d-pad, OK, Back and the two soft keys; menus are 3×3 grids shaped like the keypad, so the number keys pick; soft key labels appear in the phone's own boxes on Japanese NextFP flip phones like the Kyocera; lists wrap around; quick phrases for slow keypad typing
- **Notifications** (Direct mode, off by default): the app stays connected in the background, with no Google services needed
- **Looks:** six built-in themes (Slate by default, Pixel, Classic, Terminal, Sketchbook, Moe), your own colors for any theme, light and dark, a UI size setting, and Moe mode: your own pictures behind every screen
- **Several accounts:** in the app (Direct and Server accounts side by side, switch between them) and on the server (one server for several people, each with their own token, chats and caches)
- **Server:** a packaged Windows server with a Maintenance mode for accounts, updates (it updates itself from GitHub and can roll back) and optional modules (animated stickers, themes to download, a live log, and Mockgram, a made-up Telegram for demos)
- **Under the hood:** a developer mode in the app with the connection log, the server's live log, messages from the server, its modules and the phone's saved data

Voice calls (Direct mode) are in the dev build only, offered next to the release: they can't be tested from where I live, since Telegram's voice relays are blocked there.

## Architecture

```mermaid
flowchart LR
    Phone["Flip phone<br/>Android app (Kotlin)"] -- "HTTP + WebSocket<br/>base URL + token" --> Server["Home PC<br/>FastAPI + Telethon"]
    Server -- "MTProto" --> Proxy["MTProxy<br/>(optional)"]
    Proxy --> TG["Telegram"]
    Phone -- "Direct mode<br/>TDLib + proxy" --> TG
```

Inside the app, every screen talks to a `Backend` interface, so the same screens work with TDLib on the phone (Direct mode) or with the server (Server mode). In Server mode the phone and the server only share a **base URL and a token**; how the phone reaches the server is deliberately a separate layer (home Wi-Fi, a VPN, the internet), so it can be swapped without touching app logic.

## Getting it running

Everything is on the [Releases](https://github.com/q43b/dpadgram/releases) page. On first start the app asks how it should reach Telegram: **directly** (Direct mode, nothing else needed) or **through a Dpadgram server** on your PC. You can add more accounts of either kind later in Settings > Accounts.

### Direct mode (just the phone)

1. Download `Dpadgram-<version>.apk` to the phone and install it (allow installing from unknown sources if asked). It needs Android 7 or newer.
2. Get your own API ID and API hash at https://my.telegram.org ("API development tools"), on any device.
3. In the app, choose "Directly from this phone", then fill in the API ID and hash, pick a proxy if Telegram is blocked for you (the built-in tg-ws-proxy needs nothing to fill in), and log in by scanning a QR code with Telegram on another phone or computer (Settings > Devices > Link Desktop Device), then your two-step password if you have one. Logging in with your phone number works too, but Telegram often holds the login code back from apps like this one; if it doesn't come, the code screen switches to a QR code with one key.

**Want voice calls?** `Dpadgram-dev-<version>.apk` is the dev build: a separate app ("Dpadgram (dev)") that installs next to the normal one and also has voice calls. They are untested where it matters (the sound), so treat them as an experiment.

### Server mode (a PC at home)

**The server (Windows):**

1. Get your own API ID and API hash at https://my.telegram.org ("API development tools").
2. Download `tgflip-server-<version>-win64.zip`, unzip it anywhere and double-click `tgflip-server.exe`.
3. The first run asks for the API ID and hash, an MTProxy (only if Telegram is blocked for you; press Enter to skip) and the app token (press Enter to generate one). Then it logs in to Telegram: phone number, the code Telegram sends, and your 2FA password if you have one.
4. If Windows Firewall asks, allow it on private networks.

Later runs just start. Settings and the logins stay next to the exe (`.env`, `accounts.json`, `tg_session*.session`).

**More people on one server:** double-click `Maintenance mode.bat` (or run `tgflip-server.exe --maintenancemode`). Its menu adds an account (that person's phone number, the code Telegram sends them and their 2FA password, typed in on the PC, so the code never crosses the network), then prints the app token for their phone once. It also removes and renames accounts, switches between a private server (your apps may see the live log) and a shared one (only accounts you make admins may), gives or takes admin rights, and sets how long the server keeps the media it fetched for the apps and the most space it may take. Its Update item updates the server itself from GitHub (and can roll back); admin accounts' apps show a dot when a newer version is out. Its Modules item installs, updates, switches on or off and removes modules. Then it starts the server.

> **The phone can't connect although the server started?** Windows probably treats your home Wi-Fi as a "Public" network, where it blocks incoming connections. Set it to Private: Settings > Network & internet > Wi-Fi > (your network) > Network profile type > Private.

**The app:** install the APK as above, choose "Through my Dpadgram server on a PC", and enter your PC's IP address on the home network (e.g. `192.168.1.20`), port `9436`, and the app token. The phone must be on the same Wi-Fi as the PC (routers often have separate 2.4 GHz and 5 GHz networks: pick the PC's). On newer Android versions, allow "Nearby devices" when asked: that's how Android lets apps reach your home network. The 2.0 app needs server 2.0 for search, the archive, muting, drafts and the other new chat features; with an older server it says so.

### Keys

| Key | Chat list | Chat | Elsewhere |
|---|---|---|---|
| Up / Down | Move through chats | Move through messages | Move through lists (they wrap around) |
| OK | Open chat (or topic list) | Message menu, or the media's own action on a media line; the last row writes a message | Choose |
| Right | Open Settings | Group info (groups and channels) | |
| Left | | | Close Settings, a profile, group info or a photo |
| F1 (left soft key) | Search | Mark as read | |
| F2 (right soft key) | Options for the highlighted chat: mute, archive, info, mark read, leave or block… | Menu: send a photo, video, file or voice message, stickers, quick phrases, pinned messages, chat info | |
| 1–9 | | | In 3×3 menus and Settings: pick by number |
| Call | | Voice call (private chats, Direct mode, dev build) | |
| Back | | Cancel a reply or edit, otherwise leave | Go back |

## Building from source

### Server

Needs Python 3.15 (from python.org).

```powershell
git clone https://github.com/q43b/dpadgram.git
cd dpadgram
py -3.15 -m venv venv
.\venv\Scripts\Activate.ps1
pip install -r server\requirements.txt
cd server
python run_server.py
```

`run_server.py` does the same first-run setup as the packaged server. Alternatively, copy `server/.env.example` to `server/.env`, fill it in, and run `uvicorn server:app --host 0.0.0.0 --port 9436` (log in once with `python list_chats.py`).

To build the Windows zip: `pip install -r server\requirements-build.txt`, then `powershell -ExecutionPolicy Bypass -File server\build_server.ps1`. It lands in `dist/`.

### App

Direct mode needs two native libraries built first, in WSL (Debian): `android/tdlib/build.sh` (TDLib) and then `android/stickeranim/build.sh` (moving stickers). Dev builds also need `android/tgcalls/build.sh` (voice calls: Telegram's tgcalls and WebRTC). Their output is git-ignored.

Then open `android/` in Android Studio. **Run** installs a dev build, a separate app called "Dpadgram (dev)", so it sits next to a release install.

Release builds (`gradlew assembleRelease`) are signed with your own key: create one with `keytool`, then copy `android/keystore.properties.example` to `android/keystore.properties` and fill it in. That file and the key are git-ignored. Without them, release builds come out unsigned.

## Project layout

```
android/                   The Android app (Kotlin, Views)
  app/src/main/java/...    Screens (MainActivity, ChatActivity, SettingsActivity, ...), the Backend
                           interface with ApiClient (Server mode) and TdlibBackend (Direct mode),
                           LiveConnection, LocalCache, themes, the built-in tg-ws-proxy
                           (org/flowseal/tgwsproxy, third-party, MIT)
  app/src/debug/java/...   Dev builds only: voice calls, the TDLib test screen
  app/src/main/assets/themes/   The built-in themes
  tdlib/, stickeranim/, tgcalls/   Build scripts for the native libraries
server/
  server.py                Puts the tgflip/ package together (uvicorn server:app)
  tgflip/                  The server: settings, accounts, Telegram connection, message JSON,
                           caches, live updates, routes/ (the HTTP endpoints), updates
  run_server.py            Start script: first-run setup, Telegram login, then the server
  maintenance.py           Maintenance mode (accounts, private/shared, cache, modules, updates)
  module_loader.py         Server modules: loading them, module API 1
  tools/                   check_server.py, check_mockgram.py, build_module.py, run_demo.ps1
  build_server.ps1         Builds the packaged Windows server (PyInstaller)
  packaging/               The README and Maintenance mode.bat inside the server zip
  static/                  The earlier web client, still served at http://<PC>:9436/
modules/                   Server modules' sources: animated, themes_host, logs, mockgram, helloworld
art/                       The app and server icons and make_icons.py
docs/                      Plans, mockups and the screenshots for this README
PROJECT_BRIEF.md           Goals, decisions, milestones
```

## Security notes

- The Telegram session file gives full access to the account. It is git-ignored, never packed into the server zip, and must never be shared.
- Secrets live in `.env` and `accounts.json` (the app tokens), not in code. Each request's token picks its account, and each account's cached media sits in its own folder, so one account never reaches another's data. Token comparison uses `secrets.compare_digest`. The WebSocket token is sent as the first message, not in the URL, so it does not end up in logs.
- Message text is always shown as plain text, never interpreted as HTML.
- On the local network and inside a VPN the app uses plain HTTP; in the "Public internet" connection mode it always uses HTTPS, so the token and messages never cross the open internet readable. The server itself is meant for a trusted network; don't expose it to the internet without HTTPS in front.
- Messages saved for offline reading are kept in the app's private storage and excluded from phone backups. So are Direct mode's Telegram database and login.
- Direct mode uses your own API ID and hash, never shared ones. The built-in proxy only carries Telegram's own encrypted traffic: if it has to go through public relays run by other people, they can't read your messages.
- Release APKs are signed; the signing key and its passwords never enter the repository.

## Design decisions worth noting

- **Native app instead of the phone's browser:** in the browser, the d-pad moved focus two items at a time. The native app handles keys directly. On screens with a text box, the phone's keyboard app swallows OK before the app sees it, so the message list takes OK in `onKeyPreIme`, which runs first.
- **Push plus resync:** the WebSocket only delivers new events, so after a reconnect the app refetches current state instead of trusting what it saw before.
- **Playing by Telegram's rules:** reading, typing and online status work as in Telegram's own apps, as the API terms require; F1 "Mark as read" also marks a chat read without opening it.
- **Resilience behind a flaky proxy:** the MTProxy sometimes leaves the Telegram connection broken (`MTPROTO_CLUSTER_INVALID`). The server reconnects from scratch and retries the request once, and a watchdog checks the connection every two minutes.
- **Forum unread counts:** Telegram's own unread counter for a forum group goes stale, so the server adds up the topics' counts instead.

## Known limitations and roadmap

- **Server mode works on the home network only.** The home connection is behind carrier-grade NAT, and the remote-access options tried (Tailscale, tunnels, a rented server) are blocked or ruled out where I live. Direct mode is the way around this: it needs no PC at all.
- **Voice calls** are in the dev build only, and their sound has never been heard: Telegram's voice relays are blocked where I live.
- **Notifications** keep a connection open in the background (there's no Google push), which costs battery; they're off by default and only for Direct accounts.
- **Voice messages** play and record on Android 10 and newer. Recording round video messages isn't there.
- **Moving stickers** need Android 9 or newer.
- The packaged server is Windows-only.
- Next: a redesigned message menu.

## Credits

- [Telethon](https://github.com/LonamiWebs/Telethon) for the server's Telegram client
- [TDLib](https://github.com/tdlib/td) (Boost Software License), Telegram's own library, for Direct mode
- [tgcalls](https://github.com/TelegramMessenger/tgcalls) (LGPL-3.0) and [WebRTC](https://webrtc.org/) for voice calls in the dev build
- [tg-ws-proxy](https://github.com/Flowseal/tg-ws-proxy) by Flowseal (MIT): its Kotlin port [tg-ws-proxy-android](https://github.com/ihtfw/tg-ws-proxy-android) by ihtfw is built into Direct mode (with my changes, marked in the code); the desktop version is the MTProxy I use with the server
- [OkHttp](https://square.github.io/okhttp/) for HTTP and WebSockets, [Media3](https://developer.android.com/media/media3) for optimizing videos, [ZXing](https://github.com/zxing/zxing) for the login QR code
- [rlottie](https://github.com/Samsung/rlottie), [PyAV](https://github.com/PyAV-Org/PyAV) / [libvpx](https://chromium.googlesource.com/webm/libvpx) and [Pillow](https://python-pillow.org/) / [libwebp](https://chromium.googlesource.com/webm/libwebp) for moving stickers (on the server, and ported to C++ for the phone)
- Fonts in the themes, all under the SIL Open Font License: [Pixelify Sans](https://fonts.google.com/specimen/Pixelify+Sans), [PT Mono](https://fonts.google.com/specimen/PT+Mono), [Neucha](https://fonts.google.com/specimen/Neucha), [Comfortaa](https://fonts.google.com/specimen/Comfortaa) (Moe)
- [PyInstaller](https://pyinstaller.org/) for the packaged server

## License

MIT, see [LICENSE](LICENSE).

## Disclaimer

This is a personal project using my own Telegram account through the official API. It is not affiliated with or endorsed by Telegram.
