package com.example.network

import android.content.Context
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.net.wifi.WifiManager
import com.squareup.moshi.Moshi
import com.squareup.moshi.kotlin.reflect.KotlinJsonAdapterFactory
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import okhttp3.Request
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.NetworkInterface
import java.net.SocketTimeoutException

class DiscoveryManager(private val context: Context) {
    private val moshi = Moshi.Builder().addLast(KotlinJsonAdapterFactory()).build()
    private val healthAdapter = moshi.adapter(HealthResponse::class.java)

    private val _discoveredServers = MutableStateFlow<List<DiscoveredServer>>(emptyList())
    val discoveredServers: StateFlow<List<DiscoveredServer>> = _discoveredServers.asStateFlow()

    private val _isScanning = MutableStateFlow(false)
    val isScanning: StateFlow<Boolean> = _isScanning.asStateFlow()

    private var activeNsdListener: NsdManager.DiscoveryListener? = null
    private var multicastLock: WifiManager.MulticastLock? = null

    fun clearDiscovered() {
        _discoveredServers.value = emptyList()
    }

    private fun upsertServer(server: DiscoveredServer) {
        val current = _discoveredServers.value.toMutableList()
        val idx = current.indexOfFirst { it.host == server.host && it.port == server.port }
        if (idx >= 0) {
            current[idx] = server
        } else {
            current.add(server)
        }
        _discoveredServers.value = current
    }

    suspend fun scanForServers(
        includeHotspotProbe: Boolean = true,
        onLog: (String) -> Unit = {},
    ) {
        if (_isScanning.value) return
        _isScanning.value = true
        onLog("Starting wireless discovery (UDP :$DEFAULT_DISCOVERY_PORT + mDNS + Hotspot probe)...")

        startNsdDiscovery(onLog)
        try {
            withContext(Dispatchers.IO) {
                runUdpDiscovery(includeHotspotProbe, onLog)
            }
        } finally {
            stopNsdDiscovery()
            _isScanning.value = false
        }
    }

    private suspend fun runUdpDiscovery(
        includeHotspotProbe: Boolean,
        onLog: (String) -> Unit,
    ) = coroutineScope {
        val targets = linkedSetOf("255.255.255.255")
        val localIps = getLocalIpv4Addresses()

        localIps.forEach { ip ->
            val prefix = ip.substringBeforeLast('.')
            targets.add("$prefix.255")
            if (includeHotspotProbe) {
                targets.add("$prefix.1")
            }
        }
        if (includeHotspotProbe) {
            getGatewayAddresses().forEach { targets.add(it) }
            targets.add("192.168.137.1") // Windows Mobile Hotspot default
        }

        val socket = DatagramSocket().apply {
            broadcast = true
            soTimeout = 350
        }
        try {
            val payload = "CONNECTO_DISCOVER_V1".toByteArray(Charsets.UTF_8)
            targets.forEach { host ->
                runCatching {
                    val addr = InetAddress.getByName(host)
                    socket.send(DatagramPacket(payload, payload.size, addr, DEFAULT_DISCOVERY_PORT))
                }
            }

            val deadline = System.currentTimeMillis() + 2600L
            val buf = ByteArray(4096)
            while (System.currentTimeMillis() < deadline) {
                val packet = DatagramPacket(buf, buf.size)
                try {
                    socket.receive(packet)
                    val json = String(packet.data, 0, packet.length, Charsets.UTF_8)
                    val health = healthAdapter.fromJson(json)
                    if (health != null && health.service == "connecto") {
                        val host = health.ip.ifBlank { packet.address.hostAddress ?: "" }
                        if (host.isNotBlank()) {
                            upsertServer(
                                DiscoveredServer(
                                    host = host,
                                    port = health.port,
                                    serverName = health.serverName.ifBlank { host },
                                    certSha256 = health.certSha256,
                                    discoverySource = "UDP Beacon",
                                    tls = health.tls,
                                ),
                            )
                            onLog("Discovered '${health.serverName}' at $host:${health.port} via UDP")
                        }
                    }
                } catch (_: SocketTimeoutException) {
                    // keep polling until deadline
                }
            }

            // If UDP broadcast is filtered on strict mobile hotspots, probe likely gateway/hotspot peers over HTTPS /health
            if (_discoveredServers.value.isEmpty() && includeHotspotProbe) {
                val probeCandidates = linkedSetOf<String>()
                getGatewayAddresses().forEach { probeCandidates.add(it) }
                probeCandidates.add("192.168.137.1")
                // If device IP is 192.168.43.x or 192.168.x.x (Android hotspot), Windows often gets .2..30 or .100..254
                localIps.forEach { ip ->
                    val prefix = ip.substringBeforeLast('.')
                    if (prefix.startsWith("192.168.")) {
                        for (lastOctet in 2..20) {
                            val candidate = "$prefix.$lastOctet"
                            if (candidate != ip) probeCandidates.add(candidate)
                        }
                    }
                }
                probeCandidates.map { candidateHost ->
                    async {
                        probeHostOverHttps(candidateHost, DEFAULT_SERVER_PORT)?.let {
                            upsertServer(it)
                            onLog("Discovered '${it.serverName}' at ${it.host}:${it.port} via Hotspot Probe")
                        }
                    }
                }.awaitAll()
            }
        } catch (exc: Exception) {
            onLog("Discovery error: ${exc.message}")
        } finally {
            socket.close()
        }
    }

    suspend fun probeHostOverHttps(host: String, port: Int): DiscoveredServer? = withContext(Dispatchers.IO) {
        var observedFp = ""
        val client = PinningTlsFactory.buildClient(
            expectedCertSha256 = null,
            onObservedFingerprint = { observedFp = it },
            readTimeoutSeconds = 2,
        ).newBuilder()
            .connectTimeout(900, java.util.concurrent.TimeUnit.MILLISECONDS)
            .build()

        val req = Request.Builder()
            .url("https://$host:$port/api/v1/health")
            .get()
            .build()

        runCatching {
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@runCatching null
                val body = resp.body?.string() ?: return@runCatching null
                val health = healthAdapter.fromJson(body) ?: return@runCatching null
                if (health.service != "connecto") return@runCatching null
                DiscoveredServer(
                    host = host,
                    port = port,
                    serverName = health.serverName.ifBlank { host },
                    certSha256 = health.certSha256.ifBlank { observedFp },
                    discoverySource = "Direct HTTPS Probe",
                    tls = health.tls,
                )
            }
        }.getOrNull()
    }

    private fun startNsdDiscovery(onLog: (String) -> Unit) {
        runCatching {
            val wifi = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
            multicastLock = wifi?.createMulticastLock("connecto_mdns_lock")?.apply {
                setReferenceCounted(false)
                acquire()
            }
            val nsd = context.getSystemService(Context.NSD_SERVICE) as? NsdManager ?: return
            val listener = object : NsdManager.DiscoveryListener {
                override fun onDiscoveryStarted(regType: String?) = Unit
                override fun onServiceFound(serviceInfo: NsdServiceInfo) {
                    if (serviceInfo.serviceType.contains("_connecto")) {
                        @Suppress("DEPRECATION")
                        nsd.resolveService(
                            serviceInfo,
                            object : NsdManager.ResolveListener {
                                override fun onResolveFailed(info: NsdServiceInfo?, code: Int) = Unit
                                override fun onServiceResolved(resolved: NsdServiceInfo) {
                                    @Suppress("DEPRECATION")
                                    val host = resolved.host?.hostAddress ?: return
                                    upsertServer(
                                        DiscoveredServer(
                                            host = host,
                                            port = resolved.port,
                                            serverName = resolved.serviceName,
                                            certSha256 = "",
                                            discoverySource = "mDNS (NSD)",
                                            tls = true,
                                        ),
                                    )
                                    onLog("mDNS found '${resolved.serviceName}' at $host:${resolved.port}")
                                }
                            },
                        )
                    }
                }
                override fun onServiceLost(serviceInfo: NsdServiceInfo) = Unit
                override fun onDiscoveryStopped(serviceType: String?) = Unit
                override fun onStartDiscoveryFailed(serviceType: String?, errorCode: Int) = Unit
                override fun onStopDiscoveryFailed(serviceType: String?, errorCode: Int) = Unit
            }
            activeNsdListener = listener
            nsd.discoverServices("_connecto._tcp.", NsdManager.PROTOCOL_DNS_SD, listener)
        }.onFailure {
            onLog("mDNS NSD unavailable: ${it.message}")
        }
    }

    private fun stopNsdDiscovery() {
        runCatching {
            val nsd = context.getSystemService(Context.NSD_SERVICE) as? NsdManager
            activeNsdListener?.let { nsd?.stopServiceDiscovery(it) }
        }
        activeNsdListener = null
        runCatching {
            if (multicastLock?.isHeld == true) multicastLock?.release()
        }
        multicastLock = null
    }

    fun getLocalIpv4Addresses(): List<String> {
        val result = mutableListOf<String>()
        runCatching {
            val ifaces = NetworkInterface.getNetworkInterfaces()
            while (ifaces.hasMoreElements()) {
                val iface = ifaces.nextElement()
                if (!iface.isUp || iface.isLoopback) continue
                val addrs = iface.inetAddresses
                while (addrs.hasMoreElements()) {
                    val addr = addrs.nextElement()
                    if (addr is Inet4Address && !addr.isLoopbackAddress) {
                        addr.hostAddress?.let { result.add(it) }
                    }
                }
            }
        }
        return result
    }

    private fun getGatewayAddresses(): List<String> {
        val gateways = mutableListOf<String>()
        runCatching {
            val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            val network = cm?.activeNetwork
            val props: LinkProperties? = cm?.getLinkProperties(network)
            props?.routes?.forEach { route ->
                val gw = route.gateway
                if (gw is Inet4Address && !gw.isAnyLocalAddress && !gw.isLoopbackAddress) {
                    gw.hostAddress?.let { gateways.add(it) }
                }
            }
        }
        return gateways
    }
}
