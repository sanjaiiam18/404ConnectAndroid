package com.os404.connect.core.protocol

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

object ProtocolConstants {
    const val PROTOCOL_VERSION: Int = 1
    const val MAX_PACKET_BYTES: Int = 64 * 1024
    const val MAX_CLOCK_SKEW_SECS: Long = 300L
    const val DEFAULT_TCP_PORT: Int = 17161
    const val DEFAULT_UDP_PORT: Int = 17160
    const val DISCOVERY_MULTICAST_V4: String = "239.255.40.40"
    const val MDNS_SERVICE_TYPE_NSD: String = "_404connect._tcp."
    const val MDNS_SERVICE_TYPE_LOCAL: String = "_404connect._tcp.local."
    const val PAIRING_QR_PREFIX: String = "404connect://pair?data="
    const val PAIRING_CHALLENGE_TTL_SECS: Long = 120L
}

@Serializable
enum class PacketType(val wireName: String) {
    @SerialName("device.identity")
    DEVICE_IDENTITY("device.identity"),

    @SerialName("device.discovered")
    DEVICE_DISCOVERED("device.discovered"),

    @SerialName("device.pair.request")
    DEVICE_PAIR_REQUEST("device.pair.request"),

    @SerialName("device.pair.accept")
    DEVICE_PAIR_ACCEPT("device.pair.accept"),

    @SerialName("device.pair.reject")
    DEVICE_PAIR_REJECT("device.pair.reject"),

    @SerialName("device.heartbeat")
    DEVICE_HEARTBEAT("device.heartbeat"),

    @SerialName("device.status")
    DEVICE_STATUS("device.status"),

    @SerialName("device.status.update")
    DEVICE_STATUS_UPDATE("device.status.update"),

    @SerialName("device.status.request")
    DEVICE_STATUS_REQUEST("device.status.request"),

    @SerialName("device.status.response")
    DEVICE_STATUS_RESPONSE("device.status.response"),

    @SerialName("device.disconnect")
    DEVICE_DISCONNECT("device.disconnect"),

    @SerialName("clipboard.update")
    CLIPBOARD_UPDATE("clipboard.update"),

    @SerialName("clipboard.ack")
    CLIPBOARD_ACK("clipboard.ack"),

    @SerialName("clipboard.sync.request")
    CLIPBOARD_SYNC_REQUEST("clipboard.sync.request"),

    @SerialName("notification.created")
    NOTIFICATION_CREATED("notification.created"),

    @SerialName("notification.dismiss")
    NOTIFICATION_DISMISS("notification.dismiss"),

    @SerialName("notification.ack")
    NOTIFICATION_ACK("notification.ack"),

    @SerialName("file.transfer.request")
    FILE_TRANSFER_REQUEST("file.transfer.request"),

    @SerialName("file.transfer.accept")
    FILE_TRANSFER_ACCEPT("file.transfer.accept"),

    @SerialName("file.transfer.reject")
    FILE_TRANSFER_REJECT("file.transfer.reject"),

    @SerialName("file.transfer.chunk")
    FILE_TRANSFER_CHUNK("file.transfer.chunk"),

    @SerialName("file.transfer.progress")
    FILE_TRANSFER_PROGRESS("file.transfer.progress"),

    @SerialName("file.transfer.complete")
    FILE_TRANSFER_COMPLETE("file.transfer.complete"),

    @SerialName("file.transfer.cancel")
    FILE_TRANSFER_CANCEL("file.transfer.cancel"),

    @SerialName("sync.event.ack")
    SYNC_EVENT_ACK("sync.event.ack"),

    @SerialName("sync.event.error")
    SYNC_EVENT_ERROR("sync.event.error"),

    @SerialName("media.metadata")
    MEDIA_METADATA("media.metadata"),

    @SerialName("media.control")
    MEDIA_CONTROL("media.control"),

    @SerialName("media.request")
    MEDIA_REQUEST("media.request"),

    @SerialName("browser.url.share")
    BROWSER_URL_SHARE("browser.url.share"),

    @SerialName("telephony.call.event")
    TELEPHONY_CALL_EVENT("telephony.call.event"),

    @SerialName("telephony.sms.event")
    TELEPHONY_SMS_EVENT("telephony.sms.event"),

    @SerialName("stream.start")
    STREAM_START("stream.start"),

    @SerialName("stream.stop")
    STREAM_STOP("stream.stop"),

    @SerialName("stream.status")
    STREAM_STATUS("stream.status"),

    @SerialName("remote.input.request")
    REMOTE_INPUT_REQUEST("remote.input.request"),

    @SerialName("remote.input.consent")
    REMOTE_INPUT_CONSENT("remote.input.consent"),

    @SerialName("remote.input.event")
    REMOTE_INPUT_EVENT("remote.input.event"),

    @SerialName("remote.input.stop")
    REMOTE_INPUT_STOP("remote.input.stop");

    fun allowedUnpaired(): Boolean = when (this) {
        DEVICE_IDENTITY,
        DEVICE_PAIR_REQUEST,
        DEVICE_PAIR_ACCEPT,
        DEVICE_PAIR_REJECT,
        DEVICE_DISCONNECT -> true
        else -> false
    }

    fun isSyncEvent(): Boolean = when (this) {
        CLIPBOARD_UPDATE,
        CLIPBOARD_ACK,
        CLIPBOARD_SYNC_REQUEST,
        FILE_TRANSFER_REQUEST,
        FILE_TRANSFER_ACCEPT,
        FILE_TRANSFER_REJECT,
        FILE_TRANSFER_CHUNK,
        FILE_TRANSFER_PROGRESS,
        FILE_TRANSFER_COMPLETE,
        FILE_TRANSFER_CANCEL,
        NOTIFICATION_CREATED,
        NOTIFICATION_DISMISS,
        NOTIFICATION_ACK,
        DEVICE_STATUS,
        DEVICE_STATUS_UPDATE,
        DEVICE_STATUS_REQUEST,
        DEVICE_STATUS_RESPONSE,
        SYNC_EVENT_ACK,
        SYNC_EVENT_ERROR,
        MEDIA_METADATA,
        MEDIA_CONTROL,
        MEDIA_REQUEST,
        BROWSER_URL_SHARE,
        TELEPHONY_CALL_EVENT,
        TELEPHONY_SMS_EVENT,
        STREAM_START,
        STREAM_STOP,
        STREAM_STATUS,
        REMOTE_INPUT_REQUEST,
        REMOTE_INPUT_CONSENT,
        REMOTE_INPUT_EVENT,
        REMOTE_INPUT_STOP -> true
        else -> false
    }
}

@Serializable
enum class DeviceType(val wireName: String) {
    @SerialName("desktop")
    DESKTOP("desktop"),

    @SerialName("laptop")
    LAPTOP("laptop"),

    @SerialName("phone")
    PHONE("phone"),

    @SerialName("tablet")
    TABLET("tablet"),

    @SerialName("unknown")
    UNKNOWN("unknown");

    companion object {
        fun fromWireName(value: String?): DeviceType =
            entries.firstOrNull { it.wireName == value } ?: UNKNOWN
    }
}
