package com.os404.connect.core.protocol

import java.io.DataInputStream
import java.io.InputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import java.util.Base64

object BinaryStreamHeaderCodec {
    private val MAGIC = byteArrayOf('4'.code.toByte(), '0'.code.toByte(), '4'.code.toByte(), 'B'.code.toByte())
    const val HEADER_LEN = 32
    const val FLAG_PUSH = 0x0001
    const val FLAG_PULL = 0x0002
    const val FLAG_HAS_OFFSET = 0x0004

    data class Header(
        val version: Int,
        val flags: Int,
        val transferId: ByteArray,
        val payloadLen: Long
    ) {
        init {
            require(transferId.size == 16) { "transferId must be 16 bytes" }
        }

        override fun equals(other: Any?): Boolean {
            if (this === other) return true
            if (other !is Header) return false
            return version == other.version &&
                flags == other.flags &&
                transferId.contentEquals(other.transferId) &&
                payloadLen == other.payloadLen
        }

        override fun hashCode(): Int {
            var result = version
            result = 31 * result + flags
            result = 31 * result + transferId.contentHashCode()
            result = 31 * result + payloadLen.hashCode()
            return result
        }
    }

    fun encode(header: Header): ByteArray {
        val buf = ByteBuffer.allocate(HEADER_LEN).order(ByteOrder.BIG_ENDIAN)
        buf.put(MAGIC)
        buf.putShort(header.version.toShort())
        buf.putShort(header.flags.toShort())
        buf.put(header.transferId)
        buf.putLong(header.payloadLen)
        return buf.array()
    }

    fun decode(bytes: ByteArray): Header {
        if (bytes.size != HEADER_LEN) {
            throw ProtocolException.InvalidBinaryHeader("expected $HEADER_LEN bytes, got ${bytes.size}")
        }
        for (i in 0..3) {
            if (bytes[i] != MAGIC[i]) {
                throw ProtocolException.InvalidBinaryHeader("invalid binary stream magic")
            }
        }
        val buf = ByteBuffer.wrap(bytes).order(ByteOrder.BIG_ENDIAN)
        buf.position(4)
        val version = buf.short.toInt() and 0xFFFF
        if (version != 1) {
            throw ProtocolException.InvalidBinaryHeader("unsupported binary stream version $version")
        }
        val flags = buf.short.toInt() and 0xFFFF
        val transferId = ByteArray(16)
        buf.get(transferId)
        val payloadLen = buf.long
        return Header(version, flags, transferId, payloadLen)
    }
}

object MediaStreamCodec {
    private val MAGIC = byteArrayOf('4'.code.toByte(), '0'.code.toByte(), '4'.code.toByte(), 'S'.code.toByte())
    const val STREAM_HEADER_LEN = 24
    const val FRAME_HEADER_LEN = 24
    const val MAX_FRAME_BYTES = 4 * 1024 * 1024
    const val KIND_CAMERA = 1
    const val KIND_SCREEN = 2

    fun encodeStreamHeader(kind: Int, streamUuidBytes: ByteArray): ByteArray {
        require(streamUuidBytes.size == 16) { "streamUuidBytes must be 16 bytes" }
        return ByteBuffer.allocate(STREAM_HEADER_LEN)
            .order(ByteOrder.BIG_ENDIAN)
            .put(MAGIC)
            .putShort(1.toShort())
            .putShort(kind.toShort())
            .put(streamUuidBytes)
            .array()
    }

    fun encodeFrameHeader(seq: Long, timestampMs: Long, width: Int, height: Int, payloadLen: Int): ByteArray {
        require(payloadLen in 1..MAX_FRAME_BYTES) { "frame payloadLen $payloadLen out of bounds" }
        return ByteBuffer.allocate(FRAME_HEADER_LEN)
            .order(ByteOrder.BIG_ENDIAN)
            .putLong(seq)
            .putLong(timestampMs)
            .putShort(width.toShort())
            .putShort(height.toShort())
            .putInt(payloadLen)
            .array()
    }
}

object PacketFramer {
    fun writePacket(output: OutputStream, packet: Packet) {
        val bytes = packet.toBytes()
        val frame = ByteBuffer.allocate(4 + bytes.size)
            .order(ByteOrder.BIG_ENDIAN)
            .putInt(bytes.size)
            .put(bytes)
            .array()
        synchronized(output) {
            output.write(frame)
            output.flush()
        }
    }

    fun readPacket(input: InputStream, nowEpochSecs: Long = System.currentTimeMillis() / 1000L): Packet {
        val dis = DataInputStream(input)
        val len = dis.readInt()
        if (len == 0) {
            throw ProtocolException.EmptyPacket()
        }
        if (len < 0 || len > ProtocolConstants.MAX_PACKET_BYTES) {
            throw ProtocolException.PacketTooLarge(ProtocolConstants.MAX_PACKET_BYTES, len)
        }
        val payloadBytes = ByteArray(len)
        dis.readFully(payloadBytes)
        return Packet.fromBytesValidated(payloadBytes, nowEpochSecs)
    }
}

@Serializable
data class PairingQrPayload(
    val version: Int,
    @SerialName("device_id")
    val deviceId: String,
    @SerialName("device_name")
    val deviceName: String,
    @SerialName("cert_fingerprint")
    val certFingerprint: String,
    val challenge: String,
    val addrs: List<String>,
    @SerialName("expires_at")
    val expiresAt: Long
) {
    fun toUri(): String {
        val jsonBytes = Packet.ProtocolJson.encodeToString(this).encodeToByteArray()
        val encoded = Base64.getUrlEncoder().withoutPadding().encodeToString(jsonBytes)
        return "${ProtocolConstants.PAIRING_QR_PREFIX}$encoded"
    }

    companion object {
        fun fromUri(uri: String, nowEpochSecs: Long = System.currentTimeMillis() / 1000L): PairingQrPayload {
            val trimmed = uri.trim()
            if (!trimmed.startsWith(ProtocolConstants.PAIRING_QR_PREFIX)) {
                throw ProtocolException.InvalidPayload("invalid pairing QR URI prefix")
            }
            val encoded = trimmed.removePrefix(ProtocolConstants.PAIRING_QR_PREFIX)
            val jsonBytes = try {
                Base64.getUrlDecoder().decode(encoded)
            } catch (e: Exception) {
                throw ProtocolException.InvalidPayload("invalid base64url QR payload: ${e.message}")
            }
            val payload = try {
                Packet.ProtocolJson.decodeFromString<PairingQrPayload>(jsonBytes.decodeToString())
            } catch (e: Exception) {
                throw ProtocolException.InvalidPayload("invalid JSON QR payload: ${e.message}")
            }
            if (payload.version != ProtocolConstants.PROTOCOL_VERSION) {
                throw ProtocolException.UnsupportedVersion(ProtocolConstants.PROTOCOL_VERSION, payload.version)
            }
            if (payload.certFingerprint.length != 64 ||
                !payload.certFingerprint.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' }
            ) {
                throw ProtocolException.InvalidPayload("QR payload has invalid cert_fingerprint")
            }
            if (payload.deviceId.isBlank() || payload.deviceName.isBlank() || payload.challenge.isBlank()) {
                throw ProtocolException.InvalidPayload("QR payload missing device_id, device_name, or challenge")
            }
            if (nowEpochSecs > payload.expiresAt) {
                throw ProtocolException.InvalidPayload("QR pairing challenge expired")
            }
            return payload.copy(certFingerprint = payload.certFingerprint.lowercase())
        }
    }
}
