package com.pipi.shared

import org.bouncycastle.crypto.agreement.X25519Agreement
import org.bouncycastle.crypto.digests.SHA256Digest
import org.bouncycastle.crypto.generators.HKDFBytesGenerator
import org.bouncycastle.crypto.modes.ChaCha20Poly1305
import org.bouncycastle.crypto.params.Ed25519PrivateKeyParameters
import org.bouncycastle.crypto.params.Ed25519PublicKeyParameters
import org.bouncycastle.crypto.params.HKDFParameters
import org.bouncycastle.crypto.params.KeyParameter
import org.bouncycastle.crypto.params.ParametersWithIV
import org.bouncycastle.crypto.params.X25519PrivateKeyParameters
import org.bouncycastle.crypto.params.X25519PublicKeyParameters
import org.bouncycastle.crypto.signers.Ed25519Signer
import java.security.SecureRandom
import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi

/**
 * Identity key material. The "public key" published to the server and shared
 * with friends is the 64-byte [publicBundle] = Ed25519 public || X25519 public.
 */
class IdentityKeyPair(
    val signPrivate: ByteArray,
    val signPublic: ByteArray,
    val dhPrivate: ByteArray,
    val dhPublic: ByteArray,
) {
    val publicBundle: ByteArray get() = signPublic + dhPublic
    val publicBundleB64: String get() = Crypto.b64(publicBundle)
    val fingerprint: String get() = Crypto.fingerprint(publicBundle)

    fun wipe() {
        signPrivate.fill(0)
        dhPrivate.fill(0)
    }
}

class SealedBox(val nonce: ByteArray, val ciphertext: ByteArray)

@OptIn(ExperimentalEncodingApi::class)
object Crypto {
    const val KEY_SIZE = 32
    const val NONCE_SIZE = 12
    const val BUNDLE_SIZE = 64

    private val random = SecureRandom()

    // ---- encoding helpers ----

    fun b64(bytes: ByteArray): String = Base64.encode(bytes)
    fun unb64(s: String): ByteArray = Base64.decode(s)
    fun unb64OrNull(s: String): ByteArray? = runCatching { Base64.decode(s) }.getOrNull()

    fun hex(bytes: ByteArray): String = bytes.joinToString("") { b ->
        val v = b.toInt() and 0xff
        HEX[v ushr 4].toString() + HEX[v and 0x0f]
    }

    private const val HEX = "0123456789ABCDEF"

    fun randomBytes(n: Int): ByteArray = ByteArray(n).also { random.nextBytes(it) }

    fun randomToken(): String = hex(randomBytes(24))

    // ---- hashing ----

    fun sha256(vararg parts: ByteArray): ByteArray {
        val d = SHA256Digest()
        for (p in parts) d.update(p, 0, p.size)
        val out = ByteArray(d.digestSize)
        d.doFinal(out, 0)
        return out
    }

    /**
     * Short fingerprint: the first 30 bits of SHA-256(publicBundle) rendered as
     * 6 characters of a Crockford-style base32 alphabet (digits + uppercase, no I/L/O/U).
     * Example: `85SF69`.
     */
    fun fingerprint(publicBundle: ByteArray): String {
        val digest = sha256(publicBundle)
        val sb = StringBuilder(ShareCode.FINGERPRINT_LENGTH)
        var bitPos = 0
        repeat(ShareCode.FINGERPRINT_LENGTH) {
            var v = 0
            repeat(5) {
                val byte = digest[bitPos ushr 3].toInt() and 0xff
                val bit = (byte ushr (7 - (bitPos and 7))) and 1
                v = (v shl 1) or bit
                bitPos++
            }
            sb.append(ShareCode.FINGERPRINT_ALPHABET[v])
        }
        return sb.toString()
    }

    fun fingerprintOfB64(publicBundleB64: String): String? {
        val bytes = unb64OrNull(publicBundleB64) ?: return null
        if (bytes.size != BUNDLE_SIZE) return null
        return fingerprint(bytes)
    }

    fun isValidBundle(publicBundleB64: String): Boolean =
        unb64OrNull(publicBundleB64)?.size == BUNDLE_SIZE

    // ---- identity ----

    fun generateIdentity(): IdentityKeyPair {
        val sign = Ed25519PrivateKeyParameters(random)
        val dh = X25519PrivateKeyParameters(random)
        return IdentityKeyPair(
            signPrivate = sign.encoded,
            signPublic = sign.generatePublicKey().encoded,
            dhPrivate = dh.encoded,
            dhPublic = dh.generatePublicKey().encoded,
        )
    }

    fun signPublicOf(bundle: ByteArray): ByteArray = bundle.copyOfRange(0, KEY_SIZE)
    fun dhPublicOf(bundle: ByteArray): ByteArray = bundle.copyOfRange(KEY_SIZE, BUNDLE_SIZE)

    // ---- signatures (Ed25519) ----

    fun sign(signPrivate: ByteArray, data: ByteArray): ByteArray {
        val signer = Ed25519Signer()
        signer.init(true, Ed25519PrivateKeyParameters(signPrivate, 0))
        signer.update(data, 0, data.size)
        return signer.generateSignature()
    }

    fun verify(signPublic: ByteArray, data: ByteArray, signature: ByteArray): Boolean = runCatching {
        val signer = Ed25519Signer()
        signer.init(false, Ed25519PublicKeyParameters(signPublic, 0))
        signer.update(data, 0, data.size)
        signer.verifySignature(signature)
    }.getOrDefault(false)

    fun signAnnounce(identity: IdentityKeyPair, announce: AnnounceDto): AnnounceDto =
        announce.copy(signature = b64(sign(identity.signPrivate, announce.signingPayload())))

    fun verifyAnnounce(announce: AnnounceDto): Boolean {
        val bundle = unb64OrNull(announce.publicKey) ?: return false
        if (bundle.size != BUNDLE_SIZE) return false
        val sig = unb64OrNull(announce.signature) ?: return false
        return verify(signPublicOf(bundle), announce.signingPayload(), sig)
    }

    // ---- key derivation ----

    fun hkdf(ikm: ByteArray, salt: ByteArray?, info: String, length: Int = KEY_SIZE): ByteArray {
        val gen = HKDFBytesGenerator(SHA256Digest())
        gen.init(HKDFParameters(ikm, salt, info.encodeToByteArray()))
        val out = ByteArray(length)
        gen.generateBytes(out, 0, length)
        return out
    }

    /**
     * Symmetric session key between two identities. Both sides derive the same
     * key: ECDH(X25519) -> HKDF with a salt that is order-independent.
     */
    fun deriveSessionKey(myDhPrivate: ByteArray, myBundle: ByteArray, peerBundle: ByteArray): ByteArray {
        val agreement = X25519Agreement()
        agreement.init(X25519PrivateKeyParameters(myDhPrivate, 0))
        val shared = ByteArray(agreement.agreementSize)
        agreement.calculateAgreement(X25519PublicKeyParameters(dhPublicOf(peerBundle), 0), shared, 0)

        val (lo, hi) = if (compareBytes(myBundle, peerBundle) <= 0) myBundle to peerBundle else peerBundle to myBundle
        val salt = sha256(lo, hi)
        return hkdf(shared, salt, "pipi-session-v1")
    }

    /** Data-encryption key for at-rest chat logs; tied to the identity so a nuke makes old logs unreadable. */
    fun deriveLogKey(identity: IdentityKeyPair): ByteArray =
        hkdf(identity.dhPrivate + identity.signPrivate, sha256(identity.publicBundle), "pipi-logs-v1")

    private fun compareBytes(a: ByteArray, b: ByteArray): Int {
        val n = minOf(a.size, b.size)
        for (i in 0 until n) {
            val c = (a[i].toInt() and 0xff) - (b[i].toInt() and 0xff)
            if (c != 0) return c
        }
        return a.size - b.size
    }

    // ---- AEAD (ChaCha20-Poly1305) ----

    fun seal(key: ByteArray, plaintext: ByteArray, aad: ByteArray = ByteArray(0)): SealedBox {
        val nonce = randomBytes(NONCE_SIZE)
        val cipher = ChaCha20Poly1305()
        cipher.init(true, ParametersWithIV(KeyParameter(key), nonce))
        cipher.processAADBytes(aad, 0, aad.size)
        val out = ByteArray(cipher.getOutputSize(plaintext.size))
        val len = cipher.processBytes(plaintext, 0, plaintext.size, out, 0)
        cipher.doFinal(out, len)
        return SealedBox(nonce, out)
    }

    fun open(key: ByteArray, box: SealedBox, aad: ByteArray = ByteArray(0)): ByteArray? = runCatching {
        val cipher = ChaCha20Poly1305()
        cipher.init(false, ParametersWithIV(KeyParameter(key), box.nonce))
        cipher.processAADBytes(aad, 0, aad.size)
        val out = ByteArray(cipher.getOutputSize(box.ciphertext.size))
        val len = cipher.processBytes(box.ciphertext, 0, box.ciphertext.size, out, 0)
        val total = len + cipher.doFinal(out, len)
        if (total == out.size) out else out.copyOf(total)
    }.getOrNull()

    // ---- chat frame helpers ----

    fun sealChat(key: ByteArray, payload: ChatPayload): ChatFrame {
        val plaintext = PipiJson.encodeToString(ChatPayload.serializer(), payload).encodeToByteArray()
        val box = seal(key, plaintext, payload.senderFingerprint.encodeToByteArray())
        return ChatFrame(payload.senderFingerprint, b64(box.nonce), b64(box.ciphertext))
    }

    fun openChat(key: ByteArray, frame: ChatFrame): ChatPayload? {
        val nonce = unb64OrNull(frame.nonce) ?: return null
        val ct = unb64OrNull(frame.ciphertext) ?: return null
        val pt = open(key, SealedBox(nonce, ct), frame.senderFingerprint.encodeToByteArray()) ?: return null
        val payload = runCatching { PipiJson.decodeFromString(ChatPayload.serializer(), pt.decodeToString()) }.getOrNull()
            ?: return null
        return if (payload.senderFingerprint == frame.senderFingerprint) payload else null
    }

    // ---- blob helpers (nonce || ciphertext) ----

    fun sealBlob(key: ByteArray, plaintext: ByteArray): ByteArray {
        val box = seal(key, plaintext)
        return box.nonce + box.ciphertext
    }

    fun openBlob(key: ByteArray, blob: ByteArray): ByteArray? {
        if (blob.size < NONCE_SIZE) return null
        return open(key, SealedBox(blob.copyOfRange(0, NONCE_SIZE), blob.copyOfRange(NONCE_SIZE, blob.size)))
    }
}
