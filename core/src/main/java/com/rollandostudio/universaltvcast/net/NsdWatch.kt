package com.rollandostudio.universaltvcast.net

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock

/**
 * Suit les appareils qui s'annoncent sur le réseau sous un nom de service (mDNS) : [onFound] à chaque appareil vu, avec
 * son adresse et ses renseignements ; [onLost] (nom du service) quand il part. Android (avant la version 14) n'en
 * interroge qu'un à la fois pour toute l'appli : la file est commune à toutes les recherches.
 */
class NsdWatch(private val ctx: Context, private val service: String, private val onLost: (String) -> Unit = {},
               private val onFound: (Seen) -> Unit) {
    class Seen(val name: String, val host: String, val port: Int, private val attributes: Map<String, ByteArray?>) {
        operator fun get(key: String): String? = attributes[key]?.let { String(it) }
    }

    private val nsd get() = ctx.getSystemService(Context.NSD_SERVICE) as NsdManager
    @Volatile private var listener: NsdManager.DiscoveryListener? = null

    @Synchronized
    fun on(on: Boolean) {
        if (!on) { listener?.let { runCatching { nsd.stopServiceDiscovery(it) } }; listener = null; return }
        if (listener != null) return
        val l = object : NsdManager.DiscoveryListener {
            override fun onServiceFound(s: NsdServiceInfo) = enqueue(Ask(this@NsdWatch, s))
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
    private fun resolve(a: Ask) = nsd.resolveService(a.info, object : NsdManager.ResolveListener {
        override fun onResolveFailed(i: NsdServiceInfo, e: Int) = done(a, ok = false)
        override fun onServiceResolved(i: NsdServiceInfo) {
            val host = (if (Build.VERSION.SDK_INT >= 34) i.hostAddresses.firstOrNull { it is java.net.Inet4Address } ?: i.hostAddresses.firstOrNull() else i.host)?.hostAddress
            try { if (host != null) onFound(Seen(i.serviceName, host, i.port, i.attributes.orEmpty())) } finally { done(a, ok = true) }
        }
    })

    /** Un appareil à interroger pour [watch]. */
    private class Ask(val watch: NsdWatch, val info: NsdServiceInfo, val tries: Int = 1)

    private companion object {
        const val TRIES = 3
        const val PAUSE_MS = 500L
        /** Un appareil parti entre-temps peut ne jamais répondre : il ne doit pas bloquer les autres. */
        const val LIMIT_MS = 10_000L

        val main = Handler(Looper.getMainLooper())
        val queue = ArrayDeque<Ask>()
        var asking: Ask? = null

        fun enqueue(a: Ask) { synchronized(queue) { queue.addLast(a) }; next() }

        fun next() {
            val a = synchronized(queue) {
                if (asking != null) return
                (queue.removeFirstOrNull() ?: return).also { asking = it }
            }
            main.postAtTime({ done(a, ok = false) }, a, SystemClock.uptimeMillis() + LIMIT_MS)
            runCatching { a.watch.resolve(a) }.onFailure { done(a, ok = false) }
        }

        /** Réponse, échec ou silence : au suivant. Un échec (Android occupé) est retenté un peu plus tard. */
        fun done(a: Ask, ok: Boolean) {
            synchronized(queue) { if (asking !== a) return; asking = null }
            main.removeCallbacksAndMessages(a)
            if (!ok && a.tries < TRIES) main.postDelayed({ if (a.watch.listener != null) enqueue(Ask(a.watch, a.info, a.tries + 1)) }, PAUSE_MS)
            next()
        }
    }
}
