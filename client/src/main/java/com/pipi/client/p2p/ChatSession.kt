package com.pipi.client.p2p

import android.util.Log
import com.pipi.client.data.Friend
import com.pipi.shared.ChatFrame
import com.pipi.shared.ChatKind
import com.pipi.shared.ChatPayload
import com.pipi.shared.Crypto
import com.pipi.shared.PipiJson
import com.pipi.shared.StoredMessage
import com.pipi.shared.StoredSession
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

data class ChatMessage(
    val id: Long,
    val fromMe: Boolean,
    val timestamp: Long,
    val text: String,
)

/**
 * One live, end-to-end encrypted conversation over a [ChatTransport]
 * (direct QUIC or opaque presence-server relay). Frames are newline-delimited
 * JSON [ChatFrame]s sealed with the session key.
 */
class ChatSession internal constructor(
    val friend: Friend,
    val outbound: Boolean,
    val mode: TunnelMode,
    private val myFingerprint: String,
    private val transport: ChatTransport,
    private val key: ByteArray,
    private val onClosed: (ChatSession, String) -> Unit,
) {
    val startedAt: Long = System.currentTimeMillis()

    private val _messages = MutableStateFlow<List<ChatMessage>>(emptyList())
    val messages: StateFlow<List<ChatMessage>> = _messages

    private val _open = MutableStateFlow(true)
    val open: StateFlow<Boolean> = _open

    private val _closeReason = MutableStateFlow<String?>(null)
    val closeReason: StateFlow<String?> = _closeReason

    private val closed = AtomicBoolean(false)
    private val ids = AtomicLong(1)

    @Synchronized
    internal fun writeFrame(frame: ChatFrame) {
        transport.writeLine(PipiJson.encodeToString(ChatFrame.serializer(), frame))
    }

    internal fun writePayload(kind: ChatKind, text: String = "") {
        val payload = ChatPayload(kind, myFingerprint, System.currentTimeMillis(), text)
        writeFrame(Crypto.sealChat(key, payload))
    }

    internal fun openFrame(frame: ChatFrame): ChatPayload? {
        if (frame.senderFingerprint != friend.fingerprint) return null
        return Crypto.openChat(key, frame)
    }

    internal fun readRawLine(): String? = transport.readLine()

    fun send(text: String): Boolean {
        val trimmed = text.trim()
        if (trimmed.isEmpty() || !_open.value) return false
        return try {
            writePayload(ChatKind.TEXT, trimmed)
            _messages.update { it + ChatMessage(ids.getAndIncrement(), true, System.currentTimeMillis(), trimmed) }
            true
        } catch (e: Exception) {
            Log.w(TAG, "send failed: ${e.message}")
            close("send failed", sendBye = false)
            false
        }
    }

    internal fun onIncoming(payload: ChatPayload) {
        when (payload.kind) {
            ChatKind.TEXT -> _messages.update {
                it + ChatMessage(ids.getAndIncrement(), false, payload.timestamp, payload.text)
            }
            ChatKind.BYE -> close("${friend.username} ended the chat", sendBye = false)
            ChatKind.HELLO -> Unit
        }
    }

    /** Blocking read loop; call from an IO thread. */
    internal fun readLoop() {
        try {
            while (true) {
                val line = transport.readLine() ?: break
                val frame = runCatching { PipiJson.decodeFromString(ChatFrame.serializer(), line) }.getOrNull() ?: continue
                val payload = openFrame(frame)
                if (payload == null) {
                    Log.w(TAG, "Dropping undecryptable frame from ${frame.senderFingerprint}")
                    continue
                }
                onIncoming(payload)
                if (payload.kind == ChatKind.BYE) break
            }
            close("connection closed", sendBye = false)
        } catch (e: Exception) {
            close("connection lost", sendBye = false)
        }
    }

    fun close(reason: String = "ended", sendBye: Boolean = true) {
        if (!closed.compareAndSet(false, true)) return
        if (sendBye) runCatching { writePayload(ChatKind.BYE) }
        runCatching { transport.close() }
        _open.value = false
        _closeReason.value = reason
        onClosed(this, reason)
    }

    fun toStoredSession(): StoredSession = StoredSession(
        startedAt = startedAt,
        endedAt = System.currentTimeMillis(),
        messages = _messages.value.map { StoredMessage(it.fromMe, it.timestamp, it.text) },
    )

    companion object {
        private const val TAG = "ChatSession"
    }
}
