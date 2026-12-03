package com.pipi.shared

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** JSON configuration shared by server and client for all wire payloads. */
val PipiJson: Json = Json {
    ignoreUnknownKeys = true
    encodeDefaults = true
    classDiscriminator = "type"
}

@Serializable
enum class UserStatus {
    PRIVATE,
    DISCOVERABLE,
}

/** How a dialable endpoint was learned. */
@Serializable
enum class EndpointKind {
    LAN,
    ADVERTISED,
    OBSERVED,
    STUN,
}

/** A host:port a peer may try for a direct QUIC dial. */
@Serializable
data class EndpointDto(
    val host: String,
    val port: Int,
    val kind: EndpointKind,
)

/**
 * Signed presence announcement. Used both for the initial registration and
 * for subsequent heartbeats / updates over the WebSocket.
 *
 * [publicKey] is the base64 identity bundle (Ed25519 signing key || X25519 agreement key).
 * [ip] may be blank, in which case the server uses the observed remote address.
 * [candidates] are optional dial hints (LAN / STUN / advertised); not part of the signature.
 * [signature] is an Ed25519 signature over [AnnounceDto.signingPayload].
 */
@Serializable
data class AnnounceDto(
    val username: String,
    val publicKey: String,
    val ip: String,
    val port: Int,
    val status: UserStatus,
    val timestamp: Long,
    val signature: String = "",
    val candidates: List<EndpointDto> = emptyList(),
) {
    fun signingPayload(): ByteArray =
        "pipi-announce-v1|$username|$publicKey|$ip|$port|${status.name}|$timestamp".encodeToByteArray()
}

/** Messages exchanged over the presence WebSocket. */
@Serializable
sealed class WsMessage {

    // ---- client -> server ----

    @Serializable
    @SerialName("announce")
    data class ClientAnnounce(val announce: AnnounceDto) : WsMessage()

    @Serializable
    @SerialName("tunnel_request")
    data class TunnelRequest(
        val peerFingerprint: String,
        val candidates: List<EndpointDto> = emptyList(),
    ) : WsMessage()

    @Serializable
    @SerialName("tunnel_accept")
    data class TunnelAccept(
        val requestId: String,
        val candidates: List<EndpointDto> = emptyList(),
    ) : WsMessage()

    @Serializable
    @SerialName("tunnel_reject")
    data class TunnelReject(
        val requestId: String,
        val reason: String = "rejected",
    ) : WsMessage()

    @Serializable
    @SerialName("tunnel_frame")
    data class TunnelFrame(
        val sessionId: String,
        /** One newline-free JSON [ChatFrame] line (ciphertext). */
        val line: String,
    ) : WsMessage()

    @Serializable
    @SerialName("tunnel_close")
    data class TunnelClose(
        val sessionId: String,
        val reason: String = "closed",
    ) : WsMessage()

    // ---- server -> client ----

    @Serializable
    @SerialName("registered")
    data class Registered(
        val sessionToken: String,
        val fingerprint: String,
        val observedIp: String,
        val serverTime: Long,
    ) : WsMessage()

    @Serializable
    @SerialName("error")
    data class Error(val code: String, val message: String) : WsMessage()

    @Serializable
    @SerialName("friend_request_incoming")
    data class FriendRequestIncoming(
        val requestId: String,
        val fromUsername: String,
        val fromFingerprint: String,
        val fromPublicKey: String,
    ) : WsMessage()

    @Serializable
    @SerialName("friend_request_resolved")
    data class FriendRequestResolved(
        val requestId: String,
        val accepted: Boolean,
        val peerUsername: String,
        val peerFingerprint: String,
        val peerPublicKey: String,
    ) : WsMessage()

    @Serializable
    @SerialName("friend_request_cancelled")
    data class FriendRequestCancelled(val requestId: String, val reason: String) : WsMessage()

    @Serializable
    @SerialName("tunnel_invite")
    data class TunnelInvite(
        val requestId: String,
        val fromUsername: String,
        val fromFingerprint: String,
        val candidates: List<EndpointDto> = emptyList(),
    ) : WsMessage()

    @Serializable
    @SerialName("tunnel_ready")
    data class TunnelReady(
        val sessionId: String,
        val peerFingerprint: String,
        val peerUsername: String,
        val peerCandidates: List<EndpointDto> = emptyList(),
        /** True when this client initiated the tunnel_request. */
        val initiator: Boolean,
    ) : WsMessage()

    @Serializable
    @SerialName("tunnel_failed")
    data class TunnelFailed(
        val requestId: String = "",
        val sessionId: String = "",
        val code: String,
        val message: String,
    ) : WsMessage()
}

// ---- REST DTOs ----

@Serializable
data class DiscoverUserDto(
    val username: String,
    val fingerprint: String,
    val status: UserStatus,
)

@Serializable
data class LookupRequest(val fingerprints: List<String>)

@Serializable
data class OnlineFriendDto(
    val username: String,
    val fingerprint: String,
    val publicKey: String,
    val ip: String,
    val port: Int,
    val status: UserStatus,
    val candidates: List<EndpointDto> = emptyList(),
)

@Serializable
data class LookupResponse(val online: List<OnlineFriendDto>)

@Serializable
data class FriendRequestCreate(val toUsername: String, val toFingerprint: String)

@Serializable
data class FriendRequestCreated(val requestId: String)

@Serializable
data class FriendRespond(val requestId: String, val accept: Boolean)

@Serializable
data class ApiError(val code: String, val message: String)

@Serializable
data class HealthDto(val ok: Boolean, val onlineUsers: Int, val uptimeMs: Long)

// ---- Dashboard DTOs ----

@Serializable
data class DashboardUserDto(
    val username: String,
    val fingerprint: String,
    val ip: String,
    val port: Int,
    val status: UserStatus,
    val lastSeen: Long,
    val connectedAt: Long,
)

@Serializable
data class DashboardPendingDto(
    val requestId: String,
    val from: String,
    val to: String,
    val createdAt: Long,
)

@Serializable
data class DashboardEventDto(
    val timestamp: Long,
    val kind: String,
    val message: String,
)

@Serializable
data class DashboardStateDto(
    val serverTime: Long,
    val startedAt: Long,
    val users: List<DashboardUserDto>,
    val pending: List<DashboardPendingDto>,
    val recentEvents: List<DashboardEventDto>,
    val counters: Map<String, Long>,
)

// ---- Peer-to-peer chat frames (sent over QUIC) ----

@Serializable
enum class ChatKind {
    HELLO,
    TEXT,
    BYE,
}

/**
 * Plaintext content that gets sealed inside a [ChatFrame].
 * The sender fingerprint is repeated here (and used as AEAD associated data)
 * so the receiver can be sure the sealed payload was produced by that peer.
 */
@Serializable
data class ChatPayload(
    val kind: ChatKind,
    val senderFingerprint: String,
    val timestamp: Long,
    val text: String = "",
)

/** Wire frame; one JSON object per line over the QUIC stream. */
@Serializable
data class ChatFrame(
    val senderFingerprint: String,
    val nonce: String,
    val ciphertext: String,
)

// ---- On-device encrypted conversation logs ----

@Serializable
data class StoredMessage(
    val fromMe: Boolean,
    val timestamp: Long,
    val text: String,
)

@Serializable
data class StoredSession(
    val startedAt: Long,
    val endedAt: Long,
    val messages: List<StoredMessage>,
)

@Serializable
data class StoredConversation(
    val friendFingerprint: String,
    val friendUsername: String,
    val sessions: List<StoredSession> = emptyList(),
) {
    val messageCount: Int get() = sessions.sumOf { it.messages.size }
    val lastActivity: Long get() = sessions.maxOfOrNull { it.endedAt } ?: 0L
}
