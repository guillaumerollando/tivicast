package com.rollandostudio.universaltvcast.cast

import android.content.Context
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.mediarouter.media.MediaRouteSelector
import androidx.mediarouter.media.MediaRouter
import com.google.android.gms.cast.CastDevice
import com.google.android.gms.cast.CastMediaControlIntent
import com.google.android.gms.cast.HlsSegmentFormat
import com.google.android.gms.cast.HlsVideoSegmentFormat
import com.google.android.gms.cast.MediaInfo
import com.google.android.gms.cast.MediaLoadRequestData
import com.google.android.gms.cast.MediaMetadata
import com.google.android.gms.cast.MediaSeekOptions
import com.google.android.gms.cast.MediaStatus
import com.google.android.gms.cast.MediaTrack
import com.google.android.gms.cast.framework.CastContext
import com.google.android.gms.cast.framework.CastSession
import com.google.android.gms.cast.framework.SessionManagerListener
import com.google.android.gms.cast.framework.media.RemoteMediaClient
import com.google.android.gms.common.api.PendingResult
import com.google.android.gms.common.images.WebImage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import com.rollandostudio.universaltvcast.dlna.Renderer
import com.rollandostudio.universaltvcast.dlna.TvBusy
import com.rollandostudio.universaltvcast.dlna.TvError
import java.io.IOException
import java.util.concurrent.Executors
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * Google Cast : découverte des appareils (MediaRouter) et pilotage du lecteur standard de Google.
 * Le lecteur Cast affiche nativement une piste de sous-titres WebVTT envoyée à côté de la vidéo.
 * Toutes les commandes passent par le fil principal (exigence du SDK Cast).
 * CastContext et MediaRouter sont créés avec le contexte de l'application : rien ne retient un écran.
 */
@android.annotation.SuppressLint("StaticFieldLeak")
object CastControl {
    private const val TAG = "TvCastCast"
    private val main = Handler(Looper.getMainLooper())
    private var context: CastContext? = null
    private var router: MediaRouter? = null
    var onDevices: ((List<Renderer>) -> Unit)? = null

    private val selector: MediaRouteSelector by lazy {
        MediaRouteSelector.Builder()
            .addControlCategory(CastMediaControlIntent.categoryForCast(CastMediaControlIntent.DEFAULT_MEDIA_RECEIVER_APPLICATION_ID))
            .build()
    }

    private val callback = object : MediaRouter.Callback() {
        override fun onRouteAdded(r: MediaRouter, route: MediaRouter.RouteInfo) = publish()
        override fun onRouteRemoved(r: MediaRouter, route: MediaRouter.RouteInfo) = publish()
        override fun onRouteChanged(r: MediaRouter, route: MediaRouter.RouteInfo) = publish()
    }

    /** Coupures de la liaison Cast, avec leur raison, dans le journal de l'ambiance (sinon rien ne dit pourquoi ça s'arrête). */
    private val journal = object : SessionManagerListener<CastSession> {
        override fun onSessionSuspended(s: CastSession, reason: Int) = AmbLog.add("Cast : liaison coupée un instant (raison $reason)")
        override fun onSessionResumed(s: CastSession, wasSuspended: Boolean) = AmbLog.add("Cast : liaison revenue")
        override fun onSessionResumeFailed(s: CastSession, err: Int) = AmbLog.add("Cast : liaison pas revenue (code $err)")
        override fun onSessionEnded(s: CastSession, err: Int) = AmbLog.add("Cast : session finie (code $err)")
        override fun onSessionStartFailed(s: CastSession, err: Int) {}
        override fun onSessionStarted(s: CastSession, id: String) {}
        override fun onSessionStarting(s: CastSession) {}
        override fun onSessionEnding(s: CastSession) {}
        override fun onSessionResuming(s: CastSession, id: String) {}
    }

    private val link = CastLink()

    fun init(app: Context) {
        main.post {
            if (router != null) return@post
            runCatching {
                router = MediaRouter.getInstance(app)
                CastContext.getSharedInstance(app, Executors.newSingleThreadExecutor())
                    .addOnSuccessListener { context = it; it.sessionManager.addSessionManagerListener(journal, CastSession::class.java) }
                    .addOnFailureListener { Log.i(TAG, "Cast indisponible : ${it.message}") }
            }.onFailure { Log.i(TAG, "Cast indisponible : ${it.message}") }
        }
    }

    /** Lance (ou ralentit) la recherche des appareils Cast. */
    fun scan(active: Boolean) {
        main.post {
            val r = router ?: return@post
            r.removeCallback(callback)
            r.addCallback(selector, callback,
                if (active) MediaRouter.CALLBACK_FLAG_PERFORM_ACTIVE_SCAN else MediaRouter.CALLBACK_FLAG_REQUEST_DISCOVERY)
            publish()
        }
    }

    private fun cleanName(n: String) = n.replace("undefined_", "").trim().ifEmpty { n }

    private fun publish() {
        val r = router ?: return
        val list = r.routes
            .filter { !it.isDefault && it.isEnabled && it.matchesSelector(selector) }
            .map { route ->
                val dev = CastDevice.getFromBundle(route.extras)
                Renderer(
                    name = cleanName(route.name),
                    udn = "cast:" + (dev?.deviceId ?: route.id),
                    avUrl = "", avType = "", rcUrl = null, rcType = null,
                    manufacturer = "Google Cast", model = dev?.modelName?.let(::cleanName),
                    location = dev?.inetAddress?.hostAddress?.let { "cast://$it" } ?: "",
                    cast = true, routeId = route.id,
                )
            }
        Log.i(TAG, "appareils Cast : ${list.joinToString { it.name + " (" + it.host + ")" }.ifEmpty { "aucun" }}")
        onDevices?.invoke(list)
    }

    private fun session(): CastSession? = context?.sessionManager?.currentCastSession?.takeIf { it.isConnected }

    /** Se connecte à l'appareil (ouvre le lecteur Cast sur la télé). */
    private suspend fun connect(r: Renderer): CastSession = withContext(Dispatchers.Main) {
        val ctx = context ?: throw IOException("Google Cast indisponible sur ce téléphone")
        val rt = router ?: throw IOException("Google Cast indisponible")
        val wanted = r.udn.removePrefix("cast:")
        session()?.let { s -> if (s.castDevice?.deviceId == wanted) return@withContext s }
        val route = rt.routes.firstOrNull { it.id == r.routeId } ?: throw TvBusy(IOException("appareil Cast introuvable"))
        Log.i(TAG, "connexion à ${r.name}…")
        // Une Philips met parfois plus de 12 s à ouvrir son lecteur Cast la première fois. Délai dépassé : une vraie
        // erreur (le DLNA prend le relais), pas une annulation, qui arrêtait la commande sans rien dire.
        withTimeoutOrNull(20_000) {
            suspendCancellableCoroutine<CastSession> { cont ->
                val sm = ctx.sessionManager
                val l = object : SessionManagerListener<CastSession> {
                    fun done(s: CastSession?, err: Int?) {
                        sm.removeSessionManagerListener(this, CastSession::class.java)
                        if (!cont.isActive) return
                        if (s != null) cont.resume(s) else cont.resumeWithException(TvError("Cast $err"))
                    }
                    override fun onSessionStarted(s: CastSession, id: String) = done(s, null)
                    override fun onSessionResumed(s: CastSession, wasSuspended: Boolean) = done(s, null)
                    override fun onSessionStartFailed(s: CastSession, err: Int) = done(null, err)
                    override fun onSessionResumeFailed(s: CastSession, err: Int) = done(null, err)
                    override fun onSessionStarting(s: CastSession) {}
                    override fun onSessionEnding(s: CastSession) {}
                    override fun onSessionEnded(s: CastSession, err: Int) {}
                    override fun onSessionResuming(s: CastSession, id: String) {}
                    override fun onSessionSuspended(s: CastSession, reason: Int) {}
                }
                sm.addSessionManagerListener(l, CastSession::class.java)
                rt.selectRoute(route)
                cont.invokeOnCancellation { main.post { sm.removeSessionManagerListener(l, CastSession::class.java) } }
            }
        } ?: throw TvBusy(IOException("connexion Cast trop longue"))
    }

    /** Ouvre la connexion Cast à l'avance (pendant que le flux se prépare). */
    suspend fun prepare(r: Renderer) { withContext(Dispatchers.Main) { connect(r) } }

    private suspend fun client(r: Renderer): RemoteMediaClient =
        (connect(r).remoteMediaClient ?: throw TvBusy(IOException("lecteur Cast indisponible"))).also(::watch)

    /** Appelé dès que la vidéo arrive à sa fin (pas sur une erreur ni un remplacement). */
    var onFinished: (() -> Unit)? = null
    private var watched: RemoteMediaClient? = null
    private val statusCallback = object : RemoteMediaClient.Callback() {
        override fun onStatusUpdated() {
            val st = watched?.mediaStatus ?: return
            if (st.playerState == MediaStatus.PLAYER_STATE_IDLE && st.idleReason == MediaStatus.IDLE_REASON_FINISHED) {
                Log.i(TAG, "fin de la vidéo")
                onFinished?.invoke()
            }
        }
    }

    private fun watch(c: RemoteMediaClient) {
        if (watched === c) return
        runCatching { watched?.unregisterCallback(statusCallback) }
        watched = c
        c.registerCallback(statusCallback)
    }

    /** Réponse de la télé à une commande ; sans réponse au bout de 20 s, une erreur (plus d'attente sans fin). */
    private suspend fun PendingResult<RemoteMediaClient.MediaChannelResult>.awaitOk(what: String): Unit =
        withTimeoutOrNull(20_000) {
            suspendCancellableCoroutine<Unit> { c ->
                setResultCallback { res ->
                    if (!c.isActive) return@setResultCallback
                    if (res.status.isSuccess) c.resume(Unit)
                    else c.resumeWithException(TvError("Cast $what ${res.status.statusCode}"))
                }
            }
        } ?: throw TvError("Cast $what : pas de réponse")

    data class Sub(val url: String, val name: String, val lang: String?)

    /** Envoie la vidéo au lecteur Cast, avec titre, affiche et piste de sous-titres. */
    suspend fun load(r: Renderer, url: String, mime: String, title: String, poster: String?, sub: Sub?, startSec: Double, live: Boolean, autoplay: Boolean = true, hlsFormat: Char = 'A') =
        withContext(Dispatchers.Main) {
            val c = client(r)
            val md = MediaMetadata(MediaMetadata.MEDIA_TYPE_MOVIE).apply {
                putString(MediaMetadata.KEY_TITLE, title)
                poster?.let { addImage(WebImage(Uri.parse(it))) }
            }
            val tracks = sub?.let {
                listOf(
                    MediaTrack.Builder(1, MediaTrack.TYPE_TEXT)
                        .setSubtype(MediaTrack.SUBTYPE_SUBTITLES)
                        .setContentId(it.url)
                        .setContentType("text/vtt")
                        .setName(it.name)
                        .apply { it.lang?.let { l -> setLanguage(l) } }
                        .build()
                )
            }.orEmpty()
            val info = MediaInfo.Builder(url)
                .setContentUrl(url)
                .setStreamType(if (live) MediaInfo.STREAM_TYPE_LIVE else MediaInfo.STREAM_TYPE_BUFFERED)
                .setContentType(mime)
                .setMetadata(md)
                .setMediaTracks(tracks)
                // Ambiance en MP4 fragmenté (B) ou son à part (C) : le format dit au lecteur Cast (sans quoi son lecteur
                // par défaut refuse le MP4 fragmenté). A : rien (MPEG-TS, deviné).
                .apply {
                    when (hlsFormat) {
                        'B' -> { setHlsSegmentFormat(HlsSegmentFormat.FMP4); setHlsVideoSegmentFormat(HlsVideoSegmentFormat.FMP4) }
                        'C' -> { setHlsSegmentFormat(HlsSegmentFormat.AAC); setHlsVideoSegmentFormat(HlsVideoSegmentFormat.MPEG2_TS) }
                    }
                }
                .build()
            val req = MediaLoadRequestData.Builder()
                .setMediaInfo(info)
                .setAutoplay(autoplay)
                .setCurrentTime((startSec * 1000).toLong())
                .apply { if (tracks.isNotEmpty()) setActiveTrackIds(longArrayOf(1)) }
                .build()
            Log.i(TAG, "chargement $mime sous-titres=${sub != null} départ=${startSec.toInt()} s")
            c.load(req).awaitOk("chargement")
        }

    /** Affiche une photo avec le lecteur Cast. */
    suspend fun loadPhoto(r: Renderer, url: String, title: String) = withContext(Dispatchers.Main) {
        val c = client(r)
        val md = MediaMetadata(MediaMetadata.MEDIA_TYPE_PHOTO).apply { putString(MediaMetadata.KEY_TITLE, title) }
        val info = MediaInfo.Builder(url).setContentUrl(url).setStreamType(MediaInfo.STREAM_TYPE_NONE)
            .setContentType("image/jpeg").setMetadata(md).build()
        c.load(MediaLoadRequestData.Builder().setMediaInfo(info).setAutoplay(true).build()).awaitOk("photo")
    }

    suspend fun play(r: Renderer) = withContext(Dispatchers.Main) { client(r).play().awaitOk("lecture") }
    suspend fun pause(r: Renderer) = withContext(Dispatchers.Main) { client(r).pause().awaitOk("pause") }
    suspend fun stop(r: Renderer) = withContext(Dispatchers.Main) { runCatching { session()?.remoteMediaClient?.stop() } }

    suspend fun seek(r: Renderer, sec: Double) = withContext(Dispatchers.Main) {
        client(r).seek(MediaSeekOptions.Builder().setPosition((sec * 1000).toLong()).build()).awaitOk("déplacement")
    }

    /** Position (s), durée (s) et état au format des télés DLNA (PLAYING, PAUSED_PLAYBACK, TRANSITIONING, STOPPED). */
    suspend fun snapshot(): Triple<Double, Double, String?> = withContext(Dispatchers.Main) {
        // « CLOSED » : le lecteur Cast a été fermé sur la télé (session finie) ; « QUIT » : lecture arrêtée par
        // quelqu'un (télécommande, autre appli). Dans les deux cas, ce n'est pas une panne : on ne relance pas.
        // Liaison coupée un instant (Wi-Fi) : la télé lit toujours et le téléphone se rebranche seul, ce n'est pas une fermeture.
        val c = session()?.remoteMediaClient
        if (c == null) {
            val s = context?.sessionManager?.currentCastSession
            return@withContext link.lost(s != null && (s.isSuspended || s.isResuming || s.isConnecting), System.currentTimeMillis())
        }
        val reason = c.mediaStatus?.idleReason
        val quit = reason == MediaStatus.IDLE_REASON_CANCELED || reason == MediaStatus.IDLE_REASON_INTERRUPTED
        val st = when (c.playerState) {
            MediaStatus.PLAYER_STATE_IDLE -> if (quit) "QUIT" else "STOPPED"
            MediaStatus.PLAYER_STATE_PLAYING -> "PLAYING"
            MediaStatus.PLAYER_STATE_PAUSED -> "PAUSED_PLAYBACK"
            MediaStatus.PLAYER_STATE_BUFFERING, MediaStatus.PLAYER_STATE_LOADING -> "TRANSITIONING"
            else -> null
        }
        link.seen(c.approximateStreamPosition / 1000.0, c.streamDuration.coerceAtLeast(0) / 1000.0, st)
    }

    /**
     * Ce que le lecteur Cast de la télé dit de la lecture : état, raison d'arrêt, pistes trouvées (image, son),
     * piste active, volume et muet. Pour le journal de l'ambiance (comprendre une télé qu'on ne peut pas essayer).
     */
    suspend fun describe(): String = withContext(Dispatchers.Main) {
        val s = session() ?: return@withContext "pas de session Cast"
        val st = s.remoteMediaClient?.mediaStatus ?: return@withContext "session sans état de lecture"
        val tracks = st.mediaInfo?.mediaTracks.orEmpty().joinToString { t ->
            val type = when (t.type) { MediaTrack.TYPE_AUDIO -> "son"; MediaTrack.TYPE_VIDEO -> "image"; MediaTrack.TYPE_TEXT -> "texte"; else -> "?" }
            "$type#${t.id}${t.contentType?.let { " $it" } ?: ""}"
        }.ifEmpty { "aucune annoncée" }
        "état ${st.playerState} raison ${st.idleReason} position ${st.streamPosition / 1000}s pistes [$tracks] actives ${st.activeTrackIds?.joinToString() ?: "-"}" +
            " volume flux ${"%.2f".format(st.streamVolume)} muet ${st.isMute} volume télé ${"%.2f".format(s.volume)} muet télé ${s.isMute}"
    }

    /** Erreur de lecture signalée par le lecteur Cast (format refusé…), sinon null. */
    suspend fun lastError(): Int? = withContext(Dispatchers.Main) {
        val s = session()?.remoteMediaClient?.mediaStatus ?: return@withContext null
        if (s.playerState == MediaStatus.PLAYER_STATE_IDLE && s.idleReason == MediaStatus.IDLE_REASON_ERROR) s.idleReason else null
    }

    suspend fun volume(): Int = withContext(Dispatchers.Main) { ((session()?.volume ?: 0.0) * 100).toInt() }
    suspend fun setVolume(v: Int) = withContext(Dispatchers.Main) { runCatching { session()?.volume = v / 100.0 } }

    /** Ferme le lecteur Cast sur la télé et libère l'appareil. */
    fun disconnect() {
        main.post { runCatching { context?.sessionManager?.endCurrentSession(true) } }
    }
}
