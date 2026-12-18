package com.os404.connect.core.security

import java.io.ByteArrayInputStream
import java.security.MessageDigest
import java.security.PrivateKey
import java.security.SecureRandom
import java.security.Signature
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.util.Base64
import java.util.Locale

/**
 * Cryptographic primitives matching the 404 Connect Rust daemon (`connect-security`):
 * - CSPRNG 32-byte base64url (no padding) pairing challenges
 * - Symmetric 6-digit Short Authentication String (SAS) bound to both cert fingerprints + challenge
 * - Canonical `404CONNECT-PAIR-V1` ECDSA P-256 SHA-256 ASN.1 transcript signing & verification
 */
object PairingCrypto {
    private val secureRandom = SecureRandom()

    fun generateChallenge(): String {
        val bytes = ByteArray(32)
        secureRandom.nextBytes(bytes)
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
    }

    fun computeVerificationCode(fpA: String, fpB: String, challenge: String): String {
        val normA = fpA.lowercase(Locale.US)
        val normB = fpB.lowercase(Locale.US)
        val (first, second) = if (normA <= normB) normA to normB else normB to normA
        val material = "404CONNECT-SAS-V1|$first|$second|$challenge".encodeToByteArray()
        val digest = MessageDigest.getInstance("SHA-256").digest(material)
        val unsignedInt = ((digest[0].toLong() and 0xFFL) shl 24) or
            ((digest[1].toLong() and 0xFFL) shl 16) or
            ((digest[2].toLong() and 0xFFL) shl 8) or
            (digest[3].toLong() and 0xFFL)
        val code = unsignedInt % 1_000_000L
        return String.format(Locale.US, "%06d", code)
    }

    fun pairingTranscript(
        initiatorId: String,
        initiatorFp: String,
        responderId: String,
        responderFp: String,
        challenge: String
    ): ByteArray {
        val normInitFp = initiatorFp.lowercase(Locale.US)
        val normRespFp = responderFp.lowercase(Locale.US)
        return "404CONNECT-PAIR-V1|$initiatorId|$normInitFp|$responderId|$normRespFp|$challenge"
            .encodeToByteArray()
    }

    fun signTranscript(privateKey: PrivateKey, transcript: ByteArray): ByteArray {
        val signer = Signature.getInstance("SHA256withECDSA")
        signer.initSign(privateKey)
        signer.update(transcript)
        return signer.sign()
    }

    fun signTranscriptBase64(privateKey: PrivateKey, transcript: ByteArray): String {
        return Base64.getEncoder().encodeToString(signTranscript(privateKey, transcript))
    }

    fun verifyCertSignature(certDer: ByteArray, transcript: ByteArray, signatureBytes: ByteArray): Boolean {
        val cf = CertificateFactory.getInstance("X.509")
        val cert = cf.generateCertificate(ByteArrayInputStream(certDer)) as X509Certificate
        val verifier = Signature.getInstance("SHA256withECDSA")
        verifier.initVerify(cert.publicKey)
        verifier.update(transcript)
        return verifier.verify(signatureBytes)
    }

    fun verifyCertSignatureBase64(certDer: ByteArray, transcript: ByteArray, signatureBase64: String): Boolean {
        val sigBytes = try {
            Base64.getDecoder().decode(signatureBase64)
        } catch (_: IllegalArgumentException) {
            return false
        }
        return verifyCertSignature(certDer, transcript, sigBytes)
    }

    fun sha256Hex(bytes: ByteArray): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
        val hexChars = CharArray(digest.size * 2)
        val alphabet = "0123456789abcdef"
        for (i in digest.indices) {
            val v = digest[i].toInt() and 0xFF
            hexChars[i * 2] = alphabet[v ushr 4]
            hexChars[i * 2 + 1] = alphabet[v and 0x0F]
        }
        return String(hexChars)
    }

    fun formatFingerprintShort(fp: String): String {
        val clean = fp.lowercase(Locale.US)
        return if (clean.length >= 16) {
            "${clean.take(8)}...${clean.takeLast(8)}"
        } else {
            clean
        }
    }
}
