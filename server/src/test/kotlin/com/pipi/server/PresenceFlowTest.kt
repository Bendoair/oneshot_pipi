package com.pipi.server

import com.pipi.shared.AnnounceDto
import com.pipi.shared.Api
import com.pipi.shared.ApiError
import com.pipi.shared.Crypto
import com.pipi.shared.DashboardStateDto
import com.pipi.shared.DiscoverUserDto
import com.pipi.shared.FriendRequestCreate
import com.pipi.shared.FriendRequestCreated
import com.pipi.shared.FriendRespond
import com.pipi.shared.IdentityKeyPair
import com.pipi.shared.LookupRequest
import com.pipi.shared.LookupResponse
import com.pipi.shared.PipiJson
import com.pipi.shared.UserStatus
import com.pipi.shared.WsMessage
import io.ktor.client.HttpClient
import io.ktor.client.call.body
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.client.plugins.websocket.DefaultClientWebSocketSession
import io.ktor.client.plugins.websocket.WebSockets
import io.ktor.client.plugins.websocket.webSocketSession
import io.ktor.client.request.HttpRequestBuilder
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.parameter
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.serialization.kotlinx.json.json
import io.ktor.server.testing.testApplication
import io.ktor.websocket.Frame
import io.ktor.websocket.close
import io.ktor.websocket.readText
import kotlinx.coroutines.withTimeout
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

class PresenceFlowTest {

    init {
        // Avoid binding the real STUN UDP port inside the test host.
        System.setProperty("pipi.stun.port", "0")
    }

    private class TestPeer(val name: String, val identity: IdentityKeyPair, val status: UserStatus) {
        lateinit var ws: DefaultClientWebSocketSession
        lateinit var token: String

        fun announce(port: Int = 4433) = Crypto.signAnnounce(
            identity,
            AnnounceDto(name, identity.publicBundleB64, "", port, status, System.currentTimeMillis()),
        )

        suspend fun send(msg: WsMessage) = ws.send(Frame.Text(PipiJson.encodeToString(WsMessage.serializer(), msg)))

        suspend fun receive(): WsMessage = withTimeout(5_000) {
            val frame = ws.incoming.receive() as Frame.Text
            PipiJson.decodeFromString(WsMessage.serializer(), frame.readText())
        }

        suspend fun register() {
            send(WsMessage.ClientAnnounce(announce()))
            val reply = receive()
            assertIs<WsMessage.Registered>(reply, "expected Registered but got $reply")
            assertEquals(identity.fingerprint, reply.fingerprint)
            token = reply.sessionToken
        }
    }

    private fun HttpRequestBuilder.auth(peer: TestPeer) {
        header(Api.AUTH_HEADER, "Bearer ${peer.token}")
    }

    @Test
    fun fullFriendFlow() = testApplication {
        application { module() }
        val client = createClient {
            install(ContentNegotiation) { json(PipiJson) }
            install(WebSockets)
        }

        val alice = TestPeer("alice", Crypto.generateIdentity(), UserStatus.DISCOVERABLE)
        val bob = TestPeer("bob", Crypto.generateIdentity(), UserStatus.PRIVATE)

        alice.ws = client.webSocketSession(Api.WS)
        bob.ws = client.webSocketSession(Api.WS)
        alice.register()
        bob.register()

        // Unauthenticated requests are rejected.
        val unauth = client.get(Api.DISCOVER)
        assertEquals(HttpStatusCode.Unauthorized, unauth.status)

        // Bob discovers Alice (discoverable), but Alice cannot see Bob (private).
        val bobSees: List<DiscoverUserDto> = client.get(Api.DISCOVER) { auth(bob); parameter("q", "ali") }.body()
        assertEquals(listOf("alice"), bobSees.map { it.username })
        val aliceSees: List<DiscoverUserDto> = client.get(Api.DISCOVER) { auth(alice) }.body()
        assertTrue(aliceSees.isEmpty())

        // Offline target -> clear error.
        val offline = client.post(Api.FRIENDS_REQUEST) {
            auth(bob); contentType(ContentType.Application.Json)
            setBody(FriendRequestCreate("ghost", "ABCDEF"))
        }
        assertEquals(HttpStatusCode.NotFound, offline.status)
        assertEquals("OFFLINE", offline.body<ApiError>().code)

        // Username/fingerprint mismatch -> error.
        val mismatch = client.post(Api.FRIENDS_REQUEST) {
            auth(bob); contentType(ContentType.Application.Json)
            setBody(FriendRequestCreate("notalice", alice.identity.fingerprint))
        }
        assertEquals(HttpStatusCode.BadRequest, mismatch.status)

        // Bob adds Alice directly by share code.
        val created: FriendRequestCreated = client.post(Api.FRIENDS_REQUEST) {
            auth(bob); contentType(ContentType.Application.Json)
            setBody(FriendRequestCreate("alice", alice.identity.fingerprint))
        }.body()

        val incoming = alice.receive()
        assertIs<WsMessage.FriendRequestIncoming>(incoming)
        assertEquals(created.requestId, incoming.requestId)
        assertEquals("bob", incoming.fromUsername)
        assertEquals(bob.identity.publicBundleB64, incoming.fromPublicKey)

        // Alice accepts; Bob receives Alice's public key.
        val respond = client.post(Api.FRIENDS_RESPOND) {
            auth(alice); contentType(ContentType.Application.Json)
            setBody(FriendRespond(created.requestId, true))
        }
        assertEquals(HttpStatusCode.OK, respond.status)

        val resolved = bob.receive()
        assertIs<WsMessage.FriendRequestResolved>(resolved)
        assertTrue(resolved.accepted)
        assertEquals(alice.identity.publicBundleB64, resolved.peerPublicKey)
        assertEquals(alice.identity.fingerprint, resolved.peerFingerprint)

        // Bob looks up Alice's current endpoint.
        val lookup: LookupResponse = client.post(Api.FRIENDS_LOOKUP) {
            auth(bob); contentType(ContentType.Application.Json)
            setBody(LookupRequest(listOf(alice.identity.fingerprint, "ZZZZZZ")))
        }.body()
        assertEquals(1, lookup.online.size)
        assertEquals(4433, lookup.online.first().port)
        assertTrue(lookup.online.first().ip.isNotBlank())

        // Heartbeat with a new port updates presence.
        alice.send(WsMessage.ClientAnnounce(alice.announce(port = 5555)))
        val state: DashboardStateDto = client.get(Api.DASHBOARD_STATE).body()
        assertEquals(2, state.users.size)
        // Allow the update to land (heartbeat is async relative to the GET).
        var port = state.users.first { it.username == "alice" }.port
        var tries = 0
        while (port != 5555 && tries++ < 20) {
            kotlinx.coroutines.delay(50)
            port = client.get(Api.DASHBOARD_STATE).body<DashboardStateDto>().users.first { it.username == "alice" }.port
        }
        assertEquals(5555, port)

        // Tampered signature is rejected.
        val mallory = TestPeer("mallory", Crypto.generateIdentity(), UserStatus.PRIVATE)
        mallory.ws = client.webSocketSession(Api.WS)
        val forged = mallory.announce().copy(publicKey = alice.identity.publicBundleB64)
        mallory.send(WsMessage.ClientAnnounce(forged))
        val err = mallory.receive()
        assertIs<WsMessage.Error>(err)
        assertEquals("BAD_SIGNATURE", err.code)

        // Alice disconnects -> she disappears from lookups.
        alice.ws.close()
        tries = 0
        var stillOnline = true
        while (stillOnline && tries++ < 40) {
            kotlinx.coroutines.delay(50)
            val l: LookupResponse = client.post(Api.FRIENDS_LOOKUP) {
                auth(bob); contentType(ContentType.Application.Json)
                setBody(LookupRequest(listOf(alice.identity.fingerprint)))
            }.body()
            stillOnline = l.online.isNotEmpty()
        }
        assertTrue(!stillOnline, "alice should be offline after closing her socket")

        bob.ws.close()
    }

    @Test
    fun tunnelRelayFlow() = testApplication {
        application { module() }
        val client = createClient {
            install(ContentNegotiation) { json(PipiJson) }
            install(WebSockets)
        }

        val alice = TestPeer("alice", Crypto.generateIdentity(), UserStatus.PRIVATE)
        val bob = TestPeer("bob", Crypto.generateIdentity(), UserStatus.PRIVATE)
        alice.ws = client.webSocketSession(Api.WS)
        bob.ws = client.webSocketSession(Api.WS)
        alice.register()
        bob.register()

        // Self-tunnel rejected.
        alice.send(WsMessage.TunnelRequest(alice.identity.fingerprint))
        val selfFail = alice.receive()
        assertIs<WsMessage.TunnelFailed>(selfFail)
        assertEquals("SELF", selfFail.code)

        // Offline peer rejected.
        alice.send(WsMessage.TunnelRequest("ZZZZZZ"))
        val offlineFail = alice.receive()
        assertIs<WsMessage.TunnelFailed>(offlineFail)
        assertEquals("OFFLINE", offlineFail.code)

        // Happy path: request -> invite -> accept -> ready on both sides -> relay frame -> close.
        alice.send(
            WsMessage.TunnelRequest(
                peerFingerprint = bob.identity.fingerprint,
                candidates = listOf(
                    com.pipi.shared.EndpointDto("10.0.0.1", 4433, com.pipi.shared.EndpointKind.LAN),
                ),
            ),
        )
        val invite = bob.receive()
        assertIs<WsMessage.TunnelInvite>(invite)
        assertEquals(alice.identity.fingerprint, invite.fromFingerprint)
        assertEquals(1, invite.candidates.size)

        bob.send(
            WsMessage.TunnelAccept(
                requestId = invite.requestId,
                candidates = listOf(
                    com.pipi.shared.EndpointDto("10.0.0.2", 4433, com.pipi.shared.EndpointKind.LAN),
                ),
            ),
        )

        val aliceReady = alice.receive()
        val bobReady = bob.receive()
        assertIs<WsMessage.TunnelReady>(aliceReady)
        assertIs<WsMessage.TunnelReady>(bobReady)
        assertEquals(aliceReady.sessionId, bobReady.sessionId)
        assertTrue(aliceReady.initiator)
        assertTrue(!bobReady.initiator)
        assertEquals(bob.identity.fingerprint, aliceReady.peerFingerprint)
        assertEquals(alice.identity.fingerprint, bobReady.peerFingerprint)
        assertEquals("10.0.0.2", aliceReady.peerCandidates.first().host)
        assertEquals("10.0.0.1", bobReady.peerCandidates.first().host)

        val sessionId = aliceReady.sessionId
        alice.send(WsMessage.TunnelFrame(sessionId, """{"senderFingerprint":"x","nonce":"y","ciphertext":"z"}"""))
        val relayed = bob.receive()
        assertIs<WsMessage.TunnelFrame>(relayed)
        assertEquals(sessionId, relayed.sessionId)
        assertTrue(relayed.line.contains("ciphertext"))

        bob.send(WsMessage.TunnelFrame(sessionId, """{"senderFingerprint":"a","nonce":"b","ciphertext":"c"}"""))
        val relayedBack = alice.receive()
        assertIs<WsMessage.TunnelFrame>(relayedBack)
        assertEquals(sessionId, relayedBack.sessionId)

        alice.send(WsMessage.TunnelClose(sessionId, "done"))
        val aliceClose = alice.receive()
        val bobClose = bob.receive()
        assertIs<WsMessage.TunnelClose>(aliceClose)
        assertIs<WsMessage.TunnelClose>(bobClose)
        assertEquals(sessionId, bobClose.sessionId)

        // Frames after close fail.
        alice.send(WsMessage.TunnelFrame(sessionId, "nope"))
        val afterClose = alice.receive()
        assertIs<WsMessage.TunnelFailed>(afterClose)
        assertEquals("NOT_FOUND", afterClose.code)

        alice.ws.close()
        bob.ws.close()
    }
}
