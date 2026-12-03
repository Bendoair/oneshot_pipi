package com.pipi.client.data

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit
import com.pipi.shared.Crypto
import com.pipi.shared.PipiJson
import com.pipi.shared.ShareCode
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer

@Serializable
data class Friend(
    val fingerprint: String,
    val username: String,
    val publicKey: String,
    val addedAt: Long,
) {
    val shareCode: String get() = ShareCode.format(username, fingerprint)
    val publicBundle: ByteArray get() = Crypto.unb64(publicKey)
}

/** Friends' public keys, stored in encrypted preferences. */
class FriendRepository(context: Context) {
    private val prefs: SharedPreferences = IdentityStore.createEncryptedPrefs(context, "pipi_friends")
    private val serializer = ListSerializer(Friend.serializer())

    private val _friends = MutableStateFlow(load())
    val friends: StateFlow<List<Friend>> = _friends

    private fun load(): List<Friend> {
        val raw = prefs.getString(KEY_FRIENDS, null) ?: return emptyList()
        return runCatching { PipiJson.decodeFromString(serializer, raw) }.getOrDefault(emptyList())
            .sortedBy { it.username.lowercase() }
    }

    private fun save(list: List<Friend>) {
        prefs.edit { putString(KEY_FRIENDS, PipiJson.encodeToString(serializer, list)) }
        _friends.value = list.sortedBy { it.username.lowercase() }
    }

    fun get(fingerprint: String): Friend? = _friends.value.firstOrNull { it.fingerprint == fingerprint }

    fun isFriend(fingerprint: String): Boolean = get(fingerprint) != null

    /** Adds or updates a friend; the key must match the fingerprint. */
    fun upsert(username: String, fingerprint: String, publicKey: String): Boolean {
        val derived = Crypto.fingerprintOfB64(publicKey) ?: return false
        if (derived != fingerprint) return false
        val existing = get(fingerprint)
        val friend = Friend(fingerprint, username, publicKey, existing?.addedAt ?: System.currentTimeMillis())
        save(_friends.value.filterNot { it.fingerprint == fingerprint } + friend)
        return true
    }

    fun updateUsername(fingerprint: String, username: String) {
        val f = get(fingerprint) ?: return
        if (f.username == username) return
        save(_friends.value.map { if (it.fingerprint == fingerprint) it.copy(username = username) else it })
    }

    fun remove(fingerprint: String) {
        save(_friends.value.filterNot { it.fingerprint == fingerprint })
    }

    fun clear() {
        prefs.edit { clear() }
        _friends.value = emptyList()
    }

    companion object {
        private const val KEY_FRIENDS = "friends_json"
    }
}
