package com.pipi.server

import com.pipi.shared.AnnounceDto
import com.pipi.shared.Api
import com.pipi.shared.Crypto
import com.pipi.shared.DashboardEventDto
import com.pipi.shared.DashboardPendingDto
import com.pipi.shared.DashboardStateDto
import com.pipi.shared.DashboardUserDto
import com.pipi.shared.DiscoverUserDto
import com.pipi.shared.EndpointDto
import com.pipi.shared.EndpointKind
import com.pipi.shared.OnlineFriendDto
import com.pipi.shared.PipiJson
import com.pipi.shared.ShareCode
import com.pipi.shared.UserStatus
import com.pipi.shared.WsMessage
import io.ktor.websocket.CloseReason
import io.ktor.websocket.Frame
import io.ktor.websocket.WebSocketSession
import io.ktor.websocket.close
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.slf4j.LoggerFactory
import java.util.concurrent.atomic.AtomicLong

class OnlineUser(
    val fingerprint: String,
    val publicKey: String,
    var username: String,
    var ip: String,
    var port: Int,
    var status: UserStatus,
    var candidates: List<EndpointDto>,
    var lastSeen: Long,
    val connectedAt: Long,
    val sessionToken: String,
    val session: WebSocketSession,
) {
    val shareCode: String get() = ShareCode.format(username, fingerprint)

    fun dialCandidates(): List<EndpointDto> {
        val list = LinkedHashMap<String, EndpointDto>()
        fun put(ep: EndpointDto) {
            if (ep.host.isBlank() || ep.port !in 1..65535) return
            list.putIfAbsent("${ep.host}:${ep.port}", ep)
        }
        candidates.forEach(::put)
        put(EndpointDto(ip, port, EndpointKind.OBSERVED))
        return list.values.toList()
    }
}

class PendingRequest(
    val id: String,
    val fromFingerprint: String,
    val toFingerprint: String,
    val createdAt: Long,
)

class PendingTunnel(
    val requestId: String,
    val fromFingerprint: String,
    val toFingerprint: String,
    val fromCandidates: List<EndpointDto>,
    val createdAt: Long,
)

class RelaySession(
    val sessionId: String,
    val aFingerprint: String,
    val bFingerprint: String,
    val createdAt: Long,
    var lastActivity: Long,
)

class PresenceException(val code: String, override val message: String) : RuntimeException(message)

sealed class AnnounceResult {
    data class Ok(val user: OnlineUser, val isNew: Boolean) : AnnounceResult()
    data class Rejected(val code: String, val message: String) : AnnounceResult()
}

/**
 * In-memory presence directory. Everything here is lost on restart by design.
 */
class PresenceRegistry {
    private val log = LoggerFactory.getLogger(PresenceRegistry::class.java)
    private val mutex = Mutex()

    private val usersByFingerprint = HashMap<String, OnlineUser>()
    private val usersByToken = HashMap<String, OnlineUser>()
    private val pending = HashMap<String, PendingRequest>()
    private val pendingTunnels = HashMap<String, PendingTunnel>()
    private val relaysById = HashMap<String, RelaySession>()
    private val relayByPair = HashMap<String, String>()

    private val events = ArrayDeque<DashboardEventDto>()
    private val _eventFlow = MutableSharedFlow<DashboardEventDto>(extraBufferCapacity = 512)
    val eventFlow: SharedFlow<DashboardEventDto> = _eventFlow.asSharedFlow()

    private val counters = java.util.concurrent.ConcurrentHashMap<String, AtomicLong>()
    val startedAt: Long = System.currentTimeMillis()

    companion object {
        private const val MAX_EVENTS = 500
        private const val MAX_CANDIDATES = 16
    }

    // ---------------------------------------------------------------- events

    fun record(kind: String, message: String) {
        val evt = DashboardEventDto(System.currentTimeMillis(), kind, message)
        synchronized(events) {
            events.addLast(evt)
            while (events.size > MAX_EVENTS) events.removeFirst()
        }
        counters.computeIfAbsent(kind) { AtomicLong() }.incrementAndGet()
        _eventFlow.tryEmit(evt)
        log.info("[{}] {}", kind, message)
    }

    // -------------------------------------------------------------- announce

    suspend fun announce(announce: AnnounceDto, observedIp: String, session: WebSocketSession): AnnounceResult {
        if (!ShareCode.isValidUsername(announce.username)) {
            return AnnounceResult.Rejected("INVALID_USERNAME", "Username must be 2-24 chars of letters, digits, _ . -")
        }
        if (!Crypto.isValidBundle(announce.publicKey)) {
            return AnnounceResult.Rejected("INVALID_KEY", "Public key bundle must be 64 bytes base64")
        }
        if (announce.port !in 1..65535) {
            return AnnounceResult.Rejected("INVALID_PORT", "Port out of range")
        }
        val skew = kotlin.math.abs(System.currentTimeMillis() - announce.timestamp)
        if (skew > Api.ANNOUNCE_MAX_SKEW_MS) {
            return AnnounceResult.Rejected("CLOCK_SKEW", "Announce timestamp too far from server time")
        }
        if (!Crypto.verifyAnnounce(announce)) {
            return AnnounceResult.Rejected("BAD_SIGNATURE", "Signature does not match public key")
        }
        val fingerprint = Crypto.fingerprintOfB64(announce.publicKey)
            ?: return AnnounceResult.Rejected("INVALID_KEY", "Could not derive fingerprint")
        val ip = announce.ip.ifBlank { observedIp }
        val candidates = sanitizeCandidates(announce.candidates)

        var replaced: OnlineUser? = null
        val result = mutex.withLock {
            val existing = usersByFingerprint[fingerprint]
            if (existing != null && existing.session === session) {
                val changed = existing.username != announce.username || existing.ip != ip ||
                    existing.port != announce.port || existing.status != announce.status ||
                    existing.candidates != candidates
                existing.username = announce.username
                existing.ip = ip
                existing.port = announce.port
                existing.status = announce.status
                existing.candidates = candidates
                existing.lastSeen = System.currentTimeMillis()
                if (changed) record("update", "${existing.shareCode} -> $ip:${announce.port} ${announce.status}")
                AnnounceResult.Ok(existing, isNew = false)
            } else {
                if (existing != null) {
                    // Same identity reconnecting from a new socket: drop the old one.
                    replaced = existing
                    usersByToken.remove(existing.sessionToken)
                }
                val now = System.currentTimeMillis()
                val user = OnlineUser(
                    fingerprint = fingerprint,
                    publicKey = announce.publicKey,
                    username = announce.username,
                    ip = ip,
                    port = announce.port,
                    status = announce.status,
                    candidates = candidates,
                    lastSeen = now,
                    connectedAt = now,
                    sessionToken = Crypto.randomToken(),
                    session = session,
                )
                usersByFingerprint[fingerprint] = user
                usersByToken[user.sessionToken] = user
                record("register", "${user.shareCode} online at $ip:${announce.port} (${announce.status})")
                AnnounceResult.Ok(user, isNew = true)
            }
        }
        replaced?.let {
            runCatching { it.session.close(CloseReason(CloseReason.Codes.NORMAL, "Replaced by new session")) }
            closeRelaysFor(it.fingerprint, "peer reconnect")
        }
        return result
    }

    suspend fun heartbeatOnly(session: WebSocketSession) {
        mutex.withLock {
            usersByFingerprint.values.firstOrNull { it.session === session }?.lastSeen = System.currentTimeMillis()
        }
    }

    // ------------------------------------------------------------ disconnect

    suspend fun disconnect(session: WebSocketSession, reason: String) {
        val user = mutex.withLock {
            val u = usersByFingerprint.values.firstOrNull { it.session === session } ?: return
            if (u.session !== session) return
            usersByFingerprint.remove(u.fingerprint)
            usersByToken.remove(u.sessionToken)
            u
        }
        record("offline", "${user.shareCode} offline ($reason)")
        cancelPendingFor(user)
        cancelPendingTunnelsFor(user.fingerprint, "${user.username} went offline")
        closeRelaysFor(user.fingerprint, "peer offline")
    }

    /** Removes users whose last announce is too old. Returns the removed users. */
    suspend fun reapStale(): List<OnlineUser> {
        val cutoff = System.currentTimeMillis() - Api.PRESENCE_TIMEOUT_MS
        val stale = mutex.withLock {
            val list = usersByFingerprint.values.filter { it.lastSeen < cutoff }
            list.forEach {
                usersByFingerprint.remove(it.fingerprint)
                usersByToken.remove(it.sessionToken)
            }
            list
        }
        for (u in stale) {
            record("timeout", "${u.shareCode} timed out")
            runCatching { u.session.close(CloseReason(CloseReason.Codes.GOING_AWAY, "Presence timeout")) }
            cancelPendingFor(u)
            cancelPendingTunnelsFor(u.fingerprint, "${u.username} timed out")
            closeRelaysFor(u.fingerprint, "peer timeout")
        }
        return stale
    }

    suspend fun reapTunnels() {
        val now = System.currentTimeMillis()
        val expiredInvites = mutex.withLock {
            val list = pendingTunnels.values.filter { now - it.createdAt > Api.TUNNEL_INVITE_TIMEOUT_MS }
            list.forEach { pendingTunnels.remove(it.requestId) }
            list
        }
        for (invite in expiredInvites) {
            val from = mutex.withLock { usersByFingerprint[invite.fromFingerprint] }
            from?.sendSafely(
                WsMessage.TunnelFailed(requestId = invite.requestId, code = "TIMEOUT", message = "Tunnel invite timed out"),
            )
            record("tunnel_timeout", "invite ${invite.requestId} expired")
        }

        val idleRelays = mutex.withLock {
            val list = relaysById.values.filter { now - it.lastActivity > Api.RELAY_IDLE_TIMEOUT_MS }
            list.forEach { removeRelayLocked(it.sessionId) }
            list
        }
        for (relay in idleRelays) {
            notifyRelayClosed(relay, "idle timeout")
            record("relay_idle", "session ${relay.sessionId} idle timeout")
        }
    }

    private suspend fun cancelPendingFor(user: OnlineUser) {
        val affected = mutex.withLock {
            val list = pending.values.filter { it.fromFingerprint == user.fingerprint || it.toFingerprint == user.fingerprint }
            list.forEach { pending.remove(it.id) }
            list
        }
        for (req in affected) {
            val otherFp = if (req.fromFingerprint == user.fingerprint) req.toFingerprint else req.fromFingerprint
            val other = mutex.withLock { usersByFingerprint[otherFp] } ?: continue
            other.sendSafely(WsMessage.FriendRequestCancelled(req.id, "${user.username} went offline"))
            record("friend_cancel", "request ${req.id} cancelled: ${user.shareCode} offline")
        }
    }

    private suspend fun cancelPendingTunnelsFor(fingerprint: String, reason: String) {
        val affected = mutex.withLock {
            val list = pendingTunnels.values.filter { it.fromFingerprint == fingerprint || it.toFingerprint == fingerprint }
            list.forEach { pendingTunnels.remove(it.requestId) }
            list
        }
        for (invite in affected) {
            val otherFp = if (invite.fromFingerprint == fingerprint) invite.toFingerprint else invite.fromFingerprint
            val other = mutex.withLock { usersByFingerprint[otherFp] } ?: continue
            other.sendSafely(
                WsMessage.TunnelFailed(requestId = invite.requestId, code = "OFFLINE", message = reason),
            )
        }
    }

    // --------------------------------------------------------------- queries

    suspend fun userByToken(token: String?): OnlineUser? {
        if (token.isNullOrBlank()) return null
        return mutex.withLock { usersByToken[token] }
    }

    suspend fun userBySession(session: WebSocketSession): OnlineUser? =
        mutex.withLock { usersByFingerprint.values.firstOrNull { it.session === session } }

    suspend fun discover(query: String, requester: OnlineUser): List<DiscoverUserDto> {
        val q = query.trim().lowercase()
        val list = mutex.withLock {
            usersByFingerprint.values
                .filter { it.status == UserStatus.DISCOVERABLE && it.fingerprint != requester.fingerprint }
                .filter { q.isEmpty() || it.username.lowercase().contains(q) || it.fingerprint.lowercase().contains(q) }
                .sortedBy { it.username.lowercase() }
                .map { DiscoverUserDto(it.username, it.fingerprint, it.status) }
        }
        record("discover", "${requester.shareCode} searched \"$query\" -> ${list.size} result(s)")
        return list
    }

    suspend fun lookup(fingerprints: List<String>, requester: OnlineUser): List<OnlineFriendDto> {
        val wanted = fingerprints.map { ShareCode.normalizeFingerprint(it) }.toSet()
        val list = mutex.withLock {
            wanted.mapNotNull { usersByFingerprint[it] }
                .filter { it.fingerprint != requester.fingerprint }
                .map {
                    OnlineFriendDto(
                        it.username,
                        it.fingerprint,
                        it.publicKey,
                        it.ip,
                        it.port,
                        it.status,
                        it.dialCandidates(),
                    )
                }
        }
        record("lookup", "${requester.shareCode} looked up ${wanted.size} friend(s) -> ${list.size} online")
        return list
    }

    // ------------------------------------------------------- friend requests

    suspend fun createFriendRequest(from: OnlineUser, toUsername: String, toFingerprint: String): PendingRequest {
        val targetFp = ShareCode.normalizeFingerprint(toFingerprint)
        if (targetFp == from.fingerprint) throw PresenceException("SELF", "You cannot add yourself")
        val (target, request) = mutex.withLock {
            val target = usersByFingerprint[targetFp]
                ?: throw PresenceException("OFFLINE", "That user is not online right now")
            if (!target.username.equals(toUsername, ignoreCase = true)) {
                throw PresenceException("MISMATCH", "Username and key fingerprint do not match")
            }
            val dup = pending.values.firstOrNull {
                (it.fromFingerprint == from.fingerprint && it.toFingerprint == targetFp) ||
                    (it.fromFingerprint == targetFp && it.toFingerprint == from.fingerprint)
            }
            if (dup != null) throw PresenceException("DUPLICATE", "A friend request between you is already pending")
            val req = PendingRequest(Crypto.randomToken().substring(0, 12), from.fingerprint, targetFp, System.currentTimeMillis())
            pending[req.id] = req
            target to req
        }
        val delivered = target.sendSafely(
            WsMessage.FriendRequestIncoming(request.id, from.username, from.fingerprint, from.publicKey),
        )
        if (!delivered) {
            mutex.withLock { pending.remove(request.id) }
            throw PresenceException("OFFLINE", "Could not reach that user")
        }
        record("friend_request", "${from.shareCode} -> ${target.shareCode} (${request.id})")
        return request
    }

    suspend fun respondFriendRequest(responder: OnlineUser, requestId: String, accept: Boolean) {
        val (request, requester) = mutex.withLock {
            val req = pending[requestId] ?: throw PresenceException("NOT_FOUND", "No such pending request")
            if (req.toFingerprint != responder.fingerprint) throw PresenceException("FORBIDDEN", "Not your request")
            pending.remove(requestId)
            req to usersByFingerprint[req.fromFingerprint]
        }
        if (requester == null) {
            throw PresenceException("OFFLINE", "The requester went offline")
        }
        requester.sendSafely(
            WsMessage.FriendRequestResolved(
                requestId = request.id,
                accepted = accept,
                peerUsername = responder.username,
                peerFingerprint = responder.fingerprint,
                peerPublicKey = responder.publicKey,
            ),
        )
        record(
            if (accept) "friend_accept" else "friend_reject",
            "${responder.shareCode} ${if (accept) "accepted" else "rejected"} ${requester.shareCode} (${request.id})",
        )
    }

    // ----------------------------------------------------------- tunnels

    suspend fun requestTunnel(from: OnlineUser, peerFingerprint: String, candidates: List<EndpointDto>) {
        val targetFp = ShareCode.normalizeFingerprint(peerFingerprint)
        if (targetFp == from.fingerprint) throw PresenceException("SELF", "Cannot tunnel to yourself")
        val pairKey = pairKey(from.fingerprint, targetFp)
        val (target, invite) = mutex.withLock {
            val target = usersByFingerprint[targetFp]
                ?: throw PresenceException("OFFLINE", "That user is not online right now")
            if (relayByPair.containsKey(pairKey)) {
                throw PresenceException("DUPLICATE", "A tunnel with that peer is already open")
            }
            val dup = pendingTunnels.values.firstOrNull {
                (it.fromFingerprint == from.fingerprint && it.toFingerprint == targetFp) ||
                    (it.fromFingerprint == targetFp && it.toFingerprint == from.fingerprint)
            }
            if (dup != null) throw PresenceException("DUPLICATE", "A tunnel request is already pending")
            val invite = PendingTunnel(
                requestId = Crypto.randomToken().substring(0, 12),
                fromFingerprint = from.fingerprint,
                toFingerprint = targetFp,
                fromCandidates = sanitizeCandidates(candidates).ifEmpty { from.dialCandidates() },
                createdAt = System.currentTimeMillis(),
            )
            pendingTunnels[invite.requestId] = invite
            target to invite
        }
        val delivered = target.sendSafely(
            WsMessage.TunnelInvite(
                requestId = invite.requestId,
                fromUsername = from.username,
                fromFingerprint = from.fingerprint,
                candidates = invite.fromCandidates,
            ),
        )
        if (!delivered) {
            mutex.withLock { pendingTunnels.remove(invite.requestId) }
            throw PresenceException("OFFLINE", "Could not reach that user")
        }
        record("tunnel_request", "${from.shareCode} -> ${target.shareCode} (${invite.requestId})")
    }

    suspend fun acceptTunnel(accepter: OnlineUser, requestId: String, candidates: List<EndpointDto>) {
        data class Ready(
            val sessionId: String,
            val initiator: OnlineUser,
            val peer: OnlineUser,
            val initiatorCandidates: List<EndpointDto>,
            val peerCandidates: List<EndpointDto>,
        )

        val ready = mutex.withLock {
            val invite = pendingTunnels.remove(requestId)
                ?: throw PresenceException("NOT_FOUND", "No such tunnel invite")
            if (invite.toFingerprint != accepter.fingerprint) {
                throw PresenceException("FORBIDDEN", "Not your tunnel invite")
            }
            val initiator = usersByFingerprint[invite.fromFingerprint]
                ?: throw PresenceException("OFFLINE", "The requester went offline")
            val sessionId = Crypto.randomToken().substring(0, 16)
            val now = System.currentTimeMillis()
            val relay = RelaySession(sessionId, initiator.fingerprint, accepter.fingerprint, now, now)
            relaysById[sessionId] = relay
            relayByPair[pairKey(initiator.fingerprint, accepter.fingerprint)] = sessionId
            Ready(
                sessionId = sessionId,
                initiator = initiator,
                peer = accepter,
                initiatorCandidates = invite.fromCandidates,
                peerCandidates = sanitizeCandidates(candidates).ifEmpty { accepter.dialCandidates() },
            )
        }

        val toInitiator = WsMessage.TunnelReady(
            sessionId = ready.sessionId,
            peerFingerprint = ready.peer.fingerprint,
            peerUsername = ready.peer.username,
            peerCandidates = ready.peerCandidates,
            initiator = true,
        )
        val toPeer = WsMessage.TunnelReady(
            sessionId = ready.sessionId,
            peerFingerprint = ready.initiator.fingerprint,
            peerUsername = ready.initiator.username,
            peerCandidates = ready.initiatorCandidates,
            initiator = false,
        )
        val aOk = ready.initiator.sendSafely(toInitiator)
        val bOk = ready.peer.sendSafely(toPeer)
        if (!aOk || !bOk) {
            mutex.withLock { removeRelayLocked(ready.sessionId) }
            throw PresenceException("OFFLINE", "Could not deliver tunnel_ready")
        }
        record("tunnel_ready", "session ${ready.sessionId}: ${ready.initiator.shareCode} <-> ${ready.peer.shareCode}")
    }

    suspend fun rejectTunnel(rejecter: OnlineUser, requestId: String, reason: String) {
        val (invite, initiator) = mutex.withLock {
            val invite = pendingTunnels.remove(requestId)
                ?: throw PresenceException("NOT_FOUND", "No such tunnel invite")
            if (invite.toFingerprint != rejecter.fingerprint) {
                throw PresenceException("FORBIDDEN", "Not your tunnel invite")
            }
            invite to usersByFingerprint[invite.fromFingerprint]
        }
        initiator?.sendSafely(
            WsMessage.TunnelFailed(requestId = invite.requestId, code = "REJECTED", message = reason),
        )
        record("tunnel_reject", "${rejecter.shareCode} rejected ${invite.requestId}: $reason")
    }

    suspend fun relayFrame(sender: OnlineUser, sessionId: String, line: String) {
        if (line.isBlank() || line.length > 64 * 1024) {
            throw PresenceException("INVALID", "Relay frame too large or empty")
        }
        val (relay, peer) = mutex.withLock {
            val relay = relaysById[sessionId] ?: throw PresenceException("NOT_FOUND", "No such relay session")
            if (sender.fingerprint != relay.aFingerprint && sender.fingerprint != relay.bFingerprint) {
                throw PresenceException("FORBIDDEN", "Not a participant of this relay")
            }
            relay.lastActivity = System.currentTimeMillis()
            val peerFp = if (sender.fingerprint == relay.aFingerprint) relay.bFingerprint else relay.aFingerprint
            val peer = usersByFingerprint[peerFp]
            relay to peer
        }
        if (peer == null) {
            closeRelay(sessionId, "peer offline")
            throw PresenceException("OFFLINE", "Peer went offline")
        }
        val ok = peer.sendSafely(WsMessage.TunnelFrame(sessionId, line))
        if (!ok) {
            closeRelay(sessionId, "peer unreachable")
            throw PresenceException("OFFLINE", "Could not relay frame")
        }
        counters.computeIfAbsent("relay_frame") { AtomicLong() }.incrementAndGet()
    }

    suspend fun closeRelay(sessionId: String, reason: String, closer: OnlineUser? = null) {
        val relay = mutex.withLock {
            val r = relaysById[sessionId] ?: return
            if (closer != null && closer.fingerprint != r.aFingerprint && closer.fingerprint != r.bFingerprint) {
                throw PresenceException("FORBIDDEN", "Not a participant of this relay")
            }
            removeRelayLocked(sessionId)
            r
        }
        notifyRelayClosed(relay, reason)
        record("tunnel_close", "session $sessionId closed ($reason)")
    }

    private suspend fun closeRelaysFor(fingerprint: String, reason: String) {
        val relays = mutex.withLock {
            val list = relaysById.values.filter { it.aFingerprint == fingerprint || it.bFingerprint == fingerprint }
            list.forEach { removeRelayLocked(it.sessionId) }
            list
        }
        for (relay in relays) {
            notifyRelayClosed(relay, reason)
            record("tunnel_close", "session ${relay.sessionId} closed ($reason)")
        }
    }

    private suspend fun notifyRelayClosed(relay: RelaySession, reason: String) {
        val users = mutex.withLock {
            listOfNotNull(usersByFingerprint[relay.aFingerprint], usersByFingerprint[relay.bFingerprint])
        }
        val msg = WsMessage.TunnelClose(relay.sessionId, reason)
        users.forEach { it.sendSafely(msg) }
    }

    private fun removeRelayLocked(sessionId: String) {
        val relay = relaysById.remove(sessionId) ?: return
        relayByPair.remove(pairKey(relay.aFingerprint, relay.bFingerprint))
    }

    private fun pairKey(a: String, b: String): String {
        val x = ShareCode.normalizeFingerprint(a)
        val y = ShareCode.normalizeFingerprint(b)
        return if (x <= y) "$x|$y" else "$y|$x"
    }

    private fun sanitizeCandidates(raw: List<EndpointDto>): List<EndpointDto> {
        val out = LinkedHashMap<String, EndpointDto>()
        for (ep in raw.take(MAX_CANDIDATES)) {
            val host = ep.host.trim()
            if (host.isEmpty() || ep.port !in 1..65535) continue
            out.putIfAbsent("$host:${ep.port}", EndpointDto(host, ep.port, ep.kind))
        }
        return out.values.toList()
    }

    // -------------------------------------------------------------- dashboard

    suspend fun snapshot(): DashboardStateDto {
        val (users, pend) = mutex.withLock {
            usersByFingerprint.values.sortedBy { it.connectedAt }.map {
                DashboardUserDto(it.username, it.fingerprint, it.ip, it.port, it.status, it.lastSeen, it.connectedAt)
            } to pending.values.sortedBy { it.createdAt }.map { req ->
                DashboardPendingDto(
                    req.id,
                    usersByFingerprint[req.fromFingerprint]?.shareCode ?: req.fromFingerprint,
                    usersByFingerprint[req.toFingerprint]?.shareCode ?: req.toFingerprint,
                    req.createdAt,
                )
            }
        }
        val recent = synchronized(events) { events.toList().takeLast(100) }
        return DashboardStateDto(
            serverTime = System.currentTimeMillis(),
            startedAt = startedAt,
            users = users,
            pending = pend,
            recentEvents = recent,
            counters = counters.mapValues { it.value.get() },
        )
    }

    suspend fun onlineCount(): Int = mutex.withLock { usersByFingerprint.size }
}

suspend fun OnlineUser.sendSafely(message: WsMessage): Boolean = runCatching {
    session.send(Frame.Text(PipiJson.encodeToString(WsMessage.serializer(), message)))
    true
}.getOrDefault(false)
