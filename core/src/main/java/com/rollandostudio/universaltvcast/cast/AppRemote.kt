package com.rollandostudio.universaltvcast.cast

/**
 * Une télé reliée qui a l'appli (voir link/PhoneLink) : elle lit la vidéo elle-même ; le téléphone la pilote comme une
 * télé ordinaire (pause, position, arrêt) et suit où elle en est. Choisie dans la fenêtre « Télés » du téléphone.
 */
interface AppRemote {
    val name: String
    /** false : la télé n'a pas pu la prendre (pas joignable) ; l'envoi habituel suit. */
    suspend fun play(m: Media): Boolean
    /** null : la télé ne répond pas. */
    suspend fun status(): RemoteStatus?
    /** « toggle », « seek » (vers [value] secondes), « stop », et « volume » (0 à 100) si [hasVolume]. */
    suspend fun control(action: String, value: Double = 0.0)
    /** Le volume de la télé se règle par elle (sinon, par la télé choisie sur le téléphone). */
    val hasVolume: Boolean get() = false
    /** « Regarder sur ce téléphone » possible : le téléphone sait lire lui-même la vidéo. */
    val canHandOff: Boolean get() = true
}

/** Où en est la télé : [active] faux quand elle ne lit plus rien (vidéo finie, arrêtée à la télécommande). */
data class RemoteStatus(val active: Boolean, val playing: Boolean, val position: Double, val duration: Double, val live: Boolean,
    /** 0 à 100, -1 si inconnu. */
    val volume: Int = -1)

/**
 * Une lecture lancée ailleurs (l'ordinateur relié) que ce téléphone peut rejoindre : [remote] la pilote, [media] la montre,
 * [tv] est le nom de sa télé. [id] la distingue d'une autre lecture : une fois écartée, elle n'est plus proposée.
 */
data class RemoteOffer(val remote: AppRemote, val media: Media, val tv: String, val id: String)
