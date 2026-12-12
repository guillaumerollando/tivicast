package com.rollandostudio.universaltvcast.cast

import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.util.Log

/**
 * Son d'une radio (MP3 ou AAC) → AAC-LC 48 kHz stéréo en trames ADTS, pour le flux de l'ambiance envoyé à une télé.
 *
 * Même format que les chaînes qui ont le son sur une LG en Google Cast (6ter : AAC-LC, 48 kHz, stéréo, en-têtes ADTS
 * « MPEG-2 ») ; avant, notre son était en 44,1 kHz avec des en-têtes « MPEG-4 », et la LG n'en jouait rien.
 * Décodeur d'Android, ré-échantillonnage à 48 kHz (interpolation linéaire, suffisante pour une radio), encodeur AAC
 * d'Android ; l'heure du flux (90 kHz) traverse le tout. Une erreur : tout est refait à la trame suivante.
 */
class AacTranscoder(private val inputType: Int) {
    private val lock = Object()
    private var dec: MediaCodec? = null
    private var enc: MediaCodec? = null
    private var inRate = 0
    private var inChannels = 0
    private var lastOut = -1L
    private var released = false
    private val info = MediaCodec.BufferInfo()

    // Ré-échantillonnage : position (en échantillons d'entrée) du prochain échantillon de sortie, et dernier
    // échantillon d'entrée gardé (pour interpoler à cheval sur deux tampons).
    private var pos = 0.0
    private var prevL = 0
    private var prevR = 0
    private var outPtsUs = -1L

    /** PCM 48 kHz stéréo pas encore entré dans l'encodeur. */
    private var pending: ShortArray? = null
    private var pendingOff = 0

    /** Une trame (MP3, ou AAC avec son en-tête ADTS) à l'instant [pts] (90 kHz). */
    fun push(frame: ByteArray, pts: Long, out: (ByteArray, Long) -> Unit) = synchronized(lock) {
        if (released) return
        try {
            val d = dec ?: openDecoder(frame).also { dec = it }
            val i = d.dequeueInputBuffer(10_000)
            if (i >= 0) {
                val b = d.getInputBuffer(i)!!
                b.clear()
                val skip = if (inputType == 0x0F && frame.size > 7 && (frame[0].toInt() and 0xFF) == 0xFF) (if ((frame[1].toInt() and 1) == 1) 7 else 9) else 0
                val n = minOf(frame.size - skip, b.remaining())
                b.put(frame, skip, n)
                d.queueInputBuffer(i, 0, n, pts * 100 / 9, 0)
            }
            drainDecoder(d, out)
        } catch (e: Exception) {
            Log.i(TAG, "conversion en AAC refaite après : ${e.message}")
            close()
        }
    }

    fun release() = synchronized(lock) { released = true; close() }

    private fun openDecoder(first: ByteArray): MediaCodec {
        if (inputType != 0x0F) {
            val f = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_MPEG, 44100, 2)
            return MediaCodec.createDecoderByType(MediaFormat.MIMETYPE_AUDIO_MPEG).apply { configure(f, null, null, 0); start() }
        }
        // AAC : configuration tirée de l'en-tête ADTS de la première trame (le décodeur ne la lit pas toujours seul).
        val obj = ((first[2].toInt() shr 6) and 3) + 1
        val sf = (first[2].toInt() shr 2) and 0xF
        val ch = ((first[2].toInt() and 1) shl 2) or ((first[3].toInt() shr 6) and 3)
        val f = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, RATES.getOrElse(sf) { 44100 }, maxOf(1, ch))
        f.setByteBuffer("csd-0", java.nio.ByteBuffer.wrap(byteArrayOf(((obj shl 3) or (sf shr 1)).toByte(), (((sf and 1) shl 7) or (ch shl 3)).toByte())))
        return MediaCodec.createDecoderByType(MediaFormat.MIMETYPE_AUDIO_AAC).apply { configure(f, null, null, 0); start() }
    }

    private fun openEncoder(): MediaCodec {
        val f = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, OUT_RATE, 2).apply {
            setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
            setInteger(MediaFormat.KEY_BIT_RATE, 192_000)
            setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 64 * 1024)
        }
        return MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC).apply { configure(f, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE); start() }
    }

    private fun drainDecoder(d: MediaCodec, out: (ByteArray, Long) -> Unit) {
        while (true) {
            if (pending != null && !feedEncoder(out)) return
            val o = d.dequeueOutputBuffer(info, 0)
            if (o == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                inRate = d.outputFormat.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                inChannels = d.outputFormat.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                continue
            }
            if (o < 0) return
            val ob = d.getOutputBuffer(o)!!
            ob.position(info.offset); ob.limit(info.offset + info.size)
            val sb = ob.order(java.nio.ByteOrder.nativeOrder()).asShortBuffer()
            val pcm = ShortArray(sb.remaining()).also { sb.get(it) }
            val ptsUs = info.presentationTimeUs
            d.releaseOutputBuffer(o, false)
            if (inRate == 0) { inRate = 44100; inChannels = 2 }
            if (enc == null) enc = openEncoder()
            // Recalage sur l'heure de la radio si elle a sauté (reprise après coupure) : le son reste sur l'image.
            if (outPtsUs < 0 || kotlin.math.abs(ptsUs - outPtsUs) > 200_000) outPtsUs = ptsUs
            pending = resample(pcm); pendingOff = 0
        }
    }

    /** PCM entrelacé (inChannels, inRate) → stéréo 48 kHz entrelacé. */
    private fun resample(pcm: ShortArray): ShortArray {
        val ch = maxOf(1, inChannels)
        val frames = pcm.size / ch
        val step = inRate.toDouble() / OUT_RATE
        val out = ShortArray(((frames - pos) / step + 2).toInt().coerceAtLeast(0) * 2)
        var n = 0
        fun l(i: Int) = if (i < 0) prevL else pcm[i * ch].toInt()
        fun r(i: Int) = if (i < 0) prevR else pcm[i * ch + (if (ch > 1) 1 else 0)].toInt()
        // pos : position dans ce tampon, depuis l'échantillon -1 (le dernier du tampon précédent).
        while (pos < frames - 1 && n + 1 < out.size) {
            val i = kotlin.math.floor(pos).toInt()
            val f = pos - i
            out[n++] = (l(i) + (l(i + 1) - l(i)) * f).toInt().toShort()
            out[n++] = (r(i) + (r(i + 1) - r(i)) * f).toInt().toShort()
            pos += step
        }
        if (frames > 0) { prevL = l(frames - 1); prevR = r(frames - 1) }
        pos -= frames
        return out.copyOf(n)
    }

    /** Fait entrer le PCM en attente dans l'encodeur ; false s'il en reste (encodeur plein pour l'instant). */
    private fun feedEncoder(out: (ByteArray, Long) -> Unit): Boolean {
        val e = enc ?: return true
        val p = pending ?: return true
        while (pendingOff < p.size) {
            val i = e.dequeueInputBuffer(10_000)
            if (i < 0) { drainEncoder(e, out); return false }
            val b = e.getInputBuffer(i)!!.order(java.nio.ByteOrder.nativeOrder())
            b.clear()
            val n = minOf(p.size - pendingOff, b.remaining() / 2) and 1.inv()
            b.asShortBuffer().put(p, pendingOff, n)
            e.queueInputBuffer(i, 0, n * 2, outPtsUs, 0)
            outPtsUs += (n / 2) * 1_000_000L / OUT_RATE
            pendingOff += n
            drainEncoder(e, out)
        }
        pending = null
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
            val step = 1024L * 90_000 / OUT_RATE
            var pts = info.presentationTimeUs * 9 / 100
            if (lastOut >= 0 && pts <= lastOut) pts = lastOut + step
            lastOut = pts
            out(adts(raw), pts)
        }
    }

    /** En-tête ADTS (7 octets) : AAC-LC, 48 kHz, stéréo, identifiant « MPEG-2 » comme les chaînes de télé. */
    private fun adts(raw: ByteArray): ByteArray {
        val len = raw.size + 7
        val h = byteArrayOf(
            0xFF.toByte(), 0xF9.toByte(), // MPEG-2, couche 0, sans contrôle d'erreur
            ((1 shl 6) or (3 shl 2)).toByte(), // profil LC, 48 kHz (indice 3), canaux (bit haut 0)
            ((2 shl 6) or (len shr 11)).toByte(), // stéréo
            ((len shr 3) and 0xFF).toByte(),
            (((len and 7) shl 5) or 0x1F).toByte(),
            0xFC.toByte(),
        )
        return h + raw
    }

    private fun close() {
        dec?.let { runCatching { it.stop() }; runCatching { it.release() } }
        enc?.let { runCatching { it.stop() }; runCatching { it.release() } }
        dec = null; enc = null; pending = null; inRate = 0; inChannels = 0; pos = 0.0; outPtsUs = -1L
    }

    companion object {
        private const val TAG = "TvCastAac"
        private const val OUT_RATE = 48_000
        private val RATES = intArrayOf(96000, 88200, 64000, 48000, 44100, 32000, 24000, 22050, 16000, 12000, 11025, 8000, 7350)
    }
}
