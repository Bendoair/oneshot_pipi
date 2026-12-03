package com.pipi.client.net

import android.util.Log
import com.pipi.client.data.IdentityStore
import com.pipi.client.data.SettingsStore
import com.pipi.client.p2p.EndpointDiscovery
import com.pipi.shared.AnnounceDto
import com.pipi.shared.Api
import com.pipi.shared.Crypto
import com.pipi.shared.EndpointDto
import com.pipi.shared.PipiJson
import com.pipi.shared.WsMessage
import io.ktor.client.plugins.websocket.DefaultClientWebSocketSession
import io.ktor.client.plugins.websocket.webSocketSession
import io.ktor.websocket.Frame
import io.ktor.websocket.close
import io.ktor.websocket.readText
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.atomic.AtomicReference

sealed class ConnectionState {
    data object Disconnected : ConnectionState()
    data object Connecting : ConnectionState()
    data class Connected(val observedIp: String) : ConnectionState()
    data class Error(val message: String) : ConnectionState()
}

/**
 * Keeps a WebSocket to the presence server, registers the identity and sends
 * signed heartbeats. Server pushes (friend requests, tunnel signaling) are
 * exposed via [incoming].
 */
class PresenceClient(
    private val scope: CoroutineScope,
    private val identity: IdentityStore,
    private val settings: SettingsStore,
    private val api: ServerApi,
) {
    private val _state = MutableStateFlow<ConnectionState>(ConnectionState.Disconnected)
    val state: StateFlow<ConnectionState> = _state

    private val _incoming = MutableSharedFlow<WsMessage>(extraBufferCapacity = 64)
    val incoming: SharedFlow<WsMessage> = _incoming.asSharedFlow()

    private var loopJob: Job? = null
    private val sessionRef = AtomicReference<DefaultClientWebSocketSession?>(null)
    private var announceSignal = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
    private val sendMutex = Mutex()
    private val candidatesCache = AtomicReference<List<EndpointDto>>(emptyList())

    fun start() {
        if (loopJob?.isActive == true) return
        loopJob = scope.launch { connectLoop() }

        // Re-announce immediately when identity/settings change; reconnect when the server or keys change.
        scope.launch {
            combine(identity.snapshot, settings.settings) { id, s -> Triple(id.generation, s.serverUrl, s.quicPort) to id }
                .distinctUntilChanged { a, b -> a.first == b.first }
                .drop(1)
                .collect { reconnect() }
        }
        scope.launch {
            combine(identity.snapshot, settings.settings) { id, s ->
                listOf(id.username, id.status.name, s.advertisedHost, s.effectiveAdvertisedPort.toString())
            }
                .distinctUntilChanged()
                .drop(1)
                .collect { announceSignal.tryEmit(Unit) }
        }
    }

    suspend fun stop() {
        loopJob?.cancelAndJoin()
        loopJob = null
        closeSession("stopped")
        _state.value = ConnectionState.Disconnected
    }

    fun reconnect() {
        scope.launch {
            closeSession("reconnect")
        }
    }

    fun refreshNow() {
        announceSignal.tryEmit(Unit)
    }

    fun currentCandidates(): List<EndpointDto> = candidatesCache.get()

    suspend fun send(msg: WsMessage) {
        val ws = sessionRef.get() ?: throw IllegalStateException("Not connected to presence server")
        sendMutex.withLock {
            ws.send(Frame.Text(PipiJson.encodeToString(WsMessage.serializer(), msg)))
        }
    }

    private suspend fun closeSession(reason: String) {
        val s = sessionRef.getAndSet(null) ?: return
        runCatching { s.close(io.ktor.websocket.CloseReason(io.ktor.websocket.CloseReason.Codes.NORMAL, reason)) }
    }

    private fun refreshCandidates(refreshStun: Boolean): List<EndpointDto> {
        val list = EndpointDiscovery.collect(identity.keys, settings.settings.value, refreshStun = refreshStun)
        candidatesCache.set(list)
        return list
    }

    private fun buildAnnounce(refreshStun: Boolean): AnnounceDto {
        val snap = identity.snapshot.value
        val s = settings.settings.value
        val candidates = refreshCandidates(refreshStun)
        return Crypto.signAnnounce(
            identity.keys,
            AnnounceDto(
                username = snap.username,
                publicKey = snap.publicKeyB64,
                ip = s.advertisedHost,
                port = s.effectiveAdvertisedPort,
                status = snap.status,
                timestamp = System.currentTimeMillis(),
                candidates = candidates,
            ),
        )
    }

    private suspend fun connectLoop() {
        var backoff = 2_000L
        while (scope.isActive) {
            _state.value = ConnectionState.Connecting
            api.setToken(null)
            try {
                val url = settings.settings.value.wsUrl + Api.WS
                val ws = api.http.webSocketSession(url)
                sessionRef.set(ws)
                ws.sendMessage(WsMessage.ClientAnnounce(buildAnnounce(refreshStun = true)))

                val first = withTimeoutOrNull(10_000) { ws.receiveMessage() }
                when (first) {
                    is WsMessage.Registered -> {
                        api.setToken(first.sessionToken)
                        _state.value = ConnectionState.Connected(first.observedIp)
                        backoff = 2_000L
                        Log.i(TAG, "Registered as ${identity.fingerprint} (observed ip ${first.observedIp})")
                    }
                    is WsMessage.Error -> throw IllegalStateException("${first.code}: ${first.message}")
                    null -> throw IllegalStateException("Server did not answer registration")
                    else -> throw IllegalStateException("Unexpected reply ${first::class.simpleName}")
                }

                coroutineScope {
                    val heartbeat = launch {
                        while (isActive) {
                            val fired = withTimeoutOrNull(Api.HEARTBEAT_INTERVAL_MS) { announceSignal.first() }
                            if (fired != null) delay(250) // coalesce rapid edits
                            // Refresh STUN occasionally on the natural heartbeat cadence.
                            val refreshStun = fired == null
                            ws.sendMessage(WsMessage.ClientAnnounce(buildAnnounce(refreshStun = refreshStun)))
                        }
                    }
                    try {
                        while (isActive) {
                            val msg = ws.receiveMessage() ?: break
                            when (msg) {
                                is WsMessage.Error -> {
                                    Log.w(TAG, "Server error ${msg.code}: ${msg.message}")
                                    _incoming.emit(msg)
                                }
                                else -> _incoming.emit(msg)
                            }
                        }
                    } finally {
                        heartbeat.cancel()
                    }
                }
                throw IllegalStateException("Connection closed")
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Throwable) {
                Log.w(TAG, "Presence connection lost: ${e.message}")
                _state.value = ConnectionState.Error(e.message ?: "connection failed")
            } finally {
                api.setToken(null)
                closeSession("loop")
            }
            delay(backoff)
            backoff = (backoff * 2).coerceAtMost(20_000L)
        }
    }

    private suspend fun DefaultClientWebSocketSession.sendMessage(msg: WsMessage) {
        sendMutex.withLock {
            send(Frame.Text(PipiJson.encodeToString(WsMessage.serializer(), msg)))
        }
    }

    /** Returns null when the socket is closed. */
    private suspend fun DefaultClientWebSocketSession.receiveMessage(): WsMessage? {
        while (true) {
            val frame = incoming.receiveCatching().getOrNull() ?: return null
            if (frame !is Frame.Text) continue
            val parsed = runCatching { PipiJson.decodeFromString(WsMessage.serializer(), frame.readText()) }.getOrNull()
            if (parsed != null) return parsed
        }
    }

    companion object {
        private const val TAG = "PresenceClient"
    }
}
