package com.rollandostudio.universaltvcast.cast

import java.io.ByteArrayOutputStream

/**
 * Emballages HLS du flux de l'ambiance, à partir des images (H.264 Annex-B) et des trames son (AAC ADTS) d'un morceau :
 * - fragments MP4 (CMAF) : un segment d'initialisation par piste (image, son), puis un fragment par morceau ;
 * - son « packed audio » : trames ADTS précédées d'une étiquette ID3 qui donne l'heure du morceau.
 *
 * Pourquoi : le lecteur Google Cast d'une télé LG (webOS) jouait l'image de notre MPEG-TS mais pas le son (décembre
 * 2026). Ces deux emballages sont ceux des services de streaming ; la télé n'a plus de MPEG-TS à dépaqueter pour le son.
 */
object HlsPack {
    /** Une image ou une trame son : données, instant (90 kHz), image clé. */
    class Sample(val data: ByteArray, val pts: Long, val key: Boolean)

    /** Le morceau qui commence à [start] a du son dès son début (à 100 ms près) ; [firstSound] : sa première trame son. */
    fun startsWithSound(start: Long, firstSound: Long?) = firstSound != null && firstSound - start <= 9_000

    const val VIDEO_TRACK = 1
    const val AUDIO_TRACK = 2
    const val AUDIO_RATE = 48_000
    private const val VIDEO_SCALE = 90_000

    // ------------------------------------------------------------------ H.264

    /** Les unités NAL d'une image Annex-B (sans les codes de début). */
    fun nals(annexB: ByteArray): List<ByteArray> {
        val out = ArrayList<ByteArray>()
        var i = 0
        var start = -1
        val n = annexB.size
        while (i + 2 < n) {
            if (annexB[i].toInt() == 0 && annexB[i + 1].toInt() == 0 && annexB[i + 2].toInt() == 1) {
                if (start >= 0) {
                    var end = i
                    if (end > start && annexB[end - 1].toInt() == 0) end-- // code de début sur 4 octets
                    if (end > start) out += annexB.copyOfRange(start, end)
                }
                i += 3
                start = i
            } else i++
        }
        if (start in 0 until n) out += annexB.copyOfRange(start, n)
        return out
    }

    /** SPS et PPS d'une image clé (avec sa configuration en tête), sinon null. */
    fun paramSets(annexB: ByteArray): Pair<ByteArray, ByteArray>? {
        var sps: ByteArray? = null
        var pps: ByteArray? = null
        for (u in nals(annexB)) when (u[0].toInt() and 0x1F) { 7 -> if (sps == null) sps = u; 8 -> if (pps == null) pps = u }
        return if (sps != null && pps != null) sps to pps else null
    }

    /** Code « avc1.PPCCLL » tiré du SPS. */
    fun avcCodec(sps: ByteArray) = "avc1.%02X%02X%02X".format(sps[1].toInt() and 0xFF, sps[2].toInt() and 0xFF, sps[3].toInt() and 0xFF)

    /** Image Annex-B → format MP4 (longueur sur 4 octets devant chaque NAL ; sans AUD, SPS ni PPS, qui sont dans l'init). */
    fun avcc(annexB: ByteArray): ByteArray {
        val o = ByteArrayOutputStream(annexB.size + 16)
        for (u in nals(annexB)) {
            val t = u[0].toInt() and 0x1F
            if (t == 9 || t == 7 || t == 8) continue
            o.write(u32(u.size)); o.write(u)
        }
        return o.toByteArray()
    }

    // ------------------------------------------------------------------ AAC

    /** Trame ADTS → trame AAC brute (sans l'en-tête de 7 ou 9 octets). */
    fun rawAac(adts: ByteArray): ByteArray {
        if (adts.size < 7 || (adts[0].toInt() and 0xFF) != 0xFF) return adts
        val hl = if ((adts[1].toInt() and 1) == 1) 7 else 9
        return adts.copyOfRange(hl, adts.size)
    }

    // ------------------------------------------------------------------ MP4 fragmenté

    private fun u32(v: Int) = byteArrayOf((v ushr 24).toByte(), (v ushr 16).toByte(), (v ushr 8).toByte(), v.toByte())
    private fun u64(v: Long) = u32((v ushr 32).toInt()) + u32(v.toInt())
    private fun u16(v: Int) = byteArrayOf((v ushr 8).toByte(), v.toByte())

    private fun box(type: String, vararg parts: ByteArray): ByteArray {
        val size = 8 + parts.sumOf { it.size }
        val o = ByteArrayOutputStream(size)
        o.write(u32(size)); o.write(type.toByteArray(Charsets.ISO_8859_1))
        parts.forEach { o.write(it) }
        return o.toByteArray()
    }

    private fun full(type: String, version: Int, flags: Int, vararg parts: ByteArray) =
        box(type, byteArrayOf(version.toByte(), (flags ushr 16).toByte(), (flags ushr 8).toByte(), flags.toByte()), *parts)

    private val MATRIX = u32(0x00010000) + u32(0) + u32(0) + u32(0) + u32(0x00010000) + u32(0) + u32(0) + u32(0) + u32(0x40000000)

    private fun ftyp() = box("ftyp", "iso6".toByteArray(), u32(0), "iso6".toByteArray(), "cmfc".toByteArray(),
        "isom".toByteArray(), "mp41".toByteArray(), "dash".toByteArray())

    private fun mvhd(nextTrack: Int) = full("mvhd", 0, 0, u32(0), u32(0), u32(1000), u32(0), u32(0x00010000), u16(0x0100),
        ByteArray(10), MATRIX, ByteArray(24), u32(nextTrack))

    private fun tkhd(track: Int, audio: Boolean, w: Int, h: Int) = full("tkhd", 0, 3, u32(0), u32(0), u32(track), u32(0), u32(0),
        ByteArray(8), u16(0), u16(if (audio) 1 else 0), u16(if (audio) 0x0100 else 0), u16(0), MATRIX, u32(w shl 16), u32(h shl 16))

    private fun mdhd(scale: Int) = full("mdhd", 0, 0, u32(0), u32(0), u32(scale), u32(0), u16(0x55C4), u16(0))

    private fun hdlr(audio: Boolean) = full("hdlr", 0, 0, u32(0), (if (audio) "soun" else "vide").toByteArray(), ByteArray(12),
        (if (audio) "SoundHandler" else "VideoHandler").toByteArray() + byteArrayOf(0))

    private fun dinf() = box("dinf", full("dref", 0, 0, u32(1), full("url ", 0, 1)))

    private fun stbl(stsd: ByteArray) = box("stbl", stsd, full("stts", 0, 0, u32(0)), full("stsc", 0, 0, u32(0)),
        full("stsz", 0, 0, u32(0), u32(0)), full("stco", 0, 0, u32(0)))

    private fun trak(track: Int, audio: Boolean, w: Int, h: Int, scale: Int, stsd: ByteArray) = box("trak",
        tkhd(track, audio, w, h),
        box("mdia", mdhd(scale), hdlr(audio),
            box("minf", if (audio) full("smhd", 0, 0, u32(0)) else full("vmhd", 0, 1, ByteArray(8)), dinf(), stbl(stsd))))

    private fun moov(track: Int, trak: ByteArray) = box("moov", mvhd(track + 1), trak,
        box("mvex", full("trex", 0, 0, u32(track), u32(1), u32(0), u32(0), u32(0))))

    /** Segment d'initialisation de l'image (avcC tiré du SPS et du PPS). */
    fun videoInit(sps: ByteArray, pps: ByteArray, w: Int, h: Int): ByteArray {
        val profile = sps[1].toInt() and 0xFF
        val high = profile in setOf(100, 110, 122, 244, 44, 83, 86, 118, 128)
        val avcC = box("avcC", byteArrayOf(1, sps[1], sps[2], sps[3], 0xFF.toByte(), 0xE1.toByte()), u16(sps.size), sps,
            byteArrayOf(1), u16(pps.size), pps,
            // Profils « High » : format des couleurs (4:2:0) et profondeur (8 bits), sans SPS étendu.
            if (high) byteArrayOf(0xFD.toByte(), 0xF8.toByte(), 0xF8.toByte(), 0) else ByteArray(0))
        val avc1 = box("avc1", ByteArray(6), u16(1), ByteArray(16), u16(w), u16(h), u32(0x00480000), u32(0x00480000), u32(0),
            u16(1), ByteArray(32), u16(0x0018), u16(0xFFFF), avcC)
        val stsd = full("stsd", 0, 0, u32(1), avc1)
        return ftyp() + moov(VIDEO_TRACK, trak(VIDEO_TRACK, false, w, h, VIDEO_SCALE, stsd))
    }

    /** Segment d'initialisation du son : AAC-LC, 48 kHz, stéréo. */
    fun audioInit(): ByteArray {
        val asc = byteArrayOf(0x11, 0x90.toByte()) // AAC-LC (2), 48 kHz (3), 2 canaux
        fun desc(tag: Int, body: ByteArray) = byteArrayOf(tag.toByte(), body.size.toByte()) + body
        val dcd = desc(4, byteArrayOf(0x40, 0x15) + byteArrayOf(0, 0x18, 0) + u32(192_000) + u32(192_000) + desc(5, asc))
        val es = desc(3, u16(AUDIO_TRACK) + byteArrayOf(0) + dcd + desc(6, byteArrayOf(2)))
        val esds = full("esds", 0, 0, es)
        val mp4a = box("mp4a", ByteArray(6), u16(1), ByteArray(8), u16(2), u16(16), u16(0), u16(0), u32(AUDIO_RATE shl 16), esds)
        val stsd = full("stsd", 0, 0, u32(1), mp4a)
        return ftyp() + moov(AUDIO_TRACK, trak(AUDIO_TRACK, true, 0, 0, AUDIO_RATE, stsd))
    }

    /**
     * Fragment d'un morceau pour une piste : moof (heure de début, durée, taille et type de chaque échantillon) + mdat.
     * [endPts] : début du morceau suivant (durée du dernier échantillon image).
     */
    fun fragment(track: Int, seq: Int, samples: List<Sample>, endPts: Long): ByteArray {
        if (samples.isEmpty()) return ByteArray(0)
        val audio = track == AUDIO_TRACK
        val payloads = samples.map { if (audio) rawAac(it.data) else avcc(it.data) }
        val base = if (audio) samples[0].pts * AUDIO_RATE / 90_000 else samples[0].pts
        val entries = ByteArrayOutputStream()
        for ((i, s) in samples.withIndex()) {
            val dur = if (audio) 1024 else ((if (i + 1 < samples.size) samples[i + 1].pts else endPts) - s.pts).toInt().coerceIn(1, 90_000)
            val flags = if (audio || s.key) 0x02000000 else 0x01010000
            entries.write(u32(dur)); entries.write(u32(payloads[i].size)); entries.write(u32(flags))
        }
        fun moof(dataOffset: Int) = box("moof", full("mfhd", 0, 0, u32(seq)),
            box("traf", full("tfhd", 0, 0x020000, u32(track)), full("tfdt", 1, 0, u64(base)),
                full("trun", 0, 0x000701, u32(samples.size), u32(dataOffset), entries.toByteArray())))
        val size = moof(0).size
        val mdat = ByteArrayOutputStream()
        payloads.forEach { mdat.write(it) }
        return moof(size + 8) + box("mdat", mdat.toByteArray())
    }

    // ------------------------------------------------------------------ son « packed audio »

    /** Morceau de son : étiquette ID3 (heure MPEG-TS du premier échantillon) puis les trames ADTS. */
    fun packedAudio(samples: List<Sample>): ByteArray {
        if (samples.isEmpty()) return ByteArray(0)
        val owner = "com.apple.streaming.transportStreamTimestamp".toByteArray() + byteArrayOf(0)
        val ts = samples[0].pts and 0x1FFFFFFFFL
        val priv = owner + u64(ts)
        fun syncsafe(v: Int) = byteArrayOf(((v ushr 21) and 0x7F).toByte(), ((v ushr 14) and 0x7F).toByte(), ((v ushr 7) and 0x7F).toByte(), (v and 0x7F).toByte())
        val frame = "PRIV".toByteArray() + syncsafe(priv.size) + u16(0) + priv
        val id3 = "ID3".toByteArray() + byteArrayOf(4, 0, 0) + syncsafe(frame.size) + frame
        val o = ByteArrayOutputStream(id3.size + samples.sumOf { it.data.size })
        o.write(id3)
        samples.forEach { o.write(it.data) }
        return o.toByteArray()
    }
}
