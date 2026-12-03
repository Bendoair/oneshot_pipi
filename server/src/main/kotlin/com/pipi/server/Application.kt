package com.pipi.server

import com.pipi.shared.Api
import com.pipi.shared.ApiError
import com.pipi.shared.PipiJson
import io.ktor.http.HttpStatusCode
import io.ktor.serialization.kotlinx.json.json
import io.ktor.server.application.Application
import io.ktor.server.application.install
import io.ktor.server.application.log
import io.ktor.server.engine.embeddedServer
import io.ktor.server.netty.Netty
import io.ktor.server.plugins.calllogging.CallLogging
import io.ktor.server.plugins.contentnegotiation.ContentNegotiation
import io.ktor.server.plugins.statuspages.StatusPages
import io.ktor.server.request.path
import io.ktor.server.response.respond
import io.ktor.server.routing.routing
import io.ktor.server.sse.SSE
import io.ktor.server.websocket.WebSockets
import io.ktor.server.websocket.pingPeriod
import io.ktor.server.websocket.timeout
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.serialization.SerializationException
import org.slf4j.event.Level
import kotlin.time.Duration.Companion.seconds

fun main() {
    val port = System.getenv("PORT")?.toIntOrNull() ?: 8080
    val host = System.getenv("HOST") ?: "0.0.0.0"
    embeddedServer(Netty, port = port, host = host, module = Application::module).start(wait = true)
}

fun Application.module() {
    val registry = PresenceRegistry()
    val stunPort = System.getProperty("pipi.stun.port")?.toIntOrNull()
        ?: System.getenv("STUN_PORT")?.toIntOrNull()
        ?: Api.DEFAULT_STUN_PORT
    val stun = if (stunPort > 0) StunServer(stunPort, this) else null

    install(ContentNegotiation) {
        json(PipiJson)
    }
    install(WebSockets) {
        pingPeriod = 15.seconds
        timeout = 30.seconds
        maxFrameSize = 64 * 1024
        masking = false
    }
    install(SSE)
    install(CallLogging) {
        level = Level.INFO
        filter { call -> call.request.path().startsWith("/api") }
    }
    install(StatusPages) {
        exception<PresenceException> { call, cause ->
            val status = when (cause.code) {
                "OFFLINE", "NOT_FOUND" -> HttpStatusCode.NotFound
                "MISMATCH", "SELF", "INVALID" -> HttpStatusCode.BadRequest
                "DUPLICATE" -> HttpStatusCode.Conflict
                "FORBIDDEN" -> HttpStatusCode.Forbidden
                else -> HttpStatusCode.BadRequest
            }
            call.respond(status, ApiError(cause.code, cause.message))
        }
        exception<SerializationException> { call, cause ->
            call.respond(HttpStatusCode.BadRequest, ApiError("BAD_JSON", cause.message ?: "Malformed request"))
        }
        exception<Throwable> { call, cause ->
            call.application.log.error("Unhandled error", cause)
            call.respond(HttpStatusCode.InternalServerError, ApiError("INTERNAL", "Internal server error"))
        }
    }

    routing {
        presenceRoutes(registry)
        dashboardRoutes(registry)
    }

    // Reaper: drop users whose heartbeat stopped; expire idle relays / invites.
    launch {
        while (true) {
            delay(5_000)
            runCatching { registry.reapStale() }
            runCatching { registry.reapTunnels() }
        }
    }

    if (stun != null) {
        monitor.subscribe(io.ktor.server.application.ApplicationStarted) {
            runCatching { stun.start() }
                .onFailure { log.warn("STUN helper failed to bind udp/$stunPort: ${it.message}") }
        }
        monitor.subscribe(io.ktor.server.application.ApplicationStopped) {
            stun.stop()
        }
    }

    registry.record(
        "server",
        if (stun != null) "Pipi presence server started (STUN udp/$stunPort)"
        else "Pipi presence server started (STUN disabled)",
    )
}
