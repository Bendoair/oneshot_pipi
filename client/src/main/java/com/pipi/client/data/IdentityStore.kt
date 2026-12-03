package com.pipi.client.data

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import com.pipi.shared.Crypto
import com.pipi.shared.IdentityKeyPair
import com.pipi.shared.ShareCode
import com.pipi.shared.UserStatus
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

data class IdentitySnapshot(
    val username: String,
    val fingerprint: String,
    val publicKeyB64: String,
    val status: UserStatus,
    /** Increments every time the keys are regenerated so observers can react. */
    val generation: Int,
) {
    val shareCode: String get() = ShareCode.format(username, fingerprint)
}

/**
 * Holds the local identity (Ed25519 + X25519 keys) in Android Keystore backed
 * encrypted preferences. Keys are generated on first launch and can be
 * regenerated via [regenerate] (the "nuke").
 */
class IdentityStore(context: Context) {
    private val prefs: SharedPreferences = createEncryptedPrefs(context, "pipi_identity")

    @Volatile
    var keys: IdentityKeyPair = loadOrCreate()
        private set

    private val _snapshot = MutableStateFlow(buildSnapshot(0))
    val snapshot: StateFlow<IdentitySnapshot> = _snapshot

    val username: String get() = _snapshot.value.username
    val status: UserStatus get() = _snapshot.value.status
    val fingerprint: String get() = keys.fingerprint

    private fun loadOrCreate(): IdentityKeyPair {
        val sp = prefs.getString(KEY_SIGN_PRIV, null)
        val spub = prefs.getString(KEY_SIGN_PUB, null)
        val dp = prefs.getString(KEY_DH_PRIV, null)
        val dpub = prefs.getString(KEY_DH_PUB, null)
        if (sp != null && spub != null && dp != null && dpub != null) {
            return IdentityKeyPair(Crypto.unb64(sp), Crypto.unb64(spub), Crypto.unb64(dp), Crypto.unb64(dpub))
        }
        val fresh = Crypto.generateIdentity()
        persist(fresh)
        if (!prefs.contains(KEY_USERNAME)) {
            prefs.edit { putString(KEY_USERNAME, "user${fresh.fingerprint.take(4).lowercase()}") }
        }
        return fresh
    }

    private fun persist(k: IdentityKeyPair) {
        prefs.edit {
            putString(KEY_SIGN_PRIV, Crypto.b64(k.signPrivate))
            putString(KEY_SIGN_PUB, Crypto.b64(k.signPublic))
            putString(KEY_DH_PRIV, Crypto.b64(k.dhPrivate))
            putString(KEY_DH_PUB, Crypto.b64(k.dhPublic))
        }
    }

    private fun buildSnapshot(generation: Int) = IdentitySnapshot(
        username = prefs.getString(KEY_USERNAME, "user") ?: "user",
        fingerprint = keys.fingerprint,
        publicKeyB64 = keys.publicBundleB64,
        status = runCatching { UserStatus.valueOf(prefs.getString(KEY_STATUS, null) ?: "") }
            .getOrDefault(UserStatus.PRIVATE),
        generation = generation,
    )

    fun setUsername(name: String): Boolean {
        val trimmed = name.trim()
        if (!ShareCode.isValidUsername(trimmed)) return false
        prefs.edit { putString(KEY_USERNAME, trimmed) }
        _snapshot.value = buildSnapshot(_snapshot.value.generation)
        return true
    }

    fun setStatus(status: UserStatus) {
        prefs.edit { putString(KEY_STATUS, status.name) }
        _snapshot.value = buildSnapshot(_snapshot.value.generation)
    }

    /**
     * Destroys the current key material and generates a new identity.
     * Callers must wipe logs/friends first since they are bound to the old keys.
     */
    fun regenerate() {
        val old = keys
        // Overwrite stored key strings with junk before replacing them.
        prefs.edit {
            putString(KEY_SIGN_PRIV, Crypto.b64(Crypto.randomBytes(32)))
            putString(KEY_DH_PRIV, Crypto.b64(Crypto.randomBytes(32)))
        }
        val fresh = Crypto.generateIdentity()
        persist(fresh)
        keys = fresh
        old.wipe()
        _snapshot.value = buildSnapshot(_snapshot.value.generation + 1)
    }

    companion object {
        private const val KEY_SIGN_PRIV = "sign_priv"
        private const val KEY_SIGN_PUB = "sign_pub"
        private const val KEY_DH_PRIV = "dh_priv"
        private const val KEY_DH_PUB = "dh_pub"
        private const val KEY_USERNAME = "username"
        private const val KEY_STATUS = "status"

        fun createEncryptedPrefs(context: Context, name: String): SharedPreferences {
            val masterKey = MasterKey.Builder(context)
                .setKeyScheme(MasterKey.KeyScheme.AES256_GCM)
                .build()
            return EncryptedSharedPreferences.create(
                context,
                name,
                masterKey,
                EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
                EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM,
            )
        }
    }
}
