package com.os404.connect.core.protocol

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

private fun isHexSha256(value: String): Boolean =
    value.length == 64 && value.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' }

@Serializable
data class IdentityPayload(
    @SerialName("device_id")
    val deviceId: String,
    @SerialName("device_name")
    val deviceName: String,
    @SerialName("device_type")
    val deviceType: DeviceType,
    @SerialName("protocol_version")
    val protocolVersion: Int,
    @SerialName("tcp_port")
    val tcpPort: Int,
    @SerialName("cert_fingerprint")
    val certFingerprint: String,
    val capabilities: List<String> = emptyList()
) {
    fun validate() {
        if (deviceId.isBlank() || deviceId.length > 128) {
            throw ProtocolException.InvalidPayload("device_id must be 1..=128 characters")
        }
        if (deviceName.isBlank() || deviceName.length > 128) {
            throw ProtocolException.InvalidPayload("device_name must be 1..=128 characters")
        }
        if (tcpPort <= 0 || tcpPort > 65535) {
            throw ProtocolException.InvalidPayload("tcp_port must be 1..=65535")
        }
        if (!isHexSha256(certFingerprint)) {
            throw ProtocolException.InvalidPayload("cert_fingerprint must be a 64-char hex SHA-256 digest")
        }
        if (capabilities.size > 64) {
            throw ProtocolException.InvalidPayload("too many declared capabilities")
        }
    }
}

@Serializable
data class PairRequestPayload(
    @SerialName("device_id")
    val deviceId: String,
    @SerialName("device_name")
    val deviceName: String,
    @SerialName("cert_fingerprint")
    val certFingerprint: String,
    val challenge: String,
    @SerialName("verification_code")
    val verificationCode: String,
    val signature: String,
    @SerialName("expires_at")
    val expiresAt: Long
) {
    fun validate() {
        if (deviceId.isBlank() || deviceName.isBlank()) {
            throw ProtocolException.InvalidPayload("pair request requires non-empty device_id and device_name")
        }
        if (!isHexSha256(certFingerprint)) {
            throw ProtocolException.InvalidPayload("pair request requires 64-char hex cert_fingerprint")
        }
        if (challenge.isEmpty() || challenge.length > 256) {
            throw ProtocolException.InvalidPayload("pair request challenge must be 1..=256 characters")
        }
        if (verificationCode.isBlank() || verificationCode.length > 32) {
            throw ProtocolException.InvalidPayload("pair request verification_code invalid")
        }
        if (signature.isEmpty() || signature.length > 512) {
            throw ProtocolException.InvalidPayload("pair request signature invalid")
        }
    }
}

@Serializable
data class PairAcceptPayload(
    @SerialName("device_id")
    val deviceId: String,
    @SerialName("cert_fingerprint")
    val certFingerprint: String,
    val challenge: String,
    @SerialName("verification_code")
    val verificationCode: String,
    val signature: String
) {
    fun validate() {
        if (deviceId.isBlank() || challenge.isEmpty() || verificationCode.isBlank() || signature.isEmpty()) {
            throw ProtocolException.InvalidPayload("pair accept missing required fields")
        }
        if (!isHexSha256(certFingerprint)) {
            throw ProtocolException.InvalidPayload("pair accept requires 64-char hex cert_fingerprint")
        }
    }
}

@Serializable
data class PairRejectPayload(
    @SerialName("device_id")
    val deviceId: String,
    val reason: String
)

@Serializable
data class HeartbeatPayload(
    val sequence: Long
)

@Serializable
data class DeviceStatusPayload(
    val online: Boolean,
    @SerialName("active_plugins")
    val activePlugins: List<String> = emptyList(),
    @SerialName("battery_level")
    val batteryLevel: Int? = null,
    @SerialName("battery_charging")
    val batteryCharging: Boolean? = null,
    @SerialName("signal_strength")
    val signalStrength: Int? = null
)

@Serializable
data class DeviceStatusUpdatePayload(
    val online: Boolean,
    @SerialName("battery_percent")
    val batteryPercent: Int? = null,
    val charging: Boolean? = null,
    @SerialName("device_model")
    val deviceModel: String? = null,
    @SerialName("connection_state")
    val connectionState: String = "connected",
    @SerialName("last_sync_unix")
    val lastSyncUnix: Long = 0L,
    @SerialName("wifi_connected")
    val wifiConnected: Boolean? = null,
    @SerialName("wifi_ssid")
    val wifiSsid: String? = null,
    @SerialName("signal_strength_dbm")
    val signalStrengthDbm: Int? = null,
    @SerialName("active_plugins")
    val activePlugins: List<String> = emptyList()
)

@Serializable
data class DeviceStatusRequestPayload(
    @SerialName("request_id")
    val requestId: String
)

@Serializable
data class DisconnectPayload(
    val reason: String
)

const val MAX_CLIPBOARD_TEXT_BYTES: Int = 32 * 1024

@Serializable
data class ClipboardUpdatePayload(
    @SerialName("event_id")
    val eventId: String,
    @SerialName("content_type")
    val contentType: String = "text/plain",
    val text: String,
    @SerialName("content_hash")
    val contentHash: String,
    @SerialName("byte_len")
    val byteLen: Int,
    val sensitive: Boolean = false,
    @SerialName("source_origin")
    val sourceOrigin: String = "user"
) {
    fun validate(maxBytes: Int = MAX_CLIPBOARD_TEXT_BYTES) {
        if (eventId.isBlank() || eventId.length > 128) {
            throw ProtocolException.InvalidPayload("invalid clipboard event_id")
        }
        if (contentType != "text/plain") {
            throw ProtocolException.InvalidPayload("only text/plain clipboard payloads are supported")
        }
        if (sensitive) {
            throw ProtocolException.InvalidPayload("sensitive clipboard payloads must not be transmitted")
        }
        val actualBytes = text.encodeToByteArray().size
        if (actualBytes > minOf(maxBytes, MAX_CLIPBOARD_TEXT_BYTES)) {
            throw ProtocolException.InvalidPayload("clipboard text exceeds limit ($actualBytes > $maxBytes)")
        }
        if (!isHexSha256(contentHash)) {
            throw ProtocolException.InvalidPayload("clipboard content_hash must be 64-char hex SHA-256")
        }
    }
}

@Serializable
data class ClipboardAckPayload(
    @SerialName("event_id")
    val eventId: String,
    @SerialName("content_hash")
    val contentHash: String,
    val applied: Boolean,
    val reason: String? = null
)

@Serializable
data class ClipboardSyncRequestPayload(
    @SerialName("event_id")
    val eventId: String,
    val reason: String
)

fun isSafeFilename(name: String): Boolean {
    if (name.isEmpty() || name.length > 255 || name == "." || name == "..") return false
    if (name.contains('/') || name.contains('\\') || name.contains('\u0000')) return false
    return name.none { it.isISOControl() }
}

@Serializable
data class FileTransferRequestPayload(
    @SerialName("transfer_id")
    val transferId: String,
    @SerialName("file_name")
    val fileName: String,
    @SerialName("file_size")
    val fileSize: Long,
    val sha256: String,
    @SerialName("stream_port")
    val streamPort: Int,
    @SerialName("mime_type")
    val mimeType: String? = null,
    @SerialName("batch_id")
    val batchId: String? = null,
    @SerialName("chunk_size")
    val chunkSize: Int? = null,
    @SerialName("direction_mode")
    val directionMode: String? = null
) {
    fun validate() {
        if (transferId.isBlank() || transferId.length > 128) {
            throw ProtocolException.InvalidPayload("invalid transfer_id")
        }
        if (!isSafeFilename(fileName)) {
            throw ProtocolException.InvalidPayload("unsafe file_name '$fileName'")
        }
        if (!isHexSha256(sha256)) {
            throw ProtocolException.InvalidPayload("file transfer requires 64-char hex sha256")
        }
    }
}

@Serializable
data class FileTransferAcceptPayload(
    @SerialName("transfer_id")
    val transferId: String,
    @SerialName("stream_port")
    val streamPort: Int,
    @SerialName("resume_offset")
    val resumeOffset: Long = 0L,
    @SerialName("chunk_size")
    val chunkSize: Int = 65536
)

@Serializable
data class FileTransferRejectPayload(
    @SerialName("transfer_id")
    val transferId: String,
    val reason: String
)

@Serializable
data class FileTransferChunkPayload(
    @SerialName("transfer_id")
    val transferId: String,
    @SerialName("chunk_index")
    val chunkIndex: Long,
    val offset: Long,
    @SerialName("chunk_bytes")
    val chunkBytes: Int,
    @SerialName("chunk_sha256")
    val chunkSha256: String
)

@Serializable
data class FileTransferProgressPayload(
    @SerialName("transfer_id")
    val transferId: String,
    @SerialName("bytes_transferred")
    val bytesTransferred: Long,
    @SerialName("total_bytes")
    val totalBytes: Long,
    val completed: Boolean,
    val state: String? = null
)

@Serializable
data class FileTransferCompletePayload(
    @SerialName("transfer_id")
    val transferId: String,
    val sha256: String,
    @SerialName("bytes_transferred")
    val bytesTransferred: Long,
    val verified: Boolean,
    val error: String? = null
)

@Serializable
data class FileTransferCancelPayload(
    @SerialName("transfer_id")
    val transferId: String,
    val reason: String,
    @SerialName("pause_only")
    val pauseOnly: Boolean = false
)

@Serializable
data class NotificationCreatedPayload(
    @SerialName("notification_id")
    val notificationId: String,
    @SerialName("app_name")
    val appName: String,
    @SerialName("package_name")
    val packageName: String,
    val title: String,
    val body: String? = null,
    @SerialName("posted_at")
    val postedAt: Long,
    val dismissible: Boolean = true,
    @SerialName("is_sensitive")
    val isSensitive: Boolean = false,
    @SerialName("icon_base64")
    val iconBase64: String? = null,
    @SerialName("privacy_redacted")
    val privacyRedacted: Boolean = false
)

@Serializable
data class NotificationDismissPayload(
    @SerialName("notification_id")
    val notificationId: String,
    @SerialName("package_name")
    val packageName: String? = null,
    @SerialName("dismissed_by_device_id")
    val dismissedByDeviceId: String,
    val reason: String = ""
)

@Serializable
data class NotificationAckPayload(
    @SerialName("notification_id")
    val notificationId: String,
    @SerialName("desktop_notification_id")
    val desktopNotificationId: Long? = null,
    val accepted: Boolean,
    val reason: String? = null
)

@Serializable
data class SyncEventAckPayload(
    @SerialName("event_id")
    val eventId: String,
    @SerialName("event_type")
    val eventType: String,
    val status: String
)

@Serializable
data class SyncEventErrorPayload(
    @SerialName("event_id")
    val eventId: String,
    @SerialName("event_type")
    val eventType: String,
    val code: String,
    val message: String
)

@Serializable
data class MediaMetadataPayload(
    val supported: Boolean = false,
    @SerialName("player_name")
    val playerName: String? = null,
    val title: String? = null,
    val artist: String? = null,
    val album: String? = null,
    @SerialName("playback_state")
    val playbackState: String = "stopped",
    @SerialName("position_ms")
    val positionMs: Long = 0L,
    @SerialName("duration_ms")
    val durationMs: Long = 0L,
    @SerialName("can_play")
    val canPlay: Boolean = false,
    @SerialName("can_pause")
    val canPause: Boolean = false,
    @SerialName("can_next")
    val canNext: Boolean = false,
    @SerialName("can_previous")
    val canPrevious: Boolean = false,
    @SerialName("can_adjust_volume")
    val canAdjustVolume: Boolean = false,
    @SerialName("volume_percent")
    val volumePercent: Int? = null
)

@Serializable
data class MediaControlPayload(
    val action: String,
    val value: Int? = null
) {
    fun validate() {
        val allowed = setOf(
            "play", "pause", "play_pause", "next", "previous", "stop",
            "volume_up", "volume_down", "volume_set"
        )
        if (action !in allowed) {
            throw ProtocolException.InvalidPayload("unsupported media control action '$action'")
        }
        if (value != null && value !in 0..100) {
            throw ProtocolException.InvalidPayload("volume value must be 0..100")
        }
    }
}

@Serializable
data class MediaRequestPayload(
    @SerialName("request_id")
    val requestId: String
)

@Serializable
data class BrowserUrlSharePayload(
    @SerialName("event_id")
    val eventId: String,
    val url: String,
    val title: String? = null,
    @SerialName("require_confirmation")
    val requireConfirmation: Boolean = true
) {
    fun validate() {
        val t = url.trim()
        val lower = t.lowercase()
        if (t.isEmpty() || t.length > 2048 || !(lower.startsWith("http://") || lower.startsWith("https://"))) {
            throw ProtocolException.InvalidPayload("only http:// and https:// URLs may be shared")
        }
    }
}

@Serializable
data class TelephonyCallEventPayload(
    @SerialName("event_id")
    val eventId: String,
    val state: String,
    @SerialName("caller_name")
    val callerName: String? = null,
    @SerialName("phone_number")
    val phoneNumber: String? = null,
    @SerialName("privacy_redacted")
    val privacyRedacted: Boolean = false,
    @SerialName("timestamp_unix")
    val timestampUnix: Long
)

@Serializable
data class TelephonySmsEventPayload(
    @SerialName("event_id")
    val eventId: String,
    val sender: String,
    @SerialName("phone_number")
    val phoneNumber: String? = null,
    @SerialName("body_preview")
    val bodyPreview: String? = null,
    @SerialName("privacy_redacted")
    val privacyRedacted: Boolean = false,
    @SerialName("timestamp_unix")
    val timestampUnix: Long
)

@Serializable
data class StreamControlPayload(
    @SerialName("stream_id")
    val streamId: String,
    val kind: String,
    @SerialName("camera_facing")
    val cameraFacing: String? = null,
    val width: Int = 1280,
    val height: Int = 720,
    val fps: Int = 24,
    val quality: Int = 75,
    val codec: String = "mjpeg"
) {
    fun validate() {
        if (kind != "camera" && kind != "screen") {
            throw ProtocolException.InvalidPayload("invalid stream kind '$kind'")
        }
        if (width !in 160..3840 || height !in 120..2160 || fps !in 1..60 || quality !in 10..100) {
            throw ProtocolException.InvalidPayload("stream configuration out of bounds")
        }
    }
}

@Serializable
data class StreamStatusPayload(
    @SerialName("stream_id")
    val streamId: String,
    val kind: String,
    val active: Boolean,
    val width: Int = 0,
    val height: Int = 0,
    val fps: Int = 0,
    val reason: String? = null
)

@Serializable
data class RemoteInputRequestPayload(
    @SerialName("session_id")
    val sessionId: String,
    @SerialName("ttl_secs")
    val ttlSecs: Long,
    val reason: String
)

@Serializable
data class RemoteInputConsentPayload(
    @SerialName("session_id")
    val sessionId: String,
    val granted: Boolean,
    @SerialName("expires_at_unix")
    val expiresAtUnix: Long,
    val reason: String? = null
)

@Serializable
data class RemoteInputEventPayload(
    @SerialName("session_id")
    val sessionId: String,
    val kind: String,
    @SerialName("x_norm")
    val xNorm: Float = 0f,
    @SerialName("y_norm")
    val yNorm: Float = 0f,
    val dx: Float = 0f,
    val dy: Float = 0f,
    val text: String? = null,
    @SerialName("key_code")
    val keyCode: String? = null
) {
    fun validate() {
        if (kind !in setOf("tap", "swipe", "text", "key", "scroll")) {
            throw ProtocolException.InvalidPayload("invalid remote input event kind '$kind'")
        }
        if (xNorm !in 0f..1f || yNorm !in 0f..1f) {
            throw ProtocolException.InvalidPayload("normalized coordinates out of range")
        }
    }
}

@Serializable
data class RemoteInputStopPayload(
    @SerialName("session_id")
    val sessionId: String,
    val reason: String
)
