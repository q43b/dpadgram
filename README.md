# Telegram Flip Client

A personal, study-oriented project: use Telegram on an Android 10 flip phone with a d-pad, in a region where Telegram is blocked. A Python server on my own PC talks to Telegram, and a native Android app on the phone talks to that server. Important: vibecoded with Claude!

Built step by step as a way to learn Git/GitHub, async Python, APIs, authentication, WebSockets, Android and Kotlin, and UI design under hardware constraints.

## Screenshots

| Chat list | A chat |
|---|---|
| ![Chat list](docs/screenshots/app-chat-list.png) | ![A chat](docs/screenshots/app-chat.png) |

Taken on the Kyocera flip phone with the upcoming 2.0 and its default Slate theme. The chats are made up: they come from Mockgram, a server module that plays a pretend Telegram for demo accounts, so no real conversations are shown.

## Features

What the released app (1.9.1) does:

- **Chats:** the chat list with profile photos, unread counts and a preview of the newest message; folders of your own (with a total unread count, and the option to hide their chats from the main list); forum groups as a topic list; offline reading of the last chats and messages
- **Messages:** read and send, reply (with a quote of the original), edit, forward, delete (only the options Telegram allows), react, pin and unpin, "Go to original" for replies, ✓✓ when the other person has read your message, "Request reads" in small groups
- **Media:** photos (full screen with zoom, move and rotate; download the original), videos and round video messages, voice messages (play and record), files (download into the phone's Downloads, send any file), GIFs that play while their message is highlighted, polls and quizzes with voting. Media is sent optimized for a slow connection or as the original, your choice
- **Stickers:** pictures in the chat, still or moving (moving ones need the server's Animated stickers module), a sticker picker with your recent, favorite and installed packs, local favourites with no limit, your own descriptions for data saver mode; custom emoji as small pictures in text and reactions
- **Made for a keypad phone:** everything works with the d-pad, OK, Back and the two soft keys; soft key labels appear in the phone's own boxes on Japanese NextFP flip phones like the Kyocera; lists wrap around; "Mark as read" is a deliberate key press, so read receipts are never sent by accident; quick phrases for slow keypad typing
- **Looks:** themes (installed from a file or from the server), light and dark, a UI size setting
- **Several accounts:** in the app (switch between saved accounts) and on the server (one server for several people, each with their own token, chats and caches)
- **Server:** a packaged Windows server with a Maintenance mode for accounts, updates (it updates itself from GitHub and can roll back) and optional modules (animated stickers, themes to download, a live log, and Mockgram, a made-up Telegram for demos)
- **Under the hood:** a developer mode in the app with the server's live log, messages from the server, its modules and the phone's saved data

Coming in 2.0 (in the dev builds now):

- **Direct mode:** the app talks to Telegram itself, without the PC, through TDLib (Telegram's own library), with MTProto and SOCKS5 proxies and a built-in [tg-ws-proxy](https://github.com/Flowseal/tg-ws-proxy). On a Russian mobile network that blocks Telegram, the built-in proxy gets through by splitting its TLS hello and reaching Cloudflare through an address range the filter leaves alone
- **A new chat screen:** three styles (a tidy list, bubbles, an inbox), day separators, one header line, a pinned message bar
- **Menus shaped like the keypad:** 3×3 menus where the number keys pick, and Settings in six numbered groups
- **Slate,** a calmer default theme, with every theme built in, and your own colors for any theme

## Architecture

```mermaid
flowchart LR
    Phone["Flip phone<br/>Android app (Kotlin)"] -- "HTTP + WebSocket<br/>base URL + token" --> Server["Home PC<br/>FastAPI + Telethon"]
    Server -- "MTProto" --> Proxy["MTProxy<br/>(optional)"]
    Proxy --> TG["Telegram"]
    Phone -. "Direct mode (2.0)<br/>TDLib + proxy" .-> TG
```

In Server mode the phone and the server only share a **base URL and a token**. How the phone reaches the server is deliberately a separate layer (the app's connection modes), so it can be swapped without touching app logic. Inside the app, every screen talks to a `Backend` interface, so the same screens work with the server or, in Direct mode, with TDLib on the phone.

## Getting it running

Both downloads are on the [Releases](https://github.com/q43b/telegram-flip-client/releases) page.

### 1. The server (Windows)

1. Get your own API ID and API hash at https://my.telegram.org ("API development tools").
2. Download `tgflip-server-<version>-win64.zip`, unzip it anywhere and double-click `tgflip-server.exe`.
3. The first run asks for the API ID and hash, an MTProxy (only if Telegram is blocked for you; press Enter to skip) and the app token (press Enter to generate one). Then it logs in to Telegram: phone number, the code Telegram sends, and your 2FA password if you have one.
4. If Windows Firewall asks, allow it on private networks.

Later runs just start. Settings and the logins stay next to the exe (`.env`, `accounts.json`, `tg_session*.session`).

**More people on one server:** double-click `Maintenance mode.bat` (or run `tgflip-server.exe --maintenancemode`). Its menu adds an account (that person's phone number, the code Telegram sends them and their 2FA password, typed in on the PC, so the code never crosses the network), then prints the app token for their phone once. It also removes and renames accounts, switches between a private server (your apps may see the live log) and a shared one (only accounts you make admins may), gives or takes admin rights, and sets how long the server keeps the media it fetched for the apps (forever, some days since last used, or not at all) and the most space it may take, shared equally by the accounts. Its Update item updates the server itself: it finds a newer version on GitHub (pre-releases only if you say so), downloads and checks it, swaps it in and keeps the old one for rolling back; admin accounts' apps show a dot when a newer version is out. Its Modules item installs a module from its zip (and finds newer versions of installed ones) (downloaded from the module's own release; its `.sha256` next to it is checked first), switches modules on or off and removes them. Then it starts the server.

> **The phone can't connect although the server started?** Windows probably treats your home Wi-Fi as a "Public" network, where it blocks incoming connections. Set it to Private: Settings > Network & internet > Wi-Fi > (your network) > Network profile type > Private.

### 2. The app (Android 7 or newer)

1. Download `TG-Flip-<version>.apk` to the phone and install it (allow installing from unknown sources if asked).
2. On first start, enter the server: your PC's IP address on the home network (e.g. `192.168.1.20`), port `9436`, and the app token. The phone must be on the same Wi-Fi as the PC (routers often have separate 2.4 GHz and 5 GHz networks: pick the PC's). On newer Android versions, allow "Nearby devices" when asked: that's how Android lets apps reach your home network.

### Keys

| Key | Chat list | Chat | Elsewhere |
|---|---|---|---|
| Up / Down | Move through chats | Move through messages | Move through lists (they wrap around) |
| OK | Open chat (or topic list) | Message menu, or the media's own action on a media line; in the text box: send | Choose |
| Right | Open Settings | Group info (groups and channels) | |
| Left | | | Close Settings, a profile, group info or a photo |
| F1 (left soft key) | | Mark as read | |
| F2 (right soft key) | Open a forum's General topic | Menu: quick phrases, stickers, send a photo, video or file, record a voice message, pinned messages | |
| 1–9 | | | In 2.0's 3×3 menus and Settings: pick by number |
| Back | | Cancel a reply or edit, otherwise leave | Go back |

## Building from source

### Server

Needs Python 3.15 (from python.org).

```powershell
git clone https://github.com/q43b/telegram-flip-client.git
cd telegram-flip-client
py -3.15 -m venv venv
.\venv\Scripts\Activate.ps1
pip install -r server\requirements.txt
cd server
python run_server.py
```

`run_server.py` does the same first-run setup as the packaged server. Alternatively, copy `server/.env.example` to `server/.env`, fill it in, and run `uvicorn server:app --host 0.0.0.0 --port 9436` (log in once with `python list_chats.py`).

To build the Windows zip: `pip install -r server\requirements-build.txt`, then `powershell -ExecutionPolicy Bypass -File server\build_server.ps1`. It lands in `dist/`.

### App

Open `android/` in Android Studio. **Run** installs a dev build, a separate app called "TG Flip (dev)", so it sits next to a release install.

Dev builds also carry Direct mode, which needs two native libraries built first, in WSL (Debian): `android/tdlib/build.sh` (TDLib) and then `android/stickeranim/build.sh` (moving stickers). Their output is git-ignored. Release builds don't need them.

Release builds (`gradlew assembleRelease`) are signed with your own key: create one with `keytool`, then copy `android/keystore.properties.example` to `android/keystore.properties` and fill it in. That file and the key are git-ignored. Without them, release builds come out unsigned.

## Project layout

```
android/                   The Android app (Kotlin, Views)
  app/src/main/java/...    Screens (MainActivity, ChatActivity, SettingsActivity, ...), the Backend
                           interface and ApiClient (Server mode), LiveConnection, LocalCache, themes
  app/src/debug/java/...   Direct mode (dev builds only): TDLib backend, login, the built-in
                           tg-ws-proxy (org/flowseal/tgwsproxy, third-party, MIT)
  app/src/main/assets/themes/   The built-in themes
  tdlib/, stickeranim/     Build scripts for Direct mode's native libraries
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
art/                       The app and server icons (pixel art) and make_icons.py
docs/                      Plans, mockups and the screenshots for this README
PROJECT_BRIEF.md           Goals, decisions, milestones
```

## Security notes

- The Telegram session file gives full access to the account. It is git-ignored, never packed into the server zip, and must never be shared.
- Secrets live in `.env` and `accounts.json` (the app tokens), not in code. Each request's token picks its account, and each account's cached media sits in its own folder, so one account never reaches another's data. Token comparison uses `secrets.compare_digest`. The WebSocket token is sent as the first message, not in the URL, so it does not end up in logs.
- Message text is always shown as plain text, never interpreted as HTML.
- On the local network and inside a VPN the app uses plain HTTP; in the "Public internet" connection mode it always uses HTTPS, so the token and messages never cross the open internet readable. The server itself is meant for a trusted network; don't expose it to the internet without HTTPS in front.
- Messages saved for offline reading are kept in the app's private storage and excluded from phone backups.
- Release APKs are signed; the signing key and its passwords never enter the repository.

## Design decisions worth noting

- **Native app instead of the phone's browser:** in the browser, the d-pad moved focus two items at a time. The native app handles keys directly. On screens with a text box, the phone's keyboard app swallows OK before the app sees it, so the message list takes OK in `onKeyPreIme`, which runs first.
- **Push plus resync:** the WebSocket only delivers new events, so after a reconnect the app refetches current state instead of trusting what it saw before.
- **Keeping the user in control:** opening a chat never marks it as read; that is a separate key press, because it sends a read receipt.
- **Resilience behind a flaky proxy:** the MTProxy sometimes leaves the Telegram connection broken (`MTPROTO_CLUSTER_INVALID`). The server reconnects from scratch and retries the request once, and a watchdog checks the connection every two minutes.
- **Forum unread counts:** Telegram's own unread counter for a forum group goes stale, so the server adds up the topics' counts instead.

## Known limitations and roadmap

- **Server mode works on the home network only.** The home connection is behind carrier-grade NAT, and the remote-access options tried (Tailscale, tunnels, a rented server) are blocked or ruled out where I live. The app's VPN and Public modes are ready for when a route exists. Direct mode (2.0) is the way around this: it needs no PC at all.
- **Voice messages** play and record on Android 10 and newer (Settings already has a switch for Android 7–9, for a compatible format that comes later). Recording round video messages isn't there.
- **Moving stickers** need Android 9 or newer, and in Server mode the server's Animated stickers module.
- The packaged server is Windows-only.
- Next: releasing 2.0 (Direct mode, the new chat screen, a new app icon), then a redesigned message menu.

## Credits

- [Telethon](https://github.com/LonamiWebs/Telethon) for the server's Telegram client
- [TDLib](https://github.com/tdlib/td), Telegram's own library, for Direct mode
- [tg-ws-proxy](https://github.com/Flowseal/tg-ws-proxy) by Flowseal (MIT): its Kotlin port [tg-ws-proxy-android](https://github.com/ihtfw/tg-ws-proxy-android) by ihtfw is built into Direct mode (with my changes, marked in the code); the desktop version is the MTProxy I use with the server
- [OkHttp](https://square.github.io/okhttp/) for HTTP and WebSockets, [Media3](https://developer.android.com/media/media3) for optimizing videos, [ZXing](https://github.com/zxing/zxing) for the login QR code
- [rlottie](https://github.com/Samsung/rlottie), [PyAV](https://github.com/PyAV-Org/PyAV) / [libvpx](https://chromium.googlesource.com/webm/libvpx) and [Pillow](https://python-pillow.org/) / [libwebp](https://chromium.googlesource.com/webm/libwebp) for moving stickers
- Fonts in the themes, all under the SIL Open Font License: [Pixelify Sans](https://fonts.google.com/specimen/Pixelify+Sans), [PT Mono](https://fonts.google.com/specimen/PT+Mono), [Neucha](https://fonts.google.com/specimen/Neucha), [Comfortaa](https://fonts.google.com/specimen/Comfortaa)
- [PyInstaller](https://pyinstaller.org/) for the packaged server

## License

MIT, see [LICENSE](LICENSE).

## Disclaimer

This is a personal project using my own Telegram account through the official API. It is not affiliated with or endorsed by Telegram.
