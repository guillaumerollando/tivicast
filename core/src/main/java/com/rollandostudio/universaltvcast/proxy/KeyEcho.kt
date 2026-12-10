package com.rollandostudio.universaltvcast.proxy

import java.util.concurrent.ConcurrentHashMap

/**
 * Morceaux HLS qui se chevauchent d'une image : certains diffuseurs (6ter, décembre 2026) terminent chaque morceau
 * par l'image clé qui ouvre le morceau suivant (même horodatage, mêmes octets). Le lecteur du téléphone ignore le
 * doublon ; le lecteur Google Cast d'une télé LG (webOS) saccade, l'image revenant en arrière à chaque morceau.
 *
 * On ne retire cette dernière image que pour une source dont on a VU le doublon : l'image clé finale d'un morceau
 * est notée, et si le morceau suivant de la même source commence par elle, la source est reconnue. Une source saine
 * n'est jamais touchée (retirer une image clé qui n'est pas répétée casserait le morceau suivant).
 */
object KeyEcho {
    private const val MAX = 64
    /** Source (adresse sans le nom du morceau) → horodatage de l'image clé qui finissait son dernier morceau. */
    private val trailing = ConcurrentHashMap<String, Long>()
    /** Sources reconnues : leurs morceaux répètent l'image clé du suivant. */
    private val echoing = ConcurrentHashMap.newKeySet<String>()

    fun source(url: String) = url.substringBefore('?').substringBeforeLast('/')

    /** Le morceau [data] de la source [url], débarrassé de l'image clé finale si elle est répétée par le suivant. */
    fun process(url: String, data: ByteArray): ByteArray {
        val src = source(url)
        val s = scan(data) ?: return data
        val prev = trailing[src]
        if (prev != null && s.firstKeyPts == prev && echoing.add(src)) {
            android.util.Log.i("TvCastProxy", "morceaux qui se chevauchent d'une image : doublon retiré ($src)")
        }
        if (s.lastKeyAt >= 0) {
            if (trailing.size > MAX) trailing.clear()
            trailing[src] = s.lastKeyPts
        } else trailing.remove(src)
        return if (src in echoing && s.lastKeyAt >= 0) cut(data, s) else data
    }

    /** Pour les tests : oublie les sources vues. */
    fun reset() { trailing.clear(); echoing.clear() }

    internal class Scan(val videoPid: Int, val firstKeyPts: Long, val lastKeyAt: Int, val lastKeyPts: Long)

    /**
     * Repère la piste vidéo, l'horodatage de sa première image (si c'est une image clé) et sa dernière image si
     * c'est une image clé postérieure à toutes les autres (le début du morceau suivant). Null si rien à voir.
     */
    internal fun scan(d: ByteArray): Scan? {
        if (d.size < 188 * 4 || d[0] != Bytes.TS_SYNC) return null
        val (_, streams) = TsMerge.readPmt(d) ?: return null
        val video = streams.firstOrNull { it.first == 0x1B || it.first == 0x24 } ?: return null
        val vpid = video.second
        val hevc = video.first == 0x24
        var first = -1L
        var firstKey = false
        var count = 0
        var maxOther = -1L
        var lastAt = -1
        var lastPts = -1L
        var lastKey = false
        var p = 0
        val pkt = ByteArray(188)
        while (p + 188 <= d.size) {
            if (d[p] != Bytes.TS_SYNC) return null // morceau irrégulier : on n'y touche pas
            if (pid(d, p) == vpid && d[p + 1].toInt() and 0x40 != 0) {
                System.arraycopy(d, p, pkt, 0, 188)
                val t = TsMerge.pts(pkt)
                if (t != null) {
                    val key = randomAccess(d, p) || idrStart(d, p, hevc)
                    if (count == 0) { first = t; firstKey = key }
                    if (lastPts >= 0) maxOther = maxOf(maxOther, lastPts)
                    lastAt = p; lastPts = t; lastKey = key
                    count++
                }
            }
            p += 188
        }
        if (count < 2 || !firstKey) return null
        val tail = lastKey && lastPts > maxOther
        return Scan(vpid, first, if (tail) lastAt else -1, lastPts)
    }

    /** Retire les paquets vidéo à partir du début de la dernière image (le son et les tables restent). */
    private fun cut(d: ByteArray, s: Scan): ByteArray {
        val out = java.io.ByteArrayOutputStream(d.size)
        var p = 0
        while (p + 188 <= d.size) {
            if (!(p >= s.lastKeyAt && pid(d, p) == s.videoPid)) out.write(d, p, 188)
            p += 188
        }
        return out.toByteArray()
    }

    private fun pid(d: ByteArray, p: Int) = ((d[p + 1].toInt() and 0x1F) shl 8) or (d[p + 2].toInt() and 0xFF)

    /**
     * L'image qui commence dans ce paquet est une image clé, d'après son contenu (beaucoup de diffuseurs, dont 6ter,
     * ne posent pas l'indicateur d'accès aléatoire) : H.264 IDR (5) ou SPS (7) ; HEVC IRAP (16-21) ou VPS/SPS (32-33).
     */
    private fun idrStart(d: ByteArray, p: Int, hevc: Boolean): Boolean {
        val afc = (d[p + 3].toInt() ushr 4) and 3
        var q = p + 4
        if (afc and 2 != 0) q += 1 + (d[p + 4].toInt() and 0xFF)
        val end = p + 188
        if (q + 9 > end) return false
        q += 9 + (d[q + 8].toInt() and 0xFF) // en-tête PES
        var i = q
        while (i + 3 < end) {
            if (d[i].toInt() == 0 && d[i + 1].toInt() == 0 && d[i + 2].toInt() == 1) {
                val b = d[i + 3].toInt() and 0xFF
                if (hevc) { val t = (b ushr 1) and 0x3F; if (t in 16..21 || t == 32 || t == 33) return true }
                else { val t = b and 0x1F; if (t == 5 || t == 7) return true; if (t == 1) return false }
                i += 3
            } else i++
        }
        return false
    }

    /** Indicateur « accès aléatoire » du champ d'adaptation : le PES qui commence ici est une image clé. */
    private fun randomAccess(d: ByteArray, p: Int): Boolean {
        val afc = (d[p + 3].toInt() ushr 4) and 3
        if (afc and 2 == 0) return false
        val len = d[p + 4].toInt() and 0xFF
        return len > 0 && (d[p + 5].toInt() and 0x40) != 0
    }
}
