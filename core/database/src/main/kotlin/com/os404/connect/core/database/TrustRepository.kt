package com.os404.connect.core.database

import com.os404.connect.core.protocol.DeviceType
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton

enum class TrustStatus {
    TRUSTED,
    REVOKED,
    FINGERPRINT_MISMATCH,
    UNKNOWN
}

data class TrustedDeviceRecord(
    val deviceId: String,
    val deviceName: String,
    val deviceType: DeviceType,
    val certFingerprint: String,
    val lastIpAddress: String?,
    val lastTcpPort: Int,
    val capabilities: List<String>,
    val pairedAtEpochSecs: Long,
    val lastSeenEpochSecs: Long,
    val lastSyncEpochSecs: Long?,
    val revoked: Boolean,
    val revokedAtEpochSecs: Long?,
    val autoReconnect: Boolean
)

@Singleton
class TrustRepository @Inject constructor(
    private val trustedDeviceDao: TrustedDeviceDao,
    private val historyDao: DeviceHistoryDao
) {
    fun observeTrustedDevices(): Flow<List<TrustedDeviceRecord>> =
        trustedDeviceDao.observeTrusted().map { list -> list.map { it.toRecord() } }

    fun observeAllKnownDevices(): Flow<List<TrustedDeviceRecord>> =
        trustedDeviceDao.observeAll().map { list -> list.map { it.toRecord() } }

    fun observeRecentHistory(limit: Int = 50): Flow<List<DeviceHistoryEntity>> =
        historyDao.observeRecent(limit)

    suspend fun listTrustedDevices(): List<TrustedDeviceRecord> =
        trustedDeviceDao.listTrusted().map { it.toRecord() }

    suspend fun getDevice(deviceId: String): TrustedDeviceRecord? =
        trustedDeviceDao.getById(deviceId)?.toRecord()

    suspend fun checkTrust(deviceId: String, certFingerprint: String): TrustStatus {
        val normFp = certFingerprint.lowercase(Locale.US)
        val record = trustedDeviceDao.getById(deviceId) ?: return TrustStatus.UNKNOWN
        if (record.revoked) return TrustStatus.REVOKED
        return if (record.certFingerprint.lowercase(Locale.US) == normFp) {
            TrustStatus.TRUSTED
        } else {
            TrustStatus.FINGERPRINT_MISMATCH
        }
    }

    suspend fun recordPaired(
        deviceId: String,
        deviceName: String,
        deviceType: DeviceType,
        certFingerprint: String,
        ipAddress: String?,
        tcpPort: Int,
        capabilities: List<String>,
        nowEpochSecs: Long = System.currentTimeMillis() / 1000L
    ) {
        val entity = TrustedDeviceEntity(
            deviceId = deviceId,
            deviceName = deviceName,
            deviceType = deviceType.wireName,
            certFingerprint = certFingerprint.lowercase(Locale.US),
            lastIpAddress = ipAddress,
            lastTcpPort = tcpPort,
            capabilitiesCsv = capabilities.joinToString(","),
            pairedAtEpochSecs = nowEpochSecs,
            lastSeenEpochSecs = nowEpochSecs,
            lastSyncEpochSecs = nowEpochSecs,
            revoked = false,
            revokedAtEpochSecs = null,
            autoReconnect = true
        )
        trustedDeviceDao.upsert(entity)
        historyDao.insert(
            DeviceHistoryEntity(
                deviceId = deviceId,
                deviceName = deviceName,
                eventType = "PAIRED",
                details = "Mutual cryptographic pairing approved",
                timestampEpochSecs = nowEpochSecs
            )
        )
    }

    suspend fun touchLastSeen(
        deviceId: String,
        ipAddress: String?,
        tcpPort: Int,
        nowEpochSecs: Long = System.currentTimeMillis() / 1000L
    ) {
        trustedDeviceDao.updateLastSeen(deviceId, nowEpochSecs, ipAddress, tcpPort)
    }

    suspend fun touchLastSync(
        deviceId: String,
        nowEpochSecs: Long = System.currentTimeMillis() / 1000L
    ) {
        trustedDeviceDao.updateLastSync(deviceId, nowEpochSecs)
    }

    suspend fun renameDevice(
        deviceId: String,
        newName: String,
        nowEpochSecs: Long = System.currentTimeMillis() / 1000L
    ) {
        val clean = newName.trim()
        require(clean.isNotEmpty() && clean.length <= 128) { "Device name must be 1..128 chars" }
        trustedDeviceDao.renameDevice(deviceId, clean)
        historyDao.insert(
            DeviceHistoryEntity(
                deviceId = deviceId,
                deviceName = clean,
                eventType = "RENAMED",
                details = "Renamed to $clean",
                timestampEpochSecs = nowEpochSecs
            )
        )
    }

    suspend fun setAutoReconnect(deviceId: String, enabled: Boolean) {
        trustedDeviceDao.setAutoReconnect(deviceId, enabled)
    }

    suspend fun revokeDevice(
        deviceId: String,
        nowEpochSecs: Long = System.currentTimeMillis() / 1000L
    ): Boolean {
        val existing = trustedDeviceDao.getById(deviceId)
        val updated = trustedDeviceDao.revoke(deviceId, nowEpochSecs) > 0
        if (updated) {
            historyDao.insert(
                DeviceHistoryEntity(
                    deviceId = deviceId,
                    deviceName = existing?.deviceName ?: deviceId,
                    eventType = "REVOKED",
                    details = "Trust revoked by user",
                    timestampEpochSecs = nowEpochSecs
                )
            )
        }
        return updated
    }

    suspend fun removeDevice(deviceId: String): Boolean {
        historyDao.deleteForDevice(deviceId)
        return trustedDeviceDao.deleteById(deviceId) > 0
    }

    suspend fun appendHistory(
        deviceId: String,
        deviceName: String,
        eventType: String,
        details: String,
        nowEpochSecs: Long = System.currentTimeMillis() / 1000L
    ) {
        historyDao.insert(
            DeviceHistoryEntity(
                deviceId = deviceId,
                deviceName = deviceName,
                eventType = eventType,
                details = details,
                timestampEpochSecs = nowEpochSecs
            )
        )
    }

    private fun TrustedDeviceEntity.toRecord(): TrustedDeviceRecord {
        return TrustedDeviceRecord(
            deviceId = deviceId,
            deviceName = deviceName,
            deviceType = DeviceType.fromWireName(deviceType),
            certFingerprint = certFingerprint,
            lastIpAddress = lastIpAddress,
            lastTcpPort = lastTcpPort,
            capabilities = capabilitiesCsv.split(',').filter { it.isNotBlank() },
            pairedAtEpochSecs = pairedAtEpochSecs,
            lastSeenEpochSecs = lastSeenEpochSecs,
            lastSyncEpochSecs = lastSyncEpochSecs,
            revoked = revoked,
            revokedAtEpochSecs = revokedAtEpochSecs,
            autoReconnect = autoReconnect
        )
    }
}
