package com.pipi.shared

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class CryptoTest {

    @Test
    fun fingerprintIsSixCharsOfAlphabet() {
        val id = Crypto.generateIdentity()
        val fp = id.fingerprint
        assertEquals(6, fp.length)
        assertTrue(fp.all { it in ShareCode.FINGERPRINT_ALPHABET })
        assertTrue(ShareCode.isValidFingerprint(fp))
        assertEquals(fp, Crypto.fingerprintOfB64(id.publicBundleB64))
    }

    @Test
    fun announceSignatureRoundTrip() {
        val id = Crypto.generateIdentity()
        val announce = Crypto.signAnnounce(
            id,
            AnnounceDto("alice", id.publicBundleB64, "", 4433, UserStatus.DISCOVERABLE, 123L),
        )
        assertTrue(Crypto.verifyAnnounce(announce))
        assertFalse(Crypto.verifyAnnounce(announce.copy(username = "mallory")))
    }

    @Test
    fun sessionKeysMatchOnBothSides() {
        val a = Crypto.generateIdentity()
        val b = Crypto.generateIdentity()
        val ka = Crypto.deriveSessionKey(a.dhPrivate, a.publicBundle, b.publicBundle)
        val kb = Crypto.deriveSessionKey(b.dhPrivate, b.publicBundle, a.publicBundle)
        assertTrue(ka.contentEquals(kb))

        val frame = Crypto.sealChat(ka, ChatPayload(ChatKind.TEXT, a.fingerprint, 1L, "hello"))
        val opened = Crypto.openChat(kb, frame)
        assertNotNull(opened)
        assertEquals("hello", opened.text)

        val c = Crypto.generateIdentity()
        val kc = Crypto.deriveSessionKey(c.dhPrivate, c.publicBundle, a.publicBundle)
        assertNull(Crypto.openChat(kc, frame))
    }

    @Test
    fun blobRoundTripAndNukeMakesUnreadable() {
        val id = Crypto.generateIdentity()
        val key = Crypto.deriveLogKey(id)
        val blob = Crypto.sealBlob(key, "secret log".encodeToByteArray())
        assertEquals("secret log", Crypto.openBlob(key, blob)!!.decodeToString())
        val newKey = Crypto.deriveLogKey(Crypto.generateIdentity())
        assertNull(Crypto.openBlob(newKey, blob))
    }

    @Test
    fun shareCodeParsing() {
        val code = ShareCode.parse("my.user_name#85sf69")
        assertNotNull(code)
        assertEquals("my.user_name", code.username)
        assertEquals("85SF69", code.fingerprint)
        assertNull(ShareCode.parse("nohash"))
        assertNull(ShareCode.parse("bad#OOOOOO"))
        assertNull(ShareCode.parse("bad#12345"))
    }
}
