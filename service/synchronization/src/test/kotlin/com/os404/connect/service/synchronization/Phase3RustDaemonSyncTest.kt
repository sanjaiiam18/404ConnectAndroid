package com.os404.connect.service.synchronization

import com.os404.connect.core.common.model.ConnectionState
import com.os404.connect.core.common.sync.AndroidMediaSnapshot
import com.os404.connect.core.common.sync.AndroidNotificationSignal
import com.os404.connect.core.common.sync.MediaSessionBridge
import com.os404.connect.core.common.sync.NotificationEventBridge
import com.os404.connect.core.common.sync.Phase5ContinuityBridge
import com.os404.connect.core.common.sync.RemoteInputCommandEvent
import com.os404.connect.core.database.ClipboardEventEntity
import com.os404.connect.core.database.DeviceStatusEntity
import com.os404.connect.core.database.NotificationEntity
import com.os404.connect.core.database.SyncEventEntity
import com.os404.connect.core.database.SyncPreferencesEntity
import com.os404.connect.core.database.TransferEntity
import com.os404.connect.core.database.TrustStatus
import com.os404.connect.core.database.UserPreferences
import com.os404.connect.core.network.MtlsSessionController
import com.os404.connect.core.network.SessionTrustDelegate
import com.os404.connect.core.protocol.DeviceStatusUpdatePayload
import com.os404.connect.core.protocol.DeviceType
import com.os404.connect.core.protocol.IdentityPayload
import com.os404.connect.core.protocol.MediaStreamCodec
import com.os404.connect.core.security.SoftwareDeviceIdentityProvider
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.io.FileInputStream
import java.io.InputStream
import java.net.ServerSocket
import java.nio.file.Files
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList

private class TestInMemorySyncStorage(
    initialPrefs: UserPreferences = UserPreferences(
        onboardingCompleted = true,
        autoReconnect = true,
        clipboardSyncEnabled = true,
        notificationsSyncEnabled = true,
        fileTransferEnabled = true,
        deviceStatusSyncEnabled = true
    )
) : SyncStorage {
    private val prefsFlow = MutableStateFlow(initialPrefs)
    private val syncEventsFlow = MutableStateFlow<List<SyncEventEntity>>(emptyList())
    private val clipEventsFlow = MutableStateFlow<List<ClipboardEventEntity>>(emptyList())
    private val transfersFlow = MutableStateFlow<List<TransferEntity>>(emptyList())
    private val notificationsFlow = MutableStateFlow<List<NotificationEntity>>(emptyList())
    private val statusFlow = MutableStateFlow<List<DeviceStatusEntity>>(emptyList())
    private val devPrefs = ConcurrentHashMap<String, SyncPreferencesEntity>()
    private val seenEventIds = ConcurrentHashMap.newKeySet<String>()

    override val userPreferences: Flow<UserPreferences> = prefsFlow
    override fun observeSyncEvents(limit: Int): Flow<List<SyncEventEntity>> = syncEventsFlow.map { it.take(limit) }
    override fun observeClipboardEvents(limit: Int): Flow<List<ClipboardEventEntity>> = clipEventsFlow.map { it.take(limit) }
    override fun observeTransfers(limit: Int): Flow<List<TransferEntity>> = transfersFlow.map { it.take(limit) }
    override fun observeNotifications(limit: Int): Flow<List<NotificationEntity>> = notificationsFlow.map { it.take(limit) }
    override fun observeDeviceStatuses(): Flow<List<DeviceStatusEntity>> = statusFlow

    override suspend fun currentUserPreferences(): UserPreferences = prefsFlow.value
    override suspend fun getDevicePreferences(deviceId: String): SyncPreferencesEntity =
        devPrefs[deviceId] ?: SyncPreferencesEntity(deviceId = deviceId)
    override suspend fun saveDevicePreferences(prefs: SyncPreferencesEntity) {
        devPrefs[prefs.deviceId] = prefs
    }

    override suspend fun hasSyncEvent(eventId: String): Boolean = seenEventIds.contains(eventId)
    override suspend fun recordSyncEvent(entry: SyncEventEntity) {
        seenEventIds.add(entry.eventId)
        syncEventsFlow.value = listOf(entry) + syncEventsFlow.value.filterNot { it.eventId == entry.eventId }
    }
    override suspend fun recordClipboardEvent(entry: ClipboardEventEntity) {
        clipEventsFlow.value = listOf(entry) + clipEventsFlow.value
    }
    override suspend fun upsertTransfer(entry: TransferEntity) {
        transfersFlow.value = listOf(entry) + transfersFlow.value.filterNot { it.transferId == entry.transferId }
    }
    override suspend fun getTransfer(transferId: String): TransferEntity? =
        transfersFlow.value.firstOrNull { it.transferId == transferId }
    override suspend fun updateTransferProgress(transferId: String, bytes: Long, state: String, error: String?) {
        transfersFlow.value = transfersFlow.value.map {
            if (it.transferId == transferId) it.copy(bytesTransferred = bytes, state = state, error = error) else it
        }
    }
    override suspend fun completeTransfer(
        transferId: String,
        bytes: Long,
        path: String,
        sha256: String?,
        verified: Boolean,
        state: String,
        error: String?
    ) {
        transfersFlow.value = transfersFlow.value.map {
            if (it.transferId == transferId) {
                it.copy(
                    bytesTransferred = bytes,
                    localUriOrPath = path,
                    actualSha256 = sha256,
                    verified = verified,
                    state = state,
                    error = error
                )
            } else it
        }
    }

    override suspend fun upsertNotification(entry: NotificationEntity) {
        notificationsFlow.value = listOf(entry) + notificationsFlow.value.filterNot {
            it.deviceId == entry.deviceId && it.notificationId == entry.notificationId
        }
    }
    override suspend fun markNotificationDismissed(deviceId: String, notificationId: String) {
        notificationsFlow.value = notificationsFlow.value.map {
            if (it.deviceId == deviceId && it.notificationId == notificationId) it.copy(dismissed = true) else it
        }
    }
    override suspend fun upsertDeviceStatus(entry: DeviceStatusEntity) {
        statusFlow.value = listOf(entry) + statusFlow.value.filterNot { it.deviceId == entry.deviceId }
    }
}

private class TestJvmSyncPlatform(
    private val dlDir: File
) : LocalSyncPlatform {
    @Volatile
    var clipboardText: String? = null
    @Volatile
    var clipboardSensitive: Boolean = false

    override fun readClipboardText(): Pair<String, Boolean>? =
        clipboardText?.let { it to clipboardSensitive }

    override fun writeClipboardText(text: String) {
        clipboardText = text
        clipboardSensitive = false
    }

    override fun inspectSource(sourceRef: String): LocalFileDescriptor? {
        val f = File(sourceRef)
        if (!f.isFile || !f.canRead()) return null
        return LocalFileDescriptor(f.absolutePath, f.name, f.length(), "application/octet-stream")
    }

    override fun openSourceStream(sourceRef: String): InputStream? {
        val f = File(sourceRef)
        return if (f.isFile && f.canRead()) FileInputStream(f) else null
    }

    override fun downloadDirectory(): File = dlDir.apply { mkdirs() }
    override fun availableDownloadBytes(): Long = 10L * 1024L * 1024L * 1024L

    override fun collectDeviceStatus(
        activePlugins: List<String>,
        connectionState: String
    ): DeviceStatusUpdatePayload = DeviceStatusUpdatePayload(
        online = true,
        batteryPercent = 87,
        charging = true,
        deviceModel = "Pixel Test 404",
        connectionState = connectionState,
        lastSyncUnix = System.currentTimeMillis() / 1000L,
        wifiConnected = true,
        signalStrengthDbm = -52,
        activePlugins = activePlugins
    )
}

/**
 * Full Phase 3 cross-platform integration tests running Android's [SynchronizationEngine]
 * and [MtlsSessionController] directly against the REAL Rust `404-connectd` daemon over D-Bus and mTLS 1.3.
 */
class Phase3RustDaemonSyncTest {

    @Test
    fun `android sync engine exchanges clipboard, files, notifications, status, and recovers across reconnect against real 404-connectd`() = runBlocking {
        val cwd = File(System.getProperty("user.dir") ?: ".").canonicalFile
        val daemonBin = generateSequence(cwd) { it.parentFile }
            .map { File(it, "404Connect/target/debug/404-connectd") }
            .firstOrNull { it.exists() }
            ?: File("../../../404Connect/target/debug/404-connectd").canonicalFile
        val dbusAddr = System.getenv("DBUS_SESSION_BUS_ADDRESS")
        assumeTrue("404-connectd binary not built at ${daemonBin.path}", daemonBin.exists())
        assumeTrue("DBUS_SESSION_BUS_ADDRESS not set", !dbusAddr.isNullOrBlank())

        val tempDir = Files.createTempDirectory("404connect-p3-sync-").toFile()
        val daemonRoot = File(tempDir, "daemon").apply { mkdirs() }
        val androidDlDir = File(tempDir, "android_downloads").apply { mkdirs() }
        val rustDlDir = File(tempDir, "rust_downloads").apply { mkdirs() }
        val tcpPort = ServerSocket(0).use { it.localPort }
        val udpPort = ServerSocket(0).use { it.localPort }
        val busName = "org._404OS.Connect.P3Sync_${UUID.randomUUID().toString().replace("-", "")}"

        var proc = startDaemon(daemonBin, daemonRoot, tcpPort, udpPort, busName, File(tempDir, "daemon.log"))

        try {
            assertTrue("Daemon D-Bus did not come up", waitForDbusStatus(busName).isNotBlank())

            val identityProvider = SoftwareDeviceIdentityProvider(
                deviceName = "Android-Phase3-IT",
                deviceType = DeviceType.PHONE
            )
            val localId = identityProvider.getOrCreateIdentity()
            val trustMap = ConcurrentHashMap<String, Pair<String, TrustStatus>>()
            val controller = MtlsSessionController(
                identityProvider = identityProvider,
                trustDelegate = object : SessionTrustDelegate {
                    override suspend fun checkTrust(deviceId: String, certFingerprint: String): TrustStatus {
                        val e = trustMap[deviceId] ?: return TrustStatus.UNKNOWN
                        return if (e.first == certFingerprint) e.second else TrustStatus.FINGERPRINT_MISMATCH
                    }
                    override suspend fun onPaired(identity: IdentityPayload, ipAddress: String, tcpPort: Int) {
                        trustMap[identity.deviceId] = identity.certFingerprint to TrustStatus.TRUSTED
                    }
                    override suspend fun onLastSeen(deviceId: String, ipAddress: String, tcpPort: Int) = Unit
                    override suspend fun onLastSync(deviceId: String) = Unit
                },
                heartbeatIntervalMs = 2_000L,
                baseReconnectDelayMs = 300L
            )

            val storage = TestInMemorySyncStorage(
                UserPreferences(
                    onboardingCompleted = true,
                    autoReconnect = true,
                    clipboardSyncEnabled = true,
                    notificationsSyncEnabled = true,
                    fileTransferEnabled = true,
                    deviceStatusSyncEnabled = true,
                    mediaIntegrationEnabled = true
                )
            )
            val platform = TestJvmSyncPlatform(androidDlDir)
            val syncEngine = SynchronizationEngine(identityProvider, controller, storage, platform)

            // Pair via QR
            val qrUri = extractGdbusString(callDbus(busName, "CreatePairingQr"))
            val pending = controller.startQrPairing(qrUri).getOrThrow()
            controller.approvePendingPairing().getOrThrow()
            retryUntil(5_000L) {
                runCatching { callDbus(busName, "PairDevice", localId.deviceId, pending.verificationCode) }.isSuccess
            }
            retryUntil(5_000L) { controller.connectionState.value == ConnectionState.CONNECTED }

            // Point Rust download dir to temp folder
            callDbus(
                busName,
                "SetSyncPreferences",
                "('', true, uint32 32768, true, '${rustDlDir.absolutePath}', true, true, true, true, @as [], true)"
            )

            // 1. Android clipboard -> Rust daemon
            platform.clipboardText = "Hello from Android Phase 3"
            val clipEvtId = syncEngine.syncCurrentClipboardFromForeground().getOrThrow()!!
            assertTrue(clipEvtId.isNotBlank())
            retryUntil(4_000L) {
                callDbus(busName, "ListSyncEvents", "uint32 50").contains(clipEvtId)
            }

            // 2. Linux clipboard -> Android
            callDbus(busName, "PushClipboard", localId.deviceId, "Hello from 404OS Laptop")
            retryUntil(4_000L) {
                platform.clipboardText == "Hello from 404OS Laptop"
            }

            // 3. Duplicate / loop prevention & sensitive content exclusion
            assertTrue(syncEngine.pushClipboardText("Hello from 404OS Laptop").isFailure)
            assertTrue(syncEngine.pushClipboardText("-----BEGIN RSA PRIVATE KEY-----\nsecret").isFailure)

            // 4. Small file transfer Android -> Rust daemon (with SHA-256 verification)
            val smallFile = File(tempDir, "small_note.txt").apply {
                writeText("404 Connect Phase 3 small file check!")
            }
            val smallTxIds = syncEngine.sendFiles(listOf(smallFile.absolutePath)).getOrThrow()
            retryUntil(6_000L) {
                val txOut = callDbus(busName, "ListTransfers", "uint32 50")
                txOut.contains(smallTxIds.first()) && txOut.contains("'completed'")
            }
            val receivedSmall = File(rustDlDir, "small_note.txt")
            assertTrue("Received small file missing on Rust side", receivedSmall.exists())
            assertEquals(smallFile.readText(), receivedSmall.readText())

            // 5. Large file transfer (2 MiB) Rust daemon -> Android (with SHA-256 verification)
            val largeFile = File(tempDir, "large_payload.bin")
            val largeBytes = ByteArray(2 * 1024 * 1024) { idx -> ((idx * 17 + 3) % 251).toByte() }
            largeFile.writeBytes(largeBytes)
            val largeOut = callDbus(busName, "SendFiles", localId.deviceId, "['${largeFile.absolutePath}']")
            assertTrue(largeOut.isNotBlank())
            retryUntil(10_000L) {
                val txs = storage.observeTransfers(20).first()
                txs.any { it.fileName == "large_payload.bin" && it.state == "completed" && it.verified }
            }
            val androidReceivedLarge = File(androidDlDir, "large_payload.bin")
            assertTrue(androidReceivedLarge.exists())
            assertArrayEquals(largeBytes, androidReceivedLarge.readBytes())

            // 6. Transfer cancellation
            val cancelFile = File(tempDir, "cancel_test.bin").apply { writeBytes(ByteArray(128 * 1024) { 7 }) }
            val cancelIds = syncEngine.sendFiles(listOf(cancelFile.absolutePath)).getOrThrow()
            syncEngine.cancelTransfer(cancelIds.first(), "user aborted").getOrThrow()
            assertEquals("cancelled", storage.getTransfer(cancelIds.first())?.state)

            // 7. Android notification forwarding + sensitive redaction + dismissal sync
            val dismissRecorded = CopyOnWriteArrayList<String>()
            val dismissJob = launch {
                NotificationEventBridge.dismissCommands.collect { dismissRecorded.add(it) }
            }
            NotificationEventBridge.emitPosted(
                AndroidNotificationSignal.Posted(
                    notificationId = "notif-p3-1",
                    systemKey = "0|com.example.chat|1|null|1000",
                    appName = "404 Chat",
                    packageName = "com.example.chat",
                    title = "New Message",
                    body = "See you on 404OS",
                    postedAtEpochSecs = System.currentTimeMillis() / 1000L,
                    dismissible = true,
                    isSensitive = false,
                    iconBase64 = null
                )
            )
            retryUntil(4_000L) {
                callDbus(busName, "ListNotifications", "uint32 50").contains("notif-p3-1")
            }
            callDbus(busName, "DismissNotification", localId.deviceId, "notif-p3-1")
            retryUntil(4_000L) { dismissRecorded.contains("notif-p3-1") }
            dismissJob.cancel()

            // 8. Battery & device status synchronization
            syncEngine.pushLocalDeviceStatus().getOrThrow()
            retryUntil(4_000L) {
                val st = callDbus(busName, "ListDeviceStatuses")
                st.contains("Pixel Test 404") && st.contains("87")
            }

            // 9. Unauthorized sync request (disabled plugin on Rust daemon)
            callDbus(busName, "DisablePlugin", "clipboard")
            val blockedClip = syncEngine.pushClipboardText("Should be rejected by disabled plugin")
            assertTrue(blockedClip.isSuccess)
            delay(250)
            assertTrue(!callDbus(busName, "ListSyncEvents", "uint32 20").contains("Should be rejected"))
            callDbus(busName, "EnablePlugin", "clipboard")

            // 10. Reconnection recovery after Rust daemon restart
            proc.destroyForcibly()
            proc.waitFor()
            retryUntil(5_000L) { controller.connectionState.value != ConnectionState.CONNECTED }

            // Queue clipboard while disconnected, then restart daemon on same data-root & port
            val queued = syncEngine.pushClipboardText("Queued while daemon restarted").getOrThrow()
            assertEquals("queued", queued)

            proc = startDaemon(daemonBin, daemonRoot, tcpPort, udpPort, busName, File(tempDir, "daemon2.log"))
            assertTrue(waitForDbusStatus(busName).isNotBlank())
            retryUntil(8_000L) { controller.connectionState.value == ConnectionState.CONNECTED }
            retryUntil(5_000L) {
                callDbus(busName, "ListSyncEvents", "uint32 50").contains("29 bytes")
            }

            controller.disconnectGracefully()
        } catch (t: Throwable) {
            val log1 = runCatching { File(tempDir, "daemon.log").readText() }.getOrDefault("")
            val log2 = runCatching { File(tempDir, "daemon2.log").readText() }.getOrDefault("")
            throw AssertionError("Test failed: ${t.message}\n--- DAEMON LOG 1 ---\n$log1\n--- DAEMON LOG 2 ---\n$log2", t)
        } finally {
            proc.destroyForcibly()
            proc.waitFor()
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun `android MediaSessionBridge syncs media metadata and handles SendMediaControl against real 404-connectd`(): Unit = runBlocking {
        val cwd = File(System.getProperty("user.dir") ?: ".").canonicalFile
        val daemonBin = generateSequence(cwd) { it.parentFile }
            .map { File(it, "404Connect/target/debug/404-connectd") }
            .firstOrNull { it.exists() }
            ?: File("../../../404Connect/target/debug/404-connectd").canonicalFile
        val dbusAddr = System.getenv("DBUS_SESSION_BUS_ADDRESS")
        assumeTrue("404-connectd binary not built at ${daemonBin.path}", daemonBin.exists())
        assumeTrue("DBUS_SESSION_BUS_ADDRESS not set", !dbusAddr.isNullOrBlank())

        val tempDir = Files.createTempDirectory("404connect-p4-media-").toFile()
        val daemonRoot = File(tempDir, "daemon").apply { mkdirs() }
        val androidDlDir = File(tempDir, "dl").apply { mkdirs() }
        val tcpPort = ServerSocket(0).use { it.localPort }
        val udpPort = ServerSocket(0).use { it.localPort }
        val busName = "org._404OS.Connect.P4Media_${UUID.randomUUID().toString().replace("-", "")}"
        val proc = startDaemon(daemonBin, daemonRoot, tcpPort, udpPort, busName, File(tempDir, "daemon.log"))

        try {
            assertTrue("Daemon D-Bus did not come up", waitForDbusStatus(busName).isNotBlank())

            val identityProvider = SoftwareDeviceIdentityProvider(
                deviceName = "Android-Phase4-Media",
                deviceType = DeviceType.PHONE
            )
            val localId = identityProvider.getOrCreateIdentity()
            val trustMap = ConcurrentHashMap<String, Pair<String, TrustStatus>>()
            val controller = MtlsSessionController(
                identityProvider = identityProvider,
                trustDelegate = object : SessionTrustDelegate {
                    override suspend fun checkTrust(deviceId: String, certFingerprint: String): TrustStatus {
                        val e = trustMap[deviceId] ?: return TrustStatus.UNKNOWN
                        return if (e.first == certFingerprint) e.second else TrustStatus.FINGERPRINT_MISMATCH
                    }
                    override suspend fun onPaired(identity: IdentityPayload, ipAddress: String, tcpPort: Int) {
                        trustMap[identity.deviceId] = identity.certFingerprint to TrustStatus.TRUSTED
                    }
                    override suspend fun onLastSeen(deviceId: String, ipAddress: String, tcpPort: Int) = Unit
                    override suspend fun onLastSync(deviceId: String) = Unit
                },
                heartbeatIntervalMs = 2_000L,
                baseReconnectDelayMs = 300L
            )
            val storage = TestInMemorySyncStorage(
                UserPreferences(
                    onboardingCompleted = true,
                    autoReconnect = true,
                    clipboardSyncEnabled = true,
                    notificationsSyncEnabled = true,
                    fileTransferEnabled = true,
                    deviceStatusSyncEnabled = true,
                    mediaIntegrationEnabled = true
                )
            )
            val platform = TestJvmSyncPlatform(androidDlDir)
            val syncEngine = SynchronizationEngine(identityProvider, controller, storage, platform)

            val receivedCommands = CopyOnWriteArrayList<String>()
            val collector = launch {
                MediaSessionBridge.controlCommands.collect { receivedCommands.add(it) }
            }

            val qrUri = extractGdbusString(callDbus(busName, "CreatePairingQr"))
            val pending = controller.startQrPairing(qrUri).getOrThrow()
            controller.approvePendingPairing().getOrThrow()
            retryUntil(5_000L) {
                runCatching { callDbus(busName, "PairDevice", localId.deviceId, pending.verificationCode) }.isSuccess
            }
            retryUntil(5_000L) { controller.connectionState.value == ConnectionState.CONNECTED }

            MediaSessionBridge.updateSnapshot(
                AndroidMediaSnapshot(
                    supported = true,
                    playerName = "Spotify",
                    title = "Midnight Runner",
                    artist = "404 Band",
                    album = "Neon City",
                    playbackState = "playing",
                    positionMs = 15_000L,
                    durationMs = 210_000L,
                    canPlay = false,
                    canPause = true,
                    canNext = true,
                    canPrevious = false
                )
            )
            retryUntil(5_000L) {
                val out = callDbus(busName, "GetMediaState", localId.deviceId)
                out.contains("Midnight Runner") && out.contains("true")
            }

            callDbus(busName, "SendMediaControl", localId.deviceId, "pause")
            retryUntil(4_000L) { receivedCommands.contains("pause") }
            assertTrue("Unsupported action 'previous' must be rejected",
                runCatching { callDbus(busName, "SendMediaControl", localId.deviceId, "previous") }.isFailure)

            collector.cancel()
            MediaSessionBridge.updateSnapshot(AndroidMediaSnapshot())
            controller.disconnectGracefully()
        } finally {
            proc.destroyForcibly()
            proc.waitFor()
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun `android phase5 continuity exchanges urls, calls, sms, 404S frames, and remote input with real 404-connectd`(): Unit = runBlocking {
        val cwd = File(System.getProperty("user.dir") ?: ".").canonicalFile
        val daemonBin = generateSequence(cwd) { it.parentFile }
            .map { File(it, "404Connect/target/debug/404-connectd") }
            .firstOrNull { it.exists() }
            ?: File("../../../404Connect/target/debug/404-connectd").canonicalFile
        val dbusAddr = System.getenv("DBUS_SESSION_BUS_ADDRESS")
        assumeTrue("404-connectd binary not built at ${daemonBin.path}", daemonBin.exists())
        assumeTrue("DBUS_SESSION_BUS_ADDRESS not set", !dbusAddr.isNullOrBlank())

        val tempDir = Files.createTempDirectory("404connect-p5-cont-").toFile()
        val daemonRoot = File(tempDir, "daemon").apply { mkdirs() }
        val androidDlDir = File(tempDir, "dl").apply { mkdirs() }
        val tcpPort = ServerSocket(0).use { it.localPort }
        val udpPort = ServerSocket(0).use { it.localPort }
        val busName = "org._404OS.Connect.P5Cont_${UUID.randomUUID().toString().replace("-", "")}"
        val proc = startDaemon(daemonBin, daemonRoot, tcpPort, udpPort, busName, File(tempDir, "daemon.log"))

        try {
            assertTrue("Daemon D-Bus did not come up", waitForDbusStatus(busName).isNotBlank())
            val identityProvider = SoftwareDeviceIdentityProvider(
                deviceName = "Android-Phase5-IT",
                deviceType = DeviceType.PHONE
            )
            val localId = identityProvider.getOrCreateIdentity()
            val trustMap = ConcurrentHashMap<String, Pair<String, TrustStatus>>()
            val controller = MtlsSessionController(
                identityProvider = identityProvider,
                trustDelegate = object : SessionTrustDelegate {
                    override suspend fun checkTrust(deviceId: String, certFingerprint: String): TrustStatus {
                        val e = trustMap[deviceId] ?: return TrustStatus.UNKNOWN
                        return if (e.first == certFingerprint) e.second else TrustStatus.FINGERPRINT_MISMATCH
                    }
                    override suspend fun onPaired(identity: IdentityPayload, ipAddress: String, tcpPort: Int) {
                        trustMap[identity.deviceId] = identity.certFingerprint to TrustStatus.TRUSTED
                    }
                    override suspend fun onLastSeen(deviceId: String, ipAddress: String, tcpPort: Int) = Unit
                    override suspend fun onLastSync(deviceId: String) = Unit
                },
                heartbeatIntervalMs = 2_000L,
                baseReconnectDelayMs = 300L
            )
            val storage = TestInMemorySyncStorage(
                UserPreferences(
                    onboardingCompleted = true,
                    autoReconnect = true,
                    browserSharingEnabled = true,
                    callsSmsEnabled = true,
                    notificationShowBody = true,
                    remoteInputEnabled = true
                )
            )
            val platform = TestJvmSyncPlatform(androidDlDir)
            val syncEngine = SynchronizationEngine(identityProvider, controller, storage, platform)

            val qrUri = extractGdbusString(callDbus(busName, "CreatePairingQr"))
            val pending = controller.startQrPairing(qrUri).getOrThrow()
            controller.approvePendingPairing().getOrThrow()
            retryUntil(5_000L) {
                runCatching { callDbus(busName, "PairDevice", localId.deviceId, pending.verificationCode) }.isSuccess
            }
            retryUntil(5_000L) { controller.connectionState.value == ConnectionState.CONNECTED }

            // 1. Browser URL share Android -> Rust daemon & blocked dangerous URL
            assertTrue(syncEngine.shareUrl("javascript:alert(1)").isFailure)
            syncEngine.shareUrl("https://404os.org/continuity", "404 Continuity").getOrThrow()
            retryUntil(4_000L) {
                callDbus(busName, "ListSharedUrls", "uint32 10").contains("https://404os.org/continuity")
            }

            // 2. Call & SMS event Android -> Rust daemon
            syncEngine.pushCallEvent("ringing", "Ada Lovelace", null).getOrThrow()
            syncEngine.pushSmsEvent("BuildBot", null, "All Phase 5 tests green").getOrThrow()
            retryUntil(4_000L) {
                val tele = callDbus(busName, "ListTelephonyEvents", "uint32 10")
                tele.contains("Ada Lovelace") && tele.contains("All Phase 5 tests green")
            }

            // 3. Real mTLS 404S binary camera frame Android -> Rust daemon
            val (streamId, camSock) = syncEngine.announceAndOpenMediaStream("camera", 320, 240, 15, 75).getOrThrow()
            val framePayload = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0x11, 0x22, 0x33, 0xFF.toByte(), 0xD9.toByte())
            val frameHdr = MediaStreamCodec.encodeFrameHeader(1L, System.currentTimeMillis(), 320, 240, framePayload.size)
            camSock.getOutputStream().write(frameHdr)
            camSock.getOutputStream().write(framePayload)
            camSock.getOutputStream().flush()
            retryUntil(4_000L) {
                callDbus(busName, "ListStreamingSessions").contains(streamId) &&
                    callDbus(busName, "GetLatestStreamFrame", streamId).contains("uint16 320")
            }
            camSock.close()
            syncEngine.stopMediaStream(streamId, "camera", "done")

            // 4. Authorized Remote Input Consent -> Event Dispatch -> Emergency Stop
            val receivedInput = CopyOnWriteArrayList<RemoteInputCommandEvent>()
            val riCollector = launch { Phase5ContinuityBridge.remoteInputCommands.collect { receivedInput.add(it) } }
            val sessionOut = callDbus(busName, "RequestRemoteInput", localId.deviceId, "Slide nav", "uint64 120")
            val reqSessionId = extractGdbusString(sessionOut)
            retryUntil(4_000L) { Phase5ContinuityBridge.pendingRemoteInputReq.value?.sessionId == reqSessionId }
            syncEngine.respondRemoteInputConsent(reqSessionId, true, 120L, "Consented").getOrThrow()
            retryUntil(4_000L) { callDbus(busName, "GetRemoteInputState", localId.deviceId).contains("true") }

            callDbus(busName, "SendRemoteInput", localId.deviceId, reqSessionId, "tap", "0.5", "0.5", "0.0", "0.0", "", "")
            retryUntil(4_000L) { receivedInput.any { it.sessionId == reqSessionId && it.kind == "tap" } }

            syncEngine.stopRemoteInputSession("Done")
            riCollector.cancel()
            controller.disconnectGracefully()
        } finally {
            proc.destroyForcibly()
            proc.waitFor()
            tempDir.deleteRecursively()
        }
    }

    private fun startDaemon(
        daemonBin: File,
        dataRoot: File,
        tcpPort: Int,
        udpPort: Int,
        busName: String,
        logFile: File
    ): Process = ProcessBuilder(
        daemonBin.absolutePath,
        "--test-mode",
        "--data-root", dataRoot.absolutePath,
        "--device-name", "404OS-Phase3-Daemon",
        "--device-type", "laptop",
        "--tcp-port", tcpPort.toString(),
        "--udp-port", udpPort.toString(),
        "--dbus-name", busName
    ).apply {
        environment()["RUST_LOG"] = "debug"
    }.redirectErrorStream(true).redirectOutput(logFile).start()

    private suspend fun retryUntil(timeoutMs: Long, cond: suspend () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (runCatching { cond() }.getOrDefault(false)) return
            delay(100)
        }
        assertTrue("Condition timed out after ${timeoutMs}ms", cond())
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
        return if (start >= 0 && end > start) gdbusOutput.substring(start + 1, end) else gdbusOutput.trim()
    }
}
