package com.os404.connect.core.network

import com.os404.connect.core.common.model.DiscoveredDevice
import com.os404.connect.core.common.model.DiscoverySource
import com.os404.connect.core.protocol.IdentityPayload
import com.os404.connect.core.protocol.Packet
import com.os404.connect.core.protocol.PacketType
import com.os404.connect.core.protocol.ProtocolConstants
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.net.DatagramPacket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.MulticastSocket
import java.net.NetworkInterface
import java.net.SocketException
import java.net.SocketTimeoutException

/**
 * Pure-JVM UDP LAN broadcast + multicast (`239.255.40.40:17160`) discovery socket
 * compatible with `connect-discovery` in the 404 Connect Rust daemon.
 */
class UdpDiscoveryTransport(
    private val bindPort: Int = ProtocolConstants.DEFAULT_UDP_PORT,
    private val extraTargets: List<InetSocketAddress> = emptyList()
) {
    private var socket: MulticastSocket? = null
    private var listenJob: Job? = null
    private var announceJob: Job? = null

    val localPort: Int
        get() = socket?.localPort ?: 0

    fun start(
        scope: CoroutineScope,
        localIdentity: IdentityPayload,
        announceIntervalMs: Long = 5_000L,
        onPeerDiscovered: (DiscoveredDevice) -> Unit
    ) {
        stop()
        val sock = openSocket(bindPort)
        socket = sock

        listenJob = scope.launch(Dispatchers.IO) {
            val buf = ByteArray(ProtocolConstants.MAX_PACKET_BYTES)
            while (isActive && !sock.isClosed) {
                val dp = DatagramPacket(buf, buf.size)
                try {
                    sock.receive(dp)
                    val slice = dp.data.copyOfRange(dp.offset, dp.offset + dp.length)
                    val peer = parseUdpAnnouncement(slice, dp.address, localIdentity.deviceId)
                    if (peer != null) {
                        onPeerDiscovered(peer)
                    }
                } catch (_: SocketTimeoutException) {
                    // Periodic wakeup to check coroutine cancellation.
                } catch (_: SocketException) {
                    break
                } catch (_: Exception) {
                    // Ignore malformed packets from unrelated LAN services.
                }
            }
        }

        announceJob = scope.launch(Dispatchers.IO) {
            while (isActive && !sock.isClosed) {
                sendProbe(localIdentity)
                delay(announceIntervalMs)
            }
        }
    }

    fun sendProbe(localIdentity: IdentityPayload) {
        val sock = socket ?: return
        if (sock.isClosed) return
        val bytes = try {
            Packet.create(PacketType.DEVICE_DISCOVERED, localIdentity).toBytes()
        } catch (_: Exception) {
            return
        }
        for (target in discoveryTargets()) {
            try {
                val dp = DatagramPacket(bytes, bytes.size, target.address, target.port)
                sock.send(dp)
            } catch (_: Exception) {
                // Skip interfaces that reject broadcast/multicast.
            }
        }
    }

    fun sendUnicastProbe(host: String, port: Int, localIdentity: IdentityPayload) {
        val sock = socket ?: return
        if (sock.isClosed) return
        val bytes = try {
            Packet.create(PacketType.DEVICE_DISCOVERED, localIdentity).toBytes()
        } catch (_: Exception) {
            return
        }
        runCatching {
            val addr = InetAddress.getByName(host)
            val dp = DatagramPacket(bytes, bytes.size, addr, port)
            sock.send(dp)
        }
    }

    fun stop() {
        announceJob?.cancel()
        announceJob = null
        listenJob?.cancel()
        listenJob = null
        try {
            socket?.close()
        } catch (_: Exception) {
        }
        socket = null
    }

    private fun openSocket(preferredPort: Int): MulticastSocket {
        val sock = try {
            MulticastSocket(null).apply {
                reuseAddress = true
                bind(InetSocketAddress(preferredPort))
            }
        } catch (_: Exception) {
            // Fallback to ephemeral port if 17160 is already occupied on this host.
            MulticastSocket(null).apply {
                reuseAddress = true
                bind(InetSocketAddress(0))
            }
        }
        sock.broadcast = true
        sock.soTimeout = 1_000
        try {
            val group = InetAddress.getByName(ProtocolConstants.DISCOVERY_MULTICAST_V4)
            val interfaces = NetworkInterface.getNetworkInterfaces()
            if (interfaces != null) {
                for (iface in interfaces) {
                    if (!iface.isUp || iface.isLoopback || !iface.supportsMulticast()) continue
                    val hasV4 = iface.inetAddresses.toList().any { it is Inet4Address }
                    if (hasV4) {
                        runCatching { sock.joinGroup(InetSocketAddress(group, sock.localPort), iface) }
                    }
                }
            }
            runCatching { sock.joinGroup(group) }
        } catch (_: Exception) {
        }
        return sock
    }

    private fun discoveryTargets(): List<InetSocketAddress> {
        val targets = LinkedHashSet<InetSocketAddress>()
        val targetPort = if (bindPort > 0) bindPort else ProtocolConstants.DEFAULT_UDP_PORT
        runCatching {
            val mcast = InetAddress.getByName(ProtocolConstants.DISCOVERY_MULTICAST_V4)
            targets.add(InetSocketAddress(mcast, targetPort))
        }
        runCatching {
            val interfaces = NetworkInterface.getNetworkInterfaces()
            if (interfaces != null) {
                for (iface in interfaces) {
                    if (!iface.isUp || iface.isLoopback) continue
                    for (ifaceAddr in iface.interfaceAddresses) {
                        val bcast = ifaceAddr.broadcast
                        if (bcast is Inet4Address) {
                            targets.add(InetSocketAddress(bcast, targetPort))
                        }
                    }
                }
            }
        }
        targets.addAll(extraTargets)
        return targets.toList()
    }

    companion object {
        fun parseUdpAnnouncement(
            rawBytes: ByteArray,
            sourceAddress: InetAddress,
            selfDeviceId: String
        ): DiscoveredDevice? {
            val packet = try {
                Packet.fromBytesValidated(rawBytes)
            } catch (_: Exception) {
                return null
            }
            if (packet.packetType != PacketType.DEVICE_DISCOVERED) return null
            val identity = try {
                packet.parsePayload<IdentityPayload>().also { it.validate() }
            } catch (_: Exception) {
                return null
            }
            if (identity.deviceId == selfDeviceId) return null
            val host = sourceAddress.hostAddress ?: return null
            return DiscoveredDevice(
                deviceId = identity.deviceId,
                deviceName = identity.deviceName,
                deviceType = identity.deviceType,
                ipAddress = host,
                tcpPort = identity.tcpPort,
                certFingerprint = identity.certFingerprint.lowercase(),
                capabilities = identity.capabilities,
                source = DiscoverySource.UDP,
                lastSeenEpochMs = System.currentTimeMillis(),
                reachable = true
            )
        }
    }
}
