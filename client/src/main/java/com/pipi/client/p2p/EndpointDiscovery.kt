package com.pipi.client.p2p

import android.util.Log
import com.pipi.client.data.AppSettings
import com.pipi.shared.Api
import com.pipi.shared.Crypto
import com.pipi.shared.EndpointDto
import com.pipi.shared.EndpointKind
import com.pipi.shared.IdentityKeyPair
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.NetworkInterface
import java.net.URI
import java.util.Collections
import java.util.concurrent.atomic.AtomicReference

/** Gathers LAN / advertised / STUN dial candidates for presence announces and tunnel setup. */
object EndpointDiscovery {
    private const val TAG = "EndpointDiscovery"
    private val cachedStun = AtomicReference<EndpointDto?>(null)

    fun collect(
        identity: IdentityKeyPair,
        settings: AppSettings,
        refreshStun: Boolean = false,
    ): List<EndpointDto> {
        val port = settings.effectiveAdvertisedPort
        val out = LinkedHashMap<String, EndpointDto>()

        fun put(ep: EndpointDto) {
            if (ep.host.isBlank() || ep.port !in 1..65535) return
            out.putIfAbsent("${ep.host}:${ep.port}", ep)
        }

        if (settings.advertisedHost.isNotBlank()) {
            put(EndpointDto(settings.advertisedHost.trim(), port, EndpointKind.ADVERTISED))
        }
        for (lan in localIpv4()) {
            put(EndpointDto(lan, settings.quicPort, EndpointKind.LAN))
        }

        val stun = if (refreshStun) {
            probeStun(identity, settings)?.also { cachedStun.set(it) }
        } else {
            cachedStun.get() ?: probeStun(identity, settings)?.also { cachedStun.set(it) }
        }
        stun?.let(::put)

        return out.values.toList()
    }

    fun localIpv4(): List<String> {
        val result = ArrayList<String>()
        runCatching {
            val ifaces = Collections.list(NetworkInterface.getNetworkInterfaces())
            for (iface in ifaces) {
                if (!iface.isUp || iface.isLoopback) continue
                for (addr in Collections.list(iface.inetAddresses)) {
                    if (addr.isLoopbackAddress || addr.isLinkLocalAddress) continue
                    val host = addr.hostAddress ?: continue
                    if (host.contains(':')) continue // skip IPv6 for now
                    result += host
                }
            }
        }.onFailure { Log.w(TAG, "LAN discovery failed: ${it.message}") }
        return result.distinct()
    }

    fun probeStun(identity: IdentityKeyPair, settings: AppSettings): EndpointDto? {
        val host = stunHost(settings.serverUrl) ?: return null
        val port = Api.DEFAULT_STUN_PORT
        return runCatching {
            DatagramSocket().use { sock ->
                sock.soTimeout = 2_000
                val ts = System.currentTimeMillis()
                val pub = identity.publicBundleB64
                val payload = "${Api.STUN_PROBE_PREFIX}|$pub|$ts"
                val sig = Crypto.b64(Crypto.sign(identity.signPrivate, payload.encodeToByteArray()))
                val bytes = "$payload|$sig".encodeToByteArray()
                sock.send(DatagramPacket(bytes, bytes.size, InetAddress.getByName(host), port))
                val buf = ByteArray(512)
                val reply = DatagramPacket(buf, buf.size)
                sock.receive(reply)
                val text = String(reply.data, reply.offset, reply.length).trim()
                val parts = text.split('|')
                if (parts.size != 3 || parts[0] != Api.STUN_REPLY_PREFIX) return null
                val mappedPort = parts[2].toIntOrNull() ?: return null
                EndpointDto(parts[1], mappedPort, EndpointKind.STUN)
            }
        }.onFailure { Log.d(TAG, "STUN probe failed: ${it.message}") }.getOrNull()
    }

    private fun stunHost(serverUrl: String): String? = runCatching {
        val uri = URI(serverUrl.trim())
        uri.host?.takeIf { it.isNotBlank() }
    }.getOrNull()
}
