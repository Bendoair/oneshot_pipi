package com.pipi.client.p2p

import org.bouncycastle.asn1.x500.X500Name
import org.bouncycastle.cert.jcajce.JcaX509CertificateConverter
import org.bouncycastle.cert.jcajce.JcaX509v3CertificateBuilder
import org.bouncycastle.operator.jcajce.JcaContentSignerBuilder
import java.math.BigInteger
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.SecureRandom
import java.util.Date

/**
 * Throwaway self-signed TLS certificate for the QUIC transport. QUIC/TLS 1.3
 * requires a server certificate, but peers do not trust it: authentication
 * happens end-to-end at the application layer with the identity keys.
 */
object TransportCert {
    const val ALIAS = "pipi-transport"
    val PASSWORD: CharArray = "pipi".toCharArray()

    @Volatile
    private var cached: KeyStore? = null

    fun keyStore(): KeyStore = cached ?: synchronized(this) { cached ?: create().also { cached = it } }

    private fun create(): KeyStore {
        val kpg = KeyPairGenerator.getInstance("RSA")
        kpg.initialize(2048)
        val kp = kpg.generateKeyPair()

        val now = Date()
        val until = Date(now.time + 365L * 24 * 60 * 60 * 1000)
        val subject = X500Name("CN=pipi-peer")
        val builder = JcaX509v3CertificateBuilder(
            subject,
            BigInteger(64, SecureRandom()),
            now,
            until,
            subject,
            kp.public,
        )
        val signer = JcaContentSignerBuilder("SHA256withRSA").build(kp.private)
        val cert = JcaX509CertificateConverter().getCertificate(builder.build(signer))

        val ks = KeyStore.getInstance("PKCS12")
        ks.load(null, null)
        ks.setKeyEntry(ALIAS, kp.private, PASSWORD, arrayOf(cert))
        return ks
    }
}
