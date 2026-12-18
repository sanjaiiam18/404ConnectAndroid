package com.os404.connect.core.protocol

import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.UUID

class ProtocolTests {

    @Test
    fun `packet roundtrip and validation passes`() {
        val now = 1_796_200_000L
        val pkt = Packet.create(
            packetType = PacketType.DEVICE_HEARTBEAT,
            payload = HeartbeatPayload(sequence = 42L),
            nowEpochSecs = now
        )
        val raw = pkt.toBytes()
        val parsed = Packet.fromBytesValidated(raw, nowEpochSecs = now + 10)
        assertEquals(PacketType.DEVICE_HEARTBEAT, parsed.packetType)
        assertEquals(42L, parsed.parsePayload<HeartbeatPayload>().sequence)
    }

    @Test(expected = ProtocolException.UnsupportedVersion::class)
    fun `rejects unsupported protocol version`() {
        val json = """{"version":2,"message_id":"abc","type":"device.heartbeat","timestamp":1000,"payload":{"sequence":1}}"""
        Packet.fromBytesValidated(json.encodeToByteArray(), nowEpochSecs = 1000)
    }

    @Test(expected = ProtocolException.InvalidMessageType::class)
    fun `rejects unknown message type`() {
        val json = """{"version":1,"message_id":"abc","type":"shell.exec","timestamp":1000,"payload":{}}"""
        Packet.fromBytesValidated(json.encodeToByteArray(), nowEpochSecs = 1000)
    }

    @Test(expected = ProtocolException.TimestampOutOfRange::class)
    fun `rejects clock skew beyond 300 seconds`() {
        val pkt = Packet.create(
            packetType = PacketType.DEVICE_HEARTBEAT,
            payload = HeartbeatPayload(sequence = 1),
            nowEpochSecs = 1000L
        )
        Packet.fromBytesValidated(pkt.toBytes(), nowEpochSecs = 1350L)
    }

    @Test(expected = ProtocolException.InvalidPayload::class)
    fun `rejects forbidden binary keys in control packet`() {
        val pkt = Packet(
            version = 1,
            messageId = "msg-1",
            packetType = PacketType.FILE_TRANSFER_REQUEST,
            timestamp = 1000L,
            payload = buildJsonObject {
                put("transfer_id", "t1")
                put("file_bytes", "AAAA")
            }
        )
        pkt.validate(1000L)
    }

    @Test
    fun `allowed unpaired packet types match rust daemon`() {
        assertTrue(PacketType.DEVICE_IDENTITY.allowedUnpaired())
        assertTrue(PacketType.DEVICE_PAIR_REQUEST.allowedUnpaired())
        assertTrue(PacketType.DEVICE_PAIR_ACCEPT.allowedUnpaired())
        assertTrue(PacketType.DEVICE_PAIR_REJECT.allowedUnpaired())
        assertTrue(PacketType.DEVICE_DISCONNECT.allowedUnpaired())

        assertFalse(PacketType.DEVICE_HEARTBEAT.allowedUnpaired())
        assertFalse(PacketType.CLIPBOARD_UPDATE.allowedUnpaired())
        assertFalse(PacketType.NOTIFICATION_CREATED.allowedUnpaired())
        assertFalse(PacketType.FILE_TRANSFER_REQUEST.allowedUnpaired())
    }

    @Test(expected = ProtocolException.InvalidPayload::class)
    fun `identity payload rejects zero tcp port`() {
        IdentityPayload(
            deviceId = "dev-1",
            deviceName = "Pixel",
            deviceType = DeviceType.PHONE,
            protocolVersion = 1,
            tcpPort = 0,
            certFingerprint = "a".repeat(64)
        ).validate()
    }

    @Test
    fun `framed packet stream writes and reads 4-byte big endian prefix`() {
        val now = 1_796_200_000L
        val pkt = Packet.create(
            packetType = PacketType.DEVICE_STATUS,
            payload = DeviceStatusPayload(online = true, activePlugins = listOf("clipboard", "battery")),
            nowEpochSecs = now
        )
        val out = ByteArrayOutputStream()
        PacketFramer.writePacket(out, pkt)
        val framed = out.toByteArray()
        assertTrue(framed.size > 4)

        val decoded = PacketFramer.readPacket(ByteArrayInputStream(framed), nowEpochSecs = now)
        val status = decoded.parsePayload<DeviceStatusPayload>()
        assertTrue(status.online)
        assertEquals(listOf("clipboard", "battery"), status.activePlugins)
    }

    @Test
    fun `binary stream header 404B encodes and decodes`() {
        val uuid = ByteArray(16) { it.toByte() }
        val header = BinaryStreamHeaderCodec.Header(
            version = 1,
            flags = 0x0003,
            transferId = uuid,
            payloadLen = 1024L * 1024L * 8L
        )
        val encoded = BinaryStreamHeaderCodec.encode(header)
        assertEquals(BinaryStreamHeaderCodec.HEADER_LEN, encoded.size)
        val decoded = BinaryStreamHeaderCodec.decode(encoded)
        assertEquals(header, decoded)
        assertArrayEquals(uuid, decoded.transferId)
    }

    @Test
    fun `pairing QR payload roundtrip and expiration check`() {
        val now = 1_796_200_000L
        val qr = PairingQrPayload(
            version = 1,
            deviceId = UUID.randomUUID().toString(),
            deviceName = "404OS Workstation",
            certFingerprint = "ab".repeat(32),
            challenge = "testChallengeNonce123",
            addrs = listOf("192.168.1.44:17161"),
            expiresAt = now + 120
        )
        val uri = qr.toUri()
        assertTrue(uri.startsWith(ProtocolConstants.PAIRING_QR_PREFIX))

        val parsed = PairingQrPayload.fromUri(uri, nowEpochSecs = now + 10)
        assertEquals(qr, parsed)

        var expired = false
        try {
            PairingQrPayload.fromUri(uri, nowEpochSecs = now + 121)
        } catch (_: ProtocolException.InvalidPayload) {
            expired = true
        }
        assertTrue(expired)
    }

    @Test
    fun `phase 5 continuity payloads and media stream codec validate bounds`() {
        val urlOk = BrowserUrlSharePayload(eventId = "u1", url = "https://404os.org/docs", title = "Docs")
        urlOk.validate()
        var badUrlRejected = false
        try {
            BrowserUrlSharePayload(eventId = "u2", url = "javascript:alert(1)").validate()
        } catch (_: ProtocolException.InvalidPayload) {
            badUrlRejected = true
        }
        assertTrue(badUrlRejected)

        val streamOk = StreamControlPayload(streamId = "s1", kind = "camera", width = 1280, height = 720, fps = 24, quality = 75)
        streamOk.validate()
        var badStreamRejected = false
        try {
            StreamControlPayload(streamId = "s2", kind = "audio_only").validate()
        } catch (_: ProtocolException.InvalidPayload) {
            badStreamRejected = true
        }
        assertTrue(badStreamRejected)

        val uuid = ByteArray(16) { 0x2A }
        val streamHdr = MediaStreamCodec.encodeStreamHeader(MediaStreamCodec.KIND_CAMERA, uuid)
        assertEquals(MediaStreamCodec.STREAM_HEADER_LEN, streamHdr.size)
        assertEquals('4'.code.toByte(), streamHdr[0])
        assertEquals('0'.code.toByte(), streamHdr[1])
        assertEquals('4'.code.toByte(), streamHdr[2])
        assertEquals('S'.code.toByte(), streamHdr[3])

        val frameHdr = MediaStreamCodec.encodeFrameHeader(seq = 1L, timestampMs = 123456L, width = 1280, height = 720, payloadLen = 4096)
        assertEquals(MediaStreamCodec.FRAME_HEADER_LEN, frameHdr.size)

        val inputOk = RemoteInputEventPayload(sessionId = "ri1", kind = "tap", xNorm = 0.5f, yNorm = 0.25f)
        inputOk.validate()
        var badInputRejected = false
        try {
            RemoteInputEventPayload(sessionId = "ri1", kind = "tap", xNorm = 1.5f, yNorm = 0.5f).validate()
        } catch (_: ProtocolException.InvalidPayload) {
            badInputRejected = true
        }
        assertTrue(badInputRejected)

        MediaControlPayload(action = "volume_set", value = 65).validate()
        var badVolRejected = false
        try {
            MediaControlPayload(action = "volume_set", value = 120).validate()
        } catch (_: ProtocolException.InvalidPayload) {
            badVolRejected = true
        }
        assertTrue(badVolRejected)
    }
}
