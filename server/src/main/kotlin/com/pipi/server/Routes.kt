package com.pipi.server

import com.pipi.shared.Api
import com.pipi.shared.ApiError
import com.pipi.shared.FriendRequestCreate
import com.pipi.shared.FriendRequestCreated
import com.pipi.shared.FriendRespond
import com.pipi.shared.HealthDto
import com.pipi.shared.LookupRequest
import com.pipi.shared.LookupResponse
import com.pipi.shared.PipiJson
import com.pipi.shared.WsMessage
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import io.ktor.server.plugins.origin
import io.ktor.server.request.receive
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.websocket.webSocket
import io.ktor.websocket.CloseReason
import io.ktor.websocket.Frame
import io.ktor.websocket.close
import io.ktor.websocket.readText
import kotlinx.coroutines.channels.ClosedReceiveChannelException

fun Route.presenceRoutes(registry: PresenceRegistry) {

    get(Api.HEALTH) {
        call.respond(HealthDto(true, registry.onlineCount(), System.currentTimeMillis() - registry.startedAt))
    }

    // ------------------------------------------------------------ WebSocket

    webSocket(Api.WS) {
        val observedIp = call.request.origin.remoteAddress
        var closeReason = "closed"
        try {
            for (frame in incoming) {
                if (frame !is Frame.Text) continue
                val text = frame.readText()
                val msg = runCatching { PipiJson.decodeFromString(WsMessage.serializer(), text) }.getOrNull()
                if (msg == null) {
                    sendWs(WsMessage.Error("BAD_JSON", "Could not parse message"))
                    continue
                }
                when (msg) {
                    is WsMessage.ClientAnnounce -> {
                        when (val result = registry.announce(msg.announce, observedIp, this)) {
                            is AnnounceResult.Ok -> if (result.isNew) {
                                sendWs(
                                    WsMessage.Registered(
                                        sessionToken = result.user.sessionToken,
                                        fingerprint = result.user.fingerprint,
                                        observedIp = observedIp,
                                        serverTime = System.currentTimeMillis(),
                                    ),
                                )
                            }
                            is AnnounceResult.Rejected -> {
                                registry.record("reject", "announce from $observedIp rejected: ${result.code}")
                                sendWs(WsMessage.Error(result.code, result.message))
                                if (result.code == "BAD_SIGNATURE" || result.code == "INVALID_KEY") {
                                    close(CloseReason(CloseReason.Codes.VIOLATED_POLICY, result.code))
                                }
                            }
                        }
                    }
                    is WsMessage.TunnelRequest -> {
                        val me = registry.userBySession(this)
                        if (me == null) {
                            sendWs(WsMessage.Error("UNAUTHORIZED", "Register with announce first"))
                            continue
                        }
                        try {
                            registry.requestTunnel(me, msg.peerFingerprint, msg.candidates)
                        } catch (e: PresenceException) {
                            sendWs(WsMessage.TunnelFailed(code = e.code, message = e.message))
                        }
                    }
                    is WsMessage.TunnelAccept -> {
                        val me = registry.userBySession(this)
                        if (me == null) {
                            sendWs(WsMessage.Error("UNAUTHORIZED", "Register with announce first"))
                            continue
                        }
                        try {
                            registry.acceptTunnel(me, msg.requestId, msg.candidates)
                        } catch (e: PresenceException) {
                            sendWs(WsMessage.TunnelFailed(requestId = msg.requestId, code = e.code, message = e.message))
                        }
                    }
                    is WsMessage.TunnelReject -> {
                        val me = registry.userBySession(this)
                        if (me == null) {
                            sendWs(WsMessage.Error("UNAUTHORIZED", "Register with announce first"))
                            continue
                        }
                        try {
                            registry.rejectTunnel(me, msg.requestId, msg.reason)
                        } catch (e: PresenceException) {
                            sendWs(WsMessage.TunnelFailed(requestId = msg.requestId, code = e.code, message = e.message))
                        }
                    }
                    is WsMessage.TunnelFrame -> {
                        val me = registry.userBySession(this)
                        if (me == null) {
                            sendWs(WsMessage.Error("UNAUTHORIZED", "Register with announce first"))
                            continue
                        }
                        try {
                            registry.relayFrame(me, msg.sessionId, msg.line)
                        } catch (e: PresenceException) {
                            sendWs(WsMessage.TunnelFailed(sessionId = msg.sessionId, code = e.code, message = e.message))
                        }
                    }
                    is WsMessage.TunnelClose -> {
                        val me = registry.userBySession(this)
                        if (me == null) {
                            sendWs(WsMessage.Error("UNAUTHORIZED", "Register with announce first"))
                            continue
                        }
                        try {
                            registry.closeRelay(msg.sessionId, msg.reason, closer = me)
                        } catch (e: PresenceException) {
                            sendWs(WsMessage.TunnelFailed(sessionId = msg.sessionId, code = e.code, message = e.message))
                        }
                    }
                    else -> sendWs(WsMessage.Error("UNEXPECTED", "Unsupported client message"))
                }
            }
        } catch (e: ClosedReceiveChannelException) {
            closeReason = "socket closed"
        } catch (e: Throwable) {
            closeReason = e.message ?: e::class.simpleName ?: "error"
        } finally {
            registry.disconnect(this, closeReason)
        }
    }

    // ----------------------------------------------------------------- REST

    get(Api.DISCOVER) {
        val me = call.authenticated(registry) ?: return@get
        val q = call.request.queryParameters["q"] ?: ""
        call.respond(registry.discover(q, me))
    }

    post(Api.FRIENDS_LOOKUP) {
        val me = call.authenticated(registry) ?: return@post
        val body = call.receive<LookupRequest>()
        if (body.fingerprints.size > 500) throw PresenceException("INVALID", "Too many fingerprints")
        call.respond(LookupResponse(registry.lookup(body.fingerprints, me)))
    }

    post(Api.FRIENDS_REQUEST) {
        val me = call.authenticated(registry) ?: return@post
        val body = call.receive<FriendRequestCreate>()
        val req = registry.createFriendRequest(me, body.toUsername, body.toFingerprint)
        call.respond(FriendRequestCreated(req.id))
    }

    post(Api.FRIENDS_RESPOND) {
        val me = call.authenticated(registry) ?: return@post
        val body = call.receive<FriendRespond>()
        registry.respondFriendRequest(me, body.requestId, body.accept)
        call.respond(HttpStatusCode.OK, mapOf("ok" to true))
    }
}

private suspend fun io.ktor.server.websocket.DefaultWebSocketServerSession.sendWs(message: WsMessage) {
    send(Frame.Text(PipiJson.encodeToString(WsMessage.serializer(), message)))
}

/** Resolves the online user for the bearer token, or responds 401 and returns null. */
private suspend fun ApplicationCall.authenticated(registry: PresenceRegistry): OnlineUser? {
    val header = request.headers[Api.AUTH_HEADER]
    val token = header?.removePrefix("Bearer ")?.trim()
    val user = registry.userByToken(token)
    if (user == null) {
        respond(HttpStatusCode.Unauthorized, ApiError("UNAUTHORIZED", "Not registered; connect the presence socket first"))
        return null
    }
    return user
}
