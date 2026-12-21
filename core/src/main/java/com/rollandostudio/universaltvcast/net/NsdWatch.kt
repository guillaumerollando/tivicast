package com.rollandostudio.universaltvcast.net

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Build
import java.util.concurrent.ConcurrentLinkedQueue

/**
 * Suit les appareils qui s'annoncent sur le réseau sous un nom de service (mDNS) : [onFound] à chaque appareil vu, avec
 * son adresse et ses renseignements ; [onLost] (nom du service) quand il part. Android n'en interroge qu'un à la fois.
 */
class NsdWatch(private val ctx: Context, private val service: String, private val onLost: (String) -> Unit = {},
               private val onFound: (Seen) -> Unit) {
    class Seen(val name: String, val host: String, val port: Int, private val attributes: Map<String, ByteArray?>) {
        operator fun get(key: String): String? = attributes[key]?.let { String(it) }
    }

    private val nsd get() = ctx.getSystemService(Context.NSD_SERVICE) as NsdManager
    private var listener: NsdManager.DiscoveryListener? = null
    private val toResolve = ConcurrentLinkedQueue<NsdServiceInfo>()
    @Volatile private var resolving = false

    @Synchronized
    fun on(on: Boolean) {
        if (!on) { listener?.let { runCatching { nsd.stopServiceDiscovery(it) } }; listener = null; return }
        if (listener != null) return
        val l = object : NsdManager.DiscoveryListener {
            override fun onServiceFound(s: NsdServiceInfo) { toResolve.add(s); resolveNext() }
            override fun onServiceLost(s: NsdServiceInfo) = onLost(s.serviceName)
            override fun onDiscoveryStarted(t: String) {}
            override fun onDiscoveryStopped(t: String) {}
            override fun onStartDiscoveryFailed(t: String, e: Int) { listener = null }
            override fun onStopDiscoveryFailed(t: String, e: Int) {}
        }
        listener = l
        nsd.discoverServices(service, NsdManager.PROTOCOL_DNS_SD, l)
    }

    @Suppress("DEPRECATION")
    private fun resolveNext() {
        if (resolving) return
        val s = toResolve.poll() ?: return
        resolving = true
        nsd.resolveService(s, object : NsdManager.ResolveListener {
            override fun onResolveFailed(i: NsdServiceInfo, e: Int) { resolving = false; resolveNext() }
            override fun onServiceResolved(i: NsdServiceInfo) {
                val host = (if (Build.VERSION.SDK_INT >= 34) i.hostAddresses.firstOrNull { it is java.net.Inet4Address } ?: i.hostAddresses.firstOrNull() else i.host)?.hostAddress
                if (host != null) onFound(Seen(i.serviceName, host, i.port, i.attributes.orEmpty()))
                resolving = false; resolveNext()
            }
        })
    }
}
