package com.rollandostudio.universaltvcast.lan

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.util.Log
import com.rollandostudio.universaltvcast.data.Downloads
import com.rollandostudio.universaltvcast.pc.Pc
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withTimeoutOrNull
import java.net.InetSocketAddress
import java.net.Socket

/**
 * Quels appareils de la vidéothèque (NAS, ordinateurs) répondent en ce moment. Les films d'un appareil éteint, ou resté à la
 * maison, ne sont pas montrés : on ne pourrait pas les lire. Rien n'est oublié ([Videotheque] garde tout) : ils reviennent
 * dès que l'appareil répond. Une vidéo téléchargée se lit partout : elle reste.
 *
 * On ne demande rien quand l'appli n'est pas à l'écran.
 */
object Presence {
    private const val TAG = "TvCastPresence"

    private lateinit var app: Context
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val prefs get() = app.getSharedPreferences("presence", Context.MODE_PRIVATE)

    private val _away = MutableStateFlow<Set<String>>(emptySet())
    /** Les appareils absents ([key]). Retenu d'un lancement à l'autre : à l'hôtel, rien n'apparaît pour disparaître ensuite. */
    val away: StateFlow<Set<String>> = _away

    fun key(kind: LanDevice.Kind, host: String) = "${kind.name}:$host"
    private val Videotheque.Root.device get() = key(kind, host)

    /** Les vidéos de la vidéothèque qu'on peut lire maintenant. */
    val here: StateFlow<List<Videotheque.Item>> by lazy {
        val copies = Downloads.list.map { l -> l.filter { it.done }.mapTo(HashSet()) { it.source } }.distinctUntilChanged()
        combine(Videotheque.items, _away, copies) { all, off, kept -> filter(all, off, kept) }
            .stateIn(scope, SharingStarted.Eagerly, filter(Videotheque.items.value, _away.value, emptySet()))
    }

    /** Les noms des appareils absents dont des films sont cachés, pour le dire sur l'accueil. */
    val missing: StateFlow<List<String>> by lazy {
        combine(Videotheque.items, _away, Videotheque.roots) { all, off, roots -> names(all, off, roots) }
            .stateIn(scope, SharingStarted.Eagerly, emptyList())
    }

    internal fun filter(all: List<Videotheque.Item>, away: Set<String>, copies: Set<String>): List<Videotheque.Item> =
        if (away.isEmpty()) all else {
            val off = away.map { "$it:" }
            all.filter { i -> i.url in copies || off.none { i.root.startsWith(it) } }
        }

    internal fun names(all: List<Videotheque.Item>, away: Set<String>, roots: List<Videotheque.Root>): List<String> {
        if (away.isEmpty()) return emptyList()
        val filled = all.mapTo(HashSet()) { it.root }
        return roots.filter { it.on && it.device in away && it.key in filled }.map { it.deviceName }.distinct()
    }

    /** Cette vidéo (historique, « Reprendre ») vient-elle d'un appareil absent, sans copie ici ? */
    fun hides(url: String, away: Set<String>): Boolean {
        if (away.isEmpty() || Downloads.local(url) != null) return false
        val u = runCatching { android.net.Uri.parse(url) }.getOrNull() ?: return false
        val k = when {
            Pc.owns(url) -> key(LanDevice.Kind.PC, u.pathSegments.firstOrNull() ?: return false)
            u.scheme == "content" -> key(LanDevice.Kind.SHARE, u.pathSegments.firstOrNull()?.let { Lan.parseAddress(it)?.first } ?: return false)
            else -> key(LanDevice.Kind.MEDIA_SERVER, u.host ?: return false)
        }
        return k in away
    }

    fun init(ctx: Context) {
        app = ctx.applicationContext
        _away.value = prefs.getStringSet("away", emptySet()).orEmpty().toSet()
    }

    private fun set(k: String, off: Boolean) {
        val before = _away.value
        _away.update { if (off) it + k else it - k }
        if (_away.value == before) return
        Log.i(TAG, if (off) "un appareil ne répond plus" else "un appareil répond de nouveau")
        prefs.edit().putStringSet("away", _away.value).apply()
    }

    // ------------------------------------------------------------------ suivi, appli à l'écran

    private var job: Job? = null
    private val wake = Channel<Unit>(Channel.CONFLATED)
    private val networks = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) { wake.trySend(Unit) }
        override fun onLost(network: Network) { wake.trySend(Unit) }
    }

    /** Un réseau où un appareil de la maison peut être joint : Wi-Fi, câble, ou VPN vers chez soi. Pas la 4G seule. */
    private fun homeNetwork(): Boolean = runCatching {
        val cm = app.getSystemService(ConnectivityManager::class.java)
        @Suppress("DEPRECATION")
        cm.allNetworks.any { n ->
            cm.getNetworkCapabilities(n)?.let { c ->
                c.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) || c.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) || c.hasTransport(NetworkCapabilities.TRANSPORT_VPN)
            } == true
        }
    }.getOrDefault(true)

    @Synchronized
    fun live(on: Boolean) {
        if (!::app.isInitialized) return
        val cm = app.getSystemService(ConnectivityManager::class.java)
        if (!on) { job?.cancel(); job = null; runCatching { cm.unregisterNetworkCallback(networks) }; return }
        if (job != null) return
        runCatching { cm.registerNetworkCallback(android.net.NetworkRequest.Builder().build(), networks) }
        job = scope.launch {
            launch { followPcs() }
            launch { Videotheque.roots.collectLatest { wake.trySend(Unit) } }
            while (true) {
                // Un appareil absent est guetté de près ; sinon un coup d'œil de temps en temps suffit.
                val waiting = check()
                withTimeoutOrNull(if (waiting) 20_000L else 300_000L) { wake.receive() }
                delay(500) // plusieurs annonces du réseau d'affilée : un seul contrôle
            }
        }
    }

    /** Les ordinateurs reliés : leur liaison dit tout de suite s'ils sont là. */
    private suspend fun followPcs() = Pc.status.collectLatest { m ->
        fun each(want: (Pc.Status) -> Boolean, off: Boolean) = m.forEach { (id, s) -> if (want(s)) set(key(LanDevice.Kind.PC, id), off) }
        each({ it == Pc.Status.ONLINE }, false)
        delay(if (homeNetwork()) 4000 else 0) // une coupure d'un instant ne vide pas l'accueil
        each({ it == Pc.Status.OFFLINE || it == Pc.Status.PAUSED || it == Pc.Status.REMOVED }, true)
    }

    /** Demande aux NAS s'ils sont là. Vrai s'il en manque un. */
    private suspend fun check(): Boolean = coroutineScope {
        val roots = Videotheque.roots.value.filter { it.on }.distinctBy { it.device }
        // Un appareil retiré de la vidéothèque n'a plus à être retenu comme absent.
        _away.value.filter { k -> Videotheque.roots.value.none { it.device == k } }.forEach { set(it, false) }
        if (!homeNetwork()) { roots.forEach { set(it.device, true) }; return@coroutineScope false } // un réseau qui revient réveille
        roots.filter { it.kind != LanDevice.Kind.PC }.map { r ->
            async {
                val ok = answers(r) || run { delay(2000); answers(r) }
                set(r.device, !ok)
                ok
            }
        }.awaitAll().any { !it }
    }

    /** Une vraie demande à l'appareil : ailleurs, une autre machine peut avoir la même adresse. */
    private suspend fun answers(r: Videotheque.Root): Boolean = withTimeoutOrNull(12_000) {
        runCatching {
            runInterruptible {
                if (r.kind == LanDevice.Kind.MEDIA_SERVER) { MediaServers.resolve(r.device()); return@runInterruptible true }
                Socket().use { it.connect(InetSocketAddress(r.host, if (r.port > 0) r.port else 445), 3000) }
                r.ref.isEmpty() || Smb.exists(r.device(), r.ref)
            }
        }.getOrDefault(false)
    } ?: false
}
