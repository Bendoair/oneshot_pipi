# Pipi: peer-to-peer encrypted messaging

A Kotlin monorepo with three modules:

| Module   | What it is                                                                                  |
|----------|---------------------------------------------------------------------------------------------|
| `shared` | Kotlin Multiplatform (JVM + Android) library: wire DTOs, `username#CODE` share codes, crypto |
| `server` | Ktor presence/signaling server with a live dashboard. In-memory only, no database.           |
| `client` | Android app (Kotlin + Jetpack Compose, dark, portrait). Talks to friends directly over QUIC. |

The server only introduces peers to each other. Messages never touch it: once two
friends know each other's public key and current IP, the clients open a direct
QUIC tunnel and exchange end-to-end encrypted frames.

## How it works

```
Client A ──register/heartbeat (signed + candidates)──▶ Server ◀── Client B
Client A ──friend request (username#CODE)─▶ Server ──push──▶ Client B (accept dialog)
Client A ◀──────────── accepted + B's public key ─────────── Server ◀── accept ── Client B
Client A ──tunnel_request──▶ Server ──invite/accept──▶ Client B
Client A ◀──────── tunnel_ready + peer candidates ─────────▶ Client B
Client A ═══════ try direct QUIC (LAN / STUN candidates) ═══════ Client B
        └─ if that fails ─▶ opaque encrypted frames relayed on the presence WebSocket
```

* **Identity**: an Ed25519 signing key plus an X25519 agreement key, generated on
  first launch and stored in Keystore-backed `EncryptedSharedPreferences`.
  The 64-byte public bundle is what the server and friends see.
* **Share code**: `username#85SF69`. The 6-character code is derived from the
  SHA-256 of the public bundle. Usernames are free-form and may repeat; the code
  is what identifies you. Adding someone directly requires both to match.
* **Presence**: clients hold a WebSocket to the server and send a signed
  announce every 10 s (username, public key, advertised ip/port, status, dial
  candidates). Candidates include LAN addresses and a STUN-mapped UDP endpoint
  from the server's helper (`STUN_PORT`, default `3478`). The server rejects
  announces whose signature does not match the key, forgets users after 30 s of
  silence, and issues a bearer token for the REST calls.
* **Friend requests**: online-only. If the target is not registered right now
  the request fails with a clear error. On accept, the server hands each side the
  other's public key and the client stores it locally.
* **Tunnel**: the dialer sends a `tunnel_request` over the presence socket; both
  peers receive `tunnel_ready` with each other's candidates, race short QUIC
  dials ([Kwik](https://github.com/ptrd/kwik)), and if that fails fall back to
  relaying the same newline `ChatFrame` ciphertext over the WebSocket. The first
  frame is always a `HELLO` sealed with `HKDF(X25519(me, friend))`. The peer only
  accepts if that frame decrypts with a key derived from a *stored* friend key,
  so neither the throwaway QUIC TLS cert nor the relay path can impersonate a
  friend: authentication stays end-to-end.
* **Logs**: when a tunnel ends (either side presses End or disconnects) the
  session is appended to a per-friend blob encrypted with a key derived from the
  identity. **Nuke** overwrites and deletes every blob, clears friends and
  regenerates the keys, so old logs are unreadable even if recovered.

## Requirements

* JDK 17 (the Gradle build is pinned to it; a newer JDK as launcher fails with AGP 8.7)
* Android SDK with platform 35 and build-tools 35. Put its path in `local.properties`:

  ```
  sdk.dir=/path/to/android-sdk
  ```

## Build

```bash
# everything that can be verified without a device
./gradlew :shared:jvmTest :server:test :client:assembleDebug

# server runnable distribution
./gradlew :server:installDist
PORT=8080 server/build/install/server/bin/server

# debug APK
ls client/build/outputs/apk/debug/client-debug.apk
```

If `gradlew` picks up the wrong JDK, run with `JAVA_HOME=/path/to/jdk17 ./gradlew ...`
or set `org.gradle.java.home` in `~/.gradle/gradle.properties`.

## Running the server

```bash
PORT=8080 HOST=0.0.0.0 STUN_PORT=3478 server/build/install/server/bin/server
```

* Dashboard: `http://<server>:8080/dashboard` (also at `/`). Shows connected users,
  pending friend requests, counters and a live event log (SSE).
* Health: `GET /health`
* STUN helper: UDP `STUN_PORT` (default `3478`; set `0` to disable). Clients probe
  it to learn their mapped public UDP address.
* API (all require `Authorization: Bearer <token>` from the WebSocket registration):
  * `GET  /api/discover?q=` discoverable online users (no IPs)
  * `POST /api/friends/lookup` `{ "fingerprints": [...] }` online friends with ip/port + candidates
  * `POST /api/friends/request` `{ "toUsername", "toFingerprint" }`
  * `POST /api/friends/respond` `{ "requestId", "accept" }`
* WebSocket `/ws`: client sends `announce`, `tunnel_request`, `tunnel_accept` /
  `tunnel_reject`, `tunnel_frame`, `tunnel_close`; server replies `registered`,
  pushes friend-request events, `tunnel_invite`, `tunnel_ready`, relayed
  `tunnel_frame`, `tunnel_close`, `tunnel_failed`, `error`.

Everything is in memory. Restarting the server drops all presence, pending
requests and relay sessions; clients reconnect and re-register automatically.

## Running the client

Install `client-debug.apk` on two devices. In **Settings**:

1. **Presence server URL**: where the server runs, for example
   `http://203.0.113.10:8080`. The default `http://10.0.2.2:8080` targets a
   server on the host machine when the app runs in an Android emulator.
2. **QUIC listen port (UDP)**: default `4433`. The device binds this port for
   direct tunnels.
3. **Advertised IP / port** (optional): normally leave blank. The app collects
   LAN addresses and a STUN candidate automatically; the server also records the
   TCP-observed address. Set overrides only for a known static or port-forwarded
   endpoint.
4. Set **Visibility** to *Discoverable* to appear in other users' Discover tab,
   or stay *Private* and share your `username#CODE` in person.

Then: **Friends > Discover** to add someone (or paste their code into *Direct add*),
accept the request on the other phone, go to **Friends**, tap **Chat** next to an
online friend, talk, and press **End** to close the tunnel and save the log.
**Chats** lists active tunnels and past encrypted logs per friend.

### Network notes

Connect tries **direct QUIC** first (LAN / advertised / STUN candidates, both
sides may dial), then falls back to an **encrypted WebSocket relay** through the
presence server. Chat payloads stay end-to-end sealed; the server only forwards
opaque frames between two consenting online peers.

* Same Wi-Fi / reachable UDP: expect a direct tunnel (subtitle shows *direct QUIC*).
* Cellular / CGNAT / strict NAT: expect the relay path (*relay (encrypted)*).
* Optional port-forward still helps prefer direct links; it is no longer required
  for chat to work across mobile networks.
* Verify on real devices (`./gradlew :client:assembleDebug`); do not rely on
  emulators for NAT behaviour.

## Project layout

```
shared/src/commonMain/kotlin/com/pipi/shared/
  Api.kt         endpoint paths and timing constants
  Models.kt      DTOs: announce, WS envelopes, REST, chat frames, stored logs
  ShareCode.kt   username#CODE parsing/validation
  Crypto.kt      Ed25519 / X25519 / HKDF / ChaCha20-Poly1305 (BouncyCastle lightweight API)
server/src/main/kotlin/com/pipi/server/
  Application.kt Ktor module, plugins, stale-user reaper, STUN lifecycle
  Presence.kt    in-memory registry, friend-request + relay session state
  Routes.kt      WebSocket + REST (including tunnel signaling)
  StunServer.kt  UDP STUN helper for mapped-address candidates
  Dashboard.kt   HTML dashboard + SSE stream
client/src/main/java/com/pipi/client/
  PipiApp.kt     Application + service graph (AppContainer)
  data/          IdentityStore, SettingsStore, FriendRepository, ChatLogStore
  net/           ServerApi (REST), PresenceClient (WS + heartbeat + tunnel send)
  p2p/           QuicTunnelManager, ChatSession, ChatTransport, EndpointDiscovery,
                 TransportCert, TunnelService
  ui/            Compose screens: Chats, Friends (Friends/Discover), Settings, Chat
client/src/main/java/tech/kwik/core/util/MemoryWatcher.java
                 no-op replacement for a JMX-only Kwik class (see client/build.gradle.kts)
```

## Known limitations

* Direct QUIC across dual CGNAT is best-effort; the relay fallback covers those
  cases (see *Network notes*). Classic ICE/TURN is not used.
* Relayed frames transit the presence server as ciphertext only; the server is
  still a availability dependency while a relay session is open.
* No offline delivery of messages or friend requests; both sides must be online.
* One active tunnel per friend; a second incoming connection from the same
  friend while one is open is refused.
* The server is plain HTTP/WS. Put it behind a TLS terminator for production and
  switch the client to `https://`.
