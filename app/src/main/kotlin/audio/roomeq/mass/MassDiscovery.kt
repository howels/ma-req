package audio.roomeq.mass

import android.content.Context
import android.net.ConnectivityManager
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import java.net.Inet4Address

data class DiscoveredMass(
    val name: String,
    val host: String,
    val port: Int,
)

/**
 * Browse `_mass._tcp` announcements that Music Assistant publishes on the LAN.
 */
class MassDiscovery(context: Context) {
    private val app = context.applicationContext
    private val nsd = app.getSystemService(NsdManager::class.java)
    private val wifi = app.getSystemService(WifiManager::class.java)
    private val connectivity = app.getSystemService(ConnectivityManager::class.java)
    private val found = LinkedHashMap<String, DiscoveredMass>()
    private var multicast: WifiManager.MulticastLock? = null
    private var discoveryListener: NsdManager.DiscoveryListener? = null
    private var listener: ((List<DiscoveredMass>) -> Unit)? = null

    fun start(onChanged: (List<DiscoveredMass>) -> Unit) {
        stop()
        listener = onChanged
        multicast = wifi?.createMulticastLock("roomeq-mass")?.apply {
            setReferenceCounted(true)
            acquire()
        }
        val discovery = object : NsdManager.DiscoveryListener {
            override fun onDiscoveryStarted(serviceType: String) = Unit
            override fun onDiscoveryStopped(serviceType: String) = Unit
            override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) = Unit
            override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) = Unit

            override fun onServiceFound(service: NsdServiceInfo) {
                if (!service.serviceType.contains("mass")) return
                resolve(service)
            }

            override fun onServiceLost(service: NsdServiceInfo) {
                synchronized(found) {
                    found.remove(service.serviceName)
                }
                publish()
            }
        }
        discoveryListener = discovery
        nsd.discoverServices(SERVICE_TYPE, NsdManager.PROTOCOL_DNS_SD, discovery)
    }

    fun stop() {
        discoveryListener?.let { listener ->
            try {
                nsd.stopServiceDiscovery(listener)
            } catch (_: Exception) {
            }
        }
        discoveryListener = null
        synchronized(found) { found.clear() }
        try {
            multicast?.release()
        } catch (_: Exception) {
        }
        multicast = null
        this.listener = null
    }

    @Suppress("DEPRECATION")
    private fun resolve(service: NsdServiceInfo) {
        nsd.resolveService(
            service,
            object : NsdManager.ResolveListener {
                override fun onResolveFailed(serviceInfo: NsdServiceInfo, errorCode: Int) = Unit
                override fun onServiceResolved(info: NsdServiceInfo) = accept(info)
            },
        )
    }

    private fun accept(info: NsdServiceInfo) {
        val host = preferredMassHost(advertisedHosts(info), localIpv4(), txtMap(info)) ?: return
        val port = info.port
        if (port !in 1..65535) return
        val label = info.serviceName
            .substringBefore("._mass")
            .ifBlank { host }
        synchronized(found) {
            found[info.serviceName] = DiscoveredMass(name = label, host = host, port = port)
        }
        publish()
    }

    private fun publish() {
        val list = synchronized(found) { found.values.sortedBy { it.name.lowercase() } }
        listener?.invoke(list)
    }

    private fun advertisedHosts(info: NsdServiceInfo): List<String> {
        val hosts = mutableListOf<String>()
        if (Build.VERSION.SDK_INT >= 34) {
            for (address in info.hostAddresses) {
                address.hostAddress?.let { hosts += it }
            }
        }
        @Suppress("DEPRECATION")
        info.host?.hostAddress?.let { hosts += it }
        return hosts
    }

    private fun txtMap(info: NsdServiceInfo): Map<String, String> {
        val attributes = info.attributes ?: return emptyMap()
        val out = linkedMapOf<String, String>()
        for ((key, bytes) in attributes) {
            if (bytes == null) continue
            out[key] = bytes.toString(Charsets.UTF_8)
        }
        return out
    }

    private fun localIpv4(): List<String> {
        val cm = connectivity ?: return emptyList()
        @Suppress("DEPRECATION")
        val networks = cm.allNetworks
        val hosts = mutableListOf<String>()
        for (network in networks) {
            val links = cm.getLinkProperties(network) ?: continue
            for (link in links.linkAddresses) {
                val address = link.address
                if (address is Inet4Address) {
                    address.hostAddress?.let { hosts += it }
                }
            }
        }
        return hosts
    }

    companion object {
        /** Android NSD type; Music Assistant advertises `_mass._tcp.local.` */
        const val SERVICE_TYPE = "_mass._tcp."
    }
}
