package com.rollandostudio.universaltvcast.pc

import com.rollandostudio.universaltvcast.cast.AppRemote
import com.rollandostudio.universaltvcast.cast.Media
import com.rollandostudio.universaltvcast.cast.RemoteOffer
import com.rollandostudio.universaltvcast.cast.RemoteStatus
import com.rollandostudio.universaltvcast.cast.TvCast
import com.rollandostudio.universaltvcast.lan.Smb
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap

/**
 * Une vidéo que l'ordinateur relié passe sur une télé (lancée depuis son programme) : le téléphone la montre dans son écran
 * de lecture et la pilote par le PC (« /v1/cast »), comme une lecture qu'il aurait lancée lui-même. Le PC ne donne jamais
 * l'adresse de la vidéo ; quand c'est un de ses fichiers ou un partage du réseau, il donne sa clé commune (« key ») : le
 * téléphone sait alors la lire lui-même et peut la reprendre ([canHandOff]).
 */
internal class PcRemote(val id: String, override var name: String) : AppRemote {
    /** Vrai quand le téléphone sait lire lui-même la vidéo en cours (fichier du PC, partage du réseau). */
    @Volatile var handOff = false
    override val hasVolume get() = true
    override val canHandOff get() = handOff

    /** Le PC ne reçoit pas les vidéos du téléphone par ce chemin : l'envoi habituel suit. */
    override suspend fun play(m: Media): Boolean = false

    override suspend fun status(): RemoteStatus? =
        runCatching { status(Pc.ask(id, "GET", "/v1/cast"), System.currentTimeMillis()) }.getOrNull()

    override suspend fun control(action: String, value: Double) {
        runCatching { Pc.ask(id, "POST", "/v1/cast/$action", JSONObject().put("value", value)) }
    }

    // Un seul suivi par PC : l'écran de lecture ne le reprend pas quand la même lecture est annoncée à nouveau.
    override fun equals(other: Any?) = other is PcRemote && other.id == id
    override fun hashCode() = id.hashCode()

    companion object {
        private val ticks = ConcurrentHashMap<String, Channel<Unit>>()
        /** Télé (adresse, nom) où chaque PC relié passe une vidéo, d'après son dernier « /v1/cast ». */
        private val hosts = ConcurrentHashMap<String, Pair<String, String>>()
        /** Dernière lecture vue de chaque PC ([offerId]) ; vide : rien sur la télé. Absente : pas encore relu. */
        private val seen = ConcurrentHashMap<String, String>()

        /** Un PC relié passe une vidéo sur cette télé : elle tient la lecture d'un autre appareil. */
        fun castingOn(r: com.rollandostudio.universaltvcast.dlna.Renderer): Boolean = hosts.values.any { (h, n) -> sameTv(r, h, n) }

        /**
         * La télé [r] du téléphone est-elle celle que le PC nomme ? À son adresse ; sinon (le PC ne la voit pas à la même,
         * ou ne la donne pas : programme d'avant) à son nom.
         */
        fun sameTv(r: com.rollandostudio.universaltvcast.dlna.Renderer, host: String, name: String): Boolean =
            host.isNotEmpty() && r.host == host || name.isNotEmpty() && r.name.equals(name, ignoreCase = true)
        /** Un seul objet par PC : [TvCast] garde celui qu'il suit, dont [handOff] et [name] se mettent à jour. */
        private val remotes = ConcurrentHashMap<String, PcRemote>()

        /** Le PC a prévenu (« cast_changed ») : relire ce qui passe. */
        fun changed(id: String) { ticks[id]?.trySend(Unit) }

        /**
         * Pendant le suivi du PC : à la liaison, à chaque changement annoncé, et quand la lecture du téléphone lui-même
         * s'arrête (le PC a pu lancer la sienne pendant ce temps : elle n'avait pas pris la place), une lecture en cours
         * sur la télé passe à l'écran de lecture du téléphone. Quand le téléphone commence la sienne, celle du PC est
         * proposée par le bandeau (« Rejoindre la lecture »). Sa fin, c'est [TvCast] qui la voit en interrogeant [status].
         */
        suspend fun watch(id: String) = coroutineScope {
            val tick = Channel<Unit>(Channel.CONFLATED).also { ticks[id] = it }
            val ended = launch {
                // Arrêtée : la lecture du PC peut prendre la place. Commencée : le PC diffuse peut-être déjà, le bandeau
                // « Rejoindre la lecture » le dit tout de suite.
                TvCast.state.map { it.active }.distinctUntilChanged().drop(1).collect { tick.trySend(Unit) }
            }
            try {
                tick.trySend(Unit)
                for (x in tick) {
                    val o = try { Pc.ask(id, "GET", "/v1/cast") } catch (e: PcError) {
                        if (e.code == "introuvable") break // programme du PC d'avant la télé pilotée
                        continue
                    }
                    if (!o.optBoolean("playing") || o.optString("state") == "failed") {
                        hosts.remove(id); seen[id] = ""
                        remotes[id]?.let { TvCast.dropOffer(it) } // plus rien sur la télé : plus de bandeau
                        continue
                    }
                    val name = o.optString("tv").ifEmpty { Pc.saved(id)?.name.orEmpty() }
                    val url = url(id, o.optString("key"))
                    val r = remotes.getOrPut(id) { PcRemote(id, name) }.also { it.name = name; it.handOff = url != null }
                    val m = media(id, o, url)
                    val host = o.optString("host")
                    hosts[id] = host to o.optString("tv")
                    // Le dernier qui lance gagne : une lecture nouvelle du PC sur la télé de ce téléphone (pas celle qu'il y
                    // avait déjà à la liaison) veut dire que le PC l'a reprise ; ce téléphone la lâche, sans rien lui envoyer.
                    val offer = offerId(id, o)
                    val before = seen.put(id, offer)
                    if (before != null && before != offer) TvCast.takenBack(host, o.optString("tv"), "le PC y a lancé « ${m.title} »")
                    TvCast.showRemote(r, m, RemoteOffer(r, m, o.optString("tv"), offer))
                }
            } finally {
                ended.cancel()
                hosts.remove(id); seen.remove(id)
                ticks.remove(id, tick)
                remotes[id]?.let { TvCast.dropOffer(it) }
            }
        }

        /** L'adresse sur ce téléphone de la vidéo de clé [key] (« pc: », « smb: ») ; null s'il ne sait pas la lire lui-même. */
        fun url(id: String, key: String): String? {
            if (!key.startsWith("pc:") && !key.startsWith("smb:")) return null
            val s = Pc.saved(id) ?: return null
            return PcShare.url(key, Pc.device(s), Pc.known(id), Smb.authority)
        }

        /** Ce que montre l'écran de lecture : titre et affiche ; l'adresse, celle du téléphone quand il sait la lire, sinon
         *  une adresse qui ne sert qu'à la reconnaître. */
        fun media(id: String, o: JSONObject, url: String? = null) = Media(url = url ?: "$PREFIX$id/cast", title = o.optString("title"),
            posterUrl = o.optString("poster").takeIf { it.startsWith("http") }, startSec = o.optDouble("pos", 0.0))

        /**
         * Ce qui distingue une lecture du PC d'une autre (bandeau écarté : pas reproposé pour la même) : sa télé et son début
         * (« since ») ; un programme du PC d'avant « since » : sa télé et son titre.
         */
        fun offerId(id: String, o: JSONObject): String =
            "$id|${o.optString("tv")}|" + (o.optLong("since", 0L).takeIf { it > 0 }?.toString() ?: o.optString("title"))

        /** Début de l'adresse d'une lecture du PC que le téléphone ne sait pas lire lui-même. */
        const val PREFIX = "tivicast-pc://"

        /**
         * L'état donné par le PC, à l'instant [now]. Il relève la télé toutes les 2 s : en lecture, la place avance du temps
         * écoulé depuis (5 s au plus, les horloges du PC et du téléphone peuvent différer).
         */
        fun status(o: JSONObject, now: Long): RemoteStatus {
            val state = o.optString("state")
            val playing = state == "playing"
            var pos = o.optDouble("pos", 0.0)
            if (playing) pos += ((now - o.optLong("at", now)).coerceIn(0, 5000)) / 1000.0
            val dur = o.optDouble("dur", 0.0)
            if (dur > 0) pos = pos.coerceAtMost(dur)
            return RemoteStatus(active = o.optBoolean("playing") && state != "failed", playing = playing || state == "loading",
                position = pos, duration = dur, live = o.optBoolean("live"), volume = o.optInt("volume", -1))
        }
    }
}
