package com.os404.connect.service.synchronization

import com.os404.connect.core.common.model.ConnectionState
import com.os404.connect.core.common.sync.ActiveRemoteInputState
import com.os404.connect.core.common.sync.AndroidMediaSnapshot
import com.os404.connect.core.common.sync.AndroidNotificationSignal
import com.os404.connect.core.common.sync.MediaSessionBridge
import com.os404.connect.core.common.sync.NotificationEventBridge
import com.os404.connect.core.common.sync.PendingDesktopStreamRequest
import com.os404.connect.core.common.sync.PendingRemoteInputRequest
import com.os404.connect.core.common.sync.PendingUrlShare
import com.os404.connect.core.common.sync.Phase5ContinuityBridge
import com.os404.connect.core.common.sync.RemoteInputCommandEvent
import com.os404.connect.core.database.ClipboardDirection
import com.os404.connect.core.database.ClipboardEventEntity
import com.os404.connect.core.database.DeviceStatusEntity
import com.os404.connect.core.database.NotificationEntity
import com.os404.connect.core.database.OfflineSyncEventEntity
import com.os404.connect.core.database.SharedLinkEntity
import com.os404.connect.core.database.SyncEventEntity
import com.os404.connect.core.database.SyncPreferencesEntity
import com.os404.connect.core.database.TransferEntity
import com.os404.connect.core.network.MtlsSessionController
import com.os404.connect.core.protocol.BinaryStreamHeaderCodec
import com.os404.connect.core.protocol.ClipboardAckPayload
import com.os404.connect.core.protocol.ClipboardSyncRequestPayload
import com.os404.connect.core.protocol.ClipboardUpdatePayload
import com.os404.connect.core.protocol.DeviceStatusPayload
import com.os404.connect.core.protocol.DeviceStatusRequestPayload
import com.os404.connect.core.protocol.DeviceStatusUpdatePayload
import com.os404.connect.core.protocol.FileTransferAcceptPayload
import com.os404.connect.core.protocol.FileTransferCancelPayload
import com.os404.connect.core.protocol.FileTransferCompletePayload
import com.os404.connect.core.protocol.FileTransferProgressPayload
import com.os404.connect.core.protocol.FileTransferRejectPayload
import com.os404.connect.core.protocol.FileTransferRequestPayload
import com.os404.connect.core.protocol.MAX_CLIPBOARD_TEXT_BYTES
import com.os404.connect.core.protocol.BrowserUrlSharePayload
import com.os404.connect.core.protocol.MediaControlPayload
import com.os404.connect.core.protocol.MediaMetadataPayload
import com.os404.connect.core.protocol.MediaStreamCodec
import com.os404.connect.core.protocol.Packet
import com.os404.connect.core.protocol.PacketType
import com.os404.connect.core.protocol.RemoteInputConsentPayload
import com.os404.connect.core.protocol.RemoteInputEventPayload
import com.os404.connect.core.protocol.RemoteInputRequestPayload
import com.os404.connect.core.protocol.RemoteInputStopPayload
import com.os404.connect.core.protocol.StreamControlPayload
import com.os404.connect.core.protocol.StreamStatusPayload
import com.os404.connect.core.protocol.SyncEventAckPayload
import com.os404.connect.core.protocol.SyncEventErrorPayload
import com.os404.connect.core.protocol.TelephonyCallEventPayload
import com.os404.connect.core.protocol.TelephonySmsEventPayload
import com.os404.connect.core.protocol.NotificationAckPayload
import com.os404.connect.core.protocol.NotificationCreatedPayload
import com.os404.connect.core.protocol.NotificationDismissPayload
import com.os404.connect.core.protocol.isSafeFilename
import com.os404.connect.core.security.DeviceIdentityProvider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.DataInputStream
import java.io.File
import java.io.FileInputStream
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton

private enum class TransferControlState {
    RUN,
    PAUSE,
    CANCEL
}

private data class PendingOutboundTransfer(
    val transferId: String,
    val deviceId: String,
    val sourceRef: String,
    val fileName: String,
    val fileSize: Long,
    val sha256: String,
    val batchId: String?
)

private data class PendingInboundTransfer(
    val transferId: String,
    val deviceId: String,
    val fileName: String,
    val partFile: File,
    val finalDir: File,
    val fileSize: Long,
    val expectedSha256: String,
    val resumeOffset: Long
)

@Singleton
class SynchronizationEngine @Inject constructor(
    private val identityProvider: DeviceIdentityProvider,
    private val sessionController: MtlsSessionController,
    private val storage: SyncStorage,
    private val platform: LocalSyncPlatform
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val _latestSyncedClipboard = MutableStateFlow<String?>(null)
    val latestSyncedClipboard: StateFlow<String?> = _latestSyncedClipboard.asStateFlow()

    private val _lastSyncError = MutableStateFlow<String?>(null)
    val lastSyncError: StateFlow<String?> = _lastSyncError.asStateFlow()

    val syncEvents: Flow<List<SyncEventEntity>> = storage.observeSyncEvents()
    val clipboardEvents: Flow<List<ClipboardEventEntity>> = storage.observeClipboardEvents()
    val transfers: Flow<List<TransferEntity>> = storage.observeTransfers()
    val notifications: Flow<List<NotificationEntity>> = storage.observeNotifications()
    val deviceStatuses: Flow<List<DeviceStatusEntity>> = storage.observeDeviceStatuses()
    val offlineQueueCount: Flow<Int> = storage.observeOfflineQueueCount()
    val sharedLinks: Flow<List<SharedLinkEntity>> = storage.observeSharedLinks()

    private val _pendingIncomingUrl = MutableStateFlow<SharedLinkEntity?>(null)
    val pendingIncomingUrl: StateFlow<SharedLinkEntity?> = _pendingIncomingUrl.asStateFlow()

    @Volatile
    private var lastRemoteClipboardHash: String? = null
    @Volatile
    private var lastSentClipboardHash: String? = null
    @Volatile
    private var deferredClipboardText: String? = null

    private val outboundTransfers = ConcurrentHashMap<String, PendingOutboundTransfer>()
    private val inboundTransfers = ConcurrentHashMap<String, PendingInboundTransfer>()
    private val transferControls = ConcurrentHashMap<String, TransferControlState>()

    init {
        scope.launch {
            sessionController.incomingPackets.collect { (peerId, packet) ->
                runCatching { handleInboundPacket(peerId, packet) }
                    .onFailure { err -> _lastSyncError.value = err.message }
            }
        }

        scope.launch {
            sessionController.connectionState.collectLatest { state ->
                if (state == ConnectionState.CONNECTED) {
                    onConnectedSync()
                    // Periodic device status heartbeat while connected.
                    while (sessionController.connectionState.value == ConnectionState.CONNECTED) {
                        delay(30_000L)
                        if (sessionController.connectionState.value == ConnectionState.CONNECTED) {
                            runCatching { pushLocalDeviceStatus() }
                        }
                    }
                }
            }
        }

        scope.launch {
            NotificationEventBridge.signals.collect { signal ->
                runCatching { handleLocalNotificationSignal(signal) }
                    .onFailure { err -> _lastSyncError.value = err.message }
            }
        }

        scope.launch {
            MediaSessionBridge.snapshot.collect { snap ->
                runCatching { pushMediaSnapshot(snap) }
            }
        }
    }

    private suspend fun onConnectedSync() {
        val device = sessionController.connectedDevice.value ?: return
        runCatching { pushLocalDeviceStatus() }
        runCatching { requestPeerDeviceStatus() }

        val prefs = storage.currentUserPreferences()
        val devPrefs = storage.getDevicePreferences(device.deviceId)
        val localId = identityProvider.getOrCreateIdentity().deviceId

        val pendingOffline = storage.listPendingOfflineEvents()
        var flushedAnyClipboardFromQueue = false
        for (entry in pendingOffline) {
            if (entry.targetDeviceId != null && entry.targetDeviceId != device.deviceId) continue
            if (entry.packetType == PacketType.CLIPBOARD_UPDATE.wireName &&
                prefs.clipboardSyncEnabled &&
                devPrefs.clipboardEnabled
            ) {
                runCatching {
                    val payload = Packet.ProtocolJson.decodeFromString(ClipboardUpdatePayload.serializer(), entry.payloadJson)
                    val pkt = Packet.createSync(
                        PacketType.CLIPBOARD_UPDATE,
                        localId,
                        device.deviceId,
                        payload,
                        eventId = payload.eventId
                    )
                    sessionController.sendSyncPacket(pkt).getOrThrow()
                    lastSentClipboardHash = payload.contentHash
                    _latestSyncedClipboard.value = payload.text
                    storage.removeOfflineEvent(entry.eventId)
                    flushedAnyClipboardFromQueue = true
                }.onFailure {
                    storage.incrementOfflineRetry(entry.eventId)
                }
            }
        }

        val deferred = deferredClipboardText
        if (deferred != null) {
            deferredClipboardText = null
            if (!flushedAnyClipboardFromQueue && prefs.clipboardSyncEnabled && devPrefs.clipboardEnabled) {
                pushClipboardText(deferred, origin = "reconnect")
            }
        }
    }

    /**
     * Sync current Android clipboard (must be called while app has foreground focus on Android 10+).
     */
    suspend fun syncCurrentClipboardFromForeground(): Result<String?> = withContext(Dispatchers.IO) {
        runCatching {
            val (text, sensitive) = platform.readClipboardText()
                ?: return@runCatching null
            if (sensitive) {
                throw SecurityException("Sensitive clipboard content is excluded from synchronization")
            }
            pushClipboardText(text, origin = "foreground_focus").getOrThrow()
        }
    }

    suspend fun pushClipboardText(
        text: String,
        origin: String = "user"
    ): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            if (text.isEmpty()) throw IllegalArgumentException("Clipboard text is empty")
            val prefs = storage.currentUserPreferences()
            if (!prefs.clipboardSyncEnabled) {
                throw SecurityException("Clipboard sync is disabled in Settings")
            }
            if (ClipboardDirection.fromWireName(prefs.clipboardDirection) == ClipboardDirection.RECEIVE_ONLY) {
                throw SecurityException("Clipboard direction is set to Receive Only")
            }
            if (AndroidSyncPlatform.isSensitiveText(text)) {
                throw SecurityException("Sensitive clipboard content excluded by default")
            }
            val bytes = text.encodeToByteArray()
            val maxAllowed = minOf(prefs.clipboardMaxBytes, MAX_CLIPBOARD_TEXT_BYTES)
            if (bytes.size > maxAllowed) {
                throw IllegalArgumentException("Clipboard text exceeds limit (${bytes.size} > $maxAllowed bytes)")
            }

            val hash = AndroidSyncPlatform.sha256Hex(bytes)
            if (hash == lastRemoteClipboardHash) {
                throw IllegalStateException("Loop prevention: skipped re-sending remote clipboard content")
            }

            val connected = sessionController.connectedDevice.value
            if (connected == null || sessionController.connectionState.value != ConnectionState.CONNECTED) {
                val nowSecs = System.currentTimeMillis() / 1000L
                val offlineId = UUID.randomUUID().toString()
                val offlinePayload = ClipboardUpdatePayload(
                    eventId = offlineId,
                    contentType = "text/plain",
                    text = text,
                    contentHash = hash,
                    byteLen = bytes.size,
                    sensitive = false,
                    sourceOrigin = origin
                )
                storage.enqueueOfflineEvent(
                    OfflineSyncEventEntity(
                        eventId = offlineId,
                        targetDeviceId = null,
                        packetType = PacketType.CLIPBOARD_UPDATE.wireName,
                        payloadJson = Packet.ProtocolJson.encodeToString(ClipboardUpdatePayload.serializer(), offlinePayload),
                        createdAtEpochSecs = nowSecs,
                        expiresAtEpochSecs = nowSecs + 3600L
                    )
                )
                deferredClipboardText = text
                return@runCatching "queued"
            }

            val devPrefs = storage.getDevicePreferences(connected.deviceId)
            if (!devPrefs.clipboardEnabled) {
                throw SecurityException("Clipboard sync disabled for ${connected.deviceName}")
            }

            val eventId = UUID.randomUUID().toString()
            val payload = ClipboardUpdatePayload(
                eventId = eventId,
                contentType = "text/plain",
                text = text,
                contentHash = hash,
                byteLen = bytes.size,
                sensitive = false,
                sourceOrigin = origin
            )
            val localId = identityProvider.getOrCreateIdentity().deviceId
            val pkt = Packet.createSync(
                packetType = PacketType.CLIPBOARD_UPDATE,
                sourceDeviceId = localId,
                destinationDeviceId = connected.deviceId,
                payload = payload,
                eventId = eventId
            )
            sessionController.sendSyncPacket(pkt).getOrThrow()
            lastSentClipboardHash = hash
            _latestSyncedClipboard.value = text

            val now = System.currentTimeMillis() / 1000L
            storage.recordClipboardEvent(
                ClipboardEventEntity(
                    eventId = eventId,
                    deviceId = connected.deviceId,
                    direction = "outbound",
                    contentHash = hash,
                    byteLen = bytes.size.toLong(),
                    sourceOrigin = origin,
                    applied = true,
                    timestampUnix = now
                )
            )
            storage.recordSyncEvent(
                SyncEventEntity(
                    eventId = eventId,
                    sourceDeviceId = localId,
                    destinationDeviceId = connected.deviceId,
                    eventType = PacketType.CLIPBOARD_UPDATE.wireName,
                    timestampUnix = now,
                    direction = "outbound",
                    status = "sent",
                    summary = "${bytes.size} bytes",
                    createdAt = now
                )
            )
            eventId
        }
    }

    suspend fun clearClipboardHistory() = withContext(Dispatchers.IO) {
        storage.clearClipboardHistory()
    }

    suspend fun shareUrlToPeer(rawUrl: String, title: String? = null): Result<String> =
        shareUrl(rawUrl, title)

    suspend fun markSharedLinkOpened(linkId: String) = withContext(Dispatchers.IO) {
        storage.markSharedLinkOpened(linkId)
        if (_pendingIncomingUrl.value?.linkId == linkId) {
            _pendingIncomingUrl.value = null
        }
    }

    fun dismissIncomingUrlPrompt() {
        _pendingIncomingUrl.value = null
    }

    suspend fun clearSharedLinks() = withContext(Dispatchers.IO) {
        storage.clearSharedLinks()
    }

    suspend fun requestRemoteClipboard(): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val connected = sessionController.connectedDevice.value
                ?: throw IllegalStateException("No active connection")
            val localId = identityProvider.getOrCreateIdentity().deviceId
            val req = ClipboardSyncRequestPayload(
                eventId = UUID.randomUUID().toString(),
                reason = "manual"
            )
            val pkt = Packet.createSync(
                PacketType.CLIPBOARD_SYNC_REQUEST,
                localId,
                connected.deviceId,
                req,
                eventId = req.eventId
            )
            sessionController.sendSyncPacket(pkt).getOrThrow()
        }
    }

    suspend fun sendFiles(sourceRefs: List<String>): Result<List<String>> = withContext(Dispatchers.IO) {
        runCatching {
            if (sourceRefs.isEmpty()) throw IllegalArgumentException("No files selected")
            val prefs = storage.currentUserPreferences()
            if (!prefs.fileTransferEnabled) {
                throw SecurityException("File transfer is disabled in Settings")
            }
            val connected = sessionController.connectedDevice.value
                ?: throw IllegalStateException("No active 404OS connection")
            val devPrefs = storage.getDevicePreferences(connected.deviceId)
            if (!devPrefs.fileTransferEnabled) {
                throw SecurityException("File transfer disabled for ${connected.deviceName}")
            }

            val localId = identityProvider.getOrCreateIdentity().deviceId
            val batchId = if (sourceRefs.size > 1) UUID.randomUUID().toString() else null
            val transferIds = mutableListOf<String>()

            for (ref in sourceRefs) {
                val desc = platform.inspectSource(ref)
                    ?: throw IllegalArgumentException("Unable to access selected file: $ref")
                if (!isSafeFilename(desc.displayName)) {
                    throw SecurityException("Unsafe filename '${desc.displayName}'")
                }
                val sha = computeSourceSha256(ref)
                val transferId = UUID.randomUUID().toString()
                val now = System.currentTimeMillis() / 1000L

                val pending = PendingOutboundTransfer(
                    transferId = transferId,
                    deviceId = connected.deviceId,
                    sourceRef = ref,
                    fileName = desc.displayName,
                    fileSize = desc.sizeBytes,
                    sha256 = sha,
                    batchId = batchId
                )
                outboundTransfers[transferId] = pending

                storage.upsertTransfer(
                    TransferEntity(
                        transferId = transferId,
                        deviceId = connected.deviceId,
                        direction = "outbound",
                        fileName = desc.displayName,
                        localUriOrPath = ref,
                        fileSize = desc.sizeBytes,
                        bytesTransferred = 0L,
                        expectedSha256 = sha,
                        actualSha256 = sha,
                        verified = false,
                        state = "pending",
                        batchId = batchId,
                        error = null,
                        createdAt = now,
                        updatedAt = now
                    )
                )

                val req = FileTransferRequestPayload(
                    transferId = transferId,
                    fileName = desc.displayName,
                    fileSize = desc.sizeBytes,
                    sha256 = sha,
                    streamPort = connected.tcpPort,
                    mimeType = desc.mimeType,
                    batchId = batchId,
                    chunkSize = CHUNK_SIZE,
                    directionMode = "push"
                )
                val pkt = Packet.createSync(
                    PacketType.FILE_TRANSFER_REQUEST,
                    localId,
                    connected.deviceId,
                    req
                )
                sessionController.sendSyncPacket(pkt).getOrThrow()
                transferIds.add(transferId)
            }
            transferIds
        }
    }

    suspend fun pauseTransfer(transferId: String): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            transferControls[transferId] = TransferControlState.PAUSE
            val rec = storage.getTransfer(transferId) ?: throw IllegalArgumentException("Unknown transfer")
            storage.updateTransferProgress(transferId, rec.bytesTransferred, "paused", "Paused by user")
            val connected = sessionController.connectedDevice.value ?: return@runCatching
            val localId = identityProvider.getOrCreateIdentity().deviceId
            val pkt = Packet.createSync(
                PacketType.FILE_TRANSFER_CANCEL,
                localId,
                connected.deviceId,
                FileTransferCancelPayload(transferId, "paused by user", pauseOnly = true)
            )
            sessionController.sendSyncPacket(pkt)
        }
    }

    suspend fun resumeTransfer(transferId: String): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val rec = storage.getTransfer(transferId) ?: throw IllegalArgumentException("Unknown transfer")
            val connected = sessionController.connectedDevice.value
                ?: throw IllegalStateException("No active connection")
            if (rec.direction != "outbound") {
                throw IllegalStateException("Inbound transfer resumes when sender re-requests")
            }
            val pending = PendingOutboundTransfer(
                transferId = rec.transferId,
                deviceId = connected.deviceId,
                sourceRef = rec.localUriOrPath,
                fileName = rec.fileName,
                fileSize = rec.fileSize,
                sha256 = rec.expectedSha256,
                batchId = rec.batchId
            )
            outboundTransfers[rec.transferId] = pending
            transferControls[rec.transferId] = TransferControlState.RUN
            storage.updateTransferProgress(rec.transferId, rec.bytesTransferred, "pending", null)

            val localId = identityProvider.getOrCreateIdentity().deviceId
            val pkt = Packet.createSync(
                PacketType.FILE_TRANSFER_REQUEST,
                localId,
                connected.deviceId,
                FileTransferRequestPayload(
                    transferId = rec.transferId,
                    fileName = rec.fileName,
                    fileSize = rec.fileSize,
                    sha256 = rec.expectedSha256,
                    streamPort = connected.tcpPort,
                    batchId = rec.batchId,
                    chunkSize = CHUNK_SIZE,
                    directionMode = "push"
                )
            )
            sessionController.sendSyncPacket(pkt).getOrThrow()
        }
    }

    suspend fun cancelTransfer(transferId: String, reason: String = "cancelled by user"): Result<Unit> =
        withContext(Dispatchers.IO) {
            runCatching {
                transferControls[transferId] = TransferControlState.CANCEL
                val rec = storage.getTransfer(transferId) ?: return@runCatching
                inboundTransfers.remove(transferId)?.partFile?.delete()
                outboundTransfers.remove(transferId)
                storage.updateTransferProgress(transferId, rec.bytesTransferred, "cancelled", reason)
                val connected = sessionController.connectedDevice.value ?: return@runCatching
                val localId = identityProvider.getOrCreateIdentity().deviceId
                val pkt = Packet.createSync(
                    PacketType.FILE_TRANSFER_CANCEL,
                    localId,
                    connected.deviceId,
                    FileTransferCancelPayload(transferId, reason, pauseOnly = false)
                )
                sessionController.sendSyncPacket(pkt)
            }
        }

    suspend fun dismissNotification(deviceId: String, notificationId: String): Result<Unit> =
        withContext(Dispatchers.IO) {
            runCatching {
                storage.markNotificationDismissed(deviceId, notificationId)
                NotificationEventBridge.requestCancelNotification(notificationId)
                val connected = sessionController.connectedDevice.value ?: return@runCatching
                val localId = identityProvider.getOrCreateIdentity().deviceId
                val pkt = Packet.createSync(
                    PacketType.NOTIFICATION_DISMISS,
                    localId,
                    connected.deviceId,
                    NotificationDismissPayload(
                        notificationId = notificationId,
                        dismissedByDeviceId = localId,
                        reason = "dismissed_on_android"
                    )
                )
                sessionController.sendSyncPacket(pkt)
            }
        }

    suspend fun pushLocalDeviceStatus(): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val prefs = storage.currentUserPreferences()
            if (!prefs.deviceStatusSyncEnabled) return@runCatching
            val connected = sessionController.connectedDevice.value ?: return@runCatching
            val devPrefs = storage.getDevicePreferences(connected.deviceId)
            if (!devPrefs.deviceStatusEnabled) return@runCatching

            val activeCaps = buildList {
                if (prefs.clipboardSyncEnabled) add("clipboard")
                if (prefs.notificationsSyncEnabled) add("notifications")
                if (prefs.fileTransferEnabled) add("file_transfer")
                if (prefs.deviceStatusSyncEnabled) add("battery")
                if (prefs.mediaIntegrationEnabled) add("media")
            }
            val payload = platform.collectDeviceStatus(activeCaps, "connected")
            val localId = identityProvider.getOrCreateIdentity().deviceId
            val pkt = Packet.createSync(
                PacketType.DEVICE_STATUS_UPDATE,
                localId,
                connected.deviceId,
                payload
            )
            sessionController.sendSyncPacket(pkt).getOrThrow()
        }
    }

    suspend fun requestPeerDeviceStatus(): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val connected = sessionController.connectedDevice.value
                ?: throw IllegalStateException("No active connection")
            val localId = identityProvider.getOrCreateIdentity().deviceId
            val req = DeviceStatusRequestPayload(requestId = UUID.randomUUID().toString())
            val pkt = Packet.createSync(
                PacketType.DEVICE_STATUS_REQUEST,
                localId,
                connected.deviceId,
                req,
                eventId = req.requestId
            )
            sessionController.sendSyncPacket(pkt).getOrThrow()
        }
    }

    suspend fun saveDevicePreferences(prefs: SyncPreferencesEntity) = storage.saveDevicePreferences(prefs)
    suspend fun getDevicePreferences(deviceId: String): SyncPreferencesEntity = storage.getDevicePreferences(deviceId)

    private suspend fun pushMediaSnapshot(snap: AndroidMediaSnapshot) {
        val connected = sessionController.connectedDevice.value ?: return
        if (sessionController.connectionState.value != ConnectionState.CONNECTED) return
        val prefs = storage.currentUserPreferences()
        val payload = if (prefs.mediaIntegrationEnabled && snap.supported) {
            MediaMetadataPayload(
                supported = true,
                playerName = snap.playerName,
                title = snap.title,
                artist = snap.artist,
                album = snap.album,
                playbackState = snap.playbackState,
                positionMs = snap.positionMs,
                durationMs = snap.durationMs,
                canPlay = snap.canPlay,
                canPause = snap.canPause,
                canNext = snap.canNext,
                canPrevious = snap.canPrevious,
                canAdjustVolume = snap.canAdjustVolume,
                volumePercent = snap.volumePercent
            )
        } else {
            MediaMetadataPayload(supported = false)
        }
        val localId = identityProvider.getOrCreateIdentity().deviceId
        val pkt = Packet.createSync(PacketType.MEDIA_METADATA, localId, connected.deviceId, payload)
        sessionController.sendSyncPacket(pkt)
    }

    suspend fun shareUrl(url: String, title: String? = null): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val prefs = storage.currentUserPreferences()
            if (!prefs.browserSharingEnabled) {
                throw SecurityException("Browser sharing is disabled")
            }
            val connected = sessionController.connectedDevice.value
                ?: throw IllegalStateException("No active peer connection")
            val eventId = UUID.randomUUID().toString()
            val payload = BrowserUrlSharePayload(
                eventId = eventId,
                url = url.trim(),
                title = title?.trim()?.takeIf { it.isNotEmpty() },
                requireConfirmation = true
            )
            payload.validate()
            val localId = identityProvider.getOrCreateIdentity().deviceId
            val pkt = Packet.createSync(
                PacketType.BROWSER_URL_SHARE,
                localId,
                connected.deviceId,
                payload,
                eventId = eventId
            )
            sessionController.sendSyncPacket(pkt).getOrThrow()
            if (prefs.saveLinkHistory) {
                storage.upsertSharedLink(
                    SharedLinkEntity(
                        linkId = eventId,
                        deviceId = connected.deviceId,
                        direction = "outbound",
                        url = payload.url,
                        title = payload.title,
                        opened = false,
                        timestampEpochSecs = System.currentTimeMillis() / 1000L
                    )
                )
            }
            eventId
        }
    }

    suspend fun pushCallEvent(
        state: String,
        callerName: String?,
        phoneNumber: String?
    ): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val prefs = storage.currentUserPreferences()
            if (!prefs.callsSmsEnabled) throw SecurityException("Calls & SMS sync is disabled")
            val connected = sessionController.connectedDevice.value
                ?: throw IllegalStateException("No active peer connection")
            val eventId = UUID.randomUUID().toString()
            val redacted = !prefs.notificationShowBody
            val payload = TelephonyCallEventPayload(
                eventId = eventId,
                state = state,
                callerName = if (redacted) null else callerName,
                phoneNumber = if (redacted) null else phoneNumber,
                privacyRedacted = redacted,
                timestampUnix = System.currentTimeMillis() / 1000L
            )
            val localId = identityProvider.getOrCreateIdentity().deviceId
            val pkt = Packet.createSync(
                PacketType.TELEPHONY_CALL_EVENT,
                localId,
                connected.deviceId,
                payload,
                eventId = eventId
            )
            sessionController.sendSyncPacket(pkt).getOrThrow()
            eventId
        }
    }

    suspend fun pushSmsEvent(
        sender: String,
        phoneNumber: String?,
        bodyPreview: String?
    ): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val prefs = storage.currentUserPreferences()
            if (!prefs.callsSmsEnabled) throw SecurityException("Calls & SMS sync is disabled")
            val connected = sessionController.connectedDevice.value
                ?: throw IllegalStateException("No active peer connection")
            val eventId = UUID.randomUUID().toString()
            val redacted = !prefs.notificationShowBody
            val payload = TelephonySmsEventPayload(
                eventId = eventId,
                sender = if (redacted) "Hidden Contact" else sender,
                phoneNumber = if (redacted) null else phoneNumber,
                bodyPreview = if (redacted) null else bodyPreview?.take(512),
                privacyRedacted = redacted,
                timestampUnix = System.currentTimeMillis() / 1000L
            )
            val localId = identityProvider.getOrCreateIdentity().deviceId
            val pkt = Packet.createSync(
                PacketType.TELEPHONY_SMS_EVENT,
                localId,
                connected.deviceId,
                payload,
                eventId = eventId
            )
            sessionController.sendSyncPacket(pkt).getOrThrow()
            eventId
        }
    }

    suspend fun announceAndOpenMediaStream(
        kind: String,
        width: Int,
        height: Int,
        fps: Int,
        quality: Int,
        cameraFacing: String? = null,
        explicitStreamId: String? = null
    ): Result<Pair<String, java.net.Socket>> = withContext(Dispatchers.IO) {
        runCatching {
            val connected = sessionController.connectedDevice.value
                ?: throw IllegalStateException("No active peer connection")
            val target = sessionController.activePeerTarget()
                ?: throw IllegalStateException("No active peer host/port target")
            val streamId = explicitStreamId ?: UUID.randomUUID().toString()
            val ctrl = StreamControlPayload(
                streamId = streamId,
                kind = kind,
                cameraFacing = cameraFacing,
                width = width,
                height = height,
                fps = fps,
                quality = quality,
                codec = "mjpeg"
            )
            ctrl.validate()
            val localId = identityProvider.getOrCreateIdentity().deviceId
            val pkt = Packet.createSync(PacketType.STREAM_START, localId, connected.deviceId, ctrl)
            sessionController.sendSyncPacket(pkt).getOrThrow()

            val sock = sessionController.openBinaryMtlsStream(
                target.host,
                target.port,
                target.expectedFingerprint
            ).getOrThrow()
            val kindCode = if (kind == "camera") MediaStreamCodec.KIND_CAMERA else MediaStreamCodec.KIND_SCREEN
            val hdr = MediaStreamCodec.encodeStreamHeader(kindCode, uuidToBytes(streamId))
            sock.getOutputStream().write(hdr)
            sock.getOutputStream().flush()
            streamId to sock
        }
    }

    suspend fun stopMediaStream(streamId: String, kind: String, reason: String = "stopped by user") {
        val connected = sessionController.connectedDevice.value ?: return
        val localId = identityProvider.getOrCreateIdentity().deviceId
        val st = StreamStatusPayload(streamId = streamId, kind = kind, active = false, reason = reason)
        val pkt = Packet.createSync(PacketType.STREAM_STOP, localId, connected.deviceId, st)
        sessionController.sendSyncPacket(pkt)
    }

    suspend fun respondRemoteInputConsent(
        sessionId: String,
        granted: Boolean,
        ttlSecs: Long,
        reason: String
    ): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val connected = sessionController.connectedDevice.value
                ?: throw IllegalStateException("No active peer connection")
            val now = System.currentTimeMillis() / 1000L
            val expiresAt = if (granted) now + ttlSecs.coerceIn(10L, 1800L) else 0L
            val consent = RemoteInputConsentPayload(
                sessionId = sessionId,
                granted = granted,
                expiresAtUnix = expiresAt,
                reason = reason
            )
            val localId = identityProvider.getOrCreateIdentity().deviceId
            val pkt = Packet.createSync(PacketType.REMOTE_INPUT_CONSENT, localId, connected.deviceId, consent)
            sessionController.sendSyncPacket(pkt).getOrThrow()
            Phase5ContinuityBridge.setPendingRemoteInputRequest(null)
            Phase5ContinuityBridge.updateRemoteInputState(
                ActiveRemoteInputState(
                    sessionId = if (granted) sessionId else "",
                    active = granted,
                    expiresAtUnix = expiresAt,
                    reason = reason
                )
            )
        }
    }

    suspend fun stopRemoteInputSession(reason: String = "terminated on Android") {
        val current = Phase5ContinuityBridge.remoteInputState.value
        Phase5ContinuityBridge.updateRemoteInputState(ActiveRemoteInputState(active = false, reason = reason))
        val connected = sessionController.connectedDevice.value ?: return
        if (current.sessionId.isNotEmpty()) {
            val localId = identityProvider.getOrCreateIdentity().deviceId
            val stop = RemoteInputStopPayload(sessionId = current.sessionId, reason = reason)
            val pkt = Packet.createSync(PacketType.REMOTE_INPUT_STOP, localId, connected.deviceId, stop)
            sessionController.sendSyncPacket(pkt)
        }
    }

    private suspend fun handleLocalNotificationSignal(signal: AndroidNotificationSignal) {
        val prefs = storage.currentUserPreferences()
        if (signal is AndroidNotificationSignal.Posted && prefs.callsSmsEnabled && !prefs.notificationQuietMode) {
            if (signal.category == "call") {
                runCatching { pushCallEvent("ringing", signal.title, null) }
            } else if (signal.category == "msg" &&
                (signal.packageName.contains("messaging") || signal.packageName.contains("sms") || signal.packageName.contains("mms"))
            ) {
                runCatching { pushSmsEvent(signal.title, null, signal.body) }
            }
        }
        if (!prefs.notificationsSyncEnabled || prefs.notificationQuietMode) return
        val connected = sessionController.connectedDevice.value ?: return
        val devPrefs = storage.getDevicePreferences(connected.deviceId)
        if (!devPrefs.notificationsEnabled) return
        val localId = identityProvider.getOrCreateIdentity().deviceId

        when (signal) {
            is AndroidNotificationSignal.Posted -> {
                val blocked = devPrefs.blockedPackagesCsv.split(',').map { it.trim() }.filter { it.isNotEmpty() }
                if (blocked.contains(signal.packageName)) return

                val showBody = prefs.notificationShowBody && devPrefs.notificationShowBody && !signal.isSensitive
                val body = if (showBody) signal.body?.take(4096) else null
                val payload = NotificationCreatedPayload(
                    notificationId = signal.notificationId,
                    appName = signal.appName.take(128),
                    packageName = signal.packageName.take(256),
                    title = signal.title.take(512),
                    body = body,
                    postedAt = signal.postedAtEpochSecs,
                    dismissible = signal.dismissible,
                    isSensitive = signal.isSensitive,
                    iconBase64 = signal.iconBase64,
                    privacyRedacted = !showBody
                )
                val eventId = UUID.randomUUID().toString()
                val pkt = Packet.createSync(
                    PacketType.NOTIFICATION_CREATED,
                    localId,
                    connected.deviceId,
                    payload,
                    eventId = eventId
                )
                sessionController.sendSyncPacket(pkt)
                val now = System.currentTimeMillis() / 1000L
                storage.upsertNotification(
                    NotificationEntity(
                        notificationId = signal.notificationId,
                        deviceId = connected.deviceId,
                        appName = payload.appName,
                        packageName = payload.packageName,
                        title = payload.title,
                        bodyPreview = body,
                        dismissed = false,
                        privacyRedacted = payload.privacyRedacted,
                        postedAt = payload.postedAt,
                        updatedAt = now
                    )
                )
                storage.recordSyncEvent(
                    SyncEventEntity(
                        eventId = eventId,
                        sourceDeviceId = localId,
                        destinationDeviceId = connected.deviceId,
                        eventType = PacketType.NOTIFICATION_CREATED.wireName,
                        timestampUnix = now,
                        direction = "outbound",
                        status = "sent",
                        summary = "${payload.appName}: ${payload.title.take(40)}",
                        createdAt = now
                    )
                )
            }

            is AndroidNotificationSignal.Removed -> {
                if (!prefs.notificationSyncDismiss || !devPrefs.notificationSyncDismiss) return
                storage.markNotificationDismissed(connected.deviceId, signal.notificationId)
                val pkt = Packet.createSync(
                    PacketType.NOTIFICATION_DISMISS,
                    localId,
                    connected.deviceId,
                    NotificationDismissPayload(
                        notificationId = signal.notificationId,
                        packageName = signal.packageName,
                        dismissedByDeviceId = localId,
                        reason = "dismissed_on_android"
                    )
                )
                sessionController.sendSyncPacket(pkt)
            }
        }
    }

    suspend fun retryTransfer(transferId: String): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val rec = storage.getTransfer(transferId) ?: throw IllegalArgumentException("Unknown transfer")
            if (rec.direction != "outbound") {
                throw IllegalStateException("Only outbound transfers can be retried from Android")
            }
            val connected = sessionController.connectedDevice.value
                ?: throw IllegalStateException("No active connection")
            val desc = platform.inspectSource(rec.localUriOrPath)
                ?: throw IllegalStateException("Source file is no longer accessible")
            val newId = UUID.randomUUID().toString()
            val now = System.currentTimeMillis() / 1000L
            val sha = computeSourceSha256(rec.localUriOrPath)
            outboundTransfers[newId] = PendingOutboundTransfer(
                transferId = newId,
                deviceId = connected.deviceId,
                sourceRef = rec.localUriOrPath,
                fileName = desc.displayName,
                fileSize = desc.sizeBytes,
                sha256 = sha,
                batchId = rec.batchId
            )
            storage.upsertTransfer(
                TransferEntity(
                    transferId = newId,
                    deviceId = connected.deviceId,
                    direction = "outbound",
                    fileName = desc.displayName,
                    localUriOrPath = rec.localUriOrPath,
                    fileSize = desc.sizeBytes,
                    bytesTransferred = 0L,
                    expectedSha256 = sha,
                    actualSha256 = sha,
                    verified = false,
                    state = "pending",
                    batchId = rec.batchId,
                    error = null,
                    createdAt = now,
                    updatedAt = now
                )
            )
            val localId = identityProvider.getOrCreateIdentity().deviceId
            val req = FileTransferRequestPayload(
                transferId = newId,
                fileName = desc.displayName,
                fileSize = desc.sizeBytes,
                sha256 = sha,
                streamPort = connected.tcpPort,
                mimeType = desc.mimeType,
                batchId = rec.batchId,
                chunkSize = CHUNK_SIZE,
                directionMode = "push"
            )
            sessionController.sendSyncPacket(
                Packet.createSync(PacketType.FILE_TRANSFER_REQUEST, localId, connected.deviceId, req)
            ).getOrThrow()
        }
    }

    suspend fun acceptIncomingTransfer(transferId: String): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val pending = inboundTransfers[transferId]
                ?: throw IllegalStateException("Pending transfer not found or expired")
            val target = sessionController.activePeerTarget()
                ?: throw IllegalStateException("No active peer connection")
            val localId = identityProvider.getOrCreateIdentity().deviceId
            storage.updateTransferProgress(transferId, pending.resumeOffset, "active", null)
            val accept = FileTransferAcceptPayload(
                transferId = transferId,
                streamPort = 0,
                resumeOffset = pending.resumeOffset,
                chunkSize = CHUNK_SIZE
            )
            sessionController.sendSyncPacket(
                Packet.createSync(PacketType.FILE_TRANSFER_ACCEPT, localId, pending.deviceId, accept)
            ).getOrThrow()
            scope.launch {
                pullInboundFile(pending, target.host, target.port, target.expectedFingerprint)
            }
            Unit
        }
    }

    suspend fun rejectIncomingTransfer(transferId: String, reason: String = "declined by user"): Result<Unit> =
        withContext(Dispatchers.IO) {
            runCatching {
                val pending = inboundTransfers.remove(transferId)
                pending?.partFile?.delete()
                storage.updateTransferProgress(transferId, 0L, "rejected", reason)
                val connected = sessionController.connectedDevice.value ?: return@runCatching
                val localId = identityProvider.getOrCreateIdentity().deviceId
                sessionController.sendSyncPacket(
                    Packet.createSync(
                        PacketType.FILE_TRANSFER_REJECT,
                        localId,
                        connected.deviceId,
                        FileTransferRejectPayload(transferId, reason)
                    )
                )
                Unit
            }
        }

    private suspend fun handleInboundPacket(peerId: String, pkt: Packet) {
        val localId = identityProvider.getOrCreateIdentity().deviceId
        val eventId = pkt.effectiveEventId()
        val eventType = pkt.packetType.wireName
        val now = System.currentTimeMillis() / 1000L

        if (pkt.sourceDeviceId != null && pkt.sourceDeviceId != peerId) {
            sendSyncError(peerId, eventId, eventType, "source_mismatch", "source_device_id mismatch")
            return
        }
        if (pkt.destinationDeviceId != null && pkt.destinationDeviceId != localId) {
            sendSyncError(peerId, eventId, eventType, "destination_mismatch", "destination_device_id mismatch")
            return
        }

        if (pkt.packetType == PacketType.SYNC_EVENT_ACK || pkt.packetType == PacketType.SYNC_EVENT_ERROR) {
            storage.recordSyncEvent(
                SyncEventEntity(
                    eventId = eventId,
                    sourceDeviceId = peerId,
                    destinationDeviceId = localId,
                    eventType = eventType,
                    timestampUnix = pkt.timestamp,
                    direction = "inbound",
                    status = "acked",
                    summary = "",
                    createdAt = now
                )
            )
            return
        }

        val checkDedup = pkt.packetType != PacketType.FILE_TRANSFER_CHUNK &&
            pkt.packetType != PacketType.FILE_TRANSFER_PROGRESS
        if (checkDedup && storage.hasSyncEvent(eventId)) {
            sendSyncAck(peerId, eventId, eventType, "duplicate")
            return
        }

        val prefs = storage.currentUserPreferences()
        val devPrefs = storage.getDevicePreferences(peerId)
        val permitted = when (pkt.packetType) {
            PacketType.CLIPBOARD_UPDATE ->
                prefs.clipboardSyncEnabled &&
                    devPrefs.clipboardEnabled &&
                    ClipboardDirection.fromWireName(prefs.clipboardDirection) != ClipboardDirection.SEND_ONLY
            PacketType.CLIPBOARD_ACK, PacketType.CLIPBOARD_SYNC_REQUEST ->
                prefs.clipboardSyncEnabled && devPrefs.clipboardEnabled
            PacketType.FILE_TRANSFER_REQUEST, PacketType.FILE_TRANSFER_ACCEPT, PacketType.FILE_TRANSFER_REJECT,
            PacketType.FILE_TRANSFER_CHUNK, PacketType.FILE_TRANSFER_PROGRESS, PacketType.FILE_TRANSFER_COMPLETE,
            PacketType.FILE_TRANSFER_CANCEL ->
                prefs.fileTransferEnabled && devPrefs.fileTransferEnabled
            PacketType.NOTIFICATION_CREATED, PacketType.NOTIFICATION_DISMISS, PacketType.NOTIFICATION_ACK ->
                prefs.notificationsSyncEnabled && devPrefs.notificationsEnabled
            PacketType.DEVICE_STATUS, PacketType.DEVICE_STATUS_UPDATE, PacketType.DEVICE_STATUS_REQUEST,
            PacketType.DEVICE_STATUS_RESPONSE ->
                prefs.deviceStatusSyncEnabled && devPrefs.deviceStatusEnabled
            PacketType.MEDIA_METADATA, PacketType.MEDIA_CONTROL, PacketType.MEDIA_REQUEST ->
                prefs.mediaIntegrationEnabled
            PacketType.BROWSER_URL_SHARE ->
                prefs.browserSharingEnabled
            PacketType.STREAM_START, PacketType.STREAM_STOP, PacketType.STREAM_STATUS ->
                prefs.cameraStreamingEnabled || prefs.screenMirrorEnabled || pkt.packetType == PacketType.STREAM_STOP
            PacketType.REMOTE_INPUT_REQUEST, PacketType.REMOTE_INPUT_CONSENT,
            PacketType.REMOTE_INPUT_EVENT, PacketType.REMOTE_INPUT_STOP ->
                prefs.remoteInputEnabled || pkt.packetType == PacketType.REMOTE_INPUT_STOP || pkt.packetType == PacketType.REMOTE_INPUT_REQUEST
            PacketType.TELEPHONY_CALL_EVENT, PacketType.TELEPHONY_SMS_EVENT ->
                prefs.callsSmsEnabled
            else -> true
        }
        if (!permitted) {
            val msg = "permission denied for $eventType"
            storage.recordSyncEvent(
                SyncEventEntity(eventId, peerId, localId, eventType, pkt.timestamp, "inbound", "rejected", msg, now)
            )
            sendSyncError(peerId, eventId, eventType, "permission_denied", msg)
            return
        }

        var summary = ""
        var ackStatus = "applied"

        when (pkt.packetType) {
            PacketType.CLIPBOARD_UPDATE -> {
                val p = pkt.parsePayload<ClipboardUpdatePayload>()
                val maxBytes = minOf(prefs.clipboardMaxBytes, devPrefs.clipboardMaxBytes)
                p.validate(maxBytes)
                if (AndroidSyncPlatform.isSensitiveText(p.text)) {
                    throw SecurityException("Refusing sensitive clipboard text")
                }
                val computedHash = AndroidSyncPlatform.sha256Hex(p.text.encodeToByteArray())
                if (!computedHash.equals(p.contentHash, ignoreCase = true)) {
                    throw IllegalArgumentException("Clipboard content_hash mismatch")
                }
                lastRemoteClipboardHash = computedHash
                _latestSyncedClipboard.value = p.text
                platform.writeClipboardText(p.text)
                summary = "${p.byteLen} bytes"

                val trimmedText = p.text.trim()
                if (prefs.browserSharingEnabled &&
                    (trimmedText.startsWith("http://", ignoreCase = true) ||
                        trimmedText.startsWith("https://", ignoreCase = true)) &&
                    !trimmedText.contains('\n') &&
                    !trimmedText.contains(' ')
                ) {
                    val linkEntry = SharedLinkEntity(
                        linkId = p.eventId,
                        deviceId = peerId,
                        direction = "inbound",
                        url = trimmedText,
                        title = "Shared from 404OS",
                        opened = false,
                        timestampEpochSecs = now
                    )
                    _pendingIncomingUrl.value = linkEntry
                    if (prefs.saveLinkHistory) {
                        storage.upsertSharedLink(linkEntry)
                    }
                }

                storage.recordClipboardEvent(
                    ClipboardEventEntity(p.eventId, peerId, "inbound", computedHash, p.byteLen.toLong(), p.sourceOrigin, true, now)
                )
                val ack = ClipboardAckPayload(p.eventId, computedHash, applied = true)
                sessionController.sendSyncPacket(
                    Packet.createSync(PacketType.CLIPBOARD_ACK, localId, peerId, ack)
                )
            }

            PacketType.CLIPBOARD_SYNC_REQUEST -> {
                val latest = _latestSyncedClipboard.value
                if (latest != null && lastSentClipboardHash != null) {
                    pushClipboardText(latest, origin = "sync_request")
                }
            }

            PacketType.FILE_TRANSFER_REQUEST -> {
                val req = pkt.parsePayload<FileTransferRequestPayload>()
                req.validate()
                val dlDir = platform.downloadDirectory()
                val partFile = File(dlDir, ".${req.transferId}.${req.fileName}.part")
                val resumeOffset = if (partFile.exists() && partFile.length() <= req.fileSize) partFile.length() else 0L
                val needed = (req.fileSize - resumeOffset).coerceAtLeast(0L)
                if (platform.availableDownloadBytes() < needed + 1024L * 1024L) {
                    val rej = FileTransferRejectPayload(req.transferId, "Insufficient storage space")
                    sessionController.sendSyncPacket(
                        Packet.createSync(PacketType.FILE_TRANSFER_REJECT, localId, peerId, rej)
                    )
                    ackStatus = "rejected"
                } else {
                    val pending = PendingInboundTransfer(
                        transferId = req.transferId,
                        deviceId = peerId,
                        fileName = req.fileName,
                        partFile = partFile,
                        finalDir = dlDir,
                        fileSize = req.fileSize,
                        expectedSha256 = req.sha256.lowercase(),
                        resumeOffset = resumeOffset
                    )
                    inboundTransfers[req.transferId] = pending
                    val autoAccept = prefs.autoAcceptFiles && devPrefs.autoAcceptFiles
                    storage.upsertTransfer(
                        TransferEntity(
                            transferId = req.transferId,
                            deviceId = peerId,
                            direction = "inbound",
                            fileName = req.fileName,
                            localUriOrPath = partFile.absolutePath,
                            fileSize = req.fileSize,
                            bytesTransferred = resumeOffset,
                            expectedSha256 = req.sha256.lowercase(),
                            actualSha256 = null,
                            verified = false,
                            state = if (autoAccept) "active" else "awaiting_approval",
                            batchId = req.batchId,
                            error = null,
                            createdAt = now,
                            updatedAt = now
                        )
                    )
                    summary = "${req.fileName} (${req.fileSize} bytes)"
                    if (autoAccept) {
                        val accept = FileTransferAcceptPayload(
                            transferId = req.transferId,
                            streamPort = 0,
                            resumeOffset = resumeOffset,
                            chunkSize = req.chunkSize ?: CHUNK_SIZE
                        )
                        sessionController.sendSyncPacket(
                            Packet.createSync(PacketType.FILE_TRANSFER_ACCEPT, localId, peerId, accept)
                        )

                        // Pull bytes over mTLS binary stream from 404OS.
                        val target = sessionController.activePeerTarget()
                        val streamPort = if (req.streamPort > 0) req.streamPort else (target?.port ?: 17161)
                        if (target != null) {
                            scope.launch {
                                pullInboundFile(pending, target.host, streamPort, target.expectedFingerprint)
                            }
                        }
                    }
                }
            }

            PacketType.FILE_TRANSFER_ACCEPT -> {
                val acc = pkt.parsePayload<FileTransferAcceptPayload>()
                val pending = outboundTransfers[acc.transferId] ?: return
                val target = sessionController.activePeerTarget() ?: return
                val port = if (acc.streamPort > 0) acc.streamPort else target.port
                summary = "accepted ${pending.fileName} @ ${acc.resumeOffset}"
                scope.launch {
                    pushOutboundFile(pending, target.host, port, target.expectedFingerprint, acc.resumeOffset)
                }
            }

            PacketType.FILE_TRANSFER_REJECT -> {
                val rej = pkt.parsePayload<FileTransferRejectPayload>()
                outboundTransfers.remove(rej.transferId)
                storage.updateTransferProgress(rej.transferId, 0L, "rejected", rej.reason)
            }

            PacketType.FILE_TRANSFER_PROGRESS -> {
                val prog = pkt.parsePayload<FileTransferProgressPayload>()
                val st = prog.state ?: if (prog.completed) "completed" else "active"
                storage.updateTransferProgress(prog.transferId, prog.bytesTransferred, st, null)
            }

            PacketType.FILE_TRANSFER_COMPLETE -> {
                val comp = pkt.parsePayload<FileTransferCompletePayload>()
                val st = if (comp.verified) "completed" else "failed"
                val existing = storage.getTransfer(comp.transferId)
                storage.completeTransfer(
                    transferId = comp.transferId,
                    bytes = comp.bytesTransferred,
                    path = existing?.localUriOrPath ?: "",
                    sha256 = comp.sha256,
                    verified = comp.verified,
                    state = st,
                    error = comp.error
                )
            }

            PacketType.FILE_TRANSFER_CANCEL -> {
                val cancel = pkt.parsePayload<FileTransferCancelPayload>()
                if (cancel.pauseOnly) {
                    transferControls[cancel.transferId] = TransferControlState.PAUSE
                    val existing = storage.getTransfer(cancel.transferId)
                    storage.updateTransferProgress(cancel.transferId, existing?.bytesTransferred ?: 0L, "paused", cancel.reason)
                } else {
                    transferControls[cancel.transferId] = TransferControlState.CANCEL
                    inboundTransfers.remove(cancel.transferId)?.partFile?.delete()
                    outboundTransfers.remove(cancel.transferId)
                    val existing = storage.getTransfer(cancel.transferId)
                    storage.updateTransferProgress(cancel.transferId, existing?.bytesTransferred ?: 0L, "cancelled", cancel.reason)
                }
            }

            PacketType.NOTIFICATION_DISMISS -> {
                val d = pkt.parsePayload<NotificationDismissPayload>()
                storage.markNotificationDismissed(peerId, d.notificationId)
                NotificationEventBridge.requestCancelNotification(d.notificationId)
                summary = d.notificationId
            }

            PacketType.NOTIFICATION_ACK -> {
                ackStatus = "acked"
            }

            PacketType.DEVICE_STATUS -> {
                val legacy = pkt.parsePayload<DeviceStatusPayload>()
                storage.upsertDeviceStatus(
                    DeviceStatusEntity(
                        deviceId = peerId,
                        online = legacy.online,
                        batteryPercent = legacy.batteryLevel,
                        charging = legacy.batteryCharging,
                        deviceModel = null,
                        connectionState = "connected",
                        lastSyncUnix = now,
                        wifiConnected = null,
                        signalStrengthDbm = legacy.signalStrength,
                        activePluginsCsv = legacy.activePlugins.joinToString(","),
                        updatedAt = now
                    )
                )
            }

            PacketType.DEVICE_STATUS_UPDATE, PacketType.DEVICE_STATUS_RESPONSE -> {
                val st = pkt.parsePayload<DeviceStatusUpdatePayload>()
                storage.upsertDeviceStatus(
                    DeviceStatusEntity(
                        deviceId = peerId,
                        online = st.online,
                        batteryPercent = st.batteryPercent,
                        charging = st.charging,
                        deviceModel = st.deviceModel,
                        connectionState = st.connectionState,
                        lastSyncUnix = if (st.lastSyncUnix > 0) st.lastSyncUnix else now,
                        wifiConnected = st.wifiConnected,
                        signalStrengthDbm = st.signalStrengthDbm,
                        activePluginsCsv = st.activePlugins.joinToString(","),
                        updatedAt = now
                    )
                )
            }

            PacketType.DEVICE_STATUS_REQUEST -> {
                pushLocalDeviceStatus()
            }

            PacketType.MEDIA_REQUEST -> {
                pushMediaSnapshot(MediaSessionBridge.snapshot.value)
            }

            PacketType.MEDIA_CONTROL -> {
                val ctrl = pkt.parsePayload<MediaControlPayload>()
                ctrl.validate()
                val snap = MediaSessionBridge.snapshot.value
                if (!snap.supported && !ctrl.action.startsWith("volume_")) {
                    throw SecurityException("No active supported Android media session")
                }
                MediaSessionBridge.dispatchControl(ctrl.action, ctrl.value)
                summary = ctrl.action
            }

            PacketType.BROWSER_URL_SHARE -> {
                val prefs = storage.currentUserPreferences()
                if (!prefs.browserSharingEnabled) {
                    throw SecurityException("Browser sharing disabled")
                }
                val share = pkt.parsePayload<BrowserUrlSharePayload>()
                share.validate()
                Phase5ContinuityBridge.addPendingUrl(
                    PendingUrlShare(
                        eventId = share.eventId,
                        deviceId = peerId,
                        url = share.url,
                        title = share.title ?: share.url,
                        timestampMs = System.currentTimeMillis()
                    )
                )
                val linkEntry = SharedLinkEntity(
                    linkId = share.eventId,
                    deviceId = peerId,
                    direction = "inbound",
                    url = share.url,
                    title = share.title ?: "Shared from 404OS",
                    opened = false,
                    timestampEpochSecs = now
                )
                _pendingIncomingUrl.value = linkEntry
                if (prefs.saveLinkHistory) {
                    storage.upsertSharedLink(linkEntry)
                }
                summary = share.url
            }

            PacketType.STREAM_START -> {
                val req = pkt.parsePayload<StreamControlPayload>()
                req.validate()
                val prefs = storage.currentUserPreferences()
                val permitted = if (req.kind == "camera") prefs.cameraStreamingEnabled else prefs.screenMirrorEnabled
                if (!permitted) {
                    throw SecurityException("${req.kind} streaming is disabled in Android settings; user consent required")
                }
                Phase5ContinuityBridge.setPendingStreamRequest(
                    PendingDesktopStreamRequest(
                        streamId = req.streamId,
                        deviceId = peerId,
                        kind = req.kind,
                        cameraFacing = req.cameraFacing ?: "rear",
                        width = req.width,
                        height = req.height,
                        fps = req.fps,
                        quality = req.quality
                    )
                )
                summary = "${req.kind} start requested"
            }

            PacketType.STREAM_STOP -> {
                val stop = pkt.parsePayload<StreamStatusPayload>()
                Phase5ContinuityBridge.setPendingStreamRequest(null)
                if (stop.kind == "camera") {
                    val cur = Phase5ContinuityBridge.cameraState.value
                    if (cur.streamId == stop.streamId || cur.active) {
                        Phase5ContinuityBridge.updateCameraState(
                            cur.copy(active = false, statusText = stop.reason ?: "Stopped by desktop")
                        )
                    }
                } else {
                    val cur = Phase5ContinuityBridge.screenState.value
                    if (cur.streamId == stop.streamId || cur.active) {
                        Phase5ContinuityBridge.updateScreenState(
                            cur.copy(active = false, statusText = stop.reason ?: "Stopped by desktop")
                        )
                    }
                }
                summary = stop.kind
            }

            PacketType.REMOTE_INPUT_REQUEST -> {
                val req = pkt.parsePayload<RemoteInputRequestPayload>()
                val prefs = storage.currentUserPreferences()
                if (!prefs.remoteInputEnabled) {
                    val decline = RemoteInputConsentPayload(
                        sessionId = req.sessionId,
                        granted = false,
                        expiresAtUnix = 0L,
                        reason = "Remote input disabled on Android"
                    )
                    val declinePkt = Packet.createSync(PacketType.REMOTE_INPUT_CONSENT, localId, peerId, decline)
                    sessionController.sendSyncPacket(declinePkt)
                    throw SecurityException("Remote input disabled on Android")
                }
                Phase5ContinuityBridge.setPendingRemoteInputRequest(
                    PendingRemoteInputRequest(
                        sessionId = req.sessionId,
                        deviceId = peerId,
                        ttlSecs = req.ttlSecs,
                        reason = req.reason
                    )
                )
                summary = req.reason
            }

            PacketType.REMOTE_INPUT_EVENT -> {
                val ev = pkt.parsePayload<RemoteInputEventPayload>()
                ev.validate()
                val nowSecs = System.currentTimeMillis() / 1000L
                val st = Phase5ContinuityBridge.remoteInputState.value
                if (!st.active || st.sessionId != ev.sessionId || st.expiresAtUnix < nowSecs) {
                    throw SecurityException("Remote input session inactive or expired")
                }
                Phase5ContinuityBridge.dispatchRemoteInputCommand(
                    RemoteInputCommandEvent(
                        sessionId = ev.sessionId,
                        kind = ev.kind,
                        xNorm = ev.xNorm,
                        yNorm = ev.yNorm,
                        dx = ev.dx,
                        dy = ev.dy,
                        text = ev.text,
                        keyCode = ev.keyCode
                    )
                )
                summary = ev.kind
            }

            PacketType.REMOTE_INPUT_STOP -> {
                val stop = pkt.parsePayload<RemoteInputStopPayload>()
                Phase5ContinuityBridge.setPendingRemoteInputRequest(null)
                Phase5ContinuityBridge.updateRemoteInputState(
                    ActiveRemoteInputState(active = false, reason = stop.reason)
                )
                summary = stop.reason
            }

            else -> Unit
        }

        if (checkDedup) {
            storage.recordSyncEvent(
                SyncEventEntity(eventId, peerId, localId, eventType, pkt.timestamp, "inbound", ackStatus, summary, now)
            )
            if (pkt.packetType != PacketType.CLIPBOARD_ACK &&
                pkt.packetType != PacketType.NOTIFICATION_ACK &&
                pkt.packetType != PacketType.DEVICE_STATUS_RESPONSE
            ) {
                sendSyncAck(peerId, eventId, eventType, ackStatus)
            }
        }
    }

    private suspend fun pushOutboundFile(
        pending: PendingOutboundTransfer,
        host: String,
        port: Int,
        expectedFingerprint: String,
        resumeOffset: Long
    ) {
        val localId = identityProvider.getOrCreateIdentity().deviceId
        transferControls[pending.transferId] = TransferControlState.RUN
        var socket: javax.net.ssl.SSLSocket? = null
        try {
            socket = sessionController.openBinaryMtlsStream(host, port, expectedFingerprint).getOrThrow()
            val out = socket.outputStream
            val uuidBytes = uuidToBytes(pending.transferId)
            val remaining = (pending.fileSize - resumeOffset).coerceAtLeast(0L)
            val flags = if (resumeOffset > 0L) {
                BinaryStreamHeaderCodec.FLAG_PUSH or BinaryStreamHeaderCodec.FLAG_HAS_OFFSET
            } else {
                BinaryStreamHeaderCodec.FLAG_PUSH
            }
            val header = BinaryStreamHeaderCodec.encode(
                BinaryStreamHeaderCodec.Header(
                    version = 1,
                    flags = flags,
                    transferId = uuidBytes,
                    payloadLen = remaining
                )
            )
            out.write(header)
            if (resumeOffset > 0L) {
                val offBuf = ByteBuffer.allocate(8).order(ByteOrder.BIG_ENDIAN).putLong(resumeOffset).array()
                out.write(offBuf)
            }
            out.flush()

            val stream = platform.openSourceStream(pending.sourceRef)
                ?: throw IllegalStateException("Cannot open source stream for ${pending.fileName}")
            stream.use { input ->
                skipExact(input, resumeOffset)
                val buf = ByteArray(CHUNK_SIZE)
                var sent = resumeOffset
                var lastReported = sent
                while (true) {
                    when (transferControls[pending.transferId]) {
                        TransferControlState.PAUSE -> {
                            storage.updateTransferProgress(pending.transferId, sent, "paused", "Paused")
                            return
                        }
                        TransferControlState.CANCEL -> {
                            storage.updateTransferProgress(pending.transferId, sent, "cancelled", "Cancelled")
                            return
                        }
                        else -> Unit
                    }
                    val n = input.read(buf)
                    if (n <= 0) break
                    out.write(buf, 0, n)
                    sent += n
                    if (sent - lastReported >= 256 * 1024 || sent == pending.fileSize) {
                        lastReported = sent
                        storage.updateTransferProgress(pending.transferId, sent, "active", null)
                    }
                }
                out.flush()
            }

            // Keep stream open briefly until server completes read or closes cleanly.
            storage.completeTransfer(
                transferId = pending.transferId,
                bytes = pending.fileSize,
                path = pending.sourceRef,
                sha256 = pending.sha256,
                verified = true,
                state = "completed",
                error = null
            )
            outboundTransfers.remove(pending.transferId)
        } catch (e: Exception) {
            val ctrl = transferControls[pending.transferId]
            val st = when (ctrl) {
                TransferControlState.PAUSE -> "paused"
                TransferControlState.CANCEL -> "cancelled"
                else -> "failed"
            }
            storage.updateTransferProgress(pending.transferId, 0L, st, e.message)
            _lastSyncError.value = "File upload failed: ${e.message}"
        } finally {
            transferControls.remove(pending.transferId)
            runCatching { socket?.close() }
        }
    }

    private suspend fun pullInboundFile(
        pending: PendingInboundTransfer,
        host: String,
        port: Int,
        expectedFingerprint: String
    ) {
        val localId = identityProvider.getOrCreateIdentity().deviceId
        transferControls[pending.transferId] = TransferControlState.RUN
        var socket: javax.net.ssl.SSLSocket? = null
        try {
            socket = sessionController.openBinaryMtlsStream(host, port, expectedFingerprint).getOrThrow()
            val uuidBytes = uuidToBytes(pending.transferId)
            val pullReq = BinaryStreamHeaderCodec.encode(
                BinaryStreamHeaderCodec.Header(
                    version = 1,
                    flags = BinaryStreamHeaderCodec.FLAG_PULL,
                    transferId = uuidBytes,
                    payloadLen = pending.resumeOffset
                )
            )
            socket.outputStream.write(pullReq)
            socket.outputStream.flush()

            val dis = DataInputStream(socket.inputStream)
            val respHdrBytes = ByteArray(BinaryStreamHeaderCodec.HEADER_LEN)
            dis.readFully(respHdrBytes)
            val respHdr = BinaryStreamHeaderCodec.decode(respHdrBytes)
            var remaining = respHdr.payloadLen
            var totalWritten = pending.resumeOffset

            RandomAccessFile(pending.partFile, "rw").use { raf ->
                raf.setLength(pending.resumeOffset)
                raf.seek(pending.resumeOffset)
                val buf = ByteArray(CHUNK_SIZE)
                var lastReported = totalWritten
                while (remaining > 0L) {
                    when (transferControls[pending.transferId]) {
                        TransferControlState.PAUSE -> {
                            storage.updateTransferProgress(pending.transferId, totalWritten, "paused", "Paused")
                            return
                        }
                        TransferControlState.CANCEL -> {
                            pending.partFile.delete()
                            storage.updateTransferProgress(pending.transferId, totalWritten, "cancelled", "Cancelled")
                            return
                        }
                        else -> Unit
                    }
                    val toRead = minOf(remaining, buf.size.toLong()).toInt()
                    val n = dis.read(buf, 0, toRead)
                    if (n <= 0) throw IllegalStateException("Unexpected EOF during file download")
                    raf.write(buf, 0, n)
                    remaining -= n
                    totalWritten += n
                    if (totalWritten - lastReported >= 256 * 1024 || remaining == 0L) {
                        lastReported = totalWritten
                        storage.updateTransferProgress(pending.transferId, totalWritten, "active", null)
                    }
                }
            }

            val actualSha = computeFileSha256(pending.partFile)
            if (!actualSha.equals(pending.expectedSha256, ignoreCase = true)) {
                pending.partFile.delete()
                val err = "SHA-256 mismatch: expected ${pending.expectedSha256}, got $actualSha"
                storage.completeTransfer(pending.transferId, totalWritten, "", actualSha, false, "failed", err)
                sessionController.sendSyncPacket(
                    Packet.createSync(
                        PacketType.FILE_TRANSFER_COMPLETE,
                        localId,
                        pending.deviceId,
                        FileTransferCompletePayload(pending.transferId, actualSha, totalWritten, false, err)
                    )
                )
                return
            }

            val destFile = uniqueDestFile(pending.finalDir, pending.fileName)
            check(pending.partFile.renameTo(destFile)) { "Failed to finalize ${destFile.name}" }
            val prefs = runCatching { storage.currentUserPreferences() }.getOrNull()
            val safExportedUri = platform.exportFileToSafTree(
                treeUriString = prefs?.downloadDirectoryUri,
                sourceFile = destFile,
                displayName = pending.fileName
            )
            storage.completeTransfer(
                transferId = pending.transferId,
                bytes = totalWritten,
                path = safExportedUri ?: destFile.absolutePath,
                sha256 = actualSha,
                verified = true,
                state = "completed",
                error = null
            )
            inboundTransfers.remove(pending.transferId)
            sessionController.sendSyncPacket(
                Packet.createSync(
                    PacketType.FILE_TRANSFER_COMPLETE,
                    localId,
                    pending.deviceId,
                    FileTransferCompletePayload(pending.transferId, actualSha, totalWritten, true, null)
                )
            )
        } catch (e: Exception) {
            val ctrl = transferControls[pending.transferId]
            val st = when (ctrl) {
                TransferControlState.PAUSE -> "paused"
                TransferControlState.CANCEL -> "cancelled"
                else -> "failed"
            }
            storage.updateTransferProgress(pending.transferId, pending.partFile.length(), st, e.message)
            _lastSyncError.value = "File download failed: ${e.message}"
        } finally {
            transferControls.remove(pending.transferId)
            runCatching { socket?.close() }
        }
    }

    private suspend fun sendSyncAck(peerId: String, eventId: String, eventType: String, status: String) {
        val localId = identityProvider.getOrCreateIdentity().deviceId
        val pkt = Packet.createSync(
            PacketType.SYNC_EVENT_ACK,
            localId,
            peerId,
            SyncEventAckPayload(eventId, eventType, status)
        )
        sessionController.sendSyncPacket(pkt)
    }

    private suspend fun sendSyncError(peerId: String, eventId: String, eventType: String, code: String, msg: String) {
        val localId = identityProvider.getOrCreateIdentity().deviceId
        val pkt = Packet.createSync(
            PacketType.SYNC_EVENT_ERROR,
            localId,
            peerId,
            SyncEventErrorPayload(eventId, eventType, code, msg)
        )
        sessionController.sendSyncPacket(pkt)
    }

    private fun computeSourceSha256(sourceRef: String): String {
        val stream = platform.openSourceStream(sourceRef)
            ?: throw IllegalStateException("Cannot read file for SHA-256")
        val md = MessageDigest.getInstance("SHA-256")
        val buf = ByteArray(CHUNK_SIZE)
        stream.use { input ->
            while (true) {
                val n = input.read(buf)
                if (n <= 0) break
                md.update(buf, 0, n)
            }
        }
        return md.digest().joinToString("") { "%02x".format(it) }
    }

    private fun computeFileSha256(file: File): String {
        val md = MessageDigest.getInstance("SHA-256")
        val buf = ByteArray(CHUNK_SIZE)
        FileInputStream(file).use { input ->
            while (true) {
                val n = input.read(buf)
                if (n <= 0) break
                md.update(buf, 0, n)
            }
        }
        return md.digest().joinToString("") { "%02x".format(it) }
    }

    private fun skipExact(input: java.io.InputStream, bytes: Long) {
        var remaining = bytes
        val buf = ByteArray(8192)
        while (remaining > 0) {
            val skipped = input.skip(remaining)
            if (skipped > 0) {
                remaining -= skipped
            } else {
                val n = input.read(buf, 0, minOf(remaining, buf.size.toLong()).toInt())
                if (n <= 0) break
                remaining -= n
            }
        }
    }

    private fun uuidToBytes(uuidStr: String): ByteArray {
        val u = UUID.fromString(uuidStr)
        return ByteBuffer.allocate(16)
            .order(ByteOrder.BIG_ENDIAN)
            .putLong(u.mostSignificantBits)
            .putLong(u.leastSignificantBits)
            .array()
    }

    private fun uniqueDestFile(dir: File, fileName: String): File {
        val first = File(dir, fileName)
        if (!first.exists()) return first
        val dot = fileName.lastIndexOf('.')
        val stem = if (dot > 0) fileName.substring(0, dot) else fileName
        val ext = if (dot > 0) fileName.substring(dot) else ""
        for (i in 1..10_000) {
            val cand = File(dir, "$stem ($i)$ext")
            if (!cand.exists()) return cand
        }
        return File(dir, "${UUID.randomUUID()}-$fileName")
    }

    companion object {
        const val CHUNK_SIZE: Int = 64 * 1024
    }
}
