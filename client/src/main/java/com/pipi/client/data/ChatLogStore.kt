package com.pipi.client.data

import android.content.Context
import com.pipi.shared.Crypto
import com.pipi.shared.PipiJson
import com.pipi.shared.StoredConversation
import com.pipi.shared.StoredSession
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext
import java.io.File

data class ConversationSummary(
    val friendFingerprint: String,
    val friendUsername: String,
    val messageCount: Int,
    val lastActivity: Long,
    val lastMessage: String,
)

/**
 * Per-friend conversation logs, encrypted at rest with a key derived from the
 * local identity. Regenerating the identity makes every existing blob
 * unreadable; [nukeAll] additionally overwrites and deletes the files.
 */
class ChatLogStore(context: Context, private val identity: IdentityStore) {
    private val dir: File = File(context.filesDir, "logs").apply { mkdirs() }

    private val _summaries = MutableStateFlow<List<ConversationSummary>>(emptyList())
    val summaries: StateFlow<List<ConversationSummary>> = _summaries

    private fun key(): ByteArray = Crypto.deriveLogKey(identity.keys)

    private fun fileFor(fp: String) = File(dir, "${fp.uppercase()}.bin")

    suspend fun refresh() = withContext(Dispatchers.IO) {
        val k = key()
        val list = (dir.listFiles() ?: emptyArray())
            .filter { it.isFile && it.name.endsWith(".bin") }
            .mapNotNull { f -> decode(k, f) }
            .filter { it.sessions.isNotEmpty() }
            .map { c ->
                val last = c.sessions.lastOrNull()?.messages?.lastOrNull()
                ConversationSummary(
                    friendFingerprint = c.friendFingerprint,
                    friendUsername = c.friendUsername,
                    messageCount = c.messageCount,
                    lastActivity = c.lastActivity,
                    lastMessage = last?.let { (if (it.fromMe) "You: " else "") + it.text } ?: "",
                )
            }
            .sortedByDescending { it.lastActivity }
        _summaries.value = list
    }

    suspend fun load(fingerprint: String): StoredConversation? = withContext(Dispatchers.IO) {
        decode(key(), fileFor(fingerprint))
    }

    private fun decode(k: ByteArray, f: File): StoredConversation? {
        if (!f.exists()) return null
        val blob = runCatching { f.readBytes() }.getOrNull() ?: return null
        val plain = Crypto.openBlob(k, blob) ?: return null
        return runCatching { PipiJson.decodeFromString(StoredConversation.serializer(), plain.decodeToString()) }.getOrNull()
    }

    suspend fun appendSession(fingerprint: String, username: String, session: StoredSession) = withContext(Dispatchers.IO) {
        if (session.messages.isEmpty()) return@withContext
        val k = key()
        val f = fileFor(fingerprint)
        val existing = decode(k, f) ?: StoredConversation(fingerprint, username)
        val updated = existing.copy(friendUsername = username, sessions = existing.sessions + session)
        val plain = PipiJson.encodeToString(StoredConversation.serializer(), updated).encodeToByteArray()
        val tmp = File(dir, f.name + ".tmp")
        tmp.writeBytes(Crypto.sealBlob(k, plain))
        if (!tmp.renameTo(f)) {
            f.writeBytes(tmp.readBytes())
            tmp.delete()
        }
        refresh()
    }

    suspend fun delete(fingerprint: String) = withContext(Dispatchers.IO) {
        shred(fileFor(fingerprint))
        refresh()
    }

    /** Overwrites every log with random bytes, then deletes it. */
    suspend fun nukeAll() = withContext(Dispatchers.IO) {
        (dir.listFiles() ?: emptyArray()).forEach { shred(it) }
        _summaries.value = emptyList()
    }

    private fun shred(f: File) {
        if (!f.exists()) return
        runCatching {
            val size = f.length().toInt().coerceAtLeast(64)
            repeat(2) { f.writeBytes(Crypto.randomBytes(size)) }
        }
        f.delete()
    }
}
