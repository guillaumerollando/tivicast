package com.rollandostudio.universaltvcast.pc

import com.rollandostudio.universaltvcast.cast.Ambiance
import com.rollandostudio.universaltvcast.cast.CastState
import com.rollandostudio.universaltvcast.cast.Media
import com.rollandostudio.universaltvcast.cast.Phase
import com.rollandostudio.universaltvcast.cast.TvCast
import com.rollandostudio.universaltvcast.dlna.Renderer
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject

/**
 * Le dernier qui lance gagne. Ce que ce téléphone passe lui-même sur une télé est annoncé aux PC reliés (« PUT /v1/cast »,
 * même forme que ce que le PC donne par « GET /v1/cast ») : au moment où il prend la télé, avant de lui envoyer la vidéo
 * ([taking] : le PC cesse aussitôt de suivre la sienne et ne l'interroge plus pendant qu'elle change de vidéo), puis à chaque
 * changement et toutes les 30 s ([follow]). Le PC la montre dans son écran « En cours », comme le bandeau d'ici montre la
 * sienne. Une ambiance (photos et radio en flux, sans [CastState.media]) s'annonce de même, comme un direct, sous son nom
 * (« Ambiance · Paysages · la radio »). Un PC d'avant cette annonce répond « introuvable » : on n'insiste pas.
 */
internal object PcAnnounce {
    /**
     * L'annonce de [s], ou celle de « rien » : lecture sur le téléphone, lecture du PC pilotée d'ici, rien sur la télé.
     * [ambName] nomme une ambiance (textes de l'appli ; remplacé dans les tests).
     */
    fun of(s: CastState, ambName: (Ambiance.Now) -> String = Ambiance::nameOf): JSONObject {
        val r = s.renderer
        val m = s.media
        val amb = s.ambiance.takeIf { m == null }
        if (r == null || (m == null && amb == null) || !s.active || s.onPhone || s.remote != null) return JSONObject().put("playing", false)
        val state = when (s.phase) {
            Phase.PLAYING -> "playing"
            Phase.PAUSED -> "paused"
            else -> "loading"
        }
        return if (m != null) body(r, m.title, m.posterUrl, state, s.position, s.duration, s.live)
        else body(r, ambName(amb!!), null, state, 0.0, 0.0, true)
    }

    private fun body(r: Renderer, title: String, poster: String?, state: String, pos: Double, dur: Double, live: Boolean) = JSONObject()
        .put("playing", true).put("title", title).put("state", state).put("pos", pos).put("dur", dur).put("live", live)
        .put("tv", r.name).put("host", r.host)
        .apply { poster?.takeIf { it.startsWith("http") }?.let { put("poster", it) } }

    /** Ce qui compte pour le PC : une place qui avance d'elle-même ne vaut pas une nouvelle annonce. */
    private fun key(o: JSONObject) = listOf("playing", "title", "state", "tv", "host", "live").joinToString("|") { o.opt(it)?.toString().orEmpty() } +
        "|" + (o.optDouble("dur", 0.0) / 5).toInt()

    /** PC qui ont refusé l'annonce (programme d'avant) : plus rien ne leur est annoncé jusqu'au redémarrage de l'appli. */
    private val old = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()

    private suspend fun send(id: String, o: JSONObject, wait: Int) {
        if (id in old) return
        try { Pc.ask(id, "PUT", "/v1/cast", o, wait) } catch (e: PcError) {
            if (e.code == "introuvable") old += id
        } catch (_: Exception) {}
    }

    /**
     * Ce téléphone va envoyer [m] à [r] : chaque PC relié joignable l'apprend d'abord (1,5 s au plus, en même temps), pour
     * lâcher la télé s'il y passait quelque chose.
     */
    suspend fun taking(r: Renderer, m: Media, live: Boolean) = taking(r, body(r, m.title, m.posterUrl, "loading", m.startSec, 0.0, live))

    /** De même pour l'ambiance [now] que ce téléphone va envoyer à [r]. */
    suspend fun taking(r: Renderer, now: Ambiance.Now) = taking(r, body(r, Ambiance.nameOf(now), null, "loading", 0.0, 0.0, true))

    private suspend fun taking(r: Renderer, o: JSONObject) {
        val ids = Pc.status.value.filterValues { it == Pc.Status.ONLINE || it == Pc.Status.PAUSED }.keys
        if (ids.isEmpty()) return
        withTimeoutOrNull(1500) { coroutineScope { ids.map { id -> async { send(id, o, 1500) } }.awaitAll() } }
    }

    /** Pendant la liaison avec le PC [id] : l'annonce à chaque changement, et redite toutes les 30 s (le PC oublie après 90 s). */
    suspend fun follow(id: String) = coroutineScope {
        var last: JSONObject? = null
        launch {
            while (true) {
                delay(30_000)
                last?.takeIf { it.optBoolean("playing") }?.let { send(id, of(TvCast.state.value), 8000) }
            }
        }
        TvCast.state.map { of(it) }.distinctUntilChanged { a, b -> key(a) == key(b) }.collect { o ->
            last = o
            send(id, o, 8000)
        }
    }
}
