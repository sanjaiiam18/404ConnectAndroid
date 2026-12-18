package com.os404.connect.core.security

import com.os404.connect.core.protocol.DeviceType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetAddress
import java.security.cert.CertificateException
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.concurrent.Executors
import javax.net.ssl.SSLServerSocket
import javax.net.ssl.SSLSocket

class SecurityAndTlsTests {

    @Test
    fun `sas verification code is symmetric and 6 digits`() {
        val fpA = "0123456789abcdef".repeat(4)
        val fpB = "fedcba9876543210".repeat(4)
        val challenge = PairingCrypto.generateChallenge()

        val codeAB = PairingCrypto.computeVerificationCode(fpA, fpB, challenge)
        val codeBA = PairingCrypto.computeVerificationCode(fpB, fpA, challenge)

        assertEquals(6, codeAB.length)
        assertEquals(codeAB, codeBA)
        assertTrue(codeAB.all { it.isDigit() })
    }

    @Test
    fun `ecdsa transcript signature verifies against authentic peer cert only`() {
        val idA = SoftwareDeviceIdentityProvider("dev-a", "Phone").getOrCreateIdentity()
        val idB = SoftwareDeviceIdentityProvider("dev-b", "Laptop", DeviceType.LAPTOP).getOrCreateIdentity()
        val challenge = PairingCrypto.generateChallenge()

        val transcript = PairingCrypto.pairingTranscript(
            initiatorId = idA.deviceId,
            initiatorFp = idA.certFingerprint,
            responderId = idB.deviceId,
            responderFp = idB.certFingerprint,
            challenge = challenge
        )
        val sig = PairingCrypto.signTranscriptBase64(idA.privateKey, transcript)

        assertTrue(PairingCrypto.verifyCertSignatureBase64(idA.certDer, transcript, sig))
        assertFalse(PairingCrypto.verifyCertSignatureBase64(idB.certDer, transcript, sig))
    }

    @Test(expected = CertificateException::class)
    fun `pinning trust manager rejects wrong fingerprint`() {
        val id = SoftwareDeviceIdentityProvider().getOrCreateIdentity()
        val wrongPin = "f".repeat(64)
        val tm = PinningX509TrustManager(wrongPin)
        tm.checkServerTrusted(arrayOf(id.certificate), "ECDHE_ECDSA")
    }

    @Test(expected = CertificateException::class)
    fun `pinning trust manager rejects expired certificate`() {
        val kpg = java.security.KeyPairGenerator.getInstance("EC")
        kpg.initialize(java.security.spec.ECGenParameterSpec("secp256r1"))
        val kp = kpg.generateKeyPair()
        val past = Instant.now().minus(4000, ChronoUnit.DAYS)
        val expiredCert = X509CertificateGenerator.generateSelfSigned("expired-dev", kp.public, kp.private, now = past)
        val fp = PairingCrypto.sha256Hex(expiredCert.encoded)
        val tm = PinningX509TrustManager(fp)
        tm.checkServerTrusted(arrayOf(expiredCert), "ECDHE_ECDSA")
    }

    @Test
    fun `mtls 1_3 handshake succeeds with pinned fingerprint and fails with wrong pin`() {
        val serverId = SoftwareDeviceIdentityProvider("srv-1", "404OS", DeviceType.DESKTOP).getOrCreateIdentity()
        val clientId = SoftwareDeviceIdentityProvider("cli-1", "Android", DeviceType.PHONE).getOrCreateIdentity()

        val serverCtx = PinningSslContextFactory.createServerSslContext(serverId, clientId.certFingerprint)
        val serverSocket = serverCtx.serverSocketFactory.createServerSocket(0, 1, InetAddress.getLoopbackAddress()) as SSLServerSocket
        serverSocket.needClientAuth = true
        serverSocket.enabledProtocols = arrayOf("TLSv1.3")

        val exec = Executors.newSingleThreadExecutor()
        val serverFuture = exec.submit<String> {
            val accepted = serverSocket.accept() as SSLSocket
            accepted.startHandshake()
            val proto = accepted.session.protocol
            accepted.close()
            proto
        }

        // Valid pin succeeds
        val goodClientCtx = PinningSslContextFactory.createClientSslContext(clientId, serverId.certFingerprint)
        val goodSock = goodClientCtx.socketFactory.createSocket("127.0.0.1", serverSocket.localPort) as SSLSocket
        goodSock.enabledProtocols = arrayOf("TLSv1.3")
        goodSock.startHandshake()
        assertEquals("TLSv1.3", goodSock.session.protocol)
        goodSock.close()
        assertEquals("TLSv1.3", serverFuture.get())

        // Wrong pin is rejected during TLS handshake
        val serverFuture2 = exec.submit {
            runCatching {
                val accepted = serverSocket.accept() as SSLSocket
                accepted.startHandshake()
                accepted.close()
            }
        }
        val badClientCtx = PinningSslContextFactory.createClientSslContext(clientId, "0".repeat(64))
        val badSock = badClientCtx.socketFactory.createSocket("127.0.0.1", serverSocket.localPort) as SSLSocket
        badSock.enabledProtocols = arrayOf("TLSv1.3")
        var handshakeFailed = false
        try {
            badSock.startHandshake()
        } catch (_: Exception) {
            handshakeFailed = true
        } finally {
            runCatching { badSock.close() }
        }
        assertTrue(handshakeFailed)
        serverFuture2.get()
        serverSocket.close()
        exec.shutdown()
    }
}
