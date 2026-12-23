package com.rollandostudio.universaltvcast.link

import android.content.Context
import android.os.Build
import android.util.Log
import com.rollandostudio.universaltvcast.cast.Media
import com.rollandostudio.universaltvcast.net.NsdWatch
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.DataInputStream
import java.io.DataOutputStream
import java.net.InetSocketAddress
import java.net.Socket

/**
 * Côté téléphone : trouve les télés qui ont l'appli (mDNS, [Wire.SERVICE]), s'y relie par le code affiché, puis leur
 * recopie les réglages ([sync]) et leur envoie des vidéos ([play]). Rien ne passe par Internet.
 */
object PhoneLink {
    private const val TAG = "TvCastLink"
    /** Une télé avec l'appli, vue sur le Wi-Fi. */
    data class Tv(val id: String, val name: String, val host: String, val port: Int)
    /** Une télé reliée (clé gardée). */
    data class Linked(val id: String, val name: String, val key: ByteArray)
    enum class PairResult { OK, WRONG_CODE, CLOSED, UNREACHABLE }

    private lateinit var app: Context
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val prefs get() = app.getSharedPreferences("link_phone", Context.MODE_PRIVATE)
    private val _found = MutableStateFlow<List<Tv>>(emptyList())
    val found: StateFlow<List<Tv>> = _found
    private val _linked = MutableStateFlow<List<Linked>>(emptyList())
    val linked: StateFlow<List<Linked>> = _linked

    val id: String get() = prefs.getString("id", null) ?: Wire.randomId().also { prefs.edit().putString("id", it).apply() }

    fun init(ctx: Context) {
        if (::app.isInitialized) return
        app = ctx.applicationContext
        _linked.value = runCatching {
            val a = JSONArray(prefs.getString("tvs", "[]"))
            (0 until a.length()).map { a.getJSONObject(it).let { o -> Linked(o.getString("id"), o.getString("name"), Wire.unb64(o.getString("key"))) } }
        }.getOrDefault(emptyList())
        prefs.getString("selected", null)?.takeIf { s -> _linked.value.any { it.id == s } }?.let { select(it) }
    }

    private val watch by lazy {
        NsdWatch(app, Wire.SERVICE, onLost = { name -> _found.update { f -> f.filter { it.name != name } } }) { s ->
            val tv = Tv(s["id"] ?: return@NsdWatch, s.name, s.host, s.port)
            _found.update { f -> f.filter { it.id != tv.id } + tv }
            // Télé déjà reliée et de nouveau en vue : on lui recopie les réglages.
            if (_linked.value.any { it.id == tv.id }) scope.launch { sync(tv) }
        }
    }

    /** Recherche des télés avec l'appli (à l'écran de liaison, et au démarrage pour la recopie). */
    fun discover(on: Boolean) = watch.on(on)

    /** Ajout par adresse (essais, ou réseau qui bloque mDNS). */
    fun addByAddress(host: String, port: Int, id: String, name: String) { _found.update { f -> f.filter { it.id != id } + Tv(id, name, host, port) } }

    suspend fun pair(tv: Tv, code: String): PairResult = withContext(Dispatchers.IO) {
        runCatching {
            Socket().use { s ->
                s.connect(InetSocketAddress(tv.host, tv.port), 5000); s.soTimeout = 10_000
                val inp = DataInputStream(s.getInputStream().buffered()); val out = DataOutputStream(s.getOutputStream().buffered())
                val mine = Wire.keyPair()
                Wire.write(out, JSONObject().put("t", "hello").put("id", id).put("name", Build.MODEL).put("pub", Wire.b64(mine.public.encoded)))
                val r = Wire.read(inp)
                val key = Wire.shared(mine, Wire.unb64(r.getString("pub")))
                Wire.write(out, JSONObject().put("proof", Wire.proof(key, code)))
                val res = Wire.open(key, Wire.read(inp))
                if (res.optBoolean("ok")) {
                    save(_linked.value.filter { it.id != tv.id } + Linked(tv.id, res.optString("name", tv.name), key))
                    PairResult.OK
                } else if (res.optString("why") == "closed") PairResult.CLOSED else PairResult.WRONG_CODE
            }
        }.getOrElse { Log.w(TAG, "liaison impossible : ${it.message}"); PairResult.UNREACHABLE }
    }

    fun forget(id: String) { save(_linked.value.filter { it.id != id }); if (_selected.value == id) select(null) }

    private val _selected = MutableStateFlow<String?>(null)
    /** Télé reliée choisie comme destination des vidéos (null : les télés habituelles, DLNA / Cast). */
    val selected: StateFlow<String?> = _selected

    fun select(id: String?) {
        _selected.value = id
        prefs.edit().putString("selected", id).apply()
        com.rollandostudio.universaltvcast.cast.TvCast.appRemote = if (id == null) null else Remote(id)
    }

    /** La télé reliée choisie, pilotée par l'écran de lecture du téléphone (voir cast/AppRemote). */
    private class Remote(val id: String) : com.rollandostudio.universaltvcast.cast.AppRemote {
        private fun tv() = _found.value.firstOrNull { it.id == id }
        override val name: String get() = tv()?.name ?: _linked.value.firstOrNull { it.id == id }?.name ?: ""
        override suspend fun play(m: Media): Boolean = tv()?.let { play(it, m) } == true
        override suspend fun status(): com.rollandostudio.universaltvcast.cast.RemoteStatus? {
            val o = tv()?.let { request(it, JSONObject().put("t", "status")) } ?: return null
            return com.rollandostudio.universaltvcast.cast.RemoteStatus(o.optBoolean("active"), o.optBoolean("playing"),
                o.optDouble("pos", 0.0), o.optDouble("dur", 0.0), o.optBoolean("live"))
        }
        override suspend fun control(action: String, value: Double) {
            tv()?.let { request(it, JSONObject().put("t", "ctl").put("a", action).put("v", value)) }
        }
    }

    /** Recopie les réglages vers la télé ; elle renvoie son historique, fusionné ici (le plus récent gagne). */
    suspend fun sync(tv: Tv): Boolean {
        val r = request(tv, JSONObject().put("t", "sync").put("snap", Snapshot.export(app))) ?: return false
        // Retraits de « Reprendre » d'abord : l'historique de la télé (pas encore à jour de cette recopie) ne remet pas
        // ce qui vient d'être retiré ici, et ce qu'elle a retiré disparaît d'ici.
        com.rollandostudio.universaltvcast.data.Library.mergeAllGone(r.optJSONObject("goneAll"))
        // (Télé d'avant les profils : son historique seul ; sinon, celui de chaque profil plus bas.)
        if (!r.has("recentsAll")) r.optString("recents").takeIf { it.startsWith("[") }?.let { com.rollandostudio.universaltvcast.data.Library.mergeRecents(it) }
        // Ce qui a été vu sur la télé (et où elle en est) : la reprise et « vu » valent aussi sur le téléphone.
        // Télé qui connaît les profils : chaque profil, et la liste des profils ; sinon, le relevé seul.
        val all = r.optJSONObject("watchedAll")
        if (all != null) com.rollandostudio.universaltvcast.lan.LanStore.mergeAllWatched(all)
        else r.optString("watched").takeIf { it.startsWith("{") }?.let { com.rollandostudio.universaltvcast.lan.LanStore.mergeWatched(it) }
        r.optJSONObject("recentsAll")?.let { com.rollandostudio.universaltvcast.data.Library.mergeAllRecents(it) }
        r.optString("profiles").takeIf { it.startsWith("[") }?.let { com.rollandostudio.universaltvcast.data.Profiles.mergeFrom(it) }
        // « À voir » : ce qui a été mis de côté ou retiré sur la télé (télé d'avant la liste : rien).
        com.rollandostudio.universaltvcast.data.Watchlist.mergeAll(r.optJSONObject("watchlistAll"))
        return r.optBoolean("ok")
    }
    /** Recopie maintenant vers les télés reliées en vue (un PC vient d'être relié : elles en reçoivent l'accès). */
    fun syncAll() { _found.value.filter { t -> _linked.value.any { it.id == t.id } }.forEach { t -> scope.launch { sync(t) } } }

    suspend fun play(tv: Tv, m: Media): Boolean = send(tv, JSONObject().put("t", "play").put("media", MediaJson.write(m)))

    private suspend fun send(tv: Tv, msg: JSONObject): Boolean = request(tv, msg)?.optBoolean("ok") == true

    /** Un message chiffré à la télé reliée, et sa réponse (null : pas de réponse). */
    private suspend fun request(tv: Tv, msg: JSONObject): JSONObject? = withContext(Dispatchers.IO) {
        val l = _linked.value.firstOrNull { it.id == tv.id } ?: return@withContext null
        runCatching {
            Socket().use { s ->
                s.connect(InetSocketAddress(tv.host, tv.port), 4000); s.soTimeout = 15_000
                val out = DataOutputStream(s.getOutputStream().buffered())
                Wire.write(out, Wire.seal(l.key, msg).put("t", "msg").put("id", id))
                Wire.open(l.key, Wire.read(DataInputStream(s.getInputStream().buffered())))
            }
        }.getOrElse { Log.w(TAG, "envoi impossible : ${it.message}"); null }
    }

    private fun save(l: List<Linked>) {
        _linked.value = l
        prefs.edit().putString("tvs", JSONArray(l.map { JSONObject().put("id", it.id).put("name", it.name).put("key", Wire.b64(it.key)) }).toString()).apply()
    }
}
