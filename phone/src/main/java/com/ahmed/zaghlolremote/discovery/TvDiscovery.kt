package com.ahmed.zaghlolremote.discovery

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.net.wifi.WifiManager
import com.ahmed.zaghlolremote.diag.DiagLog
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * A TV on the local network advertising the Android TV Remote Service.
 *
 * @param name the mDNS service name (usually the TV model/name, e.g. "SHARP Android TV")
 * @param host the TV's LAN IP address
 * @param port the port from the service record (the remote session port, normally 6466)
 * @param version 2 = _androidtvremote2._tcp (current), 1 = _androidtvremote._tcp (older TVs)
 */
data class DiscoveredTv(
    val name: String,
    val host: String,
    val port: Int,
    val version: Int
)

/**
 * Discovers Android TVs on the home Wi-Fi with Android's NsdManager
 * (mDNS/Bonjour). Certified Android TV / Google TV devices advertise the
 * remote service as `_androidtvremote2._tcp` (v2 protocol, current) and
 * older ones as `_androidtvremote._tcp` (v1).
 *
 * References: tronikos/androidtvremote2 discovery, duvanjamid/tv-remote,
 * and the androidtv_direct package docs — all use `_androidtvremote2._tcp`
 * (with `_androidtvremote._tcp` for TVs with an outdated service).
 *
 * A Wi-Fi multicast lock is held while scanning, otherwise the phone's
 * Wi-Fi stack drops the mDNS replies.
 */
class TvDiscovery(context: Context) {

    companion object {
        const val SERVICE_V2 = "_androidtvremote2._tcp"
        const val SERVICE_V1 = "_androidtvremote._tcp"
    }

    private val appContext = context.applicationContext
    private val nsdManager =
        appContext.getSystemService(Context.NSD_SERVICE) as NsdManager
    private val wifiManager =
        appContext.getSystemService(Context.WIFI_SERVICE) as WifiManager

    private val scope = CoroutineScope(Dispatchers.Main + SupervisorJob())
    private var multicastLock: WifiManager.MulticastLock? = null

    private val _tvs = MutableStateFlow<List<DiscoveredTv>>(emptyList())
    val tvs: StateFlow<List<DiscoveredTv>> = _tvs.asStateFlow()

    private val _scanning = MutableStateFlow(false)
    val scanning: StateFlow<Boolean> = _scanning.asStateFlow()

    private val found = mutableMapOf<String, DiscoveredTv>()
    private var discoveryListenerV2: NsdManager.DiscoveryListener? = null
    private var discoveryListenerV1: NsdManager.DiscoveryListener? = null
    private var started = false

    fun start() {
        if (started) return
        started = true
        found.clear()
        _tvs.value = emptyList()
        _scanning.value = true
        DiagLog.log("اكتشاف", "بدأ البحث عن الشاشات في الواي فاي (_androidtvremote2._tcp)")
        try {
            val lock = wifiManager.createMulticastLock("ZaghlolRemoteDiscovery")
            lock.setReferenceCounted(true)
            lock.acquire()
            multicastLock = lock
        } catch (_: Exception) {
            // discovery may still work without the lock on some devices
        }
        discoveryListenerV2 = makeListener(SERVICE_V2, 2)
        discoveryListenerV1 = makeListener(SERVICE_V1, 1)
        try {
            nsdManager.discoverServices(SERVICE_V2, NsdManager.PROTOCOL_DNS_SD, discoveryListenerV2)
        } catch (_: Exception) {
        }
        try {
            nsdManager.discoverServices(SERVICE_V1, NsdManager.PROTOCOL_DNS_SD, discoveryListenerV1)
        } catch (_: Exception) {
        }
    }

    fun stop() {
        if (!started) return
        started = false
        _scanning.value = false
        try {
            discoveryListenerV2?.let { nsdManager.stopServiceDiscovery(it) }
        } catch (_: Exception) {
        }
        try {
            discoveryListenerV1?.let { nsdManager.stopServiceDiscovery(it) }
        } catch (_: Exception) {
        }
        discoveryListenerV2 = null
        discoveryListenerV1 = null
        try {
            multicastLock?.let { if (it.isHeld) it.release() }
        } catch (_: Exception) {
        }
        multicastLock = null
    }

    private fun makeListener(serviceType: String, version: Int): NsdManager.DiscoveryListener {
        return object : NsdManager.DiscoveryListener {
            override fun onDiscoveryStarted(regType: String) {}
            override fun onServiceFound(service: NsdServiceInfo) {
                // Resolve to get the IP address + port.
                try {
                    nsdManager.resolveService(service, object : NsdManager.ResolveListener {
                        override fun onResolveFailed(serviceInfo: NsdServiceInfo, errorCode: Int) {}
                        override fun onServiceResolved(serviceInfo: NsdServiceInfo) {
                            val hostAddress = serviceInfo.host?.hostAddress ?: return
                            val name = serviceInfo.serviceName ?: hostAddress
                            val port = if (serviceInfo.port > 0) serviceInfo.port else 6466
                            val key = "$hostAddress:$version"
                            // Prefer the v2 record when the same TV advertises both.
                            val existing = found.values.firstOrNull { it.host == hostAddress }
                            if (existing != null && existing.version == 2 && version == 1) return
                            if (existing != null) found.remove("${existing.host}:${existing.version}")
                            found[key] = DiscoveredTv(name, hostAddress, port, version)
                            DiagLog.log("اكتشاف", "لقيت شاشة: $name — $hostAddress:$port (v$version)")
                            scope.launch { _tvs.value = found.values.sortedBy { it.name } }
                        }
                    })
                } catch (_: Exception) {
                }
            }

            override fun onServiceLost(service: NsdServiceInfo) {
                // Keep the entry: a lost advertisement usually means the TV
                // went to sleep; the user can still tap it to try connecting.
            }

            override fun onDiscoveryStopped(serviceType: String) {}
            override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) {}
            override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) {}
        }
    }
}
