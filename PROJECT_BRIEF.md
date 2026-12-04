# Project Brief: Telegram Client for a Flip Phone

_Keep this file short and current. Update it after each milestone, then commit and sync._

## Goal

Use Telegram on a retro Android 10 flip phone with a d-pad, in a region where Telegram is blocked and mobile internet is restricted. Also the learner's main study project: Git/GitHub, Python, async programming, APIs, auth, security, UI under constraints.

## Learner

- Freshman CS student; university program is math-heavy and weak on programming
- New to repos, GitHub, and vibe coding
- Wants real, demonstrable experience for the job market

## Working rules

- Small milestones; run and test each before moving on
- Explain every generated piece; the learner must be able to explain it in an interview
- Commit after every working step with a clear message
- Never commit secrets: `API_ID`, `API_HASH`, `PROXY_SECRET`, `API_TOKEN`, `.env`, `*.session`
- On errors: read the message first, then share the code, the error, and the expected behavior
- Check for `(venv)` in the PowerShell prompt before running pip

## Architecture

```
Flip phone: native Android app (Kotlin)
   |  Server mode: HTTP + WebSocket, base URL + token   <- "connection layer", swappable
   v
Home PC: FastAPI + Telethon (packaged Windows server, optional modules)
   |  MTProto, optionally through an MTProxy
   v
Telegram

Direct mode (since 2.0): the app talks to Telegram itself through TDLib,
via an MTProto/SOCKS5 proxy or the built-in tg-ws-proxy (Cloudflare relays).
```

- **Server:** Python 3.15, Telethon, FastAPI + uvicorn; the `server/tgflip/` package; several accounts, a Maintenance mode, self-update from GitHub, optional modules (animated stickers, themes, live log, Mockgram for demos)
- **App:** Kotlin with Views; screens talk to a `Backend` interface (`ApiClient` for Server mode, TDLib for Direct mode)
- **Web client:** the first frontend, plain HTML/CSS/JS in `server/static/`, still served but no longer developed
- **Hosting:** the learner's Windows 11 PC

## Connection layer (phone to PC)

- Principle: app and server know only a **base URL** and a **token**. How the URL is reached is a separate layer that can be swapped without touching app logic. Keep the protocol plain HTTP + one WebSocket.
- Now: home Wi-Fi only. Remote access to the PC is shelved (2026-11-05): CGNAT, no real public IPv6, and Tailscale, tunnels and rented servers are blocked or ruled out.
- The way around it is Direct mode (2.0): the phone needs no PC. On MTS mobile data (Dec 2026), where Telegram and the usual proxies are blocked, the built-in tg-ws-proxy gets through by splitting its TLS hello and reaching the Cloudflare relays through an unthrottled Cloudflare address.

## Phone browser constraints (the old web client)

- User agent starts with "Mozilla/5.0"; no optional chaining (`?.`)
- Works: arrow functions, async/await, object spread, fetch, localStorage
- Write new JS in conservative style (`var`, `function`); test on `static/debug.html` first
- Keys: arrows = ArrowUp/Down/Left/Right, OK = Enter, soft keys F1 (112) and F2 (113); back is handled by the browser (F1 also opens the browser menu)
- Known issue: d-pad Up/Down moves focus two items at once in the phone browser (key tester shows one event; happens with our handler removed, so likely browser-native). Deferred to the native app.

## Milestones

- [x] 1. Setup: Python, Git, VS Code, GitHub repo, `.gitignore` first
- [x] 2. Telethon login, list chats, message to Saved Messages
- [x] 3. Live receive: event handler printing messages
- [x] 4. FastAPI wrapper: `GET /chats`, `GET /messages/{chat}`, `POST /send`, token auth
- [x] 5. Minimal web UI: chat list, messages, input
- [x] 6. Phone UI: reachable on LAN, d-pad focus navigation (double-jump deferred)
- [x] 7. WebSocket push for new messages, with token auth
- [x] 8. Polish: unread counts, error handling, README with diagram and screenshots
- [x] 9. Remote access from mobile data: the PC route was ruled out; solved instead by Direct mode (2.0)
- [x] 10. Native Android app (from 0.1.0-alpha, "Solid"), which fixed the d-pad double jump
- [x] 11. Media: photos, videos, voice, stickers, reactions, files, GIFs, polls, pins (0.1.0-beta to 1.9.0)
- [x] 12. Several accounts, Maintenance mode, server modules, self-update ("Almost Liquid", 1.0.0 "Melted")
- [x] 13. Themes, Under the hood, the account switcher (1.2.0 to 1.5.0)
- [x] 14. 2.0 "Plasma": Direct mode, the new chat screen, Slate, keypad-shaped menus, a new app icon, the Settings rework
- [ ] 15. A redesigned message menu
- [ ] 16. Move the server to the old laptop (24/7)

## Current status

2.0.0 "Plasma" is ready to release (app and server): Direct mode in every build, the new chat screen, Slate, 3×3 menus, Settings with an account list, saved proxies. Voice calls stay in the dev build (offered next to the release), since their sound can't be tested from Russia.

## Decisions log

- 2026-11-02: Use tg-ws-proxy (flowseal) as the PC's route to Telegram
- 2026-11-02: No rented servers for the phone-to-PC link; connection layer kept swappable
- 2026-11-02: Defer the d-pad double jump to the native app phase
- 2026-11-05: Remote access to the PC shelved (CGNAT, DPI against Tailscale, rented servers ruled out)
- 2026-11-06: Animated stickers as an optional server module, not built into the server
- 2026-11: Logging moved out of the server into an optional module (1.8.0)
- 2026-11-27: Direct mode (TDLib in the app) and a built-in tg-ws-proxy for 2.0
- 2026-12-03: Get through MTS mobile filtering with a split TLS hello and a borrowed Cloudflare address
- 2026-12-04: 2.0 ships Direct mode in the release build; voice calls only in the dev build, attached to the release

## Notes / decisions log

_(Add dated entries here as the project evolves.)_
Note 1:
- Using flowseals tg-ws-proxy for backends connection to tg servers
Note 2, 3:
- Known issue: on the flip phone's built-in browser, d-pad Up/Down moves focus two items at once (key tester shows one event per press; happens even with the page's key handler removed, so likely browser-native). Deferred to the native Android app phase, where key events can be handled directly.
- Key codes on the phone: arrows = ArrowUp/Down/Left/Right, OK = Enter, F1 (112) and F2 (113) = soft keys, back key handled by the browser.
Note 4:
Home ISP uses CGNAT (confirmed), so no direct inbound access. Remote access deferred; home Wi-Fi only for now. Options for later: ask ISP for a public IP, check IPv6, self-hosted obfuscated VPN.
