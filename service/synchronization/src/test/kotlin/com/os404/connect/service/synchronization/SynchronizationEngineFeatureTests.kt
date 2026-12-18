package com.os404.connect.service.synchronization

import com.os404.connect.core.common.sync.AndroidNotificationSignal
import com.os404.connect.core.common.sync.Phase5ContinuityBridge
import com.os404.connect.core.database.ClipboardEventEntity
import com.os404.connect.core.database.DeviceStatusEntity
import com.os404.connect.core.database.NotificationEntity
import com.os404.connect.core.database.OfflineSyncEventEntity
import com.os404.connect.core.database.SharedLinkEntity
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
import com.os404.connect.core.security.SoftwareDeviceIdentityProvider
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.io.InputStream
import java.util.concurrent.ConcurrentHashMap

private class UnitTestSyncStorage(
    initialPrefs: UserPreferences = UserPreferences(
        onboardingCompleted = true,
        clipboardSyncEnabled = true,
        notificationsSyncEnabled = true,
        fileTransferEnabled = true,
        browserSharingEnabled = true,
        saveLinkHistory = true,
        callsSmsEnabled = true,
        remoteInputEnabled = true
    )
) : SyncStorage {
    val prefsFlow = MutableStateFlow(initialPrefs)
    private val offlineQueue = MutableStateFlow<List<OfflineSyncEventEntity>>(emptyList())
    private val sharedLinksFlow = MutableStateFlow<List<SharedLinkEntity>>(emptyList())
    private val seenEventIds = ConcurrentHashMap.newKeySet<String>()
    private val devPrefs = ConcurrentHashMap<String, SyncPreferencesEntity>()

    override val userPreferences: Flow<UserPreferences> = prefsFlow
    override fun observeSyncEvents(limit: Int): Flow<List<SyncEventEntity>> = MutableStateFlow(emptyList())
    override fun observeClipboardEvents(limit: Int): Flow<List<ClipboardEventEntity>> = MutableStateFlow(emptyList())
    override fun observeTransfers(limit: Int): Flow<List<TransferEntity>> = MutableStateFlow(emptyList())
    override fun observeNotifications(limit: Int): Flow<List<NotificationEntity>> = MutableStateFlow(emptyList())
    override fun observeDeviceStatuses(): Flow<List<DeviceStatusEntity>> = MutableStateFlow(emptyList())
    override fun observeOfflineQueueCount(): Flow<Int> = offlineQueue.map { it.size }
    override fun observeSharedLinks(limit: Int): Flow<List<SharedLinkEntity>> = sharedLinksFlow.map { it.take(limit) }

    override suspend fun currentUserPreferences(): UserPreferences = prefsFlow.value
    override suspend fun getDevicePreferences(deviceId: String): SyncPreferencesEntity =
        devPrefs[deviceId] ?: SyncPreferencesEntity(deviceId = deviceId)
    override suspend fun saveDevicePreferences(prefs: SyncPreferencesEntity) {
        devPrefs[prefs.deviceId] = prefs
    }
    override suspend fun hasSyncEvent(eventId: String): Boolean = seenEventIds.contains(eventId)
    override suspend fun recordSyncEvent(entry: SyncEventEntity) { seenEventIds.add(entry.eventId) }
    override suspend fun recordClipboardEvent(entry: ClipboardEventEntity) = Unit
    override suspend fun upsertTransfer(entry: TransferEntity) = Unit
    override suspend fun getTransfer(transferId: String): TransferEntity? = null
    override suspend fun updateTransferProgress(transferId: String, bytes: Long, state: String, error: String?) = Unit
    override suspend fun completeTransfer(transferId: String, bytes: Long, path: String, sha256: String?, verified: Boolean, state: String, error: String?) = Unit
    override suspend fun upsertNotification(entry: NotificationEntity) = Unit
    override suspend fun markNotificationDismissed(deviceId: String, notificationId: String) = Unit
    override suspend fun upsertDeviceStatus(entry: DeviceStatusEntity) = Unit

    override suspend fun enqueueOfflineEvent(entry: OfflineSyncEventEntity) {
        offlineQueue.value = offlineQueue.value + entry
    }
    override suspend fun listPendingOfflineEvents(nowSecs: Long): List<OfflineSyncEventEntity> =
        offlineQueue.value.filter { it.expiresAtEpochSecs > nowSecs }
    override suspend fun removeOfflineEvent(eventId: String) {
        offlineQueue.value = offlineQueue.value.filterNot { it.eventId == eventId }
    }
    override suspend fun upsertSharedLink(entry: SharedLinkEntity) {
        sharedLinksFlow.value = listOf(entry) + sharedLinksFlow.value
    }
    override suspend fun clearSharedLinks() {
        sharedLinksFlow.value = emptyList()
    }
}

private class UnitTestSyncPlatform : LocalSyncPlatform {
    override fun readClipboardText(): Pair<String, Boolean>? = "sample" to false
    override fun writeClipboardText(text: String) = Unit
    override fun inspectSource(sourceRef: String): LocalFileDescriptor? = null
    override fun openSourceStream(sourceRef: String): InputStream? = null
    override fun downloadDirectory(): File = File(System.getProperty("java.io.tmpdir"), "404connect-ut-dl")
    override fun availableDownloadBytes(): Long = 100_000_000L
    override fun collectDeviceStatus(activePlugins: List<String>, connectionState: String): DeviceStatusUpdatePayload =
        DeviceStatusUpdatePayload(online = true, activePlugins = activePlugins, connectionState = connectionState)
}

class SynchronizationEngineFeatureTests {

    private fun newEngine(storage: UnitTestSyncStorage): SynchronizationEngine {
        val idProvider = SoftwareDeviceIdentityProvider(
            deviceName = "UT-Android",
            deviceType = DeviceType.PHONE
        )
        val controller = MtlsSessionController(
            identityProvider = idProvider,
            trustDelegate = object : SessionTrustDelegate {
                override suspend fun checkTrust(deviceId: String, certFingerprint: String) = TrustStatus.UNKNOWN
                override suspend fun onPaired(identity: IdentityPayload, ipAddress: String, tcpPort: Int) = Unit
                override suspend fun onLastSeen(deviceId: String, ipAddress: String, tcpPort: Int) = Unit
                override suspend fun onLastSync(deviceId: String) = Unit
            }
        )
        return SynchronizationEngine(idProvider, controller, storage, UnitTestSyncPlatform())
    }

    @Test
    fun `offline clipboard queues persistently and sensitive text is rejected`() = runBlocking {
        val storage = UnitTestSyncStorage()
        val engine = newEngine(storage)

        val queuedResult = engine.pushClipboardText("Offline note to sync later")
        assertEquals("queued", queuedResult.getOrNull())
        assertEquals(1, storage.observeOfflineQueueCount().first())

        val sensitiveResult = engine.pushClipboardText("ghp_1234567890abcdefSECRET")
        assertTrue(sensitiveResult.isFailure)
        assertEquals(1, storage.observeOfflineQueueCount().first())
    }

    @Test
    fun `clipboard receive-only direction blocks outbound push`() = runBlocking {
        val storage = UnitTestSyncStorage(
            UserPreferences(
                onboardingCompleted = true,
                clipboardSyncEnabled = true,
                clipboardDirection = "receive_only"
            )
        )
        val engine = newEngine(storage)
        val res = engine.pushClipboardText("Blocked outbound text")
        assertTrue(res.isFailure)
        assertEquals(0, storage.observeOfflineQueueCount().first())
    }

    @Test
    fun `shareUrl rejects non-http schemes and respects disabled setting`() = runBlocking {
        val storage = UnitTestSyncStorage(
            UserPreferences(onboardingCompleted = true, browserSharingEnabled = false)
        )
        val engine = newEngine(storage)
        assertTrue(engine.shareUrl("https://404os.org").isFailure)

        storage.prefsFlow.value = UserPreferences(onboardingCompleted = true, browserSharingEnabled = true)
        assertTrue(engine.shareUrl("javascript:alert(1)").isFailure)
    }

    @Test
    fun `calls sms and remote input fail closed when disabled or disconnected`() = runBlocking {
        val storage = UnitTestSyncStorage(
            UserPreferences(onboardingCompleted = true, callsSmsEnabled = false, remoteInputEnabled = false)
        )
        val engine = newEngine(storage)
        assertTrue(engine.pushCallEvent("ringing", "Alice", null).isFailure)
        assertTrue(engine.pushSmsEvent("Alice", null, "Hi").isFailure)
        assertTrue(engine.respondRemoteInputConsent("s1", true, 60L, "test").isFailure)

        engine.stopRemoteInputSession("unit test reset")
        assertEquals(false, Phase5ContinuityBridge.remoteInputState.value.active)
    }
}
