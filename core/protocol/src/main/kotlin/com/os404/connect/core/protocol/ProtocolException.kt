package com.os404.connect.core.protocol

sealed class ProtocolException(message: String, cause: Throwable? = null) : Exception(message, cause) {
    class EmptyPacket : ProtocolException("packet is empty")
    class PacketTooLarge(max: Int, actual: Int) : ProtocolException("packet exceeds max $max bytes (got $actual)")
    class UnsupportedVersion(expected: Int, actual: Int) : ProtocolException("unsupported version $actual (expected $expected)")
    class InvalidMessageType(type: String) : ProtocolException("unknown or missing message type: $type")
    class InvalidMessageId(id: String) : ProtocolException("invalid message_id: $id")
    class TimestampOutOfRange(timestamp: Long, now: Long) : ProtocolException("timestamp $timestamp outside +/-300s of $now")
    class InvalidPayload(reason: String) : ProtocolException(reason)
    class JsonError(reason: String, cause: Throwable? = null) : ProtocolException(reason, cause)
    class InvalidBinaryHeader(reason: String) : ProtocolException(reason)
}
