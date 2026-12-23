package com.rollandostudio.universaltvcast.link

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.provider.Settings
import android.util.Log
import com.rollandostudio.universaltvcast.cast.Media
import com.rollandostudio.universaltvcast.cast.Phase
import com.rollandostudio.universaltvcast.cast.TvCast
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.io.DataInputStream
import java.io.DataOutputStream
import java.net.ServerSocket
import java.net.Socket
import java.security.MessageDigest

/**
 * Côté télé : écoute le téléphone sur le Wi-Fi de la maison (annoncée par mDNS, [Wire.SERVICE]).
 * Liaison par code à 4 chiffres affiché à l'écran ([openPairing]) ; ensuite, recopie des réglages et vidéos à lire.
 */
object TvLink {
    private const val TAG = "TvCastLink"
    data class Peer(val id: String, val name: String, val key: ByteArray)
    sealed class Event {
        data class Paired(val name: String) : Event()
        data class Play(val media: Media) : Event()
        /** Réglages reçus : à appliquer (redémarrage de l'appli si on ne regarde rien). */
        data object Synced : Event()
        /** Le téléphone a arrêté la lecture : on quitte le lecteur. */
        data object Stopped : Event()
    }

    private lateinit var app: Context
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val prefs get() = app.getSharedPreferences("link_tv", Context.MODE_PRIVATE)
    private val _code = MutableStateFlow<String?>(null)
    /** Code affiché pendant la liaison, null sinon. */
    val code: StateFlow<String?> = _code
    private val _peers = MutableStateFlow<List<Peer>>(emptyList())
    val peers: StateFlow<List<Peer>> = _peers
    private val _events = MutableSharedFlow<Event>(extraBufferCapacity = 8)
    val events: SharedFlow<Event> = _events
    private var tries = 0
    private var server: ServerSocket? = null
    @Volatile var port = 0; private set

    val id: String get() = prefs.getString("id", null) ?: Wire.randomId().also { prefs.edit().putString("id", it).apply() }
    fun name(): String = runCatching { Settings.Global.getString(app.contentResolver, Settings.Global.DEVICE_NAME) }.getOrNull()
        ?: android.os.Build.MODEL

    fun start(ctx: Context) {
        if (server != null) return
        app = ctx.applicationContext
        _peers.value = loadPeers()
        val ss = ServerSocket(0).also { server = it; port = it.localPort }
        scope.launch { while (!ss.isClosed) { val s = runCatching { ss.accept() }.getOrNull() ?: break; scope.launch { handle(s) } } }
        announce()
    }

    /** Ouvre la liaison : un nouveau code à 4 chiffres, 5 essais. */
    fun openPairing() { tries = 0; _code.value = (1000 + java.security.SecureRandom().nextInt(9000)).toString() }
    fun closePairing() { _code.value = null }
    fun forget(id: String) { savePeers(_peers.value.filter { it.id != id }) }

    private fun announce() {
        val nsd = app.getSystemService(Context.NSD_SERVICE) as NsdManager
        val info = NsdServiceInfo().apply {
            serviceName = name(); serviceType = Wire.SERVICE; port = this@TvLink.port
            setAttribute("id", id)
        }
        nsd.registerService(info, NsdManager.PROTOCOL_DNS_SD, object : NsdManager.RegistrationListener {
            override fun onServiceRegistered(i: NsdServiceInfo) { Log.i(TAG, "annoncée : ${i.serviceName} port $port") }
            override fun onRegistrationFailed(i: NsdServiceInfo, e: Int) { Log.w(TAG, "annonce impossible ($e)") }
            override fun onServiceUnregistered(i: NsdServiceInfo) {}
            override fun onUnregistrationFailed(i: NsdServiceInfo, e: Int) {}
        })
    }

    private fun handle(s: Socket) = s.use {
        runCatching {
            s.soTimeout = 15_000
            val inp = DataInputStream(s.getInputStream().buffered()); val out = DataOutputStream(s.getOutputStream().buffered())
            val first = Wire.read(inp)
            when (first.optString("t")) {
                "hello" -> pair(first, inp, out)
                "msg" -> message(first, out)
                else -> Unit
            }
        }.onFailure { Log.w(TAG, "échange interrompu : ${it.message}") }
    }

    private fun pair(hello: JSONObject, inp: DataInputStream, out: DataOutputStream) {
        val mine = Wire.keyPair()
        Wire.write(out, JSONObject().put("pub", Wire.b64(mine.public.encoded)).put("id", id).put("name", name()))
        val key = Wire.shared(mine, Wire.unb64(hello.getString("pub")))
        val proof = Wire.read(inp).optString("proof")
        val code = _code.value
        val ok = code != null && tries < 5 && MessageDigest.isEqual(proof.toByteArray(), Wire.proof(key, code).toByteArray())
        if (!ok) {
            tries++
            if (tries >= 5) closePairing()
            Wire.write(out, Wire.seal(key, JSONObject().put("ok", false).put("why", if (code == null) "closed" else "code")))
            return
        }
        val peer = Peer(hello.getString("id"), hello.optString("name", "?"), key)
        savePeers(_peers.value.filter { it.id != peer.id } + peer)
        closePairing()
        Wire.write(out, Wire.seal(key, JSONObject().put("ok", true).put("name", name())))
        _events.tryEmit(Event.Paired(peer.name))
    }

    private fun message(first: JSONObject, out: DataOutputStream) {
        val peer = _peers.value.firstOrNull { it.id == first.optString("id") } ?: run {
            Wire.write(out, JSONObject().put("ok", false).put("why", "unknown")); return
        }
        val m = Wire.open(peer.key, first)
        when (m.optString("t")) {
            "sync" -> {
                // Même recopie que la dernière (le téléphone en renvoie une à chaque ouverture) : rien à faire.
                val snap = m.getJSONObject("snap")
                val sum = Wire.b64(MessageDigest.getInstance("SHA-256").digest(snap.toString().toByteArray()))
                if (sum != prefs.getString("last_snap", null)) {
                    Snapshot.keep(app, snap)
                    prefs.edit().putString("last_snap", sum).apply()
                    _events.tryEmit(Event.Synced)
                }
            }
            "play" -> _events.tryEmit(Event.Play(MediaJson.read(m.getJSONObject("media"))))
            // Le téléphone pilote la lecture (son écran de lecture, comme pour une télé ordinaire).
            "ctl" -> when (m.optString("a")) {
                "toggle" -> TvCast.togglePlay()
                "seek" -> TvCast.seekTo(m.optDouble("v", 0.0), 0)
                "stop" -> { TvCast.stop(); _events.tryEmit(Event.Stopped) }
            }
        }
        val reply = JSONObject().put("ok", true).put("name", name())
        // Recopie : la télé renvoie son historique (où l'on en est dans ce qu'on a regardé sur elle).
        if (m.optString("t") == "sync") reply.put("recents", com.rollandostudio.universaltvcast.data.Library.recentsJson())
            .put("watched", com.rollandostudio.universaltvcast.lan.LanStore.watchedJson())
            // Tous les profils : historique, « vu », et la liste des profils elle-même.
            .put("recentsAll", com.rollandostudio.universaltvcast.data.Library.allRecentsJson())
            .put("watchedAll", com.rollandostudio.universaltvcast.lan.LanStore.allWatchedJson())
            .put("profiles", com.rollandostudio.universaltvcast.data.Profiles.listJson())
            // Les retraits de « Reprendre » vus par la télé (venus d'un PC relié à elle, ou d'une recopie d'avant).
            .put("goneAll", com.rollandostudio.universaltvcast.data.Library.allGoneJson())
            // « À voir » de chaque profil (ce qui a été ajouté ou retiré sur la télé).
            .put("watchlistAll", com.rollandostudio.universaltvcast.data.Watchlist.allJson())
        if (m.optString("t") == "status") TvCast.state.value.let { st ->
            reply.put("active", st.media != null && st.phase in setOf(Phase.LOADING, Phase.SENDING, Phase.BUFFERING, Phase.PLAYING, Phase.PAUSED))
                .put("playing", st.phase == Phase.PLAYING).put("pos", st.position).put("dur", st.duration).put("live", st.live)
        }
        Wire.write(out, Wire.seal(peer.key, reply))
    }

    private fun loadPeers(): List<Peer> = runCatching {
        val a = JSONArray(prefs.getString("peers", "[]"))
        (0 until a.length()).map { a.getJSONObject(it).let { o -> Peer(o.getString("id"), o.getString("name"), Wire.unb64(o.getString("key"))) } }
    }.getOrDefault(emptyList())

    private fun savePeers(p: List<Peer>) {
        _peers.value = p
        prefs.edit().putString("peers", JSONArray(p.map { JSONObject().put("id", it.id).put("name", it.name).put("key", Wire.b64(it.key)) }).toString()).apply()
    }
}
