package com.rollandostudio.universaltvcast.pc

import com.rollandostudio.universaltvcast.cast.AppRemote
import com.rollandostudio.universaltvcast.cast.Media
import com.rollandostudio.universaltvcast.cast.RemoteStatus
import com.rollandostudio.universaltvcast.cast.TvCast
import kotlinx.coroutines.channels.Channel
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap

/**
 * Une vidéo que l'ordinateur relié passe sur une télé (lancée depuis son programme) : le téléphone la montre dans son écran
 * de lecture et la pilote par le PC (« /v1/cast »), comme une lecture qu'il aurait lancée lui-même. Le PC ne donne jamais
 * l'adresse de la vidéo : le téléphone ne peut pas la reprendre lui-même ([canHandOff] faux).
 */
internal class PcRemote(val id: String, override val name: String) : AppRemote {
    override val hasVolume get() = true
    override val canHandOff get() = false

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

        /** Le PC a prévenu (« cast_changed ») : relire ce qui passe. */
        fun changed(id: String) { ticks[id]?.trySend(Unit) }

        /**
         * Pendant le suivi du PC : à la liaison puis à chaque changement annoncé, une lecture en cours sur la télé passe à
         * l'écran de lecture du téléphone. Sa fin, c'est [TvCast] qui la voit en interrogeant [status].
         */
        suspend fun watch(id: String) {
            val tick = Channel<Unit>(Channel.CONFLATED).also { ticks[id] = it }
            try {
                tick.trySend(Unit)
                for (x in tick) {
                    val o = try { Pc.ask(id, "GET", "/v1/cast") } catch (e: PcError) {
                        if (e.code == "introuvable") return // programme du PC d'avant la télé pilotée
                        continue
                    }
                    if (!o.optBoolean("playing") || o.optString("state") == "failed") continue
                    val name = o.optString("tv").ifEmpty { Pc.saved(id)?.name.orEmpty() }
                    TvCast.showRemote(PcRemote(id, name), media(id, o))
                }
            } finally { ticks.remove(id, tick) }
        }

        /** Ce que montre l'écran de lecture : titre et affiche ; l'adresse ne sert qu'à la reconnaître. */
        fun media(id: String, o: JSONObject) = Media(url = "tivicast-pc://$id/cast", title = o.optString("title"),
            posterUrl = o.optString("poster").takeIf { it.startsWith("http") }, startSec = o.optDouble("pos", 0.0))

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
