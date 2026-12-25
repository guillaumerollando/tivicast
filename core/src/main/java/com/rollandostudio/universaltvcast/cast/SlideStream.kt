package com.rollandostudio.universaltvcast.cast

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.util.Log
import android.view.Surface
import java.io.ByteArrayOutputStream
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.BlockingQueue
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.math.max
import kotlin.math.min

/**
 * Diaporama diffusé comme une seule vidéo en direct : la télé ouvre son lecteur une fois, et chaque photo
 * arrive par un fondu dans le même flux, sans l'écran noir que provoque l'ouverture d'un nouveau fichier.
 *
 * Le téléphone dessine la photo courante 25 fois par seconde dans l'encodeur H.264 matériel, puis met
 * l'image en MPEG-TS. Deux façons de la servir :
 * - HLS en direct (segments d'une seconde) pour Google Cast ;
 * - un flux MPEG-TS continu pour les télés DLNA.
 */
class SlideStream private constructor(private val codec: MediaCodec, private val surface: Surface, private val scale: Float = 1f) {
    /** Définition encodée (1280 × 720 pour Google Cast, 1920 × 1080 sinon). */
    private val outW get() = (W * scale).toInt()
    private val outH get() = (H * scale).toInt()

    companion object {
        private const val TAG = "TvCastSlides"
        const val W = 1920
        const val H = 1080
        private const val FPS = 25
        /**
         * Morceaux HLS gardés (~2 s chacun) : ~24 s de réserve. Avec 4 morceaux d'1 s, le lecteur Google Cast d'une
         * télé LG (webOS) était sans cesse à court : une image toutes les deux secondes.
         */
        private const val KEEP = 12
        /** Morceaux donnés d'avance à une télé qui se branche ([reserve]) : ~8 s. */
        const val RESERVE = 4
        /** Durée visée d'un morceau HLS (90 kHz) : une image clé par seconde, un morceau toutes les deux. */
        private const val SEG_PTS = 2 * 90_000L - 4500

        /** Début de la liste HLS ; [event] : voir [castEvent]. */
        internal fun playlistHead(event: Boolean) = "#EXTM3U\n#EXT-X-VERSION:3\n#EXT-X-TARGETDURATION:2\n" +
            (if (event) "#EXT-X-PLAYLIST-TYPE:EVENT\n" else "") + "#EXT-X-INDEPENDENT-SEGMENTS\n"

        /**
         * Démarre l'encodeur ; null si le téléphone ne sait pas encoder en H.264.
         * [hd720] (télés Google Cast) : image encodée en 1280 × 720, dessinée pareil puis réduite. Le lecteur Shaka
         * du récepteur Cast refuse tout flux de plus de 1280 × 720 si la télé ne lui confirme pas savoir afficher mieux
         * (règle de Shaka sur appareil Cast) : notre 1080p était refusé en entier. Les chaînes (6ter) sont en 720p.
         */
        fun start(hd720: Boolean = false): SlideStream? = runCatching {
            val w = if (hd720) 1280 else W
            val h = if (hd720) 720 else H
            val f = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, w, h).apply {
                setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
                setInteger(MediaFormat.KEY_BIT_RATE, if (hd720) 4_000_000 else 6_000_000)
                setInteger(MediaFormat.KEY_FRAME_RATE, FPS)
                setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
            }
            val c = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
            // Profil « High » niveau 3.1/4.0, sans images B : celui des chaînes de télé (les télés le déclarent toutes) ;
            // l'encodeur qui le refuse garde ses réglages d'usine.
            val high = MediaFormat(f).apply {
                setInteger(MediaFormat.KEY_PROFILE, MediaCodecInfo.CodecProfileLevel.AVCProfileHigh)
                setInteger(MediaFormat.KEY_LEVEL, if (hd720) MediaCodecInfo.CodecProfileLevel.AVCLevel31 else MediaCodecInfo.CodecProfileLevel.AVCLevel4)
                if (android.os.Build.VERSION.SDK_INT >= 29) setInteger(MediaFormat.KEY_MAX_B_FRAMES, 0)
            }
            runCatching { c.configure(high, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE) }.onFailure {
                Log.i(TAG, "profil High refusé par l'encodeur : réglages d'usine (${it.message})")
                c.reset(); c.configure(f, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            }
            val s = c.createInputSurface()
            c.start()
            SlideStream(c, s, w.toFloat() / W).also { it.run() }
        }.onFailure { Log.w(TAG, "encodeur indisponible", it) }.getOrNull()
    }

    @Volatile private var running = true
    @Volatile private var current: Bitmap? = null
    @Volatile private var previous: Bitmap? = null
    @Volatile private var fadeStart = 0L
    /** Durée du fondu entre deux photos (album : rapide ; ambiance : lent). */
    @Volatile var fadeMs = 450L
    /** Ambiance : photo en plein écran (recadrée) avec un zoom très lent pendant [slideMs] (effet Ken Burns). */
    @Volatile var cover = false
    @Volatile var slideMs = 30_000L
    /** Visualiseur de musique : dessiné à la place des photos, à l'heure du flux de chaque image. */
    @Volatile var visual: Visualizer? = null
    /** Analyse du son pour le visualiseur (nourrie par [audio]). */
    @Volatile var spectrum: Spectrum? = null
    /** Dessiné par-dessus chaque image (horloge, crédit de la photo). */
    @Volatile var overlay: ((Canvas) -> Unit)? = null
    @Volatile private var previousStart = 0L

    /** Affiche cette photo (fondu depuis la précédente). */
    fun show(bmp: Bitmap) {
        previous = current
        previousStart = fadeStart
        current = bmp
        fadeStart = System.currentTimeMillis()
    }

    fun stop() {
        running = false
        spectrum?.stop()
        aac?.release()
        subscribers.forEach { it.offer(ByteArray(0)) }
    }

    // ------------------------------------------------------------------ dessin et encodage

    private fun run() {
        Thread({ drawLoop() }, "slides-draw").start()
        Thread({ drainLoop() }, "slides-encode").start()
    }

    private var frameCount = 0

    private fun drawLoop() {
        val paint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)
        val frameNs = 1_000_000_000L / FPS
        var next = System.nanoTime()
        try {
            while (running) {
                val drawStart = System.nanoTime()
                val canvas = runCatching { surface.lockHardwareCanvas() }.getOrElse { surface.lockCanvas(null) }
                try {
                    // Dessin toujours en 1920 × 1080, réduit si l'image encodée est plus petite (720p pour Google Cast).
                    if (scale != 1f) canvas.scale(scale, scale)
                    canvas.drawColor(Color.BLACK)
                    val now = System.currentTimeMillis()
                    val viz = visual
                    if (viz != null) runCatching { viz.draw(canvas, ptsNow()) } else {
                    val t = ((now - fadeStart).toFloat() / fadeMs).coerceIn(0f, 1f)
                    // Fondu doux (accélère puis ralentit) : plus naturel qu'un fondu linéaire, surtout s'il est lent.
                    val e = t * t * (3 - 2 * t)
                    previous?.takeIf { t < 1f && !it.isRecycled }?.let { draw(canvas, it, paint, 255, now - previousStart) }
                    current?.takeIf { !it.isRecycled }?.let { draw(canvas, it, paint, (255 * e).toInt(), now - fadeStart) }
                    }
                    overlay?.let { o -> runCatching { o(canvas) } }
                    label?.let { t -> canvas.drawText(t, 40f, 70f, labelPaint) }
                } finally {
                    surface.unlockCanvasAndPost(canvas)
                }
                stats(System.nanoTime() - drawStart)
                // Une vraie image clé (IDR) chaque seconde, demandée : certains encodeurs (celui de l'émulateur) ne font
                // sinon que des images I ordinaires, et la télé ne peut prendre le flux qu'à une IDR toutes les 40 s.
                if (++frameCount % FPS == 0) runCatching {
                    codec.setParameters(android.os.Bundle().apply { putInt(MediaCodec.PARAMETER_KEY_REQUEST_SYNC_FRAME, 0) })
                }
                next += frameNs
                val wait = next - System.nanoTime()
                if (wait > 0) Thread.sleep(wait / 1_000_000, (wait % 1_000_000).toInt()) else next = System.nanoTime()
            }
        } catch (e: Exception) {
            Log.w(TAG, "dessin", e)
        } finally {
            runCatching { codec.signalEndOfInputStream() }
        }
    }

    // Relevé de santé du flux, une fois par minute dans les journaux (pour comprendre une saccade sur la télé).
    private var statFrames = 0
    private var statSlow = 0
    private var statSumNs = 0L
    private var statMaxNs = 0L
    private var statAt = System.currentTimeMillis()
    private var statMinutes = 0
    @Volatile private var lastAudioPts = -1L
    @Volatile private var catchUps = 0
    private fun stats(ns: Long) {
        statFrames++; statSumNs += ns; if (ns > statMaxNs) statMaxNs = ns; if (ns > 40_000_000L) statSlow++
        val now = System.currentTimeMillis()
        if (now - statAt < 60_000) return
        val lead = if (lastAudioPts >= 0) (lastAudioPts - ptsNow()) / 90 else 0
        val fill = subscribers.maxOfOrNull { it.size } ?: 0
        Log.i(TAG, "relevé : ${statFrames * 1000 / (now - statAt)} im/s, dessin moyen ${statSumNs / max(1, statFrames) / 1_000_000} ms " +
            "(max ${statMaxNs / 1_000_000}, lentes $statSlow), son en avance de $lead ms, file télé $fill, rattrapages $catchUps")
        if (++statMinutes % 10 == 0) AmbLog.add("relevé : ${statFrames * 1000 / (now - statAt)} im/s, son en avance de $lead ms, file télé $fill, télés branchées ${subscribers.size}, rattrapages $catchUps")
        statFrames = 0; statSlow = 0; statSumNs = 0; statMaxNs = 0; statAt = now
    }

    /**
     * Album : photo entière, centrée, sur fond noir. Ambiance ([cover]) : plein écran, avec un zoom très lent
     * (de 100 à 108 %) pendant la durée de la photo ; [age] : temps depuis son arrivée.
     */
    private fun draw(c: Canvas, b: Bitmap, p: Paint, alpha: Int, age: Long = 0L) {
        val k0 = if (cover) kotlin.math.max(W.toFloat() / b.width, H.toFloat() / b.height) else min(W.toFloat() / b.width, H.toFloat() / b.height)
        val zoom = if (cover) 1f + 0.08f * (age.toFloat() / (slideMs + fadeMs)).coerceIn(0f, 1f) else 1f
        val k = k0 * zoom
        val w = b.width * k
        val h = b.height * k
        p.alpha = alpha
        c.drawBitmap(b, null, RectF((W - w) / 2, (H - h) / 2, (W + w) / 2, (H + h) / 2), p)
    }

    private fun drainLoop() {
        val info = MediaCodec.BufferInfo()
        var config = ByteArray(0)
        var firstPts = -1L
        try {
            while (true) {
                val i = codec.dequeueOutputBuffer(info, 100_000)
                if (i < 0) { if (!running) break else continue }
                val buf = codec.getOutputBuffer(i)!!
                val data = ByteArray(info.size)
                buf.position(info.offset); buf.get(data)
                codec.releaseOutputBuffer(i, false)
                if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) break
                if (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0) { config = data; avcCodec(data)?.let { avc = it }; continue }
                if (firstPts < 0) { firstPts = info.presentationTimeUs; firstPtsUs = firstPts }
                // Image clé : signalée par l'encodeur, ou reconnue à son contenu (IDR) ; l'encodeur de l'émulateur
                // en produit une par seconde mais ne la signale qu'une fois toutes les 40 s.
                val key = info.flags and MediaCodec.BUFFER_FLAG_KEY_FRAME != 0 || hasIdr(data)
                val pts90k = (info.presentationTimeUs - firstPts) * 9 / 100 + 90_000 // départ à 1 s
                onFrame(if (key) config + data else data, pts90k, key)
            }
        } catch (e: Exception) {
            Log.w(TAG, "encodage", e)
        } finally {
            running = false
            runCatching { codec.stop() }
            runCatching { codec.release() }
            runCatching { surface.release() }
            subscribers.forEach { it.offer(ByteArray(0)) }
            Log.i(TAG, "flux du diaporama arrêté")
            AmbLog.add("flux arrêté")
        }
    }

    /** L'image (Annex-B) contient une tranche IDR (type 5) : elle se décode seule. */
    private fun hasIdr(d: ByteArray): Boolean {
        var i = 0
        while (i + 3 < d.size) {
            if (d[i].toInt() == 0 && d[i + 1].toInt() == 0 && d[i + 2].toInt() == 1) {
                when (d[i + 3].toInt() and 0x1F) { 5 -> return true; 1 -> return false }
                i += 3
            } else i++
        }
        return false
    }

    // ------------------------------------------------------------------ son (radio de l'ambiance)

    /** Horloge de la vidéo : instant (µs, base de l'encodeur) de la première image. */
    @Volatile private var firstPtsUs = -1L

    /** Horodatage vidéo (90 kHz) de l'instant présent ; -1 tant que la première image n'est pas encodée. */
    fun ptsNow(): Long = if (firstPtsUs < 0) -1L else (System.nanoTime() / 1000 - firstPtsUs) * 9 / 100 + 90_000

    /** Fin (90 kHz) de la dernière trame son envoyée : la radio suivante reprend de là (le son ne recule jamais). */
    @Volatile var audioEnd = -1L

    /** Ajoute une piste son au flux (MP3 : 0x03, AAC ADTS : 0x0F), annoncée dès les prochaines tables. */
    fun enableAudio(streamType: Int, toAac: Boolean = false) {
        if (toAac && (streamType == 0x03 || streamType == 0x0F)) {
            aac = AacTranscoder(streamType); ts.audioType = 0x0F
            AmbLog.add("son converti en AAC 48 kHz stéréo")
        } else ts.audioType = streamType
        // Les morceaux HLS déjà faits n'ont pas de son (la radio s'ouvre après le départ de l'image) : on les oublie, et
        // le premier morceau publié commence à la prochaine image clé, son déclaré. Un lecteur Google Cast « navigateur »
        // (LG webOS) règle ses pistes sur le premier morceau qu'il lit : image seule = aucun son, jamais (les lecteurs
        // des télés DLNA, eux, suivent le changement en route).
        synchronized(lock) {
            segments.clear(); durations.clear(); segV.clear(); segA.clear(); segVts.clear(); curV.clear(); curA.clear(); curVts = ByteArrayOutputStream()
            segStartPts = -1L; seg = ByteArrayOutputStream(); soundSince = -1L
        }
    }

    /** Conversion MP3 → AAC pour Google Cast (null : le son passe tel quel). */
    @Volatile private var aac: AacTranscoder? = null

    /** Une trame son (déjà encodée) à l'instant [pts] (90 kHz). */
    fun audio(frame: ByteArray, pts: Long) {
        if (!running || ts.audioType == 0) return
        spectrum?.feed(frame, pts)
        lastAudioPts = pts
        val t = aac
        if (t != null) t.push(frame, pts, ::emitAudio) else emitAudio(frame, pts)
    }

    /**
     * Trames son en attente de leur image. La radio arrive jusqu'à 1,5 s en avance sur l'image (et l'image sort de
     * l'encodeur avec du retard) : écrites tout de suite, le son d'un morceau HLS appartenait au morceau suivant
     * (mesuré : image 82,9 → 84,9 s, son 84,2 → 86,2 s). Le lecteur Google Cast d'une LG démarrait alors l'image sans
     * son, et n'en jouait jamais. On range donc chaque trame juste avant l'image de son instant, comme dans une chaîne
     * de télé (6ter : son et image d'un morceau au même instant, à 40 ms près).
     */
    private val pendingAudio = java.util.ArrayDeque<Pair<ByteArray, Long>>()

    private fun emitAudio(frame: ByteArray, pts: Long) {
        if (!running) return
        synchronized(pendingAudio) {
            pendingAudio.addLast(frame to pts)
            while (pendingAudio.size > 500) pendingAudio.removeFirst() // plus d'image (encodeur arrêté) : on n'entasse pas
        }
    }

    /** Écrit les trames son dont l'instant est atteint par l'image [videoPts] (fil de l'encodeur, comme l'image). */
    private fun flushAudio(videoPts: Long) {
        while (true) {
            val (frame, pts) = synchronized(pendingAudio) {
                val first = pendingAudio.peekFirst() ?: return
                if (first.second > videoPts + 1800) return // pas avant l'image de son instant (20 ms de marge)
                pendingAudio.removeFirst()
            }
            val packets = ts.audio(frame, pts)
            val to = synchronized(lock) { if (segStartPts >= 0) { seg.write(packets); curA += HlsPack.Sample(frame, pts, true) }; subscribers.toList() }
            for (q in to) {
                if (q in waiting) continue // un nouveau client commence sur une image clé
                if (!q.offer(packets)) { q.clear(); waiting.add(q) } // en retard : rattrape à la prochaine image clé
            }
        }
    }

    // ------------------------------------------------------------------ segments HLS et flux continu

    private val ts = TsMuxer()

    // Images et trames son de chaque morceau, gardées brutes pour les autres emballages (MP4 fragmenté, son séparé),
    // et l'image seule en MPEG-TS (emballage C).
    private val tsVideo = TsMuxer()
    private val curV = ArrayList<HlsPack.Sample>()
    private val curA = ArrayList<HlsPack.Sample>()
    private var curVts = ByteArrayOutputStream()
    private val segV = HashMap<Int, List<HlsPack.Sample>>()
    private val segA = HashMap<Int, List<HlsPack.Sample>>()
    private val segVts = HashMap<Int, ByteArray>()
    private val segEnd = HashMap<Int, Long>()
    @Volatile private var paramSets: Pair<ByteArray, ByteArray>? = null

    /**
     * Emballage HLS servi à la télé : A = MPEG-TS image + son (d'origine) ; B = MP4 fragmenté, image et son en pistes
     * séparées ; C = image en MPEG-TS, son à part (« packed audio »).
     */
    @Volatile var format: Char = 'A'

    /** Version d'essai : l'emballage écrit en haut à gauche de l'image (« Essai B »), pour savoir lequel a le son. */
    @Volatile var label: String? = null
    private val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE; textSize = 44f; setShadowLayer(8f, 0f, 2f, Color.BLACK) }
    
    private val segments = ArrayDeque<Pair<Int, ByteArray>>() // numéro → contenu
    private val durations = HashMap<Int, Double>()
    private var seq = 0
    private var segStartPts = -1L
    private var seg = ByteArrayOutputStream()
    private val lock = Object()
    private val subscribers = CopyOnWriteArrayList<BlockingQueue<ByteArray>>()

    private val waiting = java.util.Collections.newSetFromMap(java.util.concurrent.ConcurrentHashMap<BlockingQueue<ByteArray>, Boolean>())

    private fun onFrame(annexB: ByteArray, pts: Long, key: Boolean) {
        if (key) giveUpSilentRadio(pts)
        val tables = if (key) ts.tables() else null
        val packets = ts.frame(annexB, pts, key)
        // Télés à servir, relevées avec le morceau : celle qui se branche avec une réserve ne reçoit rien en double.
        val to = synchronized(lock) {
            // Un morceau HLS par tranche de ~2 s, coupé sur une image clé (il y en a une par seconde).
            val cut = key && (segStartPts < 0 || pts - segStartPts >= SEG_PTS)
            if (cut) {
                if (segStartPts >= 0 && seg.size() > 0 && publishable()) {
                    segments.addLast(seq to seg.toByteArray())
                    durations[seq] = (pts - segStartPts) / 90_000.0
                    segV[seq] = ArrayList(curV); segA[seq] = ArrayList(curA); segVts[seq] = curVts.toByteArray(); segEnd[seq] = pts
                    curV.clear(); curA.clear(); curVts = ByteArrayOutputStream()
                    seq++
                    while (segments.size > KEEP) segments.removeFirst().first.let { o -> durations.remove(o); segV.remove(o); segA.remove(o); segVts.remove(o); segEnd.remove(o) }
                    lock.notifyAll()
                } else { curV.clear(); curA.clear(); curVts = ByteArrayOutputStream() }
                seg = ByteArrayOutputStream()
                segStartPts = pts
                seg.write(tables!!)
            }
            // Tables (PAT/PMT) à chaque image clé dans le morceau aussi : leurs compteurs se suivent sans trou.
            if (segStartPts >= 0) { if (tables != null && !cut) seg.write(tables); seg.write(packets) }
            if (segStartPts >= 0) {
                curV += HlsPack.Sample(annexB, pts, key)
                if (key) { curVts.write(tsVideo.tables()); if (paramSets == null) paramSets = HlsPack.paramSets(annexB) }
                curVts.write(tsVideo.frame(annexB, pts, key))
            }
            subscribers.toList()
        }
        val live = if (tables != null) tables + packets else packets
        for (q in to) {
            if (q in waiting) { if (!key) continue; waiting.remove(q) } // un nouveau client commence sur une image clé
            // Client en retard (la télé lit un peu moins vite que le temps réel : l'écart s'accumule, surtout avec le
            // visualiseur dont les images sont lourdes) : on ne coupe plus ; on vide son retard et il reprend à la
            // prochaine image clé (un petit saut, au lieu d'un arrêt au bout d'une demi-heure).
            // Retard qui s'installe (plus de ~4 s en attente) : on le rattrape tout de suite, d'un petit saut propre
            // à cette image clé, avant que la télé ne s'essouffle à courir après le direct.
            if (key && q.size > (if (q in reserved) 1200 else 280)) { q.clear(); catchUps++; Log.i(TAG, "client en retard de ~4 s : on repart de cette image clé"); AmbLog.add("télé en retard de ~4 s : petit saut au direct") }
            if (!q.offer(live)) { q.clear(); waiting.add(q); catchUps++; Log.i(TAG, "client en retard : on rattrape le direct"); AmbLog.add("télé en retard (file pleine) : on rattrape le direct") }
        }
        flushAudio(pts)
    }

    /** Instant (90 kHz) où la piste son a été annoncée ; -1 : pas encore compté. */
    private var soundSince = -1L

    /**
     * Le morceau qui se termine peut-il être donné à la télé ? Le tout premier doit avoir du son dès son début : un
     * lecteur Google Cast règle ses pistes dessus (voir [HlsPack.startsWithSound]).
     */
    private fun publishable() =
        ts.audioType == 0 || segments.isNotEmpty() || HlsPack.startsWithSound(segStartPts, curA.firstOrNull()?.pts)

    /** Radio muette plus de 8 s au départ : le flux part en image seule, sans annoncer de son. Avant d'écrire les tables. */
    private fun giveUpSilentRadio(pts: Long) = synchronized(lock) {
        if (ts.audioType == 0 || segments.isNotEmpty() || curA.isNotEmpty()) return@synchronized
        if (soundSince < 0) soundSince = pts
        if (pts - soundSince > 8 * 90_000L) {
            Log.w(TAG, "aucun son reçu de la radio : image seule")
            AmbLog.add("aucun son reçu de la radio en 8 s : flux en image seule")
            ts.audioType = 0
            segStartPts = -1L; seg = ByteArrayOutputStream() // le morceau commencé annonçait le son
        }
    }

    /** Attend qu'il y ait au moins [n] segments prêts (au plus [maxMs]). */
    fun awaitSegments(n: Int, maxMs: Long): Boolean {
        val end = System.currentTimeMillis() + maxMs
        synchronized(lock) {
            while (segments.size < n && running) {
                val left = end - System.currentTimeMillis()
                if (left <= 0) return false
                lock.wait(left)
            }
            return segments.size >= n
        }
    }

    /** Code « avc1.PPCCLL » du flux (profil et contraintes lus dans le SPS ; niveau plafonné à 4.0, lisible partout). */
    @Volatile private var avc = "avc1.64001F"

    private fun avcCodec(d: ByteArray): String? {
        var i = 0
        while (i + 6 < d.size) {
            if (d[i].toInt() == 0 && d[i + 1].toInt() == 0 && d[i + 2].toInt() == 1 && (d[i + 3].toInt() and 0x1F) == 7)
                return "avc1.%02X%02X%02X".format(d[i + 4].toInt() and 0xFF, d[i + 5].toInt() and 0xFF, minOf(d[i + 6].toInt() and 0xFF, 0x28))
            i++
        }
        return null
    }

    /**
     * Liste principale (live.m3u8), comme les chaînes qui ont le son sur une LG en Google Cast (6ter) : une seule
     * version, codecs déclarés (image H.264 + son AAC), définition et débit. Sans elle, le lecteur Cast de la LG devait
     * deviner le contenu et ne jouait que l'image. Les morceaux sont dans media.m3u8.
     */
    fun master(): String {
        val audio = if (ts.audioType == 0x0F) ",mp4a.40.2" else ""
        return "#EXTM3U\n#EXT-X-VERSION:3\n#EXT-X-INDEPENDENT-SEGMENTS\n" +
            "#EXT-X-STREAM-INF:BANDWIDTH=4500000,AVERAGE-BANDWIDTH=4200000,CODECS=\"$avc$audio\",RESOLUTION=${outW}x$outH,FRAME-RATE=25.000\n" +
            "media.m3u8\n"
    }

    fun playlist(): String = synchronized(lock) {
        val sb = StringBuilder(playlistHead(castEvent))
        sb.append("#EXT-X-MEDIA-SEQUENCE:").append(segments.firstOrNull()?.first ?: 0).append('\n')
        for ((n, _) in segments) {
            sb.append("#EXTINF:").append(String.format(java.util.Locale.ROOT, "%.3f", durations[n] ?: 1.0)).append(",\n")
            sb.append("seg").append(n).append(".ts\n")
        }
        sb.toString()
    }

    /**
     * Flux envoyé à Google Cast : liste déclarée « EVENT ». Sans ça, le lecteur du récepteur Google (Shaka) recommençait à
     * charger toutes les 3 s tant qu'il n'avait pas ~10 s d'avance, soit 20 s à plus d'une minute après le départ : une
     * image toutes les 3 s (LG, 25/12/2026 ; reproduit avec castcheck.mjs, y compris dans le moteur webOS 23).
     */
    @Volatile var castEvent = false

    fun segment(n: Int): ByteArray? = synchronized(lock) { segments.firstOrNull { it.first == n }?.second }

    /** Code « avc1.… » du flux (SPS), une fois la première image clé passée. */
    fun avcCodec(): String = paramSets?.first?.let { HlsPack.avcCodec(it) } ?: "avc1.64001F"

    /** Liste principale des emballages B et C : une version image, la piste son à part (EXT-X-MEDIA). */
    fun masterSplit(): String {
        val v = if (format == 'B') 7 else 4
        return "#EXTM3U\n#EXT-X-VERSION:$v\n#EXT-X-INDEPENDENT-SEGMENTS\n" +
            "#EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID=\"son\",NAME=\"Musique\",DEFAULT=YES,AUTOSELECT=YES,CHANNELS=\"2\",URI=\"audio.m3u8\"\n" +
            "#EXT-X-STREAM-INF:BANDWIDTH=4500000,CODECS=\"${avcCodec()},mp4a.40.2\",RESOLUTION=${outW}x$outH,FRAME-RATE=25.000,AUDIO=\"son\"\n" +
            "video.m3u8\n"
    }

    /** Liste des morceaux d'une piste ([audio]) pour l'emballage B ou C. */
    fun splitPlaylist(audio: Boolean): String = synchronized(lock) {
        val b = format == 'B'
        val sb = StringBuilder("#EXTM3U\n#EXT-X-VERSION:${if (b) 7 else 3}\n#EXT-X-TARGETDURATION:2\n#EXT-X-INDEPENDENT-SEGMENTS\n")
        sb.append("#EXT-X-MEDIA-SEQUENCE:").append(segments.firstOrNull()?.first ?: 0).append('\n')
        if (b) sb.append("#EXT-X-MAP:URI=\"").append(if (audio) "ainit.mp4" else "vinit.mp4").append("\"\n")
        for ((n, _) in segments) {
            sb.append("#EXTINF:").append(String.format(java.util.Locale.ROOT, "%.3f", durations[n] ?: 2.0)).append(",\n")
            sb.append(if (audio) "a" else "v").append(n).append(if (b) ".m4s" else if (audio) ".aac" else ".ts").append('\n')
        }
        sb.toString()
    }

    fun videoInit(): ByteArray? = paramSets?.let { (s, p) -> HlsPack.videoInit(s, p, outW, outH) }
    fun audioInit(): ByteArray = HlsPack.audioInit()

    /** Morceau [n] d'une piste : fragment MP4 (B), son « packed audio » ou image MPEG-TS (C). */
    fun splitSegment(n: Int, audio: Boolean, mp4: Boolean): ByteArray? = synchronized(lock) {
        val end = segEnd[n] ?: return null
        when {
            mp4 && audio -> HlsPack.fragment(HlsPack.AUDIO_TRACK, n + 1, segA[n] ?: return null, end)
            mp4 -> HlsPack.fragment(HlsPack.VIDEO_TRACK, n + 1, segV[n] ?: return null, end)
            audio -> HlsPack.packedAudio(segA[n] ?: return null)
            else -> segVts[n]
        }
    }

    /** Flux continu : les paquets arrivent dans la file, en commençant à la prochaine image clé. Fin = tableau vide. */
    // Environ 30 s de marge (images et trames son) avant de devoir rattraper le direct.
    fun subscribe(): BlockingQueue<ByteArray> {
        val q = ArrayBlockingQueue<ByteArray>(2000)
        val ahead = if (reserve) synchronized(lock) {
            // Les derniers morceaux finis puis celui en cours : la télé part avec quelques secondes d'avance.
            val b = ByteArrayOutputStream()
            segments.toList().takeLast(RESERVE).forEach { b.write(it.second) }
            if (b.size() == 0) null else {
                b.write(seg.toByteArray()); q.offer(b.toByteArray()); reserved += q; subscribers += q
                b.size()
            }
        } else null
        if (ahead == null) { waiting += q; subscribers += q }
        AmbLog.add("télé branchée sur le flux" + (ahead?.let { " (réserve de ${it / 1024} Ko)" } ?: ""))
        return q
    }
    fun unsubscribe(q: BlockingQueue<ByteArray>) {
        reserved -= q
        if (subscribers.remove(q)) AmbLog.add("télé débranchée du flux (${q.size} paquets en attente, $catchUps rattrapage(s))")
    }
    /**
     * Donner quelques secondes d'avance à la télé qui se branche (voir [subscribe]). Seulement pour les Samsung : elles
     * coupaient l'ambiance au bout d'une ou deux minutes (« problème réseau ») ; les autres lisent bien sans.
     */
    @Volatile var reserve = false
    private val reserved = java.util.Collections.newSetFromMap(java.util.concurrent.ConcurrentHashMap<BlockingQueue<ByteArray>, Boolean>())
    val alive: Boolean get() = running
    /** Télés branchées sur le flux continu (DLNA) en ce moment. */
    val clients: Int get() = subscribers.size
    /** Dernière demande de la télé (liste ou morceau, en HLS) : une télé Google Cast éteinte n'en fait plus. */
    @Volatile var lastPull = 0L
}

/**
 * Multiplexeur MPEG-TS minimal : une piste vidéo H.264 (PID 0x100), et une piste son facultative (PID 0x101,
 * MP3 ou AAC déjà encodés : la radio de l'ambiance), PAT/PMT, PTS et PCR.
 */
class TsMuxer {
    private val cc = IntArray(0x2000)
    /** Type de la piste son (0 : pas de son ; 0x03 MP3 ; 0x0F AAC ADTS). */
    @Volatile var audioType = 0

    fun tables(): ByteArray {
        val a = audioType
        val streams = byteArrayOf(0x1B, 0xE1.toByte(), 0x00, 0xF0.toByte(), 0x00) + // H.264 sur PID 0x100
            (if (a != 0) byteArrayOf(a.toByte(), 0xE1.toByte(), 0x01, 0xF0.toByte(), 0x00) else ByteArray(0)) // son sur PID 0x101
        val len = 9 + streams.size + 4
        return section(0, byteArrayOf(
            0x00, 0xB0.toByte(), 0x0D, 0x00, 0x01, 0xC1.toByte(), 0x00, 0x00, // PAT, ts id 1, version 0
            0x00, 0x01, 0xF0.toByte(), 0x00, // programme 1 → PMT PID 0x1000
        )) + section(0x1000, byteArrayOf(
            0x02, 0xB0.toByte(), len.toByte(), 0x00, 0x01, (0xC1 or (if (a != 0) 2 else 0)).toByte(), 0x00, 0x00, // PMT (version 1 avec son)
            0xE1.toByte(), 0x00, 0xF0.toByte(), 0x00, // PCR PID 0x100, pas d'info programme
        ) + streams)
    }

    /** Une trame son → paquets TS (PES borné, PTS seul). */
    fun audio(frame: ByteArray, pts: Long): ByteArray {
        val pesLen = 8 + frame.size
        val pes = byteArrayOf(
            0, 0, 1, 0xC0.toByte(), (pesLen ushr 8).toByte(), pesLen.toByte(),
            0x80.toByte(), 0x80.toByte(), 5,
            (0x21 or ((pts ushr 29).toInt() and 0x0E)).toByte(), (pts ushr 22).toByte(),
            ((pts ushr 14).toInt() or 1).toByte(), (pts ushr 7).toByte(), ((pts shl 1).toInt() or 1).toByte(),
        ) + frame
        val out = ByteArrayOutputStream(pes.size + 400)
        var off = 0
        var first = true
        while (off < pes.size) {
            val p = ByteArray(188)
            p[0] = 0x47
            p[1] = ((if (first) 0x40 else 0) or 0x01).toByte(); p[2] = 0x01
            val left = pes.size - off
            var af = ByteArray(0)
            var room = 184
            if (left < room) {
                val stuff = room - left
                af = if (stuff == 1) byteArrayOf(0) else byteArrayOf((stuff - 1).toByte(), 0) + ByteArray(stuff - 2) { 0xFF.toByte() }
                room = left
            }
            p[3] = ((if (af.isNotEmpty()) 0x30 else 0x10) or next(0x101)).toByte()
            System.arraycopy(af, 0, p, 4, af.size)
            System.arraycopy(pes, off, p, 4 + af.size, room)
            off += room
            first = false
            out.write(p)
        }
        return out.toByteArray()
    }

    private fun section(pid: Int, body: ByteArray): ByteArray {
        val crc = crc32(body)
        val payload = byteArrayOf(0) + body + byteArrayOf((crc ushr 24).toByte(), (crc ushr 16).toByte(), (crc ushr 8).toByte(), crc.toByte())
        val p = ByteArray(188) { 0xFF.toByte() }
        p[0] = 0x47; p[1] = (0x40 or (pid ushr 8)).toByte(); p[2] = pid.toByte(); p[3] = (0x10 or next(pid)).toByte()
        System.arraycopy(payload, 0, p, 4, payload.size)
        return p
    }

    /** Une image (Annex-B) → paquets TS. */
    fun frame(annexB: ByteArray, pts: Long, key: Boolean): ByteArray {
        val aud = byteArrayOf(0, 0, 0, 1, 0x09, 0xF0.toByte())
        val pesHeader = byteArrayOf(
            0, 0, 1, 0xE0.toByte(), 0, 0, // longueur 0 : non bornée (vidéo)
            0x80.toByte(), 0x80.toByte(), 5,
            (0x21 or ((pts ushr 29).toInt() and 0x0E)).toByte(), (pts ushr 22).toByte(),
            ((pts ushr 14).toInt() or 1).toByte(), (pts ushr 7).toByte(), ((pts shl 1).toInt() or 1).toByte(),
        )
        val pes = pesHeader + aud + annexB
        val out = ByteArrayOutputStream(pes.size + pes.size / 184 * 4 + 376)
        var off = 0
        var first = true
        // Horloge (PCR) 700 ms avant l'affichage : les données arrivent bien avant leur instant, comme dans un flux de
        // télé (6ter : ~1 s). Avec 100 ms, une grosse image clé arrivait après son heure pour un lecteur de télé qui se
        // cale sur cette horloge (modèle de décodage de la norme MPEG-TS).
        val pcr = (pts - 63_000).coerceAtLeast(0)
        while (off < pes.size) {
            val p = ByteArray(188)
            p[0] = 0x47
            p[1] = ((if (first) 0x40 else 0) or 0x01).toByte(); p[2] = 0x00
            val left = pes.size - off
            var af = ByteArray(0)
            if (first) {
                // Champ d'adaptation : PCR (+ accès aléatoire sur une image clé).
                af = byteArrayOf(7, (0x10 or if (key) 0x40 else 0).toByte(),
                    (pcr ushr 25).toByte(), (pcr ushr 17).toByte(), (pcr ushr 9).toByte(), (pcr ushr 1).toByte(),
                    (((pcr and 1) shl 7).toInt() or 0x7E).toByte(), 0)
            }
            var room = 184 - af.size
            if (left < room) {
                // Bourrage dans le champ d'adaptation pour remplir le dernier paquet.
                val stuff = room - left
                af = if (af.isEmpty()) {
                    if (stuff == 1) byteArrayOf(0) else byteArrayOf((stuff - 1).toByte(), 0) + ByteArray(stuff - 2) { 0xFF.toByte() }
                } else {
                    byteArrayOf((af[0] + stuff).toByte()) + af.copyOfRange(1, af.size) + ByteArray(stuff) { 0xFF.toByte() }
                }
                room = left
            }
            p[3] = ((if (af.isNotEmpty()) 0x30 else 0x10) or next(0x100)).toByte()
            System.arraycopy(af, 0, p, 4, af.size)
            System.arraycopy(pes, off, p, 4 + af.size, room)
            off += room
            first = false
            out.write(p)
        }
        return out.toByteArray()
    }

    private fun next(pid: Int): Int { val c = cc[pid]; cc[pid] = (c + 1) and 0x0F; return c }

    private fun crc32(data: ByteArray): Int {
        var crc = -1
        for (b in data) {
            crc = crc xor ((b.toInt() and 0xFF) shl 24)
            repeat(8) { crc = if (crc and Int.MIN_VALUE != 0) (crc shl 1) xor 0x04C11DB7 else crc shl 1 }
        }
        return crc
    }
}
