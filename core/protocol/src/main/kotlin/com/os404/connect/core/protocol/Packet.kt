package com.os404.connect.core.protocol

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.util.UUID
import kotlin.math.abs

@Serializable
data class Packet(
    val version: Int = ProtocolConstants.PROTOCOL_VERSION,
    @SerialName("message_id")
    val messageId: String = UUID.randomUUID().toString(),
    @SerialName("type")
    val packetType: PacketType,
    val timestamp: Long = System.currentTimeMillis() / 1000L,
    @SerialName("event_id")
    val eventId: String? = null,
    @SerialName("source_device_id")
    val sourceDeviceId: String? = null,
    @SerialName("destination_device_id")
    val destinationDeviceId: String? = null,
    val payload: JsonObject
) {
    fun effectiveEventId(): String = eventId ?: messageId

    fun validate(nowEpochSecs: Long = System.currentTimeMillis() / 1000L) {
        if (version != ProtocolConstants.PROTOCOL_VERSION) {
            throw ProtocolException.UnsupportedVersion(ProtocolConstants.PROTOCOL_VERSION, version)
        }
        if (messageId.isEmpty() || messageId.length > 128 || !messageId.all(::isValidMessageIdChar)) {
            throw ProtocolException.InvalidMessageId(messageId)
        }
        if (eventId != null && (eventId.isEmpty() || eventId.length > 128 || !eventId.all(::isValidMessageIdChar))) {
            throw ProtocolException.InvalidMessageId(eventId)
        }
        if (sourceDeviceId != null && (sourceDeviceId.isEmpty() || sourceDeviceId.length > 128 || !sourceDeviceId.all(::isValidMessageIdChar))) {
            throw ProtocolException.InvalidPayload("invalid source_device_id")
        }
        if (destinationDeviceId != null && (destinationDeviceId.isEmpty() || destinationDeviceId.length > 128 || !destinationDeviceId.all(::isValidMessageIdChar))) {
            throw ProtocolException.InvalidPayload("invalid destination_device_id")
        }
        if (abs(nowEpochSecs - timestamp) > ProtocolConstants.MAX_CLOCK_SKEW_SECS) {
            throw ProtocolException.TimestampOutOfRange(timestamp, nowEpochSecs)
        }
        for (forbidden in FORBIDDEN_BINARY_KEYS) {
            if (payload.containsKey(forbidden)) {
                throw ProtocolException.InvalidPayload(
                    "binary field '$forbidden' is forbidden in JSON control packets"
                )
            }
        }
    }

    fun toBytes(): ByteArray {
        val bytes = ProtocolJson.encodeToString(this).encodeToByteArray()
        if (bytes.size > ProtocolConstants.MAX_PACKET_BYTES) {
            throw ProtocolException.PacketTooLarge(ProtocolConstants.MAX_PACKET_BYTES, bytes.size)
        }
        return bytes
    }

    inline fun <reified T> parsePayload(): T {
        return try {
            ProtocolJson.decodeFromJsonElement<T>(payload)
        } catch (e: Exception) {
            throw ProtocolException.InvalidPayload("failed to decode ${packetType.wireName} payload: ${e.message}")
        }
    }

    companion object {
        val ProtocolJson: Json = Json {
            ignoreUnknownKeys = true
            encodeDefaults = true
            explicitNulls = false
        }

        private val FORBIDDEN_BINARY_KEYS = listOf("file_bytes", "binary_data", "raw_bytes", "blob")

        private fun isValidMessageIdChar(c: Char): Boolean {
            return (c in 'a'..'z') || (c in 'A'..'Z') || (c in '0'..'9') || c == '-' || c == '_'
        }

        inline fun <reified T> create(
            packetType: PacketType,
            payload: T,
            nowEpochSecs: Long = System.currentTimeMillis() / 1000L,
            messageId: String = UUID.randomUUID().toString()
        ): Packet {
            val element: JsonElement = try {
                ProtocolJson.encodeToJsonElement(payload)
            } catch (e: Exception) {
                throw ProtocolException.JsonError("failed to encode payload: ${e.message}", e)
            }
            val obj = element as? JsonObject
                ?: throw ProtocolException.InvalidPayload("packet payload must serialize to a JSON object")
            return Packet(
                version = ProtocolConstants.PROTOCOL_VERSION,
                messageId = messageId,
                packetType = packetType,
                timestamp = nowEpochSecs,
                payload = obj
            ).also { it.validate(nowEpochSecs) }
        }

        inline fun <reified T> createSync(
            packetType: PacketType,
            sourceDeviceId: String,
            destinationDeviceId: String,
            payload: T,
            nowEpochSecs: Long = System.currentTimeMillis() / 1000L,
            eventId: String = UUID.randomUUID().toString()
        ): Packet {
            val element: JsonElement = try {
                ProtocolJson.encodeToJsonElement(payload)
            } catch (e: Exception) {
                throw ProtocolException.JsonError("failed to encode payload: ${e.message}", e)
            }
            val obj = element as? JsonObject
                ?: throw ProtocolException.InvalidPayload("packet payload must serialize to a JSON object")
            return Packet(
                version = ProtocolConstants.PROTOCOL_VERSION,
                messageId = eventId,
                packetType = packetType,
                timestamp = nowEpochSecs,
                eventId = eventId,
                sourceDeviceId = sourceDeviceId,
                destinationDeviceId = destinationDeviceId,
                payload = obj
            ).also { it.validate(nowEpochSecs) }
        }

        fun fromBytesValidated(
            bytes: ByteArray,
            nowEpochSecs: Long = System.currentTimeMillis() / 1000L
        ): Packet {
            if (bytes.isEmpty()) {
                throw ProtocolException.EmptyPacket()
            }
            if (bytes.size > ProtocolConstants.MAX_PACKET_BYTES) {
                throw ProtocolException.PacketTooLarge(ProtocolConstants.MAX_PACKET_BYTES, bytes.size)
            }

            val rawObj = try {
                ProtocolJson.parseToJsonElement(bytes.decodeToString()).jsonObject
            } catch (e: Exception) {
                throw ProtocolException.JsonError("invalid JSON root object: ${e.message}", e)
            }

            val version = rawObj["version"]?.jsonPrimitive?.intOrNull
                ?: throw ProtocolException.InvalidPayload("missing or invalid version")
            if (version != ProtocolConstants.PROTOCOL_VERSION) {
                throw ProtocolException.UnsupportedVersion(ProtocolConstants.PROTOCOL_VERSION, version)
            }

            val typeStr = rawObj["type"]?.jsonPrimitive?.content
                ?: throw ProtocolException.InvalidMessageType("<missing>")
            if (PacketType.entries.none { it.wireName == typeStr }) {
                throw ProtocolException.InvalidMessageType(typeStr)
            }

            val packet = try {
                ProtocolJson.decodeFromJsonElement<Packet>(rawObj)
            } catch (e: Exception) {
                throw ProtocolException.JsonError("failed to decode packet envelope: ${e.message}", e)
            }
            packet.validate(nowEpochSecs)
            return packet
        }
    }
}
