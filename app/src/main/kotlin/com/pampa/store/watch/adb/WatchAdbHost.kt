@file:Suppress("DEPRECATION")
package com.pampa.store.watch.adb

import java.math.BigInteger
import java.security.KeyPairGenerator
import java.security.PrivateKey
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.util.Date
import org.bouncycastle.jce.X509Principal
import org.bouncycastle.x509.X509V3CertificateGenerator

internal class WatchAdbHost : AutoCloseable {
    val publicKey: java.security.PublicKey
    @Volatile var privateKey: PrivateKey?
        private set
    val certificate: X509Certificate

    init {
        val pair = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()
        publicKey = pair.public
        privateKey = pair.private
        val now = System.currentTimeMillis()
        val generated = X509V3CertificateGenerator().apply {
            val name = X509Principal("CN=Pampa Store")
            setSerialNumber(BigInteger.valueOf(now))
            setIssuerDN(name)
            setSubjectDN(name)
            setNotBefore(Date(now - 86_400_000))
            setNotAfter(Date(now + 86_400_000))
            setPublicKey(pair.public)
            setSignatureAlgorithm("SHA512withRSA")
        }.generate(pair.private)
        // B1. Anche alla prima generazione, la pubblica deve venire dalla factory Android.
        certificate = CertificateFactory.getInstance("X.509")
            .generateCertificate(generated.encoded.inputStream()) as X509Certificate
        check(certificate.publicKey.encoded.contentEquals(publicKey.encoded))
        certificate.verify(publicKey)
    }

    override fun close() {
        val key = privateKey
        privateKey = null
        // Alcuni provider non supportano destroy(). Mai esportata o scritta su disco.
        runCatching { key?.destroy() }
    }
}
