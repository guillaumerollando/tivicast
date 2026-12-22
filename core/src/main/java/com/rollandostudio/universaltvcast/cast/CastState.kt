package com.rollandostudio.universaltvcast.cast

import androidx.annotation.StringRes
import com.rollandostudio.universaltvcast.dlna.Renderer
import com.rollandostudio.universaltvcast.proxy.Hls
import java.io.IOException

enum class Phase { IDLE, LOADING, SENDING, BUFFERING, PLAYING, PAUSED, STOPPED }

/** Album photo : les photos choisies, celle affichée, et le diaporama automatique. */
data class Slides(val uris: List<String>, val index: Int = 0, val auto: Boolean = false, val videos: Set<Int> = emptySet()) {
    val isVideo: Boolean get() = index in videos
}

data class Notice(@param:StringRes val res: Int, val arg: String? = null, val error: Boolean = false)

data class CastState(
    val renderers: List<Renderer> = emptyList(),
    val renderer: Renderer? = null,
    val searching: Boolean = false,
    val media: Media? = null,
    val isHls: Boolean = false,
    val continuous: Boolean = true,
    val splitAudio: Boolean = false,
    val subIndex: Int = -1,
    val phase: Phase = Phase.IDLE,
    val position: Double = 0.0,
    val duration: Double = 0.0,
    val volume: Int? = null,
    val notice: Notice? = null,
    /** Album photo en cours d'affichage sur la télé. */
    val slides: Slides? = null,
    /** Décalage des sous-titres en secondes (positif : ils apparaissent plus tard). */
    val subDelay: Double = 0.0,
    /** La télé affiche l'écran d'attente de l'appli (fin de vidéo, arrêt). */
    val idle: Boolean = false,
    /** Langues des sous-titres déjà présents dans la vidéo (MKV), à choisir sur la télé. */
    val embeddedSubs: List<String> = emptyList(),
    /** Générique de début, récapitulatif, générique de fin (bouton « Passer »), s'ils sont connus. */
    val skips: List<Skips.Segment> = emptyList(),
    /** Chaîne ou flux en direct (liste HLS sans fin) : pas de durée, la lecture reprend toujours au direct. */
    val live: Boolean = false,
    /** Direct : retard voulu sur le direct (secondes) et ce que le flux garde en arrière. */
    val liveBehind: Double = 0.0,
    val liveWindow: Double = 0.0,
    /** La lecture se fait sur ce téléphone (dans l'écran de lecture) plutôt que sur la télé. */
    val onPhone: Boolean = false,
    /** Pistes son proposées par la vidéo (« français », « VO »…) et celle choisie. */
    val audioTracks: List<Hls.Track> = emptyList(),
    val audioIndex: Int = -1,
    /** Mode Ambiance en cours sur la télé (photos qui défilent, radio), ou null. */
    val ambiance: Ambiance.Now? = null,
    /** La vidéo passe sur une télé reliée qui a l'appli (son nom) : le téléphone la pilote. */
    val remote: String? = null,
    /** La télé lit la vidéo elle-même sur l'ordinateur relié : rien ne passe par le téléphone. */
    val direct: Boolean = false,
    /**
     * L'ordinateur relié passe une vidéo sur une télé pendant que ce téléphone a sa propre lecture (même en pause) : le
     * bandeau « Rejoindre la lecture » la propose ([TvCast.joinOffer]) au lieu de couper celle du téléphone.
     */
    val offer: RemoteOffer? = null,
) {
    val active: Boolean get() = phase in setOf(Phase.SENDING, Phase.BUFFERING, Phase.PLAYING, Phase.PAUSED)

    /** L'épisode suivant de ce qui se lit ([Media.nextEpisodeUrl]) ; jamais pendant un direct. */
    fun nextEpisodeUrl(): String? = if (live) null else media?.nextEpisodeUrl()
}

internal class NoTv : IOException("no tv")
internal class NoWifi : IOException("no wifi")
internal class Drm : IOException("drm")
