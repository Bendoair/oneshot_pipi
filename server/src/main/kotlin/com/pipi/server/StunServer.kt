package com.pipi.server

import com.pipi.shared.Api
import com.pipi.shared.Crypto
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.slf4j.LoggerFactory
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetSocketAddress
import java.nio.charset.StandardCharsets
import kotlin.math.abs

/**
 * Tiny UDP helper that echoes the observed source address so clients can
 * advertise a STUN candidate. Probe format (UTF-8 text):
 *
 *   pipi-stun-v1|<publicKeyB64>|<timestampMs>|<signatureB64>
 *
 * Reply:
 *
 *   pipi-stun-reply|<ip>|<port>
 */
class StunServer(
    private val port: Int,
    private val scope: CoroutineScope,
) {
    private val log = LoggerFactory.getLogger(StunServer::class.java)
    private var socket: DatagramSocket? = null
    private var job: Job? = null

    fun start() {
        if (job?.isActive == true) return
        val sock = DatagramSocket(null).apply {
            reuseAddress = true
            bind(InetSocketAddress(port))
        }
        socket = sock
        job = scope.launch(Dispatchers.IO) {
            log.info("STUN helper listening on udp/{}", port)
            val buf = ByteArray(2048)
            while (isActive) {
                try {
                    val packet = DatagramPacket(buf, buf.size)
                    sock.receive(packet)
                    handle(packet)
                } catch (e: Exception) {
                    if (isActive) log.debug("STUN receive error: {}", e.message)
                }
            }
        }
    }

    fun stop() {
        job?.cancel()
        job = null
        runCatching { socket?.close() }
        socket = null
    }

    private fun handle(packet: DatagramPacket) {
        val text = String(packet.data, packet.offset, packet.length, StandardCharsets.UTF_8).trim()
        val parts = text.split('|')
        if (parts.size != 4 || parts[0] != Api.STUN_PROBE_PREFIX) return
        val publicKey = parts[1]
        val timestamp = parts[2].toLongOrNull() ?: return
        val signature = parts[3]
        if (abs(System.currentTimeMillis() - timestamp) > Api.ANNOUNCE_MAX_SKEW_MS) return
        val bundle = Crypto.unb64OrNull(publicKey) ?: return
        if (bundle.size != Crypto.BUNDLE_SIZE) return
        val sig = Crypto.unb64OrNull(signature) ?: return
        val payload = "${Api.STUN_PROBE_PREFIX}|$publicKey|$timestamp".encodeToByteArray()
        if (!Crypto.verify(Crypto.signPublicOf(bundle), payload, sig)) return

        val ip = packet.address.hostAddress ?: return
        val reply = "${Api.STUN_REPLY_PREFIX}|$ip|${packet.port}".encodeToByteArray()
        sockSend(reply, packet)
    }

    private fun sockSend(bytes: ByteArray, to: DatagramPacket) {
        val sock = socket ?: return
        sock.send(DatagramPacket(bytes, bytes.size, to.address, to.port))
    }
}
