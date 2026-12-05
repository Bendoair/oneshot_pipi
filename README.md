# Pipi

Peer-to-peer encrypted messaging. A presence server introduces friends; chat goes
direct over QUIC (or an encrypted WebSocket relay if that fails). Messages never
touch the server in cleartext.

## Setup

* JDK 17 (Gradle is pinned to it; a newer JDK as launcher fails with AGP 8.7)
* Android SDK with platform 35 and build-tools 35. Put its path in `local.properties`:

  ```
  sdk.dir=/path/to/android-sdk
  ```

Build:

```bash
./gradlew :shared:jvmTest :server:test :client:assembleDebug
./gradlew :server:installDist
```

If `gradlew` picks up the wrong JDK, run with `JAVA_HOME=/path/to/jdk17 ./gradlew ...`
or set `org.gradle.java.home` in `~/.gradle/gradle.properties`.

## Usage

### Server

```bash
PORT=8080 HOST=0.0.0.0 STUN_PORT=3478 server/build/install/server/bin/server
```

* Dashboard: `http://<server>:8080/dashboard`
* Health: `GET /health`
* STUN helper: UDP `STUN_PORT` (default `3478`; set `0` to disable)

Everything is in memory. Restarting drops presence and pending requests; clients
reconnect and re-register automatically.

### Client

Install `client/build/outputs/apk/debug/client-debug.apk` on two devices.

In **Settings**:

1. **Presence server URL** — e.g. `http://203.0.113.10:8080`. Default
   `http://10.0.2.2:8080` targets a host-machine server from an Android emulator.
2. **QUIC listen port (UDP)** — default `4433`.
3. **Advertised IP / port** — leave blank unless you need a static or
   port-forwarded endpoint.
4. **Visibility** — *Discoverable* to appear in Discover, or *Private* and share
   your `username#CODE` in person.

Then:

1. **Friends → Discover** (or paste a code into *Direct add*)
2. Accept the request on the other phone
3. **Friends → Chat** next to an online friend
4. Press **End** to close the tunnel and save the log

**Chats** lists active tunnels and past encrypted logs per friend.

Same Wi-Fi usually gets a direct QUIC tunnel; cellular / strict NAT falls back to
relay. Prefer real devices over emulators when checking NAT behaviour.
