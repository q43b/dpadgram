# Calls (plan, 2026-12-04)

Voice calls in TG Flip, before 2.0. The owner can't make Telegram calls at home (Russia has
restricted them since August 2025), but other keitai owners elsewhere can, so calls are built
for them, and tested as far as we can here.

## What a call is made of

- **Signalling** (ringing, accepting, declining, hanging up, the keys): TDLib does it, over the
  same MTProto connection as everything else, so it works through the built-in proxy. Today the
  app already sees `UpdateCall` (the "Answer on another device" pop-up, missed-call notifications).
- **Audio**: not in TDLib. TDLib hands over what a call needs once both sides agreed
  (`CallStateReady`: protocol versions, servers, encryption key, the four emoji, `allow_p2p`,
  config), and a separate library carries the voice: Telegram's **tgcalls** (on WebRTC,
  `tg_owt`). It speaks UDP to Telegram's relay servers or straight to the other phone (P2P), never
  through MTProto, so no MTProto proxy (and not the built-in tg-ws-proxy) can carry it.

## Decisions

- **Direct accounts only.** In Server mode the PC would have to relay the voice both ways over the
  WebSocket; slow and complicated. Server accounts keep "Answer on another device" (maybe a
  Decline later: `phone.DiscardCall` from the server is cheap).
- **tgcalls, not libtgvoip.** libtgvoip is lighter and public domain, but it's the old protocol
  (2.4.4); whether today's apps still accept it can't be checked here. tgcalls is what every
  current Telegram app speaks. License: tgcalls is LGPL-3.0, tg_owt BSD; both stay separate .so
  files we build from source (users could swap them), with their licenses next to them. We write our
  own small JNI glue (Telegram Android's Java side is GPLv2, so we don't copy it).
- **Voice only.** No video calls (the flip phone has no front camera), no group calls / voice
  chats for now.
- **No vibration** (owner). An incoming call rings with the phone's ringtone, in the "Incoming calls"
  channel that exists already.
- Dev builds only, like all of Direct mode until 2.0.

## Keys (proposal)

| Screen | OK / CALL | F1 | F2 | Back | Volume |
|---|---|---|---|---|---|
| Incoming | Answer | Decline | | Decline | |
| In a call | | Hang up | Menu: Mute, Speaker, Show the key emoji | asks: End the call / Back to the app (the call goes on; a bar in the chat list returns to it) | call volume |
| Private chat | CALL key: call this person | | | | |

Also "☎ Call" in a person's profile and on call lines in chats ("☎ Call back").

## Steps

0. **A test bench: none.** Two official apps on the home Wi-Fi with peer-to-peer on for everybody
   still hang at "Connecting" (owner, 2026-12-04), so the audio is built without testing it here.
1. **Signalling and screens** (works whatever the network does). `CallActivity` (incoming,
   outgoing, in a call: name, photo, state "Requesting… / Ringing… / Exchanging keys… /
   Connecting… / 0:12 / Call ended: busy"), the four key emoji, Decline, Hang up, the CALL key and
   the Call rows; `Calls` behind `DirectMode` (createCall, acceptCall, discardCall,
   sendCallSignalingData). The incoming pop-up becomes this screen. Without audio, Answer stays
   greyed with "Calls need the audio part (coming)".
2. **Build tgcalls** for armeabi-v7a in WSL (`android/tgcalls/build.sh` after TDLib's, output
   git-ignored like TDLib's), plus our JNI glue. Measure the APK growth (guess: 8-15 MB) and
   whether the MT6761 keeps up (CPU while talking).
3. **Audio in calls**: start tgcalls on `CallStateReady`, pass signalling data both ways
   (`UpdateNewCallSignalingData` / `sendCallSignalingData`), microphone permission, a foreground
   service of type `phoneCall`/`microphone` so the call goes on with the flip closed or the screen off,
   audio focus, earpiece by default and Speaker, Mute, volume keys, ringtone. End: duration in
   `discardCall`.
4. **Testing**: a keitai owner abroad with a dev build.
   Things that can't be checked here are listed in the release notes as untested.

Later, maybe: a Recent calls list, Bluetooth headsets, rating calls, Server-mode Decline.

## How it is built (step 1, 2026-12-04)

- `Calls` (debug): fed every TDLib update from `Tdlib.start`, keeps the one call that matters (a second
  call while one goes on is left to TDLib, which answers it busy), opens `CallActivity` when a new call
  starts (mine or ringing for me), `start` (CreateCall), `accept` (AcceptCall; off while `CAN_ANSWER` is
  false), `hangUp` (DiscardCall with the talking time), and an "In a call with X" notification while
  a call goes on and its screen is closed. `PROTOCOL` offers today's official versions until tgcalls says
  its own.
- `CallActivity` (debug): photo, name, state line, the four emoji once Ready, a hint line, soft key
  F1 Decline / Hang up; Back declines a ringing call, asks during one, closes after; closes itself
  2.5 s after the end. Over the lock screen. The ringing notification (`TdlibNotifications`) opens it
  as a full-screen intent.
- The call bar (owner's idea): `call_bar.xml` + `CallBar.kt` `followsCall`, under the connection bar of
  the chat list and topics and under a chat's header: "☎ In a call with Anna · 0:12" (green, the
  palette's `connected`) while a call is being made or goes on; OK or a tap returns to the call screen.
  D-pad: list's first row Up -> call bar -> Up -> connection bar; Down goes back. Text from
  `DirectMode.callLine`.
- `TdlibLive` no longer sends `call_ringing`/`call_ended` (the server still does): a Direct account
  has the call screen instead of `IncomingCallAlert`.
- Main app: `Calling` (DirectMode.kt; `available` = a Direct account in a dev build) behind the CALL
  key in a private chat, "☎ Call back" on call lines (the message menu's media slot; OK on the line in
  the reader) and "☎ Call" in a person's profile (not bots).

## Owner's answers (2026-12-04)

- The LAN test didn't connect: no test bench.
- Back during a call asks "End the call" / "Back to the app"; Back on an incoming call declines it.
- Answer works with both OK and CALL.

## How it is built (steps 2-3, voice, 2026-12-04)

- `android/tgcalls/build.sh` (WSL Debian, after TDLib's build.sh, whose SDK it uses): a sparse, shallow checkout of Telegram Android at a fixed commit (`TGA_COMMIT`) in `~/tga`, only its native folder, its WebRTC Java module and the submodules a call needs (tgcalls, WebRTC M159, absl, libyuv, opus, BoringSSL, libsrtp, sframe, libvpx, dav1d, ffmpeg, td, openh264); NDK 27.2 (installed if missing); armeabi-v7a, API 24, c++_static. Builds gently: `nice -n 19` and 4 jobs (`JOBS=16 bash build.sh` for speed; the owner's music stuttered at full speed). First run downloads ~700 MB and takes long; later runs rebuild only what changed.
- CMake (`android/tgcalls/CMakeLists.txt`) uses a folder of links to Telegram's native folder, so their `voip/CMakeLists.txt` source lists work unchanged; Telegram's own glue (`voip/*.cpp`, `voip/broadcast/`, GPL) is filtered out of `voipandroid`, leaving tgcalls (LGPL-3.0), WebRTC (BSD), their prebuilt codec/BoringSSL archives, and our glue `android/tgcalls/src/tgflip_calls.cpp`. cpufeatures is defined by hand (WSL's cmake lacks `android_ndk_import_module_cpufeatures`).
- Output (git-ignored): `android/tgcalls/libs/armeabi-v7a/libtgflipcalls.so` (18 MB stripped) and `android/tgcalls/java/` (WebRTC's `org.webrtc` and `org.jni_zero` Java, plus WebRTC's and tgcalls' licenses). Dev builds pick both up (`sourceSets` debug); the app's Java level is 17 (WebRTC's Java needs it). Dev APK 29 -> 47 MB; release builds have none of it.
- Glue: registers `InstanceV2Impl` (7.0.0-9.0.0) and `InstanceV2ReferenceImpl` (10.0.0, 11.0.0), the versions the official apps offer, which `Calls.PROTOCOL` sends to TDLib. TDLib's servers are mapped as Telegram Desktop maps them: a reflector = a UDP relay endpoint (its 16-byte peer tag) plus a TURN server with login "reflector" and the tag in hex as password, numbered 1, 2, ... in id order; a WebRTC server = STUN and/or TURN. The audio is WebRTC's `JavaAudioDeviceModule` (voice-communication mic, hardware echo cancelling and noise suppression), made native with `getNative(environment)` (M159), wrapped in `SafeAudioDevice`, which answers the calls the SDK module leaves unimplemented (device names and selection, mic volume, mute, AGC).
- `CallEngine.kt` (debug): loads the library on the first call (`available`, logs "Call library loaded: <versions>, layer N" under the tag `TGFlipCalls`), starts tgcalls at `CallStateReady`, passes signalling both ways (`SendCallSignalingData` / `UpdateNewCallSignalingData`), mute, and reports states (`ESTABLISHED` starts the call timer; `FAILED` hangs up as disconnected). Audio: `MODE_IN_COMMUNICATION`, audio focus, restored afterwards. tgcalls' own log of the last call: `files/calls/last_call.log`. `CallService`: a foreground service (type microphone) while the voice part runs, so the mic keeps working when the screen is left.
- Not tested: calls don't connect on the owner's network (Russia). A tester abroad is needed.
