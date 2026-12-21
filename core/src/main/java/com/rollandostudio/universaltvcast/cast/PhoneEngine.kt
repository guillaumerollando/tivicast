package com.rollandostudio.universaltvcast.cast

import android.content.Context
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.webkit.WebSettings
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.hls.HlsMediaSource
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.MergingMediaSource
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import com.rollandostudio.universaltvcast.proxy.Voices
import java.io.File

/**
 * Lecture sur le téléphone, dans l'écran de lecture de l'appli (même écran, mêmes commandes que pour la télé).
 * Un seul lecteur pour toute l'appli ; l'écran l'affiche dans son cadre, ou en plein écran en paysage.
 *
 * Vidéo : lue à sa source (en-têtes du site, son séparé, sous-titres choisis dans l'appli).
 * Direct : lu depuis l'enregistrement du téléphone (le relais), comme la télé : pause et retour en arrière marchent
 * pareil, même sur les chaînes qui ne gardent qu'une minute en ligne.
 */
@OptIn(UnstableApi::class)
object PhoneEngine {
    private const val OWN_SUBS = "tvcast-subs"
    /** Ce que l'écran de lecture a besoin de savoir, à chaque instant. */
    data class Status(val phase: Phase, val position: Double, val duration: Double, val ended: Boolean, val error: Boolean)

    private val main = Handler(Looper.getMainLooper())
    private val _player = kotlinx.coroutines.flow.MutableStateFlow<ExoPlayer?>(null)
    /** Le lecteur en cours (l'écran l'affiche) ; null quand rien ne joue sur le téléphone. */
    val playerFlow: kotlinx.coroutines.flow.StateFlow<ExoPlayer?> = _player

    /** Proportions de l'image (largeur / hauteur), pour la petite fenêtre « image dans l'image ». */
    val aspect: Float get() = player?.videoSize?.let { if (it.width > 0 && it.height > 0) it.width * it.pixelWidthHeightRatio / it.height else null } ?: (16f / 9f)
    private val player: ExoPlayer? get() = _player.value
    /** Couleur dominante de l'image en cours (ARGB), pour la lueur de l'écran de lecture ; null : aucune. */
    val glow = kotlinx.coroutines.flow.MutableStateFlow<Int?>(null)

    /** Dernier état connu (lisible de n'importe quel fil). */
    @Volatile var last: Status? = null
        private set
    @Volatile var onStatus: ((Status) -> Unit)? = null
    /** Voix trouvées par le lecteur lui-même (nom, langue), pour les formats que l'appli ne lit pas à l'ouverture. */
    @Volatile var onAudioTracks: ((List<Pair<String, String?>>) -> Unit)? = null
    private var ended = false
    private var error = false

    private val ticker = object : Runnable {
        override fun run() { report(); main.postDelayed(this, 500) }
    }

    /** Lance la lecture (remplace ce qui jouait). `liveUrl` : flux continu du relais, pour un direct. */
    fun play(ctx: Context, m: Media, startSec: Double, subtitle: ByteArray?, hls: Boolean, liveUrl: String?) = main.post {
        val p = player ?: build(ctx).also { _player.value = it }
        wantedAudio = null
        p.trackSelectionParameters = p.trackSelectionParameters.buildUpon().clearOverridesOfType(C.TRACK_TYPE_AUDIO)
            .clearOverridesOfType(C.TRACK_TYPE_TEXT).setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false).build()
        textTracks.value = emptyList(); textSelected.value = -1
        // La même vidéo relancée (retour en arrière, autre voix) garde la piste choisie ; un sous-titre de l'appli la remplace.
        if (m.url != textFor || subtitle != null) wantedText = null
        textFor = m.url
        // Sous-titres choisis par l'appli (carte « Sous-titres ») : le lecteur n'affiche que ceux-là, jamais d'autres
        // pistes de la vidéo de lui-même (DASH, HLS : il prenait la langue du téléphone).
        appSubs = m.subs.isNotEmpty() || subtitle != null
        appSubtitle = subtitle != null
        ended = false
        error = false
        val ua = m.headers.entries.firstOrNull { it.key.equals("User-Agent", true) }?.value
            ?: runCatching { WebSettings.getDefaultUserAgent(ctx) }.getOrNull()
        val http = DefaultHttpDataSource.Factory()
            .setAllowCrossProtocolRedirects(true)
            .setDefaultRequestProperties(if (liveUrl != null) emptyMap() else m.headers.filterKeys { !it.equals("User-Agent", true) })
            .apply { if (ua != null && liveUrl == null) setUserAgent(ua) }
        val data = DefaultDataSource.Factory(ctx, http)
        val source: MediaSource = if (liveUrl != null) {
            // Flux continu (TS ou MP4 fragmenté) servi par le téléphone lui-même.
            ProgressiveMediaSource.Factory(data).createMediaSource(MediaItem.fromUri(liveUrl))
        } else {
            val subs = subtitle?.let { bytes ->
                val f = File(ctx.cacheDir, "phone_subtitles.srt").apply { writeBytes(bytes) }
                listOf(MediaItem.SubtitleConfiguration.Builder(Uri.fromFile(f)).setId(OWN_SUBS)
                    .setMimeType(MimeTypes.APPLICATION_SUBRIP).setSelectionFlags(C.SELECTION_FLAG_DEFAULT).build())
            }.orEmpty()
            val item = MediaItem.Builder().setUri(m.url).setSubtitleConfigurations(subs)
                .apply {
                    // DASH : le lecteur du téléphone le lit directement (module DASH de Media3).
                    val dash = m.mime?.contains("dash", true) == true || m.url.substringBefore('?').endsWith(".mpd", true)
                    if (dash) setMimeType(MimeTypes.APPLICATION_MPD) else if (hls) setMimeType(MimeTypes.APPLICATION_M3U8)
                }.build()
            var s: MediaSource = DefaultMediaSourceFactory(data).createMediaSource(item)
            // Image et son servis à part (certains sites) : joués ensemble.
            m.audioUrl?.let { a ->
                s = MergingMediaSource(true, s, HlsMediaSource.Factory(data).createMediaSource(
                    MediaItem.Builder().setUri(a).setMimeType(MimeTypes.APPLICATION_M3U8).build()))
            }
            s
        }
        p.setMediaSource(source)
        if (liveUrl == null && startSec > 1) p.seekTo((startSec * 1000).toLong())
        p.playWhenReady = true
        p.prepare()
        main.removeCallbacks(ticker)
        main.post(ticker)
    }

    private fun build(ctx: Context): ExoPlayer = ExoPlayer.Builder(ctx.applicationContext)
        .setSeekBackIncrementMs(10_000)
        .setSeekForwardIncrementMs(10_000)
        .setAudioAttributes(AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MOVIE).build(), true)
        .setHandleAudioBecomingNoisy(true)
        .build().apply {
            trackSelectionParameters = trackSelectionParameters.buildUpon()
                .setPreferredTextLanguage(java.util.Locale.getDefault().language).build()
            addListener(object : Player.Listener {
                override fun onPlaybackStateChanged(state: Int) { if (state == Player.STATE_ENDED) ended = true; report() }
                override fun onIsPlayingChanged(isPlaying: Boolean) = report()
                override fun onTracksChanged(tracks: androidx.media3.common.Tracks) { applyAudio(); readTextTracks(); reportAudio(tracks) }
                // Pour comprendre un « problème de son » : qui a interrompu la lecture, et le volume.
                override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
                    if (reason == Player.PLAY_WHEN_READY_CHANGE_REASON_AUDIO_FOCUS_LOSS || reason == Player.PLAY_WHEN_READY_CHANGE_REASON_AUDIO_BECOMING_NOISY)
                        android.util.Log.w("TvCastPhone", "lecture interrompue par le système (raison $reason : son pris par une autre appli ou casque débranché)")
                    report()
                }
                override fun onVolumeChanged(volume: Float) { android.util.Log.i("TvCastPhone", "volume du lecteur : $volume") }
                override fun onAudioSessionIdChanged(audioSessionId: Int) { android.util.Log.i("TvCastPhone", "session audio $audioSessionId") }
                override fun onPlayerError(e: PlaybackException) {
                    android.util.Log.w("TvCastPhone", "lecture impossible : ${e.errorCodeName}", e)
                    error = true
                    report()
                }
            })
        }

    private fun report() {
        val p = player ?: return
        val phase = when {
            error -> Phase.STOPPED
            p.playbackState == Player.STATE_ENDED -> Phase.STOPPED
            p.playbackState == Player.STATE_BUFFERING -> if (p.playWhenReady) Phase.BUFFERING else Phase.PAUSED
            p.playbackState == Player.STATE_READY -> if (p.playWhenReady) Phase.PLAYING else Phase.PAUSED
            else -> Phase.IDLE
        }
        val dur = p.duration.takeIf { it != C.TIME_UNSET && it > 0 }?.div(1000.0) ?: 0.0
        val st = Status(phase, p.currentPosition / 1000.0, dur, ended, error)
        last = st
        onStatus?.invoke(st)
    }

    /** Sous-titres intégrés à la vidéo (MKV, MP4) que le téléphone sait afficher ; ceux de l'appli n'y sont pas. */
    data class TextTrack(val label: String?, val lang: String?)
    val textTracks = kotlinx.coroutines.flow.MutableStateFlow<List<TextTrack>>(emptyList())
    /** Piste intégrée affichée sur le téléphone : son rang dans [textTracks], ou -1 (aucune, ou un sous-titre de l'appli). */
    val textSelected = kotlinx.coroutines.flow.MutableStateFlow(-1)

    @Volatile private var appSubs = false
    @Volatile private var appSubtitle = false

    /** Piste intégrée choisie par l'utilisateur ([textTracks]), -1 : aucune, null : pas encore choisi. Et sa vidéo. */
    @Volatile private var wantedText: Int? = null
    @Volatile private var textFor: String? = null

    private fun isOwn(f: androidx.media3.common.Format) = f.id?.contains(OWN_SUBS) == true

    /** Les pistes de sous-titres du lecteur, celle de l'appli ([own]) ou celles de la vidéo. */
    private fun texts(p: ExoPlayer, own: Boolean) = p.currentTracks.groups.filter { it.type == C.TRACK_TYPE_TEXT }
        .flatMap { g -> (0 until g.length).filter { g.isTrackSupported(it) && isOwn(g.getTrackFormat(it)) == own }.map { g to it } }

    private fun readTextTracks() {
        val p = player ?: return
        val inside = texts(p, own = false)
        applyText(p, inside)
        textTracks.value = inside.map { (g, i) -> g.getTrackFormat(i).let { TextTrack(it.label, it.language) } }
        textSelected.value = wantedText?.takeIf { it < inside.size } ?: if (appSubs) -1 else inside.indexOfFirst { (g, i) -> g.isTrackSelected(i) }
    }

    /** Le choix de l'utilisateur d'abord, puis le sous-titre de l'appli ; sans l'un ni l'autre, le lecteur suit la langue du téléphone. */
    private fun applyText(p: ExoPlayer, inside: List<Pair<androidx.media3.common.Tracks.Group, Int>>) {
        val want = wantedText
        val track = when {
            want != null -> inside.getOrNull(want)
            appSubtitle -> texts(p, own = true).firstOrNull()
            else -> null
        }
        if (track == null && want == null && !appSubs) return
        val b = p.trackSelectionParameters.buildUpon().setTrackTypeDisabled(C.TRACK_TYPE_TEXT, track == null)
        if (track != null) b.setOverrideForType(androidx.media3.common.TrackSelectionOverride(track.first.mediaTrackGroup, track.second))
        val next = b.build()
        if (next != p.trackSelectionParameters) p.trackSelectionParameters = next
    }

    /** Choisit la piste de sous-titres intégrée [index] sur le téléphone, ou aucune (-1). */
    fun selectText(index: Int) = main.post {
        wantedText = index
        val p = player ?: return@post
        applyText(p, texts(p, own = false))
        textSelected.value = index
    }

    private fun reportAudio(tracks: androidx.media3.common.Tracks) {
        val list = tracks.groups.filter { it.type == C.TRACK_TYPE_AUDIO }.flatMap { g ->
            (0 until g.length).filter { g.isTrackSupported(it) }.map { g.getTrackFormat(it) }
        }.map { f -> (f.label ?: Voices.langName(f.language) ?: "?") to f.language }
        if (list.size >= 2) onAudioTracks?.invoke(list)
    }

    /** Piste son voulue (nom, langue, rang parmi les voix) : appliquée dès que le lecteur connaît les pistes. */
    @Volatile private var wantedAudio: Triple<String, String?, Int>? = null

    fun selectAudio(name: String, lang: String?, index: Int = -1) = main.post { wantedAudio = Triple(name, lang, index); applyAudio() }

    private fun iso3(l: String?) = l?.let { runCatching { java.util.Locale.forLanguageTag(it).isO3Language }.getOrNull()?.ifEmpty { it } ?: it }

    private fun applyAudio() {
        val p = player ?: return
        val (name, lang, index) = wantedAudio ?: return
        val all = p.currentTracks.groups.filter { it.type == C.TRACK_TYPE_AUDIO }.flatMap { g -> (0 until g.length).map { g to it } }
        val sameLang = all.filter { (g, i) -> lang != null && iso3(g.getTrackFormat(i).language) == iso3(lang) }
        val pick = all.firstOrNull { (g, i) -> g.getTrackFormat(i).label == name }
            ?: sameLang.singleOrNull()
            ?: all.getOrNull(index)
            ?: sameLang.firstOrNull()
            ?: return
        p.trackSelectionParameters = p.trackSelectionParameters.buildUpon()
            .setOverrideForType(androidx.media3.common.TrackSelectionOverride(pick.first.mediaTrackGroup, pick.second)).build()
        android.util.Log.i("TvCastPhone", "voix choisie : ${pick.first.getTrackFormat(pick.second).label ?: pick.first.getTrackFormat(pick.second).language}")
    }

    fun pause() = main.post { player?.pause() }
    fun resume() = main.post { player?.play() }
    fun seekTo(sec: Double) = main.post { player?.seekTo((sec * 1000).toLong()) }

    /** Position de la vidéo (secondes), d'après le dernier état connu. */
    val position: Double get() = last?.position ?: 0.0

    /** Arrête et libère le lecteur (on repasse sur la télé, ou on arrête). */
    fun stop() = main.post {
        main.removeCallbacks(ticker)
        player?.release()
        _player.value = null
        last = null
    }
}
