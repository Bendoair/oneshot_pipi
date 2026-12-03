package com.pipi.shared

/** Server endpoint paths shared between server and client. */
object Api {
    const val WS = "/ws"
    const val DISCOVER = "/api/discover"
    const val FRIENDS_LOOKUP = "/api/friends/lookup"
    const val FRIENDS_REQUEST = "/api/friends/request"
    const val FRIENDS_RESPOND = "/api/friends/respond"
    const val HEALTH = "/health"

    const val DASHBOARD = "/dashboard"
    const val DASHBOARD_STATE = "/dashboard/state"
    const val DASHBOARD_EVENTS = "/dashboard/events"

    /** Bearer token issued by the server on successful WS registration. */
    const val AUTH_HEADER = "Authorization"

    /** QUIC ALPN identifier used for peer-to-peer tunnels. */
    const val QUIC_ALPN = "pipi/1"

    /** Clients announce (heartbeat) at this interval. */
    const val HEARTBEAT_INTERVAL_MS = 10_000L

    /** Server forgets a user whose last announce is older than this. */
    const val PRESENCE_TIMEOUT_MS = 30_000L

    /** Max accepted clock skew for signed announce payloads. */
    const val ANNOUNCE_MAX_SKEW_MS = 120_000L

    /** How long both peers race direct QUIC before falling back to relay. */
    const val DIRECT_CONNECT_BUDGET_MS = 4_000L

    /** Pending tunnel invites expire if the peer does not accept. */
    const val TUNNEL_INVITE_TIMEOUT_MS = 30_000L

    /** Idle relay sessions are torn down after this silence. */
    const val RELAY_IDLE_TIMEOUT_MS = 120_000L

    /** Default UDP port for the server-side STUN helper. */
    const val DEFAULT_STUN_PORT = 3478

    /** Magic prefix for STUN probe / reply UDP packets. */
    const val STUN_PROBE_PREFIX = "pipi-stun-v1"
    const val STUN_REPLY_PREFIX = "pipi-stun-reply"
}
