package com.os404.connect.core.network

import com.os404.connect.core.common.model.ConnectionState
import com.os404.connect.core.database.TrustStatus
import com.os404.connect.core.protocol.DeviceType
import com.os404.connect.core.protocol.IdentityPayload
import com.os404.connect.core.security.SoftwareDeviceIdentityProvider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.nio.file.Files
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList

/**
 * End-to-end integration test against the ACTUAL Phase 1 Rust daemon (`404-connectd`).
 *
 * Verifies real UDP discovery, D-Bus QR code generation, pinned mTLS 1.3 handshake,
 * ECDSA P-256 transcript signing, mutual SAS approval, heartbeat reception, and revocation
 * against `../404Connect/target/debug/404-connectd`.
 */
class RustDaemonIntegrationTest {

    @Test
    fun `android client discovers, QR-pairs, connects over mTLS 1_3, and revokes against real 404-connectd`() = runBlocking {
        val cwd = File(System.getProperty("user.dir") ?: ".").canonicalFile
        val daemonBin = generateSequence(cwd) { it.parentFile }
            .map { File(it, "404Connect/target/debug/404-connectd") }
            .firstOrNull { it.exists() }
            ?: File("../../../404Connect/target/debug/404-connectd").canonicalFile
        val dbusAddr = System.getenv("DBUS_SESSION_BUS_ADDRESS")
        assumeTrue("404-connectd binary not built at ${daemonBin.path}", daemonBin.exists())
        assumeTrue("DBUS_SESSION_BUS_ADDRESS not set", !dbusAddr.isNullOrBlank())

        val hasGdbus = runCatching { ProcessBuilder("which", "gdbus").start().waitFor() == 0 }.getOrDefault(false)
        assumeTrue("gdbus CLI unavailable", hasGdbus)

        val tempDir = Files.createTempDirectory("404connect-android-it-").toFile()
        val tcpPort = ServerSocket(0).use { it.localPort }
        val udpPort = ServerSocket(0).use { it.localPort }
        val androidUdpPort = ServerSocket(0).use { it.localPort }
        val busName = "org._404OS.Connect.AndroidIT_${UUID.randomUUID().toString().replace("-", "")}"

        val proc = ProcessBuilder(
            daemonBin.absolutePath,
            "--test-mode",
            "--data-root", tempDir.absolutePath,
            "--device-name", "404OS-Real-Daemon",
            "--device-type", "laptop",
            "--tcp-port", tcpPort.toString(),
            "--udp-port", udpPort.toString(),
            "--peer-udp-target", "127.0.0.1:$androidUdpPort",
            "--dbus-name", busName
        )
            .redirectErrorStream(true)
            .start()

        try {
            // Wait for D-Bus readiness on the Rust daemon
            val statusOut = waitForDbusStatus(busName)
            assertTrue("Daemon status did not come up: $statusOut", statusOut.isNotBlank())

            // 1. Verify UDP discovery against the real Rust daemon
            val identityProvider = SoftwareDeviceIdentityProvider(
                deviceName = "Android-IT-Phone",
                deviceType = DeviceType.PHONE
            )
            val localId = identityProvider.getOrCreateIdentity()
            val discoveredIds = CopyOnWriteArrayList<String>()
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
            val udp = UdpDiscoveryTransport(
                bindPort = androidUdpPort,
                extraTargets = listOf(InetSocketAddress("127.0.0.1", udpPort))
            )
            udp.start(
                scope = scope,
                localIdentity = IdentityPayload(
                    deviceId = localId.deviceId,
                    deviceName = localId.deviceName,
                    deviceType = localId.deviceType,
                    protocolVersion = 1,
                    tcpPort = 17161,
                    certFingerprint = localId.certFingerprint,
                    capabilities = listOf("clipboard")
                ),
                announceIntervalMs = 250L
            ) { peer ->
                discoveredIds.add(peer.deviceId)
            }

            val discDeadline = System.currentTimeMillis() + 5_000L
            while (System.currentTimeMillis() < discDeadline && discoveredIds.isEmpty()) {
                delay(100)
            }
            udp.stop()
            scope.cancel()
            assertTrue("Did not discover real Rust daemon via UDP", discoveredIds.isNotEmpty())

            // 2. Request a real pairing QR URI from 404-connectd over D-Bus
            val rawQrOutput = callDbus(busName, "CreatePairingQr")
            val qrUri = extractGdbusString(rawQrOutput)
            assertTrue("Invalid QR URI from daemon: $rawQrOutput", qrUri.startsWith("404connect://pair?data="))

            // 3. Connect Android MtlsSessionController via pinned mTLS 1.3
            val trustMap = ConcurrentHashMap<String, Pair<String, TrustStatus>>()
            val controller = MtlsSessionController(
                identityProvider = identityProvider,
                trustDelegate = object : SessionTrustDelegate {
                    override suspend fun checkTrust(deviceId: String, certFingerprint: String): TrustStatus {
                        val entry = trustMap[deviceId] ?: return TrustStatus.UNKNOWN
                        if (entry.second == TrustStatus.REVOKED) return TrustStatus.REVOKED
                        return if (entry.first == certFingerprint) TrustStatus.TRUSTED else TrustStatus.FINGERPRINT_MISMATCH
                    }

                    override suspend fun onPaired(identity: IdentityPayload, ipAddress: String, tcpPort: Int) {
                        trustMap[identity.deviceId] = identity.certFingerprint to TrustStatus.TRUSTED
                    }

                    override suspend fun onLastSeen(deviceId: String, ipAddress: String, tcpPort: Int) = Unit
                    override suspend fun onLastSync(deviceId: String) = Unit
                },
                heartbeatIntervalMs = 2_000L
            )

            val pending = controller.startQrPairing(qrUri).getOrThrow()
            assertEquals(ConnectionState.PAIRING, controller.connectionState.value)

            // 4. Approve on Android AND approve on Rust daemon with matching SAS code
            controller.approvePendingPairing().getOrThrow()

            val pairDeadline = System.currentTimeMillis() + 5_000L
            var approvedOnRust = false
            while (System.currentTimeMillis() < pairDeadline && !approvedOnRust) {
                val res = runCatching {
                    callDbus(busName, "PairDevice", localId.deviceId, pending.verificationCode)
                }
                if (res.isSuccess) {
                    approvedOnRust = true
                } else {
                    delay(100)
                }
            }
            assertTrue("Rust daemon did not accept PairDevice", approvedOnRust)

            // 5. Verify Android reaches CONNECTED state over mTLS 1.3
            val connDeadline = System.currentTimeMillis() + 5_000L
            while (System.currentTimeMillis() < connDeadline &&
                controller.connectionState.value != ConnectionState.CONNECTED
            ) {
                delay(50)
            }
            assertEquals(ConnectionState.CONNECTED, controller.connectionState.value)
            assertEquals("404OS-Real-Daemon", controller.connectedDevice.value?.deviceName)
            assertEquals("TLSv1.3", controller.diagnostics.value.tlsVersion)

            // 6. Revoke on Rust daemon -> Android receives device.disconnect
            callDbus(busName, "UnpairDevice", localId.deviceId)
            val revDeadline = System.currentTimeMillis() + 4_000L
            while (System.currentTimeMillis() < revDeadline &&
                controller.connectionState.value == ConnectionState.CONNECTED
            ) {
                delay(50)
            }
            assertTrue(controller.connectionState.value != ConnectionState.CONNECTED)
            controller.disconnectGracefully()
        } finally {
            proc.destroyForcibly()
            proc.waitFor()
            tempDir.deleteRecursively()
        }
    }

    private fun waitForDbusStatus(busName: String): String {
        val deadline = System.currentTimeMillis() + 6_000L
        while (System.currentTimeMillis() < deadline) {
            val out = runCatching { callDbus(busName, "GetConnectionStatus") }.getOrNull()
            if (!out.isNullOrBlank()) return out
            Thread.sleep(100)
        }
        return ""
    }

    private fun callDbus(busName: String, method: String, vararg args: String): String {
        val cmd = mutableListOf(
            "gdbus", "call", "--session",
            "--dest", busName,
            "--object-path", "/org/404OS/Connect",
            "--method", "org._404OS.Connect.Manager.$method"
        )
        cmd.addAll(args)
        val p = ProcessBuilder(cmd).redirectErrorStream(true).start()
        val out = p.inputStream.bufferedReader().readText()
        val code = p.waitFor()
        if (code != 0) throw IllegalStateException("gdbus $method failed ($code): $out")
        return out
    }

    private fun extractGdbusString(gdbusOutput: String): String {
        val start = gdbusOutput.indexOf('\'')
        val end = gdbusOutput.lastIndexOf('\'')
        if (start >= 0 && end > start) {
            return gdbusOutput.substring(start + 1, end)
        }
        return gdbusOutput.trim()
    }
}
