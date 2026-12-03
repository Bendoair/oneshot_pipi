package com.pipi.client.p2p

import android.util.Log
import com.pipi.client.data.ChatLogStore
import com.pipi.client.data.Friend
import com.pipi.client.data.FriendRepository
import com.pipi.client.data.IdentityStore
import com.pipi.client.data.SettingsStore
import com.pipi.client.net.PresenceClient
import com.pipi.shared.Api
import com.pipi.shared.ChatFrame
import com.pipi.shared.ChatKind
import com.pipi.shared.Crypto
import com.pipi.shared.EndpointDto
import com.pipi.shared.EndpointKind
import com.pipi.shared.PipiJson
import com.pipi.shared.WsMessage
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import tech.kwik.agent15.env.PlatformMapping
import tech.kwik.core.QuicClientConnection
import tech.kwik.core.QuicConnection
import tech.kwik.core.QuicStream
import tech.kwik.core.log.NullLogger
import tech.kwik.core.server.ApplicationProtocolConnection
import tech.kwik.core.server.ApplicationProtocolConnectionFactory
import tech.kwik.core.server.ServerConnectionConfig
import tech.kwik.core.server.ServerConnector
import java.time.Duration
import java.util.concurrent.ConcurrentHashMap

sealed class ListenerState {
    data object Stopped : ListenerState()
    data class Listening(val port: Int) : ListenerState()
    data class Failed(val message: String) : ListenerState()
}

class TunnelException(message: String) : Exception(message)

private class PendingDirect(
    val friend: Friend,
    val deferred: CompletableDeferred<ChatSession>,
)

private class PendingRelay(
    val friend: Friend,
    val sessionId: String,
    val transport: RelayChatTransport,
    val initiator: Boolean,
)

/**
 * Owns the QUIC listener, outgoing dials, and relay fallbacks. Every connection
 * is authenticated end-to-end: the first frame must decrypt with the session key
 * derived from the *stored* friend public key, otherwise the peer is dropped.
 */
class QuicTunnelManager(
    private val scope: CoroutineScope,
    private val identity: IdentityStore,
    private val friends: FriendRepository,
    private val chatLogs: ChatLogStore,
    private val settings: SettingsStore,
    private val presence: PresenceClient,
) {
    private val _sessions = MutableStateFlow<Map<String, ChatSession>>(emptyMap())
    /** Active sessions keyed by friend fingerprint. */
    val sessions: StateFlow<Map<String, ChatSession>> = _sessions

    private val _listener = MutableStateFlow<ListenerState>(ListenerState.Stopped)
    val listener: StateFlow<ListenerState> = _listener

    private val _events = MutableSharedFlow<String>(extraBufferCapacity = 16)
    /** Human readable notifications (incoming chat started, chat ended...). */
    val events: SharedFlow<String> = _events.asSharedFlow()

    private var connector: ServerConnector? = null
    private var listeningPort: Int = -1

    private val pendingDirect = ConcurrentHashMap<String, PendingDirect>()
    private val pendingRelays = ConcurrentHashMap<String, PendingRelay>()
    private val relayTransports = ConcurrentHashMap<String, RelayChatTransport>() // sessionId -> transport
    private val relayBySession = ConcurrentHashMap<String, String>() // sessionId -> friend fp
    private val readyWaiters = ConcurrentHashMap<String, CompletableDeferred<WsMessage.TunnelReady>>()
    private val connectMutex = Mutex()

    init {
        runCatching { PlatformMapping.usePlatformMapping(PlatformMapping.Platform.Android) }
        scope.launch { presence.incoming.collect { onPresenceMessage(it) } }
    }

    // ---------------------------------------------------------------- listener

    private val listenerMutex = Mutex()

    fun startListener() {
        scope.launch(Dispatchers.IO) {
            listenerMutex.withLock {
                val port = settings.settings.value.quicPort
                if (connector != null && listeningPort == port) return@withLock
                stopListenerInternal()
                bindListener(port)
            }
        }
    }

    private fun bindListener(port: Int) {
        try {
            val config = ServerConnectionConfig.builder()
                .maxIdleTimeoutInSeconds(120)
                .maxOpenPeerInitiatedBidirectionalStreams(4)
                .maxOpenPeerInitiatedUnidirectionalStreams(0)
                .retryRequired(false)
                .build()
            val c = ServerConnector.builder()
                .withPort(port)
                .withKeyStore(TransportCert.keyStore(), TransportCert.ALIAS, TransportCert.PASSWORD)
                .withConfiguration(config)
                .withLogger(NullLogger())
                .build()
            c.registerApplicationProtocol(Api.QUIC_ALPN, IncomingFactory())
            c.start()
            connector = c
            listeningPort = port
            _listener.value = ListenerState.Listening(port)
            Log.i(TAG, "QUIC listener on udp/$port")
        } catch (e: Throwable) {
            Log.e(TAG, "Failed to start QUIC listener", e)
            _listener.value = ListenerState.Failed(e.message ?: e::class.java.simpleName)
        }
    }

    fun stopListener() {
        scope.launch(Dispatchers.IO) { listenerMutex.withLock { stopListenerInternal() } }
    }

    private fun stopListenerInternal() {
        connector?.let { runCatching { it.close() } }
        connector = null
        listeningPort = -1
        _listener.value = ListenerState.Stopped
    }

    private inner class IncomingFactory : ApplicationProtocolConnectionFactory {
        override fun maxConcurrentPeerInitiatedBidirectionalStreams(): Int = 4
        override fun maxConcurrentPeerInitiatedUnidirectionalStreams(): Int = 0

        override fun createConnection(protocol: String, connection: QuicConnection): ApplicationProtocolConnection =
            object : ApplicationProtocolConnection {
                override fun acceptPeerInitiatedStream(stream: QuicStream) {
                    scope.launch(Dispatchers.IO) { handleIncoming(connection, stream) }
                }
            }
    }

    private fun readLineRaw(input: java.io.InputStream, max: Int = 16 * 1024): String? {
        val buf = java.io.ByteArrayOutputStream()
        while (true) {
            val b = input.read()
            if (b < 0) return if (buf.size() == 0) null else buf.toString("UTF-8")
            if (b == '\n'.code) return buf.toString("UTF-8")
            buf.write(b)
            if (buf.size() > max) throw TunnelException("handshake frame too large")
        }
    }

    private fun handleIncoming(connection: QuicConnection, stream: QuicStream) {
        try {
            val line = readLineRaw(stream.inputStream) ?: throw TunnelException("peer sent nothing")
            val frame = PipiJson.decodeFromString(ChatFrame.serializer(), line)
            val friend = friends.get(frame.senderFingerprint)
                ?: throw TunnelException("unknown peer ${frame.senderFingerprint}")
            val key = sessionKey(friend)
            val hello = Crypto.openChat(key, frame)
            if (hello == null || hello.kind != ChatKind.HELLO) throw TunnelException("bad handshake from ${friend.shareCode}")
            if (_sessions.value[friend.fingerprint]?.open?.value == true) {
                throw TunnelException("already chatting with ${friend.username}")
            }

            val transport = QuicChatTransport(connection, stream)
            val session = ChatSession(
                friend = friend,
                outbound = false,
                mode = TunnelMode.DIRECT,
                myFingerprint = identity.fingerprint,
                transport = transport,
                key = key,
                onClosed = ::onSessionClosed,
            )
            session.writePayload(ChatKind.HELLO)
            register(session)
            pendingDirect.remove(friend.fingerprint)?.deferred?.complete(session)
            abandonRelay(friend.fingerprint, "direct")
            _events.tryEmit("${friend.username} connected (direct)")
            session.readLoop()
        } catch (e: Exception) {
            Log.w(TAG, "Incoming connection rejected: ${e.message}")
            runCatching { connection.close() }
        }
    }

    // --------------------------------------------------------- orchestration

    private fun onPresenceMessage(msg: WsMessage) {
        when (msg) {
            is WsMessage.TunnelInvite -> scope.launch { handleTunnelInvite(msg) }
            is WsMessage.TunnelReady -> scope.launch { handleTunnelReady(msg) }
            is WsMessage.TunnelFrame -> handleTunnelFrame(msg)
            is WsMessage.TunnelClose -> handleTunnelClose(msg)
            is WsMessage.TunnelFailed -> {
                Log.w(TAG, "Tunnel failed ${msg.code}: ${msg.message}")
                _events.tryEmit("Tunnel failed: ${msg.message}")
                failPendingForFailed(msg)
            }
            else -> Unit
        }
    }

    private suspend fun handleTunnelInvite(msg: WsMessage.TunnelInvite) {
        val friend = friends.get(msg.fromFingerprint)
        if (friend == null) {
            runCatching { presence.send(WsMessage.TunnelReject(msg.requestId, "not a friend")) }
            return
        }
        if (_sessions.value[friend.fingerprint]?.open?.value == true) {
            runCatching { presence.send(WsMessage.TunnelReject(msg.requestId, "already chatting")) }
            return
        }
        pendingDirect.putIfAbsent(friend.fingerprint, PendingDirect(friend, CompletableDeferred()))
        runCatching {
            presence.send(
                WsMessage.TunnelAccept(
                    requestId = msg.requestId,
                    candidates = presence.currentCandidates().ifEmpty {
                        EndpointDiscovery.collect(identity.keys, settings.settings.value)
                    },
                ),
            )
        }.onFailure {
            pendingDirect.remove(friend.fingerprint)
            Log.w(TAG, "Failed to accept tunnel: ${it.message}")
        }
    }

    private suspend fun handleTunnelReady(msg: WsMessage.TunnelReady) {
        val friend = friends.get(msg.peerFingerprint) ?: run {
            runCatching { presence.send(WsMessage.TunnelClose(msg.sessionId, "unknown peer")) }
            return
        }
        val transport = RelayChatTransport(msg.sessionId) { presence.send(it) }
        val pending = PendingRelay(friend, msg.sessionId, transport, msg.initiator)
        pendingRelays[friend.fingerprint] = pending
        relayTransports[msg.sessionId] = transport
        relayBySession[msg.sessionId] = friend.fingerprint
        readyWaiters.remove(friend.fingerprint)?.complete(msg)

        if (!msg.initiator) {
            scope.launch(Dispatchers.IO) {
                runCatching {
                    raceDirectThenRelay(
                        friend = friend,
                        peerCandidates = msg.peerCandidates,
                        transport = transport,
                        outbound = false,
                    )
                }.onFailure { e ->
                    Log.w(TAG, "Callee tunnel setup failed: ${e.message}")
                    abandonRelay(friend.fingerprint, e.message ?: "failed")
                }
            }
        }
    }

    private fun handleTunnelFrame(msg: WsMessage.TunnelFrame) {
        relayTransports[msg.sessionId]?.onRemoteLine(msg.line)
    }

    private fun handleTunnelClose(msg: WsMessage.TunnelClose) {
        val fp = relayBySession.remove(msg.sessionId)
        relayTransports.remove(msg.sessionId)?.onRemoteClosed()
        if (fp != null) pendingRelays.remove(fp)
        if (msg.reason == "direct") return
        val session = fp?.let { _sessions.value[it] }
        if (session != null && session.mode == TunnelMode.RELAY) {
            session.close(msg.reason, sendBye = false)
        }
    }

    private fun failPendingForFailed(msg: WsMessage.TunnelFailed) {
        if (msg.sessionId.isNotBlank()) {
            val fp = relayBySession.remove(msg.sessionId)
            relayTransports.remove(msg.sessionId)?.onRemoteClosed()
            if (fp != null) {
                pendingRelays.remove(fp)
                pendingDirect.remove(fp)?.deferred?.completeExceptionally(TunnelException(msg.message))
                readyWaiters.remove(fp)?.completeExceptionally(TunnelException(msg.message))
            }
        } else {
            // Invite rejected / timed out before a session id existed.
            readyWaiters.entries.toList().forEach { (fp, deferred) ->
                if (!deferred.isCompleted) {
                    readyWaiters.remove(fp)
                    deferred.completeExceptionally(TunnelException(msg.message))
                }
            }
        }
    }

    private fun abandonRelay(friendFingerprint: String, reason: String) {
        val pending = pendingRelays.remove(friendFingerprint) ?: return
        relayBySession.remove(pending.sessionId)
        relayTransports.remove(pending.sessionId)?.onRemoteClosed()
        scope.launch {
            runCatching { presence.send(WsMessage.TunnelClose(pending.sessionId, reason)) }
        }
    }

    /**
     * Initiator entry: request a tunnel, wait for ready, race QUIC candidates,
     * then fall back to the encrypted WS relay.
     */
    suspend fun connect(friend: Friend, fallbackIp: String, fallbackPort: Int): ChatSession =
        withContext(Dispatchers.IO) {
            _sessions.value[friend.fingerprint]?.takeIf { it.open.value }?.let { return@withContext it }
            connectMutex.withLock {
                _sessions.value[friend.fingerprint]?.takeIf { it.open.value }?.let { return@withLock it }

                val candidates = LinkedHashMap<String, EndpointDto>()
                fun put(ep: EndpointDto) {
                    if (ep.host.isBlank() || ep.port !in 1..65535) return
                    candidates.putIfAbsent("${ep.host}:${ep.port}", ep)
                }
                if (fallbackIp.isNotBlank()) {
                    put(EndpointDto(fallbackIp, fallbackPort, EndpointKind.OBSERVED))
                }

                val myCandidates = presence.currentCandidates().ifEmpty {
                    EndpointDiscovery.collect(identity.keys, settings.settings.value)
                }

                val readyDeferred = CompletableDeferred<WsMessage.TunnelReady>()
                readyWaiters[friend.fingerprint] = readyDeferred
                try {
                    presence.send(WsMessage.TunnelRequest(friend.fingerprint, myCandidates))
                    val readyMsg = withTimeout(Api.TUNNEL_INVITE_TIMEOUT_MS) { readyDeferred.await() }
                    readyMsg.peerCandidates.forEach(::put)

                    val pending = pendingRelays[friend.fingerprint]
                        ?: throw TunnelException("Relay session missing after tunnel_ready")

                    raceDirectThenRelay(
                        friend = friend,
                        peerCandidates = candidates.values.toList(),
                        transport = pending.transport,
                        outbound = true,
                    )
                } catch (e: Exception) {
                    readyWaiters.remove(friend.fingerprint)
                    abandonRelay(friend.fingerprint, e.message ?: "failed")
                    throw if (e is TunnelException) e else TunnelException(e.message ?: "Could not connect")
                }
            }
        }

    private suspend fun raceDirectThenRelay(
        friend: Friend,
        peerCandidates: List<EndpointDto>,
        transport: RelayChatTransport,
        outbound: Boolean,
    ): ChatSession {
        _sessions.value[friend.fingerprint]?.takeIf { it.open.value }?.let { return it }

        val directWait = pendingDirect[friend.fingerprint]?.deferred
            ?: CompletableDeferred<ChatSession>().also {
                pendingDirect[friend.fingerprint] = PendingDirect(friend, it)
            }

        val directJob = scope.async(Dispatchers.IO) {
            dialCandidates(friend, peerCandidates)
        }

        val winner: ChatSession? = try {
            withTimeoutOrNull(Api.DIRECT_CONNECT_BUDGET_MS) {
                select {
                    directWait.onAwait { it }
                    directJob.onAwait { it }
                }
            }
        } catch (e: Exception) {
            Log.d(TAG, "Direct race ended: ${e.message}")
            null
        }

        if (winner != null) {
            directJob.cancel()
            pendingDirect.remove(friend.fingerprint)
            abandonRelay(friend.fingerprint, "direct")
            return winner
        }

        directJob.cancel()
        pendingDirect.remove(friend.fingerprint)?.deferred?.cancel()

        return startRelaySession(friend, transport, outbound)
    }

    private suspend fun dialCandidates(friend: Friend, candidates: List<EndpointDto>): ChatSession {
        if (candidates.isEmpty()) throw TunnelException("No dial candidates")
        var lastError: Exception? = null
        for (ep in candidates) {
            _sessions.value[friend.fingerprint]?.takeIf { it.open.value }?.let { return it }
            try {
                return dialOne(friend, ep.host, ep.port)
            } catch (e: Exception) {
                lastError = e
                Log.d(TAG, "Dial ${ep.host}:${ep.port} failed: ${e.message}")
            }
        }
        throw lastError ?: TunnelException("Could not connect to ${friend.username}")
    }

    private suspend fun dialOne(friend: Friend, ip: String, port: Int): ChatSession {
        val key = sessionKey(friend)
        val connection = QuicClientConnection.newBuilder()
            .host(ip)
            .port(port)
            .applicationProtocol(Api.QUIC_ALPN)
            .noServerCertificateCheck()
            .connectTimeout(Duration.ofSeconds(3))
            .maxIdleTimeout(Duration.ofSeconds(120))
            .maxOpenPeerInitiatedBidirectionalStreams(0)
            .logger(NullLogger())
            .build()
        try {
            connection.connect()
            connection.keepAlive(25)
            val stream = connection.createStream(true)
            val quicTransport = QuicChatTransport(connection, stream)
            val session = ChatSession(
                friend = friend,
                outbound = true,
                mode = TunnelMode.DIRECT,
                myFingerprint = identity.fingerprint,
                transport = quicTransport,
                key = key,
                onClosed = ::onSessionClosed,
            )
            session.writePayload(ChatKind.HELLO)

            val replyLine = try {
                withTimeout(5_000) { runInterruptible(Dispatchers.IO) { session.readRawLine() } }
            } catch (e: TimeoutCancellationException) {
                throw TunnelException("${friend.username} did not answer the handshake")
            } ?: throw TunnelException("${friend.username} closed the connection")
            val frame = PipiJson.decodeFromString(ChatFrame.serializer(), replyLine)
            val reply = session.openFrame(frame)
            if (reply == null || reply.kind != ChatKind.HELLO) throw TunnelException("Peer failed authentication")

            register(session)
            abandonRelay(friend.fingerprint, "direct")
            pendingDirect.remove(friend.fingerprint)?.deferred?.complete(session)
            scope.launch(Dispatchers.IO) { session.readLoop() }
            _events.tryEmit("Connected to ${friend.username} (direct)")
            return session
        } catch (e: Exception) {
            runCatching { connection.close() }
            throw if (e is TunnelException) e else TunnelException(e.message ?: "Could not connect to ${friend.username}")
        }
    }

    private suspend fun startRelaySession(
        friend: Friend,
        transport: RelayChatTransport,
        outbound: Boolean,
    ): ChatSession = withContext(Dispatchers.IO) {
        _sessions.value[friend.fingerprint]?.takeIf { it.open.value }?.let { return@withContext it }

        // Keep transport registered for incoming frames during handshake.
        val key = sessionKey(friend)
        val session = ChatSession(
            friend = friend,
            outbound = outbound,
            mode = TunnelMode.RELAY,
            myFingerprint = identity.fingerprint,
            transport = transport,
            key = key,
            onClosed = ::onSessionClosed,
        )

        if (outbound) {
            session.writePayload(ChatKind.HELLO)
            val replyLine = withTimeout(10_000) {
                runInterruptible(Dispatchers.IO) { session.readRawLine() }
            } ?: throw TunnelException("${friend.username} closed the relay")
            val frame = PipiJson.decodeFromString(ChatFrame.serializer(), replyLine)
            val reply = session.openFrame(frame)
            if (reply == null || reply.kind != ChatKind.HELLO) throw TunnelException("Peer failed authentication")
            register(session)
            scope.launch(Dispatchers.IO) { session.readLoop() }
        } else {
            val line = withTimeout(15_000) {
                runInterruptible(Dispatchers.IO) { session.readRawLine() }
            } ?: throw TunnelException("relay closed before handshake")
            val frame = PipiJson.decodeFromString(ChatFrame.serializer(), line)
            val hello = session.openFrame(frame)
            if (hello == null || hello.kind != ChatKind.HELLO) throw TunnelException("bad relay handshake")
            session.writePayload(ChatKind.HELLO)
            register(session)
            scope.launch(Dispatchers.IO) { session.readLoop() }
        }

        _events.tryEmit("Connected to ${friend.username} (relay)")
        session
    }

    // --------------------------------------------------------------- lifecycle

    fun end(fingerprint: String) {
        _sessions.value[fingerprint]?.close("You ended the chat")
        abandonRelay(fingerprint, "ended")
    }

    fun closeAll(saveLogs: Boolean) {
        val all = _sessions.value.values.toList()
        if (!saveLogs) suppressSave.addAll(all.map { it.friend.fingerprint })
        all.forEach { it.close("closed") }
        _sessions.value = emptyMap()
        pendingRelays.keys.toList().forEach { abandonRelay(it, "closed") }
        pendingDirect.clear()
        readyWaiters.clear()
    }

    private val suppressSave = java.util.Collections.synchronizedSet(HashSet<String>())

    private fun register(session: ChatSession) {
        _sessions.update { it + (session.friend.fingerprint to session) }
    }

    private fun onSessionClosed(session: ChatSession, reason: String) {
        _sessions.update { current ->
            if (current[session.friend.fingerprint] === session) current - session.friend.fingerprint else current
        }
        abandonRelay(session.friend.fingerprint, reason)
        val skip = suppressSave.remove(session.friend.fingerprint)
        scope.launch {
            if (!skip) {
                runCatching { chatLogs.appendSession(session.friend.fingerprint, session.friend.username, session.toStoredSession()) }
                    .onFailure { Log.e(TAG, "Failed to save chat log", it) }
            }
            _events.emit("Chat with ${session.friend.username} ended: $reason")
        }
    }

    private fun sessionKey(friend: Friend): ByteArray =
        Crypto.deriveSessionKey(identity.keys.dhPrivate, identity.keys.publicBundle, friend.publicBundle)

    companion object {
        private const val TAG = "QuicTunnel"
    }
}
