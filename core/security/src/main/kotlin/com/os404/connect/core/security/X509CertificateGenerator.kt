package com.os404.connect.core.security

import org.bouncycastle.asn1.x500.X500Name
import org.bouncycastle.asn1.x509.BasicConstraints
import org.bouncycastle.asn1.x509.Extension
import org.bouncycastle.asn1.x509.GeneralName
import org.bouncycastle.asn1.x509.GeneralNames
import org.bouncycastle.cert.jcajce.JcaX509CertificateConverter
import org.bouncycastle.cert.jcajce.JcaX509v3CertificateBuilder
import org.bouncycastle.operator.jcajce.JcaContentSignerBuilder
import java.math.BigInteger
import java.security.PrivateKey
import java.security.PublicKey
import java.security.SecureRandom
import java.security.cert.X509Certificate
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.Date

/**
 * Generates self-signed ECDSA P-256 X.509 certificates matching 404OS Connect identity semantics:
 * `CN=<deviceId>, O=404OS Connect` with SAN URI `urn:404os:device:<deviceId>`.
 */
object X509CertificateGenerator {
    private val random = SecureRandom()

    fun generateSelfSigned(
        deviceId: String,
        publicKey: PublicKey,
        privateKey: PrivateKey,
        now: Instant = Instant.now()
    ): X509Certificate {
        val subject = X500Name("CN=$deviceId, O=404OS Connect")
        val serial = BigInteger(128, random).abs().max(BigInteger.ONE)
        val notBefore = Date.from(now.minus(1, ChronoUnit.DAYS))
        val notAfter = Date.from(now.plus(3650, ChronoUnit.DAYS))

        val builder = JcaX509v3CertificateBuilder(
            subject,
            serial,
            notBefore,
            notAfter,
            subject,
            publicKey
        )

        builder.addExtension(Extension.basicConstraints, true, BasicConstraints(false))
        val san = GeneralNames(GeneralName(GeneralName.uniformResourceIdentifier, "urn:404os:device:$deviceId"))
        builder.addExtension(Extension.subjectAlternativeName, false, san)

        // Intentionally omit explicit provider so AndroidKeyStore PrivateKey routes to AndroidKeyStore SPI.
        val signer = JcaContentSignerBuilder("SHA256withECDSA").build(privateKey)
        val holder = builder.build(signer)
        return JcaX509CertificateConverter().getCertificate(holder)
    }
}
