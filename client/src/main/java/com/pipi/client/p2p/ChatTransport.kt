package com.pipi.client.p2p

import com.pipi.shared.WsMessage
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.runBlocking
import tech.kwik.core.QuicConnection
import tech.kwik.core.QuicStream
import java.io.BufferedReader
import java.io.BufferedWriter
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.util.concurrent.atomic.AtomicBoolean

enum class TunnelMode {
    DIRECT,
    RELAY,
}

/** Byte-line transport used by [ChatSession] (QUIC stream or presence WS relay). */
interface ChatTransport {
    val mode: TunnelMode
    fun writeLine(line: String)
    fun readLine(): String?
    fun close()
}

class QuicChatTransport(
    private val connection: QuicConnection,
    stream: QuicStream,
) : ChatTransport {
    override val mode: TunnelMode = TunnelMode.DIRECT
    private val writer = BufferedWriter(OutputStreamWriter(stream.outputStream, Charsets.UTF_8))
    private val reader = BufferedReader(InputStreamReader(stream.inputStream, Charsets.UTF_8))
    private val closed = AtomicBoolean(false)

    @Synchronized
    override fun writeLine(line: String) {
        writer.write(line)
        writer.write("\n")
        writer.flush()
    }

    override fun readLine(): String? = reader.readLine()

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        runCatching { connection.close() }
    }
}

/**
 * Multiplexes newline JSON chat frames over presence WebSocket [WsMessage.TunnelFrame] messages.
 */
class RelayChatTransport(
    val sessionId: String,
    private val send: suspend (WsMessage) -> Unit,
) : ChatTransport {
    override val mode: TunnelMode = TunnelMode.RELAY
    private val incoming = Channel<String>(Channel.UNLIMITED)
    private val closed = AtomicBoolean(false)

    fun onRemoteLine(line: String) {
        if (!closed.get()) incoming.trySend(line)
    }

    fun onRemoteClosed() {
        incoming.close()
    }

    @Synchronized
    override fun writeLine(line: String) {
        if (closed.get()) throw IllegalStateException("relay closed")
        runBlocking { send(WsMessage.TunnelFrame(sessionId, line)) }
    }

    override fun readLine(): String? = runBlocking {
        try {
            incoming.receive()
        } catch (_: Exception) {
            null
        }
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        incoming.close()
        runBlocking {
            runCatching { send(WsMessage.TunnelClose(sessionId, "closed")) }
        }
    }
}
