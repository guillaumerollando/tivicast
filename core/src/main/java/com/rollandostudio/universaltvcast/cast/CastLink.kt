package com.rollandostudio.universaltvcast.cast

/**
 * Distingue une liaison Google Cast coupée un instant (la télé lit toujours, le téléphone se rebranche seul) d'un lecteur
 * fermé sur la télé. Les deux étaient confondus : une brève coupure du Wi-Fi arrêtait l'ambiance ou la vidéo.
 */
internal class CastLink(private val patienceMs: Long = 60_000) {
    private var pos = 0.0
    private var dur = 0.0
    private var since = 0L

    /** La télé répond : on retient où elle en est. */
    fun seen(pos: Double, dur: Double, state: String?): Triple<Double, Double, String?> {
        this.pos = pos; this.dur = dur; since = 0L
        return Triple(pos, dur, state)
    }

    /** Pas de liaison : « TRANSITIONING » à la dernière position tant qu'elle peut revenir, « CLOSED » si la session est finie. */
    fun lost(mayComeBack: Boolean, now: Long): Triple<Double, Double, String?> {
        if (mayComeBack) {
            if (since == 0L) since = now
            if (now - since < patienceMs) return Triple(pos, dur, "TRANSITIONING")
        }
        since = 0L
        return Triple(0.0, 0.0, "CLOSED")
    }
}
