package com.pipi.shared

/**
 * `username#85SF69` style share code. The hash part is the short public-key
 * fingerprint produced by [Crypto.fingerprint].
 */
data class ShareCode(val username: String, val fingerprint: String) {
    override fun toString(): String = format(username, fingerprint)

    companion object {
        const val FINGERPRINT_LENGTH = 6

        /** Crockford-style base32 alphabet: digits + uppercase letters without I, L, O, U. */
        const val FINGERPRINT_ALPHABET = "0123456789ABCDEFGHJKMNPQRSTVWXYZ"

        private val USERNAME_REGEX = Regex("^[A-Za-z0-9_.-]{2,24}$")
        private val CODE_REGEX = Regex("^([A-Za-z0-9_.-]{2,24})#([0-9A-Za-z]{6})$")

        fun format(username: String, fingerprint: String): String = "$username#${normalizeFingerprint(fingerprint)}"

        fun isValidUsername(username: String): Boolean = USERNAME_REGEX.matches(username)

        fun normalizeFingerprint(fp: String): String = fp.trim().uppercase()

        fun isValidFingerprint(fp: String): Boolean {
            val n = normalizeFingerprint(fp)
            return n.length == FINGERPRINT_LENGTH && n.all { it in FINGERPRINT_ALPHABET }
        }

        fun parse(raw: String): ShareCode? {
            val m = CODE_REGEX.matchEntire(raw.trim()) ?: return null
            val fp = normalizeFingerprint(m.groupValues[2])
            if (!isValidFingerprint(fp)) return null
            return ShareCode(m.groupValues[1], fp)
        }
    }
}
