package com.rollandostudio.universaltvcast.download

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.MediaCodecList
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.util.Log
import androidx.annotation.OptIn
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.audio.ChannelMixingAudioProcessor
import androidx.media3.common.audio.ChannelMixingMatrix
import androidx.media3.common.util.Clock
import androidx.media3.common.util.UnstableApi
import androidx.media3.effect.Presentation
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.trackselection.DefaultTrackSelector
import androidx.media3.exoplayer.trackselection.TrackSelector
import androidx.media3.transformer.AudioEncoderSettings
import androidx.media3.transformer.Composition
import androidx.media3.transformer.DefaultDecoderFactory
import androidx.media3.transformer.DefaultEncoderFactory
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.Effects
import androidx.media3.transformer.ExoPlayerAssetLoader
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.ProgressHolder
import androidx.media3.transformer.Transformer
import androidx.media3.transformer.VideoEncoderSettings
import com.rollandostudio.universaltvcast.R
import com.rollandostudio.universaltvcast.data.Downloads
import com.rollandostudio.universaltvcast.lan.Smb
import com.rollandostudio.universaltvcast.pc.Pc
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import kotlin.coroutines.resume
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import com.rollandostudio.universaltvcast.core.R as CoreR

/**
 * Fait les téléchargements de [Downloads], un à la fois, au premier plan (notification avec l'avancement) : l'écran
 * peut s'éteindre, l'appli être quittée. Copie : par blocs de 1 Mo, reprise là où elle s'était arrêtée après une
 * coupure. Version plus légère : convertie sur le téléphone par sa puce vidéo (720p, H.265 sinon H.264, son AAC
 * stéréo), directement depuis le NAS : on ne garde jamais l'original en plus.
 */
class DownloadService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var running = false
    private var wifi: WifiManager.WifiLock? = null
    private var wake: PowerManager.WakeLock? = null
    private val nm get() = getSystemService(NotificationManager::class.java)

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        Downloads.init(this)
        nm.createNotificationChannel(NotificationChannel(CHANNEL, getString(R.string.dl_channel), NotificationManager.IMPORTANCE_LOW))
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val n = notification(null, 0f, indeterminate = true)
        if (Build.VERSION.SDK_INT >= 29) startForeground(ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC) else startForeground(ID, n)
        if (!running) {
            running = true
            wifi = (applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager)
                .createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "tvcast:dl").apply { setReferenceCounted(false); acquire() }
            wake = getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "tvcast:dl").apply { setReferenceCounted(false); acquire(6 * 3_600_000L) }
            scope.launch { loop() }
        }
        return START_NOT_STICKY
    }

    /** Android 15 : temps de premier plan écoulé (6 h par jour) ; ce qui reste attend la prochaine ouverture. */
    override fun onTimeout(startId: Int, fgsType: Int) { stopEverything() }

    override fun onDestroy() {
        runCatching { wifi?.release(); wake?.release() }
        scope.coroutineContext[kotlinx.coroutines.Job]?.cancel()
        super.onDestroy()
    }

    private fun stopEverything() {
        running = false
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private suspend fun loop() {
        while (true) {
            val d = Downloads.list.value.lastOrNull { it.state == Downloads.State.WAITING } ?: break
            Downloads.update(d.source) { it.copy(state = Downloads.State.RUNNING, why = null) }
            val why = runCatching { if (d.light) convert(d) else copy(d) }.getOrElse { e ->
                Log.w(TAG, "« ${d.title} »", e)
                when (e) { is NoSpace -> WHY_SPACE; is ExportException -> WHY_LIGHT; else -> WHY_NETWORK }
            }
            // Retiré pendant qu'on le faisait : rien à noter.
            if (Downloads.of(d.source) == null) { runCatching { File(d.file + ".part").delete() }; continue }
            if (why == null) {
                Downloads.update(d.source) { it.copy(state = Downloads.State.DONE, bytes = it.total) }
                done(d)
            } else Downloads.update(d.source) { it.copy(state = Downloads.State.FAILED, why = why) }
        }
        stopEverything()
    }

    private class NoSpace : IOException()
    private class Removed : Exception()

    // ------------------------------------------------------------------ copie du fichier tel quel

    /** Copie l'original ; null quand c'est fini (sinon [Removed] ou une erreur). Reprend après une coupure (5 essais). */
    private suspend fun copy(d: Downloads.Dl): String? = withContext(Dispatchers.IO) {
        val part = File(d.file + ".part")
        var tries = 0
        while (true) {
            try {
                copyOnce(d, part)
                if (!part.renameTo(File(d.file))) throw IOException("renommage")
                return@withContext null
            } catch (e: Removed) {
                part.delete(); return@withContext null
            } catch (e: NoSpace) {
                throw e
            } catch (e: IOException) {
                if (++tries > 5) throw e
                Log.i(TAG, "coupure, nouvel essai : ${e.message}")
                delay(4000L * tries)
            }
        }
        @Suppress("UNREACHABLE_CODE") null
    }

    private fun copyOnce(d: Downloads.Dl, part: File) {
        var from = part.length()
        val buf = ByteArray(1 shl 20)
        var last = 0L
        fun progress(now: Long, total: Long) {
            if (Downloads.of(d.source) == null) throw Removed()
            if (System.currentTimeMillis() - last < 1000) return
            last = System.currentTimeMillis()
            if (Downloads.freeBytes() < 150L * 1024 * 1024) throw NoSpace()
            Downloads.update(d.source) { it.copy(bytes = now, total = total) }
            notify(d, if (total > 0) now.toFloat() / total else 0f)
        }
        val pc = Pc.owns(d.source)
        if (d.source.startsWith("content:") && !pc) {
            Smb.openForCopy(Uri.parse(d.source)).use { raf ->
                val total = raf.length()
                if (from > total) { part.delete(); from = 0 }
                raf.seek(from)
                FileOutputStream(part, true).use { out ->
                    while (from < total) {
                        val k = raf.read(buf, 0, minOf(buf.size.toLong(), total - from).toInt())
                        if (k <= 0) throw IOException("fin inattendue")
                        out.write(buf, 0, k); from += k
                        progress(from, total)
                    }
                }
                if (from < total) throw IOException("incomplet")
            }
        } else {
            // Vidéo d'un PC relié : un lien neuf à chaque essai (il pourrait avoir expiré).
            val url = if (pc) kotlinx.coroutines.runBlocking { Pc.link(d.source, fresh = true).url } else d.source
            val c = java.net.URL(url).openConnection() as java.net.HttpURLConnection
            c.connectTimeout = 8000; c.readTimeout = 30_000
            if (from > 0) c.setRequestProperty("Range", "bytes=$from-")
            try {
                val code = c.responseCode
                if (code !in 200..299) throw IOException("réponse $code")
                // Le serveur ne sait pas reprendre : on recommence du début.
                if (from > 0 && code != 206) { part.delete(); from = 0 }
                val total = (c.getHeaderField("Content-Length")?.toLongOrNull() ?: -1L).let { if (it > 0) it + from else 0L }
                c.inputStream.use { inp ->
                    FileOutputStream(part, from > 0).use { out ->
                        while (true) {
                            val k = inp.read(buf); if (k < 0) break
                            out.write(buf, 0, k); from += k
                            progress(from, total)
                        }
                    }
                }
                if (total > 0 && from < total) throw IOException("incomplet")
            } finally { c.disconnect() }
        }
    }

    // ------------------------------------------------------------------ version plus légère

    /** Convertit le film en version légère ; null quand c'est fini. Fil principal (le convertisseur l'exige). */
    @OptIn(UnstableApi::class)
    private suspend fun convert(d: Downloads.Dl): String? {
        val height = withContext(Dispatchers.IO) { videoHeight(d.source) }
        val hevc = hasHevcEncoder()
        val video = VideoEncoderSettings.Builder().setBitrate(if (hevc) 1_300_000 else 2_000_000).build()
        val audio = AudioEncoderSettings.Builder().setBitrate(128_000).build()
        val lang = java.util.Locale.getDefault().language
        val trackSelector = TrackSelector.Factory { ctx ->
            DefaultTrackSelector(ctx).apply { setParameters(buildUponParameters().setPreferredAudioLanguage(lang)) }
        }
        val transformer = Transformer.Builder(this)
            .setVideoMimeType(if (hevc) MimeTypes.VIDEO_H265 else MimeTypes.VIDEO_H264)
            .setAudioMimeType(MimeTypes.AUDIO_AAC)
            .setEncoderFactory(DefaultEncoderFactory.Builder(this).setRequestedVideoEncoderSettings(video)
                .setRequestedAudioEncoderSettings(audio).setEnableFallback(true).build())
            .setAssetLoaderFactory(ExoPlayerAssetLoader.Factory(this, DefaultDecoderFactory.Builder(this).setEnableDecoderFallback(true).build(),
                Clock.DEFAULT, DefaultMediaSourceFactory(this), trackSelector))
            .build()
        // Le son en stéréo (un 5.1 tient trois fois plus de place, et un téléphone n'a que deux oreillettes).
        val mix = ChannelMixingAudioProcessor().apply {
            for (n in 1..8) runCatching { putChannelMixingMatrix(ChannelMixingMatrix.create(n, 2)) }
        }
        val effects = Effects(listOf(mix), if (height == null || height > 720) listOf(Presentation.createForHeight(720)) else emptyList())
        val item = EditedMediaItem.Builder(MediaItem.fromUri(d.source)).setEffects(effects).build()
        val out = File(d.file + ".part.mp4").apply { delete() }
        val handler = Handler(Looper.getMainLooper())
        val holder = ProgressHolder()
        return suspendCancellableCoroutine { cont ->
            var finished = false
            val poll = object : Runnable {
                override fun run() {
                    if (finished) return
                    if (Downloads.of(d.source) == null) { transformer.cancel(); out.delete(); finished = true; cont.resume(null); return }
                    if (Downloads.freeBytes() < 150L * 1024 * 1024) { transformer.cancel(); out.delete(); finished = true; cont.resume(WHY_SPACE); return }
                    if (transformer.getProgress(holder) == Transformer.PROGRESS_STATE_AVAILABLE) {
                        Downloads.update(d.source) { it.copy(bytes = holder.progress * 10L, total = 1000L) }
                        notify(d, holder.progress / 100f)
                    }
                    handler.postDelayed(this, 1000)
                }
            }
            transformer.addListener(object : Transformer.Listener {
                override fun onCompleted(composition: Composition, result: ExportResult) {
                    if (finished) return
                    finished = true
                    cont.resume(if (out.renameTo(File(d.file))) null else WHY_NETWORK)
                }
                override fun onError(composition: Composition, result: ExportResult, e: ExportException) {
                    if (finished) return
                    finished = true; out.delete()
                    Log.w(TAG, "conversion de « ${d.title} » : ${e.errorCodeName}", e)
                    // Coupure du réseau pendant la lecture de l'original : pas la faute du film.
                    cont.resume(if (e.errorCode in 2000..2999) WHY_NETWORK else WHY_LIGHT)
                }
            })
            transformer.start(item, out.path)
            handler.post(poll)
            cont.invokeOnCancellation { handler.post { finished = true; transformer.cancel(); out.delete() } }
        }
    }

    private fun videoHeight(url: String): Int? = runCatching {
        val r = MediaMetadataRetriever()
        try {
            if (url.startsWith("content:")) r.setDataSource(this, Uri.parse(url)) else r.setDataSource(url, HashMap())
            r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull()
        } finally { runCatching { r.release() } }
    }.getOrNull()


    // ------------------------------------------------------------------ notification

    private fun openApp(): PendingIntent = PendingIntent.getActivity(this, 0,
        packageManager.getLaunchIntentForPackage(packageName)!!.addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP), PendingIntent.FLAG_IMMUTABLE)

    private fun notification(d: Downloads.Dl?, fraction: Float, indeterminate: Boolean = false): Notification =
        Notification.Builder(this, CHANNEL)
            .setSmallIcon(CoreR.drawable.ic_notif)
            .setContentTitle(d?.title ?: getString(R.string.dl_channel))
            .apply {
                if (d != null) setContentText(getString(if (d.light) R.string.dl_converting else R.string.dl_copying, (fraction * 100).toInt()))
                val waiting = Downloads.list.value.count { it.state == Downloads.State.WAITING }
                if (waiting > 0) setSubText(resources.getQuantityString(R.plurals.dl_waiting, waiting, waiting))
            }
            .setProgress(100, (fraction * 100).toInt(), indeterminate)
            .setContentIntent(openApp())
            .setOngoing(true).setOnlyAlertOnce(true)
            .setCategory(Notification.CATEGORY_PROGRESS)
            .build()

    private fun notify(d: Downloads.Dl, fraction: Float) = nm.notify(ID, notification(d, fraction))

    /** « Prêt à regarder sans réseau » : une notification à part, qui reste. */
    private fun done(d: Downloads.Dl) = nm.notify(d.source.hashCode(), Notification.Builder(this, CHANNEL)
        .setSmallIcon(CoreR.drawable.ic_notif)
        .setContentTitle(d.title).setContentText(getString(R.string.dl_ready))
        .setContentIntent(openApp()).setAutoCancel(true).build())

    companion object {
        private const val TAG = "TvCastDownload"
        private const val CHANNEL = "downloads"
        private const val ID = 7301
        /** Raisons d'un échec (traduites par l'écran). */
        const val WHY_SPACE = "space"
        const val WHY_NETWORK = "network"
        const val WHY_LIGHT = "light"

        /** Le téléphone sait-il fabriquer du H.265 par sa puce (deux fois plus petit que le H.264 à qualité égale) ? */
        fun hasHevcEncoder(): Boolean = runCatching {
            MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos.any { c ->
                c.isEncoder && c.supportedTypes.any { it.equals(MimeTypes.VIDEO_H265, true) } && (Build.VERSION.SDK_INT < 29 || c.isHardwareAccelerated)
            }
        }.getOrDefault(false)

        /** Lance (ou réveille) les téléchargements en attente. */
        fun kick(ctx: Context) {
            if (Downloads.list.value.none { it.state == Downloads.State.WAITING }) return
            runCatching { ctx.startForegroundService(Intent(ctx, DownloadService::class.java)) }
                .onFailure { Log.w(TAG, "démarrage impossible : ${it.message}") }
        }
    }
}
