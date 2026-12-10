package com.rollandostudio.universaltvcast.cast

import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.util.Log

/**
 * Son MP3 d'une radio → AAC (trames ADTS), pour le flux de l'ambiance envoyé par Google Cast.
 *
 * Les lecteurs Google Cast des télés qui ne sont pas des Android TV (LG webOS, décembre 2026) lisent le direct HLS
 * dans un navigateur : du MP3 dans un flux MPEG-TS n'y passe pas (aucun son, et l'image se fige en attendant le son).
 * L'AAC y est lu partout. Les télés DLNA gardent le MP3 d'origine, qu'elles lisent très bien.
 *
 * Décodeur MP3 puis encodeur AAC d'Android, appelés au fil des trames ; l'heure du flux (90 kHz) les traverse en µs.
 * Une erreur (trame abîmée après une coupure de la radio) : les deux sont refaits à la trame suivante.
 */
class AacTranscoder {
    private val lock = Object()
    private var dec: MediaCodec? = null
    private var enc: MediaCodec? = null
    private var rate = 0
    private var channels = 0
    private var lastOut = -1L
    private var released = false
    private val info = MediaCodec.BufferInfo()
    /** PCM décodé pas encore entré dans l'encodeur (le tampon d'entrée de l'encodeur peut être plus petit). */
    private var pcm: ByteArray? = null
    private var pcmOff = 0
    private var pcmPtsUs = 0L

    /** Une trame MP3 à l'instant [pts] (90 kHz) ; [out] reçoit les trames AAC prêtes, avec leur instant. */
    fun push(frame: ByteArray, pts: Long, out: (ByteArray, Long) -> Unit) = synchronized(lock) {
        if (released) return
        try {
            val d = dec ?: openDecoder().also { dec = it }
            val i = d.dequeueInputBuffer(10_000)
            if (i >= 0) {
                val b = d.getInputBuffer(i)!!
                b.clear()
                val n = minOf(frame.size, b.remaining())
                b.put(frame, 0, n)
                d.queueInputBuffer(i, 0, n, pts * 100 / 9, 0)
            }
            drainDecoder(d, out)
        } catch (e: Exception) {
            Log.i(TAG, "conversion en AAC refaite après : ${e.message}")
            close()
        }
    }

    fun release() = synchronized(lock) { released = true; close() }

    private fun openDecoder(): MediaCodec {
        val f = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_MPEG, 44100, 2)
        return MediaCodec.createDecoderByType(MediaFormat.MIMETYPE_AUDIO_MPEG).apply { configure(f, null, null, 0); start() }
    }

    private fun openEncoder(rate: Int, channels: Int): MediaCodec {
        val f = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, rate, channels).apply {
            setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
            setInteger(MediaFormat.KEY_BIT_RATE, 192_000)
            setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 64 * 1024)
        }
        return MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC).apply { configure(f, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE); start() }
    }

    private fun drainDecoder(d: MediaCodec, out: (ByteArray, Long) -> Unit) {
        while (true) {
            // Reste du PCM précédent d'abord : l'encodeur prend tout, dans l'ordre.
            if (pcm != null && !feedEncoder(out)) return
            val o = d.dequeueOutputBuffer(info, 0)
            if (o == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                val of = d.outputFormat
                val r = of.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                val c = of.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                if (r != rate || c != channels || enc == null) {
                    enc?.let { runCatching { it.stop() }; runCatching { it.release() } }
                    rate = r; channels = c
                    enc = openEncoder(r, c)
                }
                continue
            }
            if (o < 0) return
            val ob = d.getOutputBuffer(o)!!
            ob.position(info.offset); ob.limit(info.offset + info.size)
            val bytes = ByteArray(info.size).also { ob.get(it) }
            pcmPtsUs = info.presentationTimeUs
            d.releaseOutputBuffer(o, false)
            if (enc == null) {
                // Format pas encore annoncé : celui de la configuration.
                rate = 44100; channels = 2; enc = openEncoder(rate, channels)
            }
            pcm = bytes; pcmOff = 0
        }
    }

    /** Fait entrer le PCM en attente dans l'encodeur ; false s'il en reste (encodeur plein pour l'instant). */
    private fun feedEncoder(out: (ByteArray, Long) -> Unit): Boolean {
        val e = enc ?: return true
        val p = pcm ?: return true
        while (pcmOff < p.size) {
            val i = e.dequeueInputBuffer(10_000)
            if (i < 0) { drainEncoder(e, out); return false }
            val b = e.getInputBuffer(i)!!
            b.clear()
            val n = minOf(p.size - pcmOff, b.remaining())
            b.put(p, pcmOff, n)
            val bytesPerSec = rate.toLong() * channels * 2
            val t = pcmPtsUs + pcmOff * 1_000_000L / maxOf(1L, bytesPerSec)
            e.queueInputBuffer(i, 0, n, t, 0)
            pcmOff += n
            drainEncoder(e, out)
        }
        pcm = null
        return true
    }

    private fun drainEncoder(e: MediaCodec, out: (ByteArray, Long) -> Unit) {
        while (true) {
            val o = e.dequeueOutputBuffer(info, 0)
            if (o == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) continue
            if (o < 0) return
            if (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0 || info.size == 0) { e.releaseOutputBuffer(o, false); continue }
            val ob = e.getOutputBuffer(o)!!
            ob.position(info.offset); ob.limit(info.offset + info.size)
            val raw = ByteArray(info.size).also { ob.get(it) }
            e.releaseOutputBuffer(o, false)
            // Le son ne recule jamais (la télé cale l'image sur le son).
            val step = 1024L * 90_000 / maxOf(1, rate)
            var pts = info.presentationTimeUs * 9 / 100
            if (lastOut >= 0 && pts <= lastOut) pts = lastOut + step
            lastOut = pts
            out(adts(raw), pts)
        }
    }

    /** En-tête ADTS (7 octets, AAC-LC) devant une trame brute. */
    private fun adts(raw: ByteArray): ByteArray {
        val sf = RATES.indexOf(rate).takeIf { it >= 0 } ?: 4
        val len = raw.size + 7
        val h = byteArrayOf(
            0xFF.toByte(), 0xF1.toByte(),
            ((1 shl 6) or (sf shl 2) or ((channels shr 2) and 1)).toByte(), // profil LC (1 = objet 2 − 1)
            (((channels and 3) shl 6) or (len shr 11)).toByte(),
            ((len shr 3) and 0xFF).toByte(),
            (((len and 7) shl 5) or 0x1F).toByte(),
            0xFC.toByte(),
        )
        return h + raw
    }

    private fun close() {
        dec?.let { runCatching { it.stop() }; runCatching { it.release() } }
        enc?.let { runCatching { it.stop() }; runCatching { it.release() } }
        dec = null; enc = null; pcm = null; rate = 0; channels = 0
    }

    companion object {
        private const val TAG = "TvCastAac"
        private val RATES = intArrayOf(96000, 88200, 64000, 48000, 44100, 32000, 24000, 22050, 16000, 12000, 11025, 8000, 7350)
    }
}
