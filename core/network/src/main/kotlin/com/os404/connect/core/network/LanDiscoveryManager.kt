package com.os404.connect.core.network

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import com.os404.connect.core.common.model.DiscoveredDevice
import com.os404.connect.core.common.model.DiscoverySource
import com.os404.connect.core.protocol.DeviceType
import com.os404.connect.core.protocol.IdentityPayload
import com.os404.connect.core.protocol.ProtocolConstants
import com.os404.connect.core.security.DeviceIdentityProvider
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.net.Inet4Address
import java.util.concurrent.Executors
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Coordinates local network discovery across mDNS (`_404connect._tcp.`) via `NsdManager`
 * and UDP broadcast/multicast (`239.255.40.40:17160`), with deduplication, timeout,
 * stale-device expiry, and Wi-Fi network change monitoring.
 *
 * Discovery NEVER establishes trust automatically.
 */
@Singleton
class LanDiscoveryManager @Inject constructor(
    @ApplicationContext private val context: Context,
    private val identityProvider: DeviceIdentityProvider
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val udpTransport = UdpDiscoveryTransport()
    private val nsdExecutor = Executors.newSingleThreadExecutor()

    private var nsdManager: NsdManager? = null
    private var discoveryListener: NsdManager.DiscoveryListener? = null
    private var multicastLock: WifiManager.MulticastLock? = null
    private var networkCallback: ConnectivityManager.NetworkCallback? = null
    private var expiryJob: Job? = null
    private var timeoutJob: Job? = null

    private val _isDiscovering = MutableStateFlow(false)
    val isDiscovering: StateFlow<Boolean> = _isDiscovering.asStateFlow()

    private val _discoveredDevices = MutableStateFlow<List<DiscoveredDevice>>(emptyList())
    val discoveredDevices: StateFlow<List<DiscoveredDevice>> = _discoveredDevices.asStateFlow()

    private val _networkAvailable = MutableStateFlow(true)
    val networkAvailable: StateFlow<Boolean> = _networkAvailable.asStateFlow()

    private val deviceMap = LinkedHashMap<String, DiscoveredDevice>()
    private val mapLock = Any()

    fun startDiscovery(timeoutMs: Long = 30_000L) {
        if (_isDiscovering.value) {
            triggerProbe()
            return
        }
        val local = identityProvider.getOrCreateIdentity()
        val localIdentityPayload = IdentityPayload(
            deviceId = local.deviceId,
            deviceName = local.deviceName,
            deviceType = local.deviceType,
            protocolVersion = ProtocolConstants.PROTOCOL_VERSION,
            tcpPort = ProtocolConstants.DEFAULT_TCP_PORT,
            certFingerprint = local.certFingerprint,
            capabilities = listOf("clipboard", "notifications", "file_transfer", "battery")
        )

        _isDiscovering.value = true
        acquireMulticastLock()
        registerNetworkMonitor()

        udpTransport.start(
            scope = scope,
            localIdentity = localIdentityPayload,
            announceIntervalMs = 4_000L,
            onPeerDiscovered = ::upsertDevice
        )

        startMdnsBrowse(local.deviceId)

        expiryJob?.cancel()
        expiryJob = scope.launch {
            while (isActive) {
                delay(5_000L)
                pruneStaleDevices(ttlMs = 30_000L)
            }
        }

        timeoutJob?.cancel()
        if (timeoutMs > 0L) {
            timeoutJob = scope.launch {
                delay(timeoutMs)
                stopDiscovery()
            }
        }
    }

    fun triggerProbe() {
        val local = identityProvider.getOrCreateIdentity()
        val payload = IdentityPayload(
            deviceId = local.deviceId,
            deviceName = local.deviceName,
            deviceType = local.deviceType,
            protocolVersion = ProtocolConstants.PROTOCOL_VERSION,
            tcpPort = ProtocolConstants.DEFAULT_TCP_PORT,
            certFingerprint = local.certFingerprint,
            capabilities = listOf("clipboard", "notifications", "file_transfer", "battery")
        )
        scope.launch {
            udpTransport.sendProbe(payload)
        }
    }

    fun probeManualHost(host: String, udpPort: Int = ProtocolConstants.DEFAULT_UDP_PORT) {
        val cleanHost = host.trim()
        if (cleanHost.isEmpty()) return
        if (!_isDiscovering.value) {
            startDiscovery(timeoutMs = 30_000L)
        }
        val local = identityProvider.getOrCreateIdentity()
        val payload = IdentityPayload(
            deviceId = local.deviceId,
            deviceName = local.deviceName,
            deviceType = local.deviceType,
            protocolVersion = ProtocolConstants.PROTOCOL_VERSION,
            tcpPort = ProtocolConstants.DEFAULT_TCP_PORT,
            certFingerprint = local.certFingerprint,
            capabilities = listOf("clipboard", "notifications", "file_transfer", "battery", "media")
        )
        scope.launch {
            udpTransport.sendUnicastProbe(cleanHost, udpPort, payload)
        }
    }

    fun stopDiscovery() {
        _isDiscovering.value = false
        timeoutJob?.cancel()
        timeoutJob = null
        expiryJob?.cancel()
        expiryJob = null
        udpTransport.stop()
        stopMdnsBrowse()
        unregisterNetworkMonitor()
        releaseMulticastLock()
    }

    private fun startMdnsBrowse(selfDeviceId: String) {
        val manager = context.getSystemService(Context.NSD_SERVICE) as? NsdManager ?: return
        nsdManager = manager

        val listener = object : NsdManager.DiscoveryListener {
            override fun onDiscoveryStarted(regType: String) = Unit
            override fun onDiscoveryStopped(serviceType: String) = Unit
            override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) {
                runCatching { manager.stopServiceDiscovery(this) }
            }

            override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) {
                runCatching { manager.stopServiceDiscovery(this) }
            }

            override fun onServiceFound(serviceInfo: NsdServiceInfo) {
                resolveNsdService(manager, serviceInfo, selfDeviceId)
            }

            override fun onServiceLost(serviceInfo: NsdServiceInfo) {
                val lostName = serviceInfo.serviceName
                synchronized(mapLock) {
                    var changed = false
                    val updated = deviceMap.mapValues { (_, dev) ->
                        if (lostName.contains(dev.deviceId.take(12))) {
                            changed = true
                            dev.copy(reachable = false)
                        } else {
                            dev
                        }
                    }
                    if (changed) {
                        deviceMap.clear()
                        deviceMap.putAll(updated)
                        _discoveredDevices.value = deviceMap.values.toList()
                    }
                }
            }
        }
        discoveryListener = listener
        runCatching {
            manager.discoverServices(
                ProtocolConstants.MDNS_SERVICE_TYPE_NSD,
                NsdManager.PROTOCOL_DNS_SD,
                listener
            )
        }
    }

    @Suppress("DEPRECATION")
    private fun resolveNsdService(
        manager: NsdManager,
        serviceInfo: NsdServiceInfo,
        selfDeviceId: String
    ) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            val cb = object : NsdManager.ServiceInfoCallback {
                override fun onServiceInfoCallbackRegistrationFailed(errorCode: Int) = Unit
                override fun onServiceLost() = Unit
                override fun onServiceInfoCallbackUnregistered() = Unit
                override fun onServiceUpdated(resolved: NsdServiceInfo) {
                    parseNsdServiceInfo(resolved, selfDeviceId)?.let(::upsertDevice)
                    runCatching { manager.unregisterServiceInfoCallback(this) }
                }
            }
            runCatching { manager.registerServiceInfoCallback(serviceInfo, nsdExecutor, cb) }
        } else {
            runCatching {
                manager.resolveService(
                    serviceInfo,
                    object : NsdManager.ResolveListener {
                        override fun onResolveFailed(serviceInfo: NsdServiceInfo, errorCode: Int) = Unit
                        override fun onServiceResolved(resolved: NsdServiceInfo) {
                            parseNsdServiceInfo(resolved, selfDeviceId)?.let(::upsertDevice)
                        }
                    }
                )
            }
        }
    }

    private fun stopMdnsBrowse() {
        val manager = nsdManager
        val listener = discoveryListener
        if (manager != null && listener != null) {
            runCatching { manager.stopServiceDiscovery(listener) }
        }
        discoveryListener = null
    }

    @Suppress("DEPRECATION")
    private fun parseNsdServiceInfo(info: NsdServiceInfo, selfDeviceId: String): DiscoveredDevice? {
        val attrs = info.attributes
        val deviceId = attrs["id"]?.decodeToString()?.trim() ?: return null
        if (deviceId == selfDeviceId || deviceId.isEmpty()) return null
        val fp = attrs["fp"]?.decodeToString()?.trim()?.lowercase() ?: return null
        if (fp.length != 64) return null

        val name = attrs["name"]?.decodeToString()?.trim()?.ifEmpty { null } ?: "404OS Device"
        val type = DeviceType.fromWireName(attrs["type"]?.decodeToString()?.trim())
        val caps = attrs["caps"]?.decodeToString()?.split(',')?.filter { it.isNotBlank() } ?: emptyList()
        val host = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            info.hostAddresses.firstOrNull { it is Inet4Address } ?: info.hostAddresses.firstOrNull()
        } else {
            info.host
        } ?: return null
        val ip = host.hostAddress ?: return null
        val port = info.port.takeIf { it > 0 } ?: return null

        return DiscoveredDevice(
            deviceId = deviceId,
            deviceName = name,
            deviceType = type,
            ipAddress = ip,
            tcpPort = port,
            certFingerprint = fp,
            capabilities = caps,
            source = DiscoverySource.MDNS,
            lastSeenEpochMs = System.currentTimeMillis(),
            reachable = true
        )
    }

    private fun upsertDevice(device: DiscoveredDevice) {
        synchronized(mapLock) {
            deviceMap[device.deviceId] = device
            _discoveredDevices.value = deviceMap.values.sortedByDescending { it.lastSeenEpochMs }
        }
    }

    private fun pruneStaleDevices(ttlMs: Long) {
        val now = System.currentTimeMillis()
        synchronized(mapLock) {
            val iterator = deviceMap.entries.iterator()
            var changed = false
            while (iterator.hasNext()) {
                val entry = iterator.next()
                if (now - entry.value.lastSeenEpochMs > ttlMs) {
                    iterator.remove()
                    changed = true
                }
            }
            if (changed) {
                _discoveredDevices.value = deviceMap.values.toList()
            }
        }
    }

    private fun acquireMulticastLock() {
        runCatching {
            val wifi = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
            if (multicastLock == null && wifi != null) {
                multicastLock = wifi.createMulticastLock("404connect-discovery").apply {
                    setReferenceCounted(false)
                }
            }
            multicastLock?.acquire()
        }
    }

    private fun releaseMulticastLock() {
        runCatching {
            if (multicastLock?.isHeld == true) {
                multicastLock?.release()
            }
        }
    }

    private fun registerNetworkMonitor() {
        if (networkCallback != null) return
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return
        val req = NetworkRequest.Builder()
            .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
            .addTransportType(NetworkCapabilities.TRANSPORT_ETHERNET)
            .build()
        val cb = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                _networkAvailable.value = true
                if (_isDiscovering.value) {
                    triggerProbe()
                }
            }

            override fun onLost(network: Network) {
                _networkAvailable.value = false
                synchronized(mapLock) {
                    val marked = deviceMap.mapValues { (_, d) -> d.copy(reachable = false) }
                    deviceMap.clear()
                    deviceMap.putAll(marked)
                    _discoveredDevices.value = deviceMap.values.toList()
                }
            }
        }
        networkCallback = cb
        runCatching { cm.registerNetworkCallback(req, cb) }
    }

    private fun unregisterNetworkMonitor() {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
        val cb = networkCallback
        if (cm != null && cb != null) {
            runCatching { cm.unregisterNetworkCallback(cb) }
        }
        networkCallback = null
    }
}
