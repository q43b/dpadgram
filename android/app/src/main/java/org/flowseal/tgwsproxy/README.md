# tg-ws-proxy core (third-party, MIT)

The `proxy/` package is copied unchanged from ihtfw/tg-ws-proxy-android
(https://github.com/ihtfw/tg-ws-proxy-android, commit 9603b85b3dcc3c6aa91947e12b9764beb7c1219d,
2026-11-16), a Kotlin port of Flowseal/tg-ws-proxy (https://github.com/Flowseal/tg-ws-proxy).
MIT license: see LICENSE next to this file. Left out: its update checker (`UpdateCheck.kt`) and
the app around it (Compose screens, service).

Changed here (marked "Dpadgram" in the code): `WsPool.connectNow`, used by `ProxyServer` on a pool
miss, so a connection that comes while the pool is still filling opens its own WebSocket instead
of going straight to the fallbacks (which hung for minutes where Cloudflare and TCP are blocked).
And `proxy/SplitHello.kt` (2026-12-03, for MTS mobile data): `SplitHelloSocket` splits the TLS
ClientHello of every Cloudflare relay connection (`RawWebSocket.connect`, the H2 OkHttp client)
and `CfAddress` reaches the relays at a big Cloudflare site's address that passes a download check (used in `Bridge`,
`CfWorkerPool`, `CfH2Transport`); `CfAddress.forget()` makes the next connection check again (TG
Flip calls it when the network comes back or changes). Keep these when updating.

Dpadgram runs it inside the app for Direct mode accounts that choose "tg-ws-proxy"
(`com.q43b.tgflip.WsProxy`): a local MTProto proxy on 127.0.0.1 that TDLib connects to, and which
carries the traffic to Telegram over WebSocket. To update it, copy the newer `proxy/` folder over
this one and note the commit here.
