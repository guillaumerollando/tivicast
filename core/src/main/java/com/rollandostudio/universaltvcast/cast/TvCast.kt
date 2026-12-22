package com.rollandostudio.universaltvcast.cast

import android.content.Context
import android.net.Uri
import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import com.rollandostudio.universaltvcast.core.R
import com.rollandostudio.universaltvcast.data.Channels
import com.rollandostudio.universaltvcast.data.IptvStore
import com.rollandostudio.universaltvcast.Engine
import com.rollandostudio.universaltvcast.data.Library
import com.rollandostudio.universaltvcast.data.Resume
import com.rollandostudio.universaltvcast.data.Power
import com.rollandostudio.universaltvcast.dlna.Dlna
import com.rollandostudio.universaltvcast.dlna.Renderer
import com.rollandostudio.universaltvcast.dlna.TvBusy
import com.rollandostudio.universaltvcast.dlna.TvError
import com.rollandostudio.universaltvcast.net.Http
import com.rollandostudio.universaltvcast.net.HttpError
import com.rollandostudio.universaltvcast.net.Mime
import com.rollandostudio.universaltvcast.net.Net
import com.rollandostudio.universaltvcast.net.Streams
import com.rollandostudio.universaltvcast.pc.Pc
import com.rollandostudio.universaltvcast.pc.PcError
import com.rollandostudio.universaltvcast.proxy.Dash
import com.rollandostudio.universaltvcast.proxy.Hls
import com.rollandostudio.universaltvcast.proxy.ProxyServer
import com.rollandostudio.universaltvcast.proxy.Subtitles
import com.rollandostudio.universaltvcast.subs.SubtitleFinder
import java.io.IOException
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.concurrent.Executors

/**
 * Le nom du fichier dit-il quel film ou épisode c'est ? Non pour un nom générique (« index.m3u8 ») ou un identifiant
 * technique (« 130430-001-A ») : chercher un film à ce nom en trouverait un au hasard.
 */
internal fun identifiable(name: String): Boolean {
    val base = name.substringAfterLast('/').substringBeforeLast('.').lowercase()
    if (base in GENERIC_NAMES) return false
    // Identifiant technique : rien que des chiffres, tirets et soulignés, ou presque pas de lettres. Avant : « 5 chiffres
    // ou plus », ce qui écartait tous les vrais noms de Stremio (« Dune.2021.1080p.WEBRip.x264 » : 11 chiffres) — plus
    // d'affiche ni de vrai titre pour eux.
    val letters = base.count { it.isLetter() }
    val digits = base.count { it.isDigit() }
    return !(letters < 3 && digits >= 5) && base.isNotBlank()
}

private val GENERIC_NAMES = setOf(
    "index", "master", "playlist", "manifest", "stream", "video", "chunklist", "main", "live", "prog_index",
    "media", "mono", "output", "file", "default", "hls", "play", "embed", "dash", "mpd", "stream_dash", "manifest_dash",
    // Mots qui ne désignent aucun film : sans ça, « film.mp4 » était pris pour un vrai film (affiche comprise).
    "film", "movie", "movies", "episode", "ep", "clip", "sample", "test", "trailer", "bande-annonce", "vod",
    "watch", "player", "source", "download", "telechargement", "fichier", "sans titre", "untitled", "new",
)

/**
 * Le chef d'orchestre : choix de la télé, préparation de la vidéo, commandes de lecture.
 * [app] est le contexte de l'application (pas d'un écran) : le garder ici ne retient aucune activité.
 */
@android.annotation.SuppressLint("StaticFieldLeak")
object TvCast {
    internal lateinit var app: Context
    internal val cmd = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
    internal val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    internal val _state = MutableStateFlow(CastState())
    val state: StateFlow<CastState> = _state

    internal val proxy by lazy { ProxyServer(app) }
    // État de la vidéo en cours : écrit par le fil des commandes, lu par le suivi de la télé (autre fil), d'où @Volatile.
    @Volatile private var remoteId: String? = null
    @Volatile private var hlsDuration = 0.0
    @Volatile private var fmp4 = false
    /** La vidéo est un manifeste DASH (envoyé à la télé en flux continu). */
    @Volatile private var dash = false
    @Volatile private var startOffset = 0.0
    @Volatile private var castTime = 0L
    @Volatile private var subVersion = 0
    internal var pollJob: Job? = null
    /**
     * Envoi demandé alors qu'aucune télé n'était trouvée : il part dès qu'elle apparaît, mais seulement dans les
     * 2 minutes. Plus tard, la télé retrouvée (rallumée, revenue sur le Wi-Fi) ne doit pas se lancer toute seule.
     */
    @Volatile private var pendingSince = 0L
    private var pendingCast: Boolean
        get() = pendingSince > 0 && System.currentTimeMillis() - pendingSince < 120_000
        set(v) { pendingSince = if (v) System.currentTimeMillis() else 0L }
    private val sinks = java.util.concurrent.ConcurrentHashMap<String, List<String>>()

    private fun sinksOf(r: Renderer): List<String> =
        sinks.getOrPut(r.udn) { runCatching { Dlna.sinkMimes(r) }.getOrDefault(emptyList()) }

    /**
     * Appli de la télé : tout se lit sur l'appareil lui-même (le lecteur « téléphone » du moteur), on ne cherche
     * jamais d'autre télé. À régler avant [init].
     */
    @Volatile var thisDevice = false

    /**
     * Télé reliée qui a l'appli, choisie comme destination (téléphone) : une vidéo ouverte lui est envoyée directement
     * (elle la lit elle-même) et l'écran de lecture du téléphone la pilote. Pas joignable : l'envoi habituel suit.
     */
    @Volatile var appRemote: AppRemote? = null
    /** Une vidéo passe sur la télé reliée ([appRemote]) : les commandes partent vers elle. */
    @Volatile private var remoteOn: AppRemote? = null
    private var remoteJob: kotlinx.coroutines.Job? = null

    /** Suit la télé reliée chaque seconde ; elle ne lit plus rien ou ne répond plus (3 fois) : fin. */
    private fun followRemote(r: AppRemote) {
        remoteJob?.cancel()
        remoteJob = scope.launch {
            var misses = 0
            var seen = false
            while (remoteOn === r) {
                delay(1000)
                val st = r.status()
                if (st == null) { if (++misses >= 3) break else continue }
                misses = 0
                if (st.active) seen = true
                else if (seen || System.currentTimeMillis() - remoteSince > 15_000) break else continue
                val hold = System.currentTimeMillis() < holdPositionUntil
                _state.update { it.copy(phase = if (st.playing) Phase.PLAYING else Phase.PAUSED, live = st.live,
                    position = if (hold) it.position else st.position, duration = st.duration.takeIf { d -> d > 0 } ?: it.duration,
                    volume = if (st.volume >= 0 && !volumeSending) st.volume else it.volume) }
            }
            // Une lecture du PC que le téléphone ne sait pas lire lui-même : rien à relancer ensuite, l'écran se vide.
            if (remoteOn === r) { remoteOn = null; _state.update { it.copy(phase = Phase.STOPPED, remote = null,
                media = it.media?.takeUnless { m -> m.url.startsWith(com.rollandostudio.universaltvcast.pc.PcRemote.PREFIX) }) } }
        }
    }
    @Volatile private var remoteSince = 0L

    /**
     * Une vidéo lancée ailleurs sur une télé (par l'ordinateur relié) : l'écran de lecture et la mini-barre la montrent et
     * la pilotent par [r], sans rien envoyer à la télé. Rien si ce téléphone lit déjà quelque chose lui-même : on ne coupe
     * pas sa lecture, et on n'envoie pas « Arrêter » à une télé qui lit peut-être celle du PC.
     */
    /** « Regarder sur ce téléphone » possible : faux pendant une lecture du PC que le téléphone ne sait pas lire lui-même. */
    fun canHandOff(): Boolean = remoteOn?.canHandOff ?: true

    /** Le volume de la lecture en cours se règle par l'appli qui la pilote (PC relié) : les touches du téléphone passent par elle. */
    fun remoteHasVolume(): Boolean = remoteOn?.hasVolume == true

    fun showRemote(r: AppRemote, media: Media, offer: RemoteOffer? = null) = exec {
        val s = _state.value
        val mine = remoteOn
        if (mine == r) {
            if (s.media?.title != media.title || s.media?.url != media.url) _state.update { it.copy(media = media, position = media.startSec, duration = 0.0, remote = r.name) }
            if (s.offer != null) _state.update { it.copy(offer = null) }
            return@exec
        }
        if (mine != null || s.active || sending() || thisDevice) {
            // Le téléphone garde sa lecture ; le bandeau propose de rejoindre celle du PC (pas celle déjà écartée).
            if (offer != null && offer.id !in dismissedOffers && s.offer != offer) _state.update { it.copy(offer = offer) }
            return@exec
        }
        _state.update { it.copy(media = media, onPhone = false, phase = Phase.SENDING, position = media.startSec, duration = 0.0,
            notice = null, remote = r.name, offer = null) }
        remoteOn = r; remoteSince = System.currentTimeMillis()
        followRemote(r)
    }

    /** Lectures proposées puis écartées (bandeau fermé) : elles ne reviennent pas, le temps de la session. */
    private val dismissedOffers: MutableSet<String> = java.util.concurrent.ConcurrentHashMap.newKeySet()

    /** La lecture proposée par [r] s'est arrêtée (ou le PC n'est plus suivi) : le bandeau disparaît. */
    fun dropOffer(r: AppRemote) = _state.update { if (it.offer?.remote == r) it.copy(offer = null) else it }

    /** Bandeau fermé : cette lecture-là n'est plus proposée. */
    fun dismissOffer() = _state.update { s -> s.offer?.let { dismissedOffers += it.id }; s.copy(offer = null) }

    /**
     * « Rejoindre la lecture » : le téléphone laisse la sienne (sans rien envoyer à la télé, qui passe peut-être déjà
     * celle du PC ; où il en était reste dans l'historique) et montre celle du PC, pilotée par lui.
     */
    fun joinOffer() = exec {
        val o = _state.value.offer ?: return@exec
        remoteOn?.let { if (it != o.remote) { remoteOn = null; remoteJob?.cancel() } }
        if (_state.value.onPhone) PhoneEngine.stop()
        pendingCast = false
        proxy.stopLive()
        Album.slideJob?.cancel(); seekJob?.cancel(); pollJob?.cancel()
        Album.stopStream()
        CastService.stop(app)
        _state.update { it.copy(media = o.media, onPhone = false, phase = Phase.SENDING, position = o.media.startSec, duration = 0.0,
            notice = null, remote = o.remote.name, offer = null, slides = null, idle = false, live = false, liveBehind = 0.0,
            liveWindow = 0.0, isHls = false, splitAudio = false, subIndex = -1, subDelay = 0.0, embeddedSubs = emptyList(),
            skips = emptyList(), audioTracks = emptyList(), audioIndex = -1) }
        remoteOn = o.remote; remoteSince = System.currentTimeMillis()
        followRemote(o.remote)
    }

    fun init(ctx: Context) {
        if (::app.isInitialized) return
        app = ctx.applicationContext
        if (thisDevice) _state.update { it.copy(onPhone = true) }
        com.rollandostudio.universaltvcast.net.Images.init(app)
        com.rollandostudio.universaltvcast.Engine.init(app)
        Library.init(app)
        com.rollandostudio.universaltvcast.data.IptvStore.init(app)
        com.rollandostudio.universaltvcast.data.Xtream.init(app)
        com.rollandostudio.universaltvcast.data.OpenSources.init(app)
        com.rollandostudio.universaltvcast.data.Epg.init(app)
        com.rollandostudio.universaltvcast.data.Power.init(app)
        com.rollandostudio.universaltvcast.data.Housekeeping.run(app)
        _state.update { it.copy(continuous = Library.continuousHls.value) }
        CastControl.init(app)
        CastControl.onDevices = { list -> castDevices = list; publish(allDevices()) }
        CastControl.onFinished = { onMediaEnded() }
        PhoneEngine.onStatus = { st -> if (_state.value.onPhone) onPhoneStatus(st) }
        // Voix vues par le lecteur du téléphone quand l'appli n'en a pas trouvé à l'ouverture (AVI…) : choix sur le téléphone.
        PhoneEngine.onAudioTracks = { list ->
            if (_state.value.audioTracks.isEmpty()) _state.update { st ->
                val names = mutableMapOf<String, Int>()
                val tracks = list.mapIndexed { i, (n, l) ->
                    val k = (names[n] ?: 0) + 1; names[n] = k
                    Hls.Track(if (k > 1) "$n $k" else n, l, "exo:$i", i == 0)
                }
                st.copy(audioTracks = tracks, audioIndex = 0)
            }
        }
        // Avancement noté toutes les 15 s : « Reprendre » saura ce qui est fini. À l'arrêt et au changement de vidéo,
        // la dernière position connue est notée tout de suite et écrite sur le disque : sinon on perdait jusqu'à 15 s
        // (et tout, juste après une avance rapide). Pas près de la fin : « vu » s'en charge, et le noter l'effacerait.
        scope.launch {
            var last = 0L
            var seen: Triple<String, Double, Double>? = null
            fun noteSeen() {
                val (url, pos, dur) = seen ?: return
                seen = null
                if (Resume.finished(pos, dur, false)) return
                Library.setProgress(url, pos, dur)
                Engine.flush()
            }
            _state.collect { s ->
                val m = s.media
                if (m == null || m.url != seen?.first || s.phase == Phase.STOPPED) noteSeen()
                if (m == null || s.phase == Phase.STOPPED) return@collect
                if (s.slides != null || s.live || s.duration <= 0 || s.position <= 0) return@collect
                seen = Triple(m.url, s.position, s.duration)
                val now = System.currentTimeMillis()
                if (now - last < 15_000) return@collect
                last = now
                Library.setProgress(m.url, s.position, s.duration)
            }
        }
        proxy.onSourceDenied = { _ ->
            if (!isChannel()) _state.update { it.copy(notice = Notice(R.string.err_protected, error = true)) }
        }
        // La source refuse la vidéo quand la télé la demande : inutile d'insister (la télé échouerait, on renverrait,
        // allers-retours sur l'écran) ; on arrête et on dit pourquoi.
        proxy.onSourceError = { code ->
            val s = _state.value
            // Seulement les refus nets (pas une panne passagère du site, 5xx, qui peut se rattraper).
            if (code in setOf(401, 403, 404, 410) && (s.active || s.phase == Phase.SENDING || s.phase == Phase.BUFFERING)) {
                Log.w("TvCast", "la source refuse la vidéo (erreur $code) : arrêt")
                pollJob?.cancel()
                val n = if (isChannel()) Notice(R.string.err_channel_denied, code.toString(), true)
                    else Notice(R.string.err_source, code.toString(), true)
                stop()
                scope.launch { delay(600); _state.update { it.copy(notice = n) } }
            }
        }
    }

    @Volatile private var dlnaDevices: List<Renderer> = emptyList()
    @Volatile private var castDevices: List<Renderer> = emptyList()
    /**
     * Une seule entrée par télé : si elle a Cast et DLNA (même adresse IP), on garde Cast — il affiche
     * les sous-titres — avec le DLNA en secours.
     */
    private fun allDevices(): List<Renderer> {
        val dlna = dlnaDevices
        val merged = castDevices.map { c ->
            val twin = dlna.firstOrNull { it.host.isNotEmpty() && it.host == c.host }
            if (twin == null) c else c.copy(name = twin.name, fallback = twin)
        }
        val twins = merged.mapNotNull { it.fallback?.udn }.toSet()
        return merged + dlna.filter { it.udn !in twins }
    }

    /** L'appareil réellement piloté (l'entrée DLNA de secours si Cast a été abandonné pour cette vidéo). */
    @Volatile internal var via: Renderer? = null
    private fun target(): Renderer? = via ?: _state.value.renderer

    /** Vrai pendant qu'une commande est envoyée à la télé : on ne l'interroge pas en même temps. */
    @Volatile internal var busy = false

    /** Commande en cours (pour pouvoir l'annuler pendant un chargement). */
    @Volatile private var running: kotlinx.coroutines.Job? = null

    internal fun exec(block: suspend () -> Unit) = scope.launch(cmd) {
        running = coroutineContext[kotlinx.coroutines.Job]
        busy = true
        try {
            block()
        } catch (e: kotlinx.coroutines.TimeoutCancellationException) {
            // Un délai dépassé se déguise en annulation : sans ce cas, la commande s'arrêtait sans rien dire.
            Log.w("TvCast", "command timed out", e)
            fail(e)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w("TvCast", "command failed", e)
            fail(e)
        } finally {
            busy = false
        }
    }

    /** Une chaîne (liste IPTV, ou direct) plutôt qu'une vidéo de site. */
    private fun isChannel(): Boolean = _state.value.media?.channel != null || _state.value.live

    private fun fail(e: Exception) {
        val n = when (e) {
            is PcError -> Notice(Pc.message(e), e.code, true)
            is NoTv -> Notice(R.string.notice_pick_tv, error = true)
            is NoWifi -> Notice(R.string.err_no_wifi, error = true)
            is SourceGone -> Notice(R.string.err_source_app_closed, sourceLabel(_state.value.media ?: return), true)
            is SourceUnreachable -> Notice(R.string.err_source_unreachable, error = true)
            is Drm -> Notice(R.string.err_drm, error = true)
            is TvError -> Notice(R.string.err_tv, e.detail, true)
            is TvBusy -> Notice(R.string.err_tv_busy, error = true)
            is HttpError -> Notice(if (isChannel()) R.string.err_channel_denied else R.string.err_source, e.code.toString(), true)
            // Le téléphone a son Wi-Fi : c'est la source (le serveur de la chaîne) qui ne répond pas, pas le réseau.
            is UnknownHostException, is ConnectException, is SocketTimeoutException ->
                if (Net.localIp() == null) Notice(R.string.err_network, error = true) else Notice(R.string.err_source_unreachable, error = true)
            else -> Notice(R.string.err_generic, e.message ?: e.javaClass.simpleName, true)
        }
        _state.update {
            it.copy(notice = n, phase = if (it.phase == Phase.SENDING || it.phase == Phase.LOADING) Phase.IDLE else it.phase)
        }
    }

    fun dismissNotice() = _state.update { it.copy(notice = null) }

    // ------------------------------------------------------------------ télés

    fun discover() {
        if (thisDevice || _state.value.searching) return
        _state.update { it.copy(searching = true) }
        CastControl.scan(active = true)
        scope.launch {
            val found = mutableListOf<Renderer>()
            // Allumée = a répondu à la recherche du réseau (SSDP), ou, pour celles qui n'y répondent jamais (Philips
            // Titan OS), lit une vidéo ou a son service Google Cast ouvert. Une télé déjà vue allumée le reste le temps
            // de la revérifier (pas de clignotement de la télé choisie pendant la recherche).
            val before = dlnaDevices.filter { it.awake }.map { it.host }.toSet()
            val ssdp = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
            val probed = java.util.concurrent.ConcurrentHashMap<String, Boolean>()
            fun isAwake(h: String) = h in ssdp || (probed[h] ?: (h in before))
            fun refresh() {
                dlnaDevices = synchronized(found) { found.map { it.copy(awake = isAwake(it.host)) } }
                publish(allDevices())
            }
            try {
                Dlna.discover(app, Library.knownTvs, onAwake = { h -> if (ssdp.add(h)) refresh() }) { r ->
                    Library.rememberTv(r.location)
                    synchronized(found) { if (found.none { it.udn == r.udn }) found += r }
                    refresh()
                    if (r.host !in ssdp) scope.launch(Dispatchers.IO) {
                        probed[r.host] = probeAwake(r)
                        refresh()
                    }
                }
            } catch (e: Exception) {
                Log.w("TvCast", "discovery", e)
            }
            refresh()
            CastControl.scan(active = false)
            _state.update { it.copy(searching = false) }
            // Vidéo ouverte sans télé allumée en vue : elle se lit sur le téléphone, tout de suite.
            if (pendingAuto) {
                pendingAuto = false
                val s = _state.value
                if (s.renderer == null && s.media != null && !s.active && playOnTv == null) autoPhone()
            }
            // Télé voulue, mais aucune n'est allumée : pas de « Choisis une télé » inutile, la vidéo part sur le téléphone.
            if (pendingCast && _state.value.renderer == null) {
                val s = _state.value
                // Sauf si l'utilisateur vient de demander la télé : une Philips au repos ne répond pas à la recherche
                // et passerait pour éteinte ; on lui laisse le choix au lieu de repartir sur le téléphone.
                if (playOnTv != true && s.renderers.none { it.awake } && s.media != null && !s.active && !s.onPhone) {
                    pendingCast = false; autoPhone()
                } else if (s.media != null && s.renderers.isNotEmpty()) _state.update { it.copy(notice = Notice(R.string.notice_pick_tv)) }
            }
            if (pendingCast && _state.value.renderer != null && _state.value.media != null) {
                pendingCast = false
                exec { castAt(_state.value.media?.startSec ?: 0.0) }
            }
            if (Album.pendingPhotos && _state.value.renderer != null && _state.value.slides != null) {
                Album.pendingPhotos = false
                exec { Album.showItem(_state.value.slides?.index ?: 0) }
            }
        }
    }

    /**
     * Une télé qui ne répond pas à la recherche du réseau est-elle allumée ? Oui si elle lit ou garde une vidéo en
     * pause, ou si son service Google Cast est ouvert (il se ferme en veille sur les Philips Titan OS, alors que leur
     * récepteur DLNA, lui, répond encore et accepterait une vidéo sans rien montrer).
     */
    private fun probeAwake(r: Renderer): Boolean {
        val st = runCatching { Dlna.transportState(r) }.getOrNull()
        if (st == "PLAYING" || st == "PAUSED_PLAYBACK") return true
        val castUp = Dlna.castServiceUp(r.host)
        if (castUp) Library.rememberCastHost(r.host)
        return castUp
    }

    private var watchJob: kotlinx.coroutines.Job? = null

    /**
     * Pendant que l'appli est ouverte : une télé qui s'éteint disparaît de la liste (et n'est plus affichée comme
     * connectée), une télé qui s'allume apparaît, sans relancer de recherche. Seulement pour les télés reconnues à
     * leur service Cast ; les autres répondent d'elles-mêmes à la recherche (relancée au retour dans l'appli).
     */
    fun watchTvs(on: Boolean) {
        if (thisDevice) return
        watchJob?.cancel()
        if (!on) return
        watchJob = scope.launch(Dispatchers.IO) {
            while (true) {
                delay(15_000)
                val s = _state.value
                if (s.searching || s.active) continue
                var changed = false
                dlnaDevices = dlnaDevices.map { r ->
                    if (r.host !in Library.castHosts) return@map r
                    val up = probeAwake(r)
                    if (up != r.awake) { changed = true; Log.i("TvCast", "${r.name} ${if (up) "allumée" else "éteinte"}") }
                    r.copy(awake = up)
                }
                if (changed) publish(allDevices())
            }
        }
    }

    /** Ajout manuel d'une télé par son adresse IP. */
    fun addByIp(ip: String) {
        _state.update { it.copy(searching = true) }
        scope.launch {
            val r = runCatching { Dlna.probe(ip.trim()) }.getOrNull()
            _state.update { it.copy(searching = false) }
            if (r == null) {
                _state.update { it.copy(notice = Notice(R.string.err_ip_not_found, ip.trim(), true)) }
                return@launch
            }
            Library.rememberTv(r.location)
            dlnaDevices = dlnaDevices.filter { it.udn != r.udn } + r
            publish(allDevices())
            chooseTv(r)
        }
    }

    private fun publish(list: List<Renderer>) {
        _state.update { s ->
            fun matches(r: Renderer, udn: String?) = udn != null && (r.udn == udn || r.fallback?.udn == udn)
            // Comme les autres applis : seules les télés allumées sont proposées (une Google TV, un Chromecast s'annoncent
            // eux-mêmes ; une télé DLNA doit répondre). Exception : celle où une vidéo passe en ce moment.
            val sorted = list.filter { it.awake || (s.active && matches(it, s.renderer?.udn)) }.sortedBy { it.name.lowercase() }
            // La télé en cours reste choisie tant qu'elle est allumée (ou qu'une vidéo y passe) ; éteinte, elle n'est plus
            // affichée comme connectée. Choix automatique : la dernière utilisée, ou la seule allumée.
            val keep = s.renderer?.let { cur -> sorted.firstOrNull { matches(it, cur.udn) } ?: cur.takeIf { s.active } }
            val awake = sorted.filter { it.awake }
            val sel = keep ?: awake.firstOrNull { matches(it, Library.lastTv) } ?: awake.singleOrNull()
            s.copy(renderers = sorted, renderer = sel)
        }
    }

    /**
     * Se déconnecter de la télé : on cesse de la piloter, on coupe le service et on oublie le choix,
     * pour pouvoir repartir de zéro. La télé reçoit un « Stop » (ou la fin de la session Cast) : elle quitte
     * l'écran d'attente et revient à sa dernière source, comme avant la diffusion.
     */
    fun disconnect() {
        // Libérer vraiment la télé : on arrête son lecteur (écran d'attente, photo ou vidéo), elle revient
        // d'elle-même à ce qu'elle affichait avant.
        val tv = target()
        if (tv != null && !tv.cast) scope.launch { runCatching { Dlna.stop(tv) } }
        pollJob?.cancel()
        seekJob?.cancel()
        Album.slideJob?.cancel()
        _state.update { it.copy(slides = it.slides?.copy(auto = false), idle = false) }
        Library.lastTv = null
        pendingCast = false
        if (_state.value.renderer?.cast == true) CastControl.disconnect()
        Album.stopStream()
        via = null
        CastService.stop(app)
        _state.update { it.copy(renderer = null, phase = Phase.IDLE, position = 0.0, volume = null, notice = null) }
    }

    /** Télé choisie à la main pendant cette session (gardée même si elle ne répond pas à la recherche). */
    @Volatile private var chosenNow: String? = null
    /** Vidéo ouverte pendant la recherche des télés : décider télé ou téléphone une fois la recherche finie. */
    @Volatile private var pendingAuto = false

    fun chooseTv(r: Renderer) {
        chosenNow = r.udn
        Library.lastTv = r.udn
        val previous = _state.value.renderer
        _state.update { it.copy(renderer = r, volume = null) }
        if (previous?.udn != r.udn) {
            val s = _state.value
            if (s.active) exec {
                previous?.let { p -> if (p.cast) CastControl.disconnect() else runCatching { Dlna.stop(p) } }
                castAt(s.position)
            } else if (pendingCast && s.media != null) {
                pendingCast = false
                exec { castAt(_state.value.media?.startSec ?: 0.0) }
            }
        }
    }

    // ------------------------------------------------------------------ vidéo

    /**
     * Où lire, choisi par l'utilisateur pendant cette session : la télé (true), ce téléphone (false), pas encore
     * choisi (null). Tant qu'il n'a pas choisi, rien ne part sur la télé : il pourrait couper ce qui y passe.
     */
    @Volatile private var playOnTv: Boolean? = null

    /** Met en pause la vidéo de la page ouverte dans le navigateur (branché par le navigateur). */
    @Volatile var pausePageMedia: (() -> Unit)? = null

    /**
     * @param toTv l'utilisateur a explicitement demandé la télé (« Caster sur la télé » depuis une autre appli).
     */
    fun open(media: Media, autoCast: Boolean = true, toTv: Boolean = false) = exec {
        // Télé avec l'appli choisie : elle lit la vidéo elle-même. Les fichiers du téléphone restent ici (la télé
        // ne les voit pas) ; ceux du réseau (NAS) passent, la télé reliée en a les accès.
        val remote = appRemote
        if (remote != null && autoCast && (!media.isLocal || media.url.startsWith("content://" + app.packageName + ".smb") || Pc.owns(media.url)) && remote.play(media)) {
            if (_state.value.onPhone) PhoneEngine.stop()
            _state.update { it.copy(media = media, onPhone = false, phase = Phase.SENDING, position = media.startSec, duration = 0.0,
                notice = Notice(R.string.notice_sent_tv_app), remote = remote.name) }
            Library.addRecent(media, live = false)
            remoteOn = remote; remoteSince = System.currentTimeMillis()
            followRemote(remote)
            return@exec
        }
        // La lecture du PC montrée ici n'est pas la nôtre : en la quittant, l'écran ne doit pas, même un instant, passer pour
        // une lecture de ce téléphone (elle serait annoncée au PC, qui lâcherait la télé avant qu'on sache qu'il la tenait).
        if (remoteOn != null) { remoteOn = null; remoteJob?.cancel(); _state.update { it.copy(remote = null, phase = Phase.LOADING) } }
        if (toTv) { playOnTv = true; if (_state.value.onPhone) { PhoneEngine.stop(); _state.update { it.copy(onPhone = false) } } }
        pollJob?.cancel()
        Album.slideJob?.cancel()
        Album.stopStream()
        // Sur le téléphone, l'ancienne vidéo s'arrête tout de suite : elle ne doit pas continuer sous le nom de la
        // nouvelle pendant que celle-ci se prépare (elle passait pour une « vidéo de quelques secondes »).
        if (_state.value.onPhone) PhoneEngine.stop()
        _state.update {
            it.copy(media = media, slides = null, phase = Phase.LOADING, isHls = false, splitAudio = false, subIndex = media.defaultSub,
                position = 0.0, duration = 0.0, notice = null, continuous = Library.continuousHls.value, subDelay = 0.0,
                embeddedSubs = emptyList(), skips = emptyList(), live = false, liveBehind = 0.0, liveWindow = 0.0, audioTracks = emptyList(), audioIndex = -1)
        }
        forgetSource()
        // Éteint, en pause, disque débranché : dit tout de suite, avec la vraie raison.
        if (Pc.owns(media.url)) Pc.link(media.url, fresh = true)
        if (!media.isLocal) {
            remoteId = proxy.register(media.url, media.headers, audio = media.audioUrl)
            // Multicast ou RTSP : un direct, sans durée ni retour en arrière.
            if (!media.url.startsWith("http", true)) _state.update {
                it.copy(live = true, media = it.media?.copy(mime = if (Streams.multicast(media.url)) "video/mp2t" else it.media.mime))
            }
            remoteId?.let { id -> scope.launch { runCatching { proxy.prefetchMeta(id) } } }
            val hls = media.mime?.contains("mpegurl", true) == true || media.mime?.contains("dash", true) == true ||
                Mime.ext(media.url) == "m3u8" || Mime.ext(media.url) == "mpd" || MediaProbe.sniffHls(media)
            if (hls) {
                val plan = try {
                    Hls.load(media.url, media.headers)
                } catch (e: Dash.Protected) {
                    throw Drm()
                } catch (e: Dash.Live) {
                    null
                }
                // DASH : toujours en flux continu (aucune télé ne lit le .mpd par le relais), lecteur du téléphone prévenu.
                dash = plan?.dash == true
                if (dash) _state.update { it.copy(media = it.media?.copy(mime = "application/dash+xml")) }
                // Direct en DASH : le téléphone le lit lui-même (pas de flux continu possible vers la télé).
                if (plan == null) _state.update { it.copy(media = it.media?.copy(mime = "application/dash+xml")) }
                else {
                if (plan.encryptedSample) throw Drm()
                // Langues et sous-titres de la vidéo (liste maîtresse) : à choisir, sur la télé comme sur le téléphone.
                if (plan.endList) runCatching { Hls.tracks(media.url, media.headers) }
                    .onFailure { Log.w("TvCast", "pistes de la liste : ${it.message}") }
                    .onSuccess { (a, t) -> Log.i("TvCast", "pistes : ${a.size} son, ${t.size} sous-titres") }
                    .getOrNull()?.let { (audio, subs) ->
                    val def = audio.indexOfFirst { it.default }.takeIf { it >= 0 } ?: if (audio.isNotEmpty()) 0 else -1
                    proxy.audioChoice = audio.getOrNull(def)?.uri
                    _state.update { st ->
                        val m = st.media ?: return@update st
                        val extra = subs.filter { t -> m.subs.none { it.uri == t.uri } }.map { SubSource(it.uri, it.name) }
                        st.copy(audioTracks = audio, audioIndex = def, media = m.copy(subs = m.subs + extra))
                    }
                }
                hlsDuration = if (plan.endList) plan.duration else 0.0
                fmp4 = plan.fmp4
                _state.update {
                    it.copy(isHls = true, splitAudio = plan.splitAudio, duration = hlsDuration, live = !plan.endList,
                        liveWindow = if (plan.endList) 0.0 else plan.duration,
                        continuous = if (dash) true else if (plan.splitAudio) false else it.continuous)
                }
                // Titre lisible pour un direct ouvert par son lien (« index.m3u8 ») : le nom de la chaîne.
                val t = _state.value.media?.title.orEmpty()
                if (!plan.endList && (t.isBlank() || t.contains(".m3u8", true) || t.startsWith("http"))) {
                    val name = Channels.find("${media.url} ${media.pageUrl}")?.name ?: app.getString(R.string.video_live)
                    _state.update { it.copy(media = it.media?.copy(title = name)) }
                }
                // Direct sans image : le logo de la chaîne, s'il est dans une liste importée.
                if (!plan.endList && _state.value.media?.posterUrl == null) {
                    val m0 = _state.value.media
                    IptvStore.logoFor(m0?.channel ?: m0?.title, media.url)?.let { logo ->
                        _state.update { it.copy(media = it.media?.copy(posterUrl = logo)) }
                    }
                }
                }
            }
        }
        val probe = scope.async { runCatching { MediaProbe.embedded(app, media) }.getOrNull() }
        findSkips(media)
        identify()
        val inside = kotlinx.coroutines.withTimeoutOrNull(3000) { probe.await() }
        val inVideo = inside?.subs.orEmpty()
        // Plusieurs voix dans le fichier (VF, VO… ; MKV, MP4, TS) : au choix, sur le téléphone comme sur la télé.
        val voices = inside?.voices.orEmpty()
        if (voices.size >= 2) {
            val tracks = voices.map { Hls.Track(it.name, it.lang, it.id, it.default) }
            val def = tracks.indexOfFirst { it.default }.takeIf { it >= 0 } ?: 0
            // Voix d'un fichier : choisies sur le téléphone ; sur la télé, avec sa télécommande (rien à retoucher).
            proxy.audioChoice = null
            Log.i("TvCast", "voix du fichier : ${tracks.joinToString { it.name }}")
            _state.update { it.copy(audioTracks = tracks, audioIndex = def) }
        } else if (_state.value.audioTracks.isEmpty()) proxy.audioChoice = null
        if (inVideo.isNotEmpty()) {
            // La vidéo a ses propres sous-titres (réglables sur la télé) : on n'en superpose pas d'autres.
            Log.i("TvCastSubs", "sous-titres déjà dans la vidéo : ${inVideo.joinToString()}")
            _state.update { it.copy(embeddedSubs = inVideo, subIndex = -1) }
        }
        _state.value.media?.let { Library.addRecent(it, live = _state.value.live) }
        loadSubtitle()
        _state.update { it.copy(phase = Phase.IDLE) }
        if (autoCast && playOnTv == null) {
            // Pas encore choisi : l'écran de lecture propose la télé ou ce téléphone ; sans télé allumée, téléphone.
            // Jamais d'attente : la recherche des télés tourne déjà en fond (démarrage, retour dans l'appli) ;
            // une télé qui apparaît se propose par le bouton « Regarder sur la télé ».
            val s = _state.value
            when {
                s.renderer != null -> Unit
                // Déjà sur le téléphone : on zappe sur place, sans rien rechercher.
                s.onPhone -> castAt(media.startSec)
                // Recherche en cours (appli tout juste ouverte) : on attend sa fin, quelques secondes au plus.
                s.searching -> pendingAuto = true
                else -> autoPhone()
            }
        } else if (autoCast) {
            if (_state.value.renderer != null || _state.value.onPhone) castAt(media.startSec)
            else if (!_state.value.searching && _state.value.renderers.none { it.awake }) {
                // Aucune télé allumée en vue : on vérifie le réseau, et sans télé la vidéo part sur le téléphone.
                pendingCast = true
                discover()
            } else {
                pendingCast = true
                if (!_state.value.searching) _state.update { it.copy(notice = Notice(R.string.notice_pick_tv)) }
                discover()
            }
        }
    }

    /** L'image de la page arrive après le lancement : la vidéo en cours venue de cette page en profite. */
    fun setPageImage(page: String, image: String) {
        val m0 = _state.value.media ?: return
        if (m0.pageUrl != page || m0.backdropUrl != null) return
        // Sur la vidéo telle qu'elle est maintenant (pas une copie prise avant : on perdrait titre et sous-titres).
        _state.update { st ->
            val m = st.media?.takeIf { it.pageUrl == page && it.backdropUrl == null } ?: return@update st
            st.copy(media = m.copy(posterUrl = m.posterUrl ?: image, backdropUrl = image))
        }
        Library.setRecentImage(page, image)
    }

    /**
     * « Regarder sur ce téléphone » : la télé s'arrête sur l'écran d'attente, le téléphone reprend au même endroit
     * (même moment du direct), dans l'écran de lecture de l'appli. Une seule lecture à la fois.
     */
    fun toPhone() {
        val s = _state.value
        val m = s.media ?: return
        // Lecture sur la télé reliée : elle s'arrête, le téléphone reprend au même endroit.
        remoteOn?.let { r ->
            if (!r.canHandOff) return
            remoteOn = null; remoteJob?.cancel()
            scope.launch { r.control("stop") }
            playOnTv = false
            exec { _state.update { it.copy(onPhone = true, notice = null, remote = null) }; castAt(s.position) }
            return
        }
        if (s.slides != null || s.onPhone) return
        playOnTv = false
        val at = if (s.live) currentBehind() else if (s.active || s.position > 1) s.position else m.startSec
        pendingCast = false
        if (s.active || s.phase == Phase.LOADING || s.phase == Phase.SENDING) stop(keepRecording = true)
        exec {
            _state.update { it.copy(onPhone = true, notice = null) }
            castAt(at)
        }
    }

    /** Lecture sur le téléphone faute de télé allumée : ce n'est pas un choix, la question reviendra avec une télé. */
    private fun autoPhone() {
        val keep = playOnTv
        toPhone()
        playOnTv = keep
    }

    /** « Regarder sur la télé » depuis le téléphone : la télé reprend au même endroit. */
    fun toTv() {
        if (thisDevice) return
        val s = _state.value
        if (!s.onPhone) return
        val pos = if (s.live) currentBehind() else PhoneEngine.position
        playOnTv = true
        PhoneEngine.stop()
        _state.update { it.copy(onPhone = false, phase = Phase.IDLE) }
        resumeOnTv(pos)
    }

    /** L'appli passe en arrière-plan : la lecture sur le téléphone se met en pause (pas de son caché). */
    fun appHidden() {
        val s = _state.value
        if (s.onPhone && (s.phase == Phase.PLAYING || s.phase == Phase.BUFFERING)) togglePlay()
    }

    /** Lance (ou relance, après un déplacement) la lecture sur le téléphone. */
    private fun phonePlay(start: Double) {
        val s = _state.value
        val m = s.media ?: return
        pollJob?.cancel()
        _state.update {
            it.copy(phase = Phase.SENDING, notice = null, idle = false,
                liveBehind = if (it.live) start else it.liveBehind, position = if (it.live) 0.0 else start)
        }
        // Direct : depuis l'enregistrement du téléphone (comme la télé), pour pouvoir mettre en pause et revenir.
        // Sauf son à part de l'image (CNews, Dailymotion) : l'enregistrement ne garde que l'image, le lecteur
        // attendait le son sans fin ; le lecteur d'Android lit alors la liste lui-même (son et image).
        val liveUrl = if (s.live && s.isHls && !s.splitAudio && m.audioUrl == null && remoteId != null)
            continuousUrl(proxy.baseUrl(), start, fmp4)
            // Multicast (UDP / RTP) : reçu et relayé en HTTP par le téléphone, que son lecteur lit comme un direct.
            else if (Streams.multicast(m.url) && remoteId != null) relayUrl(proxy.baseUrl(), "stream.ts")
            else null
        if (s.live) liveClock.start(start)
        PhoneEngine.play(app, m, start, proxy.subtitle, s.isHls, liveUrl)
        s.audioTracks.getOrNull(s.audioIndex)?.let { PhoneEngine.selectAudio(it.name, it.lang, s.audioIndex) }
    }

    private fun onPhoneStatus(st: PhoneEngine.Status) {
        val s = _state.value
        // Nouvelle vidéo en préparation : un dernier état de l'ancienne ne compte plus.
        if (s.phase == Phase.LOADING) return
        if (st.error) {
            _state.update { it.copy(phase = Phase.STOPPED, notice = Notice(R.string.phone_error, error = true)) }
            return
        }
        if (st.ended && !s.live) s.media?.let { Library.markFinished(it.url) }
        val behind = if (s.live) liveClock.update(st.phase == Phase.PLAYING) else s.liveBehind
        val window = if (s.live) liveRecording()?.second ?: s.liveWindow else s.liveWindow
        _state.update {
            it.copy(
                phase = if (it.phase == Phase.SENDING && st.phase == Phase.IDLE) it.phase else st.phase,
                position = if (it.live) 0.0 else shownPosition(st.position, it.position),
                duration = if (it.live) 0.0 else if (st.duration > 0) st.duration else it.duration,
                liveBehind = behind, liveWindow = window,
            )
        }
    }

    /** Retour du téléphone vers la télé : la vidéo y reprend là où le téléphone s'est arrêté. */
    fun resumeOnTv(pos: Double) {
        val m = _state.value.media ?: return
        _state.update { it.copy(media = m.copy(startSec = pos), position = pos) }
        if (_state.value.renderer == null) {
            pendingCast = true
            if (_state.value.renderers.isNotEmpty()) _state.update { it.copy(notice = Notice(R.string.notice_pick_tv)) }
            discover()
            return
        }
        // Direct : [pos] est le retard du téléphone sur le direct ; la télé reprend avec le même.
        if (!sending()) exec { castAt(pos) }
    }

    /**
     * L'appli source n'a pas fourni de sous-titres (Stremio n'en transmet jamais) : on les cherche
     * d'après le nom du fichier, avant le premier envoi à la télé (5 s au plus).
     */
    private suspend fun identify() {
        // Vidéo d'un PC relié : les sous-titres rangés à côté d'elle sont proposés, qu'on reconnaisse le film ou non.
        _state.value.media?.takeIf { it.subs.isEmpty() }?.let { v ->
            val near = Pc.subs(v.url)
            if (near.isNotEmpty()) {
                val lang = java.util.Locale.getDefault().language
                _state.update { it.copy(media = v.copy(subs = near.map { n -> n.first }), subIndex = near.indexOfFirst { n -> n.second?.let(SubtitleFinder::norm) == lang }) }
            }
        }
        val m = _state.value.media ?: return
        // Vidéo d'une autre appli (Stremio…) dont l'adresse n'a pas de nom de fichier (« …/<code>/0 ») : on cherche
        // d'après le titre qu'elle a transmis. Pas pour une page web (son titre n'est pas celui du film).
        val name = m.fileName ?: m.title.takeIf { m.fromPhoneApp && it.isNotBlank() } ?: return
        // Nom de fichier générique (« index.m3u8 », « master.m3u8 »…) ou direct : il ne dit rien du film, et
        // chercher des sous-titres trouverait n'importe quel film du même nom.
        if (!identifiable(name) || (_state.value.isHls && hlsDuration <= 0.0)) {
            // Titre lisible à la place de « index.m3u8 » : « Direct » ou « Vidéo ».
            if (m.title == name || m.title.substringAfterLast('/') == name) _state.update {
                val live = it.isHls && hlsDuration <= 0.0
                // Chaîne connue (Arte, France 24…) : son nom ; sinon « Direct » / « Vidéo ».
                val known = if (live) Channels.find("${m.url} ${m.pageUrl}")?.name else null
                it.copy(media = m.copy(title = known ?: app.getString(if (live) R.string.video_live else R.string.video_generic)))
            }
            return
        }
        val size = remoteId?.let { id -> runCatching { proxy.prefetchMeta(id); proxy.totalOf(id) }.getOrNull() }
        val phoneLang = java.util.Locale.getDefault().language
        val preferred = listOf(phoneLang, "en").distinct()
        val result = kotlinx.coroutines.withTimeoutOrNull(5000) {
            kotlinx.coroutines.withContext(Dispatchers.IO) { SubtitleFinder.find(name, size, preferred) }
        }
        val parsed = SubtitleFinder.parse(name)
        val nice = result?.name ?: parsed.display
        // Ceux du PC d'abord, puis ceux trouvés en ligne.
        val near = Pc.subs(m.url).takeIf { l -> l.map { it.first } == m.subs }.orEmpty()
        val keepSubs = m.subs.isNotEmpty() && near.isEmpty() // l'appli source en a fourni : on les garde
        val counts = HashMap<String, Int>()
        val subs = if (keepSubs) m.subs else near.map { it.first } + result?.subs.orEmpty().map { f ->
            val label = SubtitleFinder.label(f.lang)
            val n = (counts[label] ?: 0) + 1
            counts[label] = n
            SubSource(f.url, if (n == 1) label else "$label $n")
        }
        // Sélection automatique : la langue du téléphone, sinon l'anglais.
        val auto = if (keepSubs) _state.value.subIndex else preferred.firstNotNullOfOrNull { lang ->
            (near.map { it.second } + result?.subs.orEmpty().map { it.lang }).indexOfFirst { it != null && SubtitleFinder.norm(it) == lang }.takeIf { it >= 0 }
        } ?: -1
        val titleIsFileName = m.title == name || m.title.contains('.') && !m.title.contains(' ')
        _state.update {
            it.copy(
                media = (it.media ?: m).copy(
                    subs = subs, title = if (titleIsFileName) nice else m.title,
                    posterUrl = result?.art?.poster ?: m.posterUrl,
                    backdropUrl = result?.art?.backdrop ?: m.backdropUrl,
                    logoUrl = result?.art?.logo ?: m.logoUrl,
                    season = if (parsed.isSeries) parsed.season else null,
                    episode = if (parsed.isSeries) parsed.episode else null,
                ),
                subIndex = auto,
            )
        }
    }

    // ------------------------------------------------------------------ album (photos et vidéos) : voir Album.kt

    fun openPhotos(uris: List<Uri>) = Album.open(uris)

    private var skipJob: kotlinx.coroutines.Job? = null

    /**
     * Cherche où sont les génériques et le récapitulatif (bouton « Passer »), une fois la durée connue
     * (AniSkip la compare à celle de l'épisode). Pas pour un direct.
     */
    private fun findSkips(media: Media) {
        skipJob?.cancel()
        skipJob = scope.launch(Dispatchers.IO) {
            var waited = 0
            while (_state.value.duration <= 0 && waited < 40) { delay(1000); waited++ }
            val s = _state.value
            if (s.live || s.media?.url != media.url) return@launch
            val found = runCatching { Skips.find(app, s.media ?: media, s.duration) }
                .onFailure { Log.w("TvCastSkip", "recherche des génériques", it) }.getOrDefault(emptyList())
            Log.i("TvCastSkip", "${found.size} passage(s) à sauter pour ${s.media?.fileName ?: s.media?.title}")
            if (found.isNotEmpty()) _state.update { if (it.media?.url == media.url) it.copy(skips = found) else it }
        }
    }

    /** Un message sur l'écran de lecture (ex. « Le NAS ne répond pas »). */
    fun notify(n: Notice) { _state.update { it.copy(notice = n) } }
    fun photoAt(i: Int) = Album.photoAt(i)
    fun nextPhoto(delta: Int) = Album.nextPhoto(delta)
    fun toggleSlideshow() = Album.toggleSlideshow()

    /** Nouvelle vidéo (ou album) : on oublie tout ce qui concernait la précédente, côté relais compris. */
    internal fun forgetSource() {
        proxy.reset()
        remoteId = null; hlsDuration = 0.0; fmp4 = false; dash = false; rawSubtitle = null
    }

    // ------------------------------------------------------------------ fin de lecture et écran d'attente

    @Volatile private var endHandled = -1L

    /**
     * La vidéo est arrivée au bout. Plutôt que de laisser la télé repartir sur sa dernière source (HDMI…),
     * on enchaîne : élément suivant de l'album, sinon l'écran d'attente de l'appli.
     */
    private fun onMediaEnded() {
        val s = _state.value
        if (s.idle || s.media == null) return
        val sl = s.slides
        if (sl != null && !sl.isVideo) return // une photo ne « finit » pas
        if (endHandled == castTime) return
        endHandled = castTime
        pollJob?.cancel()
        if (sl == null) Library.markFinished(s.media.url)
        Log.i("TvCast", "fin de lecture : ${if (sl != null) "élément suivant de l'album" else "écran d'attente"}")
        exec {
            val cur = _state.value.slides
            if (cur != null && (cur.auto || cur.index < cur.uris.size - 1)) {
                Album.shownAt = System.currentTimeMillis()
                Album.showItem(cur.index + 1)
            } else showIdle()
        }
    }

    /** Affiche l'écran d'attente de l'appli sur la télé (la télé reste sur le lecteur). */
    private suspend fun showIdle() {
        val r = target() ?: return
        Album.stopStream()
        val jpeg = kotlinx.coroutines.withContext(Dispatchers.Default) { IdleScreen.jpeg(app) }
        proxy.putImage("idle", jpeg)
        val url = "${proxy.baseUrl()}/img/idle/attente.jpg"
        val name = app.getString(R.string.app_name)
        if (r.cast) CastControl.loadPhoto(r, url, name)
        else {
            TvSteps.replaceMedia(r, url, Dlna.didl(name, url, "image/jpeg", null, false))
            runCatching { Dlna.play(r) }
        }
        _state.update { it.copy(idle = true, phase = Phase.STOPPED) }
    }

    /** « Voir sur la télé » (Personnalisation) : montre l'écran d'attente choisi, si rien ne joue. Faux sans télé. */
    fun previewIdle(): Boolean {
        if (target() == null || _state.value.active) return false
        exec { if (!_state.value.active) showIdle() }
        return true
    }

    // ------------------------------------------------------------------ sous-titres (chargement)

    /** Sous-titres choisis, avant décalage. */
    @Volatile private var rawSubtitle: ByteArray? = null

    private fun applySubtitle() {
        proxy.subtitle = rawSubtitle?.let { Subtitles.shift(it, (_state.value.subDelay * 1000).toLong()) }
        subVersion++
    }

    private fun loadSubtitle() {
        proxy.subtitle = null
        rawSubtitle = null
        val s = _state.value
        val sub = s.media?.subs?.getOrNull(s.subIndex) ?: return
        try {
            val uri = Uri.parse(sub.uri)
            val bytes = if (sub.uri.startsWith(Hls.VTT_JOIN)) Hls.vttJoin(sub.uri.removePrefix(Hls.VTT_JOIN), s.media.headers)
            else if (sub.uri.startsWith(Dash.TEXT))
                Dash.textBytes(sub.uri, s.media.headers)
            else if (uri.scheme == "http" || uri.scheme == "https") Http.fetch(sub.uri, s.media.headers).bytes
            else app.contentResolver.openInputStream(uri)?.use { it.readBytes() } ?: throw IOException("unreadable")
            rawSubtitle = Subtitles.toSrt(bytes)
            applySubtitle()
        } catch (e: Exception) {
            Log.w("TvCast", "subtitle", e)
            _state.update { it.copy(subIndex = -1, notice = Notice(R.string.err_subtitle, error = true)) }
        }
    }

    /** Direct : un renvoi automatique a déjà été tenté pour ce cast. */
    @Volatile private var liveRetried = false
    /** La vidéo a déjà été renvoyée parce que la télé n'avait pas démarré. */
    @Volatile private var startRetried = false
    /** La télé, restée coincée sans jamais lire, a déjà été arrêtée puis relancée pour ce cast. */
    @Volatile private var stuckRetried = false
    /** Le dernier envoi attend en pause (réglage des sous-titres) : une télé en pause n'est pas coincée. */
    @Volatile private var castPaused = false
    /** Position demandée au dernier envoi (pour le renvoyer à l'identique). */
    @Volatile private var lastCastStart = 0.0

    internal suspend fun castAt(start: Double, forceDlna: Boolean = false, paused: Boolean = false, keepRetry: Boolean = false) {
        // La vidéo part ailleurs : le lecteur de la page ne continue pas derrière.
        pausePageMedia?.invoke()
        // Lecture sur le téléphone : même demande (reprise, déplacement dans le direct, chaîne suivante…), autre écran.
        if (_state.value.onPhone) { phonePlay(start); return }
        // RTSP : seul le lecteur du téléphone sait les lire ; on le dit et la chaîne passe sur le téléphone.
        _state.value.media?.url?.takeIf { Streams.phoneOnly(it) }?.let {
            autoPhone()
            _state.update { st -> st.copy(notice = Notice(R.string.stream_phone_only)) }
            return
        }
        if (!keepRetry) { liveRetried = false; startRetried = false; stuckRetried = false }
        castPaused = paused
        pcDirect = false
        lastCastStart = start
        val chosen = _state.value.renderer ?: throw NoTv()
        // Télé en veille (son service Cast, d'habitude ouvert, est fermé) : son récepteur DLNA prendrait la vidéo
        // sans rien montrer. On ne l'envoie pas, on le dit.
        if (!chosen.cast && chosen.host in Library.castHosts &&
            !kotlinx.coroutines.withContext(Dispatchers.IO) { Dlna.castServiceUp(chosen.host) }) {
            Log.i("TvCast", "${chosen.name} en veille (service Cast fermé) : rien n'est envoyé")
            _state.update { it.copy(phase = Phase.IDLE, notice = Notice(R.string.notice_tv_standby, chosen.name)) }
            return
        }
        val s = _state.value
        val m = s.media ?: return
        Net.localIp() ?: throw NoWifi()
        // Vidéo servie par une autre appli du téléphone (Stremio…) : si elle a été fermée, rien ne sert d'envoyer
        // (la télé tenterait, échouerait, et on renverrait) ; on le dit tout de suite.
        pendingPause = false
        livePausedAt = 0L
        // Direct : « start » est le retard voulu sur le direct.
        _state.update { it.copy(phase = Phase.SENDING, notice = null, idle = false, liveBehind = if (it.live) start else it.liveBehind) }
        if (_state.value.live) liveClock.start(start)
        // Le dernier qui lance gagne. La télé passe peut-être la vidéo du PC relié : il l'apprend avant tout envoi, cesse de
        // la suivre et ne l'interroge plus pendant qu'elle change de vidéo.
        val foreign = !chosen.cast && com.rollandostudio.universaltvcast.pc.PcRemote.castingOn(chosen)
        com.rollandostudio.universaltvcast.pc.PcAnnounce.taking(chosen, m, _state.value.live)
        SourceCheck.verify(m, _state.value.isHls)
        val base = proxy.baseUrl()
        var r = chosen
        // Cast ne lit pas notre flux fusionné : on passe par le DLNA de la télé si elle en a un.
        if (chosen.cast && !forceDlna && !(m.audioUrl != null && chosen.fallback != null)) {
            try {
                via = null
                castViaGoogleCast(chosen, s, m, start, base, paused)
                return
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val fb = chosen.fallback ?: throw e
                Log.i("TvCastCast", "Cast a échoué (${e.message}) : repli sur le DLNA de ${fb.name}")
                CastControl.disconnect()
                r = fb
            }
        } else if (chosen.cast) {
            r = chosen.fallback ?: throw NoTv()
        }
        via = if (r !== chosen) r else null
        val tvMimes = sinksOf(r)
        // Une télé qui ne lit pas le HLS reçoit toujours le flux continu.
        // Image et son séparés : seul le flux continu (fusionné par le relais) les réunit.
        val continuous = s.isHls && (dash || s.continuous || m.audioUrl != null || !Dlna.accepts(tvMimes, "application/vnd.apple.mpegurl"))
        if (continuous != (s.isHls && s.continuous)) _state.update { it.copy(continuous = true) }
        // Télé DLNA qui ignore les sous-titres externes : on les intègre au MP4 (piste texte), sans réencodage.
        val embedUrl = embeddedUrl(m, s, continuous, base)
        val (url, rawMime) = when {
            embedUrl != null -> embedUrl to "video/mp4"
            m.isLocal -> pcUrl(m, r, tvMimes) ?: localUrl(m, base)
            continuous -> continuousUrl(base, start, fmp4) to (if (fmp4) "video/mp4" else "video/mp2t")
            s.isHls -> relayUrl(base, "index.m3u8") to "application/vnd.apple.mpegurl"
            Streams.multicast(m.url) -> relayUrl(base, "stream.ts") to "video/mp2t"
            else -> relayUrl(base, "video.${Mime.ext(m.url).ifEmpty { "mp4" }}") to
                (m.mime?.takeIf { Mime.isMedia(it) } ?: Mime.guess(m.url))
        }
        val mime = Dlna.adaptMime(rawMime, tvMimes)
        proxy.mimeOverride = mime.takeIf { it != rawMime }
        // Télés DLNA : la déclaration Dolby Vision d'un MKV en fait refuser la lecture (Philips Titan OS) ; on la
        // masque, l'image reste en HDR10 (couche de base). Les appareils Google Cast la reçoivent intacte.
        proxy.maskDolbyVision = !r.cast
        val subUrl = proxy.subtitle?.let { "$base/sub/$subVersion/subtitles.srt" }
        proxy.subtitleUrl = subUrl
        startOffset = if (continuous) start.toLong().toDouble() else 0.0
        // N'arrêter que si la télé lit déjà quelque chose : sur certaines télés (Philips Titan OS),
        // un « Stop » à vide ferme le lecteur et renvoie sur la dernière source (HDMI…).
        // Description minimale : une affiche (albumArtURI) faisait clignoter la Philips à chaque déplacement.
        // La télé tient la lecture d'un autre appareil (le PC) : changer de vidéo par-dessus la laissait coincée (la Philips
        // venait voir la nouvelle d'un seul HEAD, puis plus rien). Comme on le ferait à la main : arrêter d'abord.
        if (foreign) {
            Log.i("TvCast", "${r.name} passe la vidéo du PC : arrêt avant d'envoyer la nôtre")
            runCatching { Dlna.stop(r) }
            delay(1500)
        }
        TvSteps.replaceMedia(r, url, Dlna.didl(m.title, url, mime, subUrl,
            seekable = !continuous && !Streams.multicast(m.url)))
        TvSteps.playWhenReady(r)
        castTime = System.currentTimeMillis()
        CastService.start(app)
        _state.update { it.copy(phase = Phase.BUFFERING, position = start) }
        if (!continuous && start > 1) {
            // Reprendre au bon endroit : attendre que la télé lise vraiment, puis s'y placer (2 essais).
            holdPositionUntil = System.currentTimeMillis() + 20_000
            seekTarget = start
            val end = System.currentTimeMillis() + 15_000
            while (System.currentTimeMillis() < end &&
                runCatching { Dlna.transportState(r) }.getOrNull() != "PLAYING"
            ) delay(400)
            delay(600)
            var ok = false
            for (attempt in 0 until 3) {
                ok = runCatching { Dlna.seek(r, start) }.isSuccess
                if (ok) break
                delay(1200)
                TvSteps.waitUntilSettled(r, 4000)
            }
            Log.i("TvCast", "reprise à ${start.toInt()} s : ${if (ok) "faite" else "refusée par la télé"}")
            holdPositionUntil = System.currentTimeMillis() + 2000
        }
        if (paused) {
            // Réglage en cours (sous-titres) : la vidéo attend, en pause, au bon endroit.
            TvSteps.waitUntilSettled(r, 4000)
            runCatching { Dlna.pause(r) }.onSuccess { _state.update { it.copy(phase = Phase.PAUSED) } }
        }
        if (_state.value.volume == null) runCatching { Dlna.getVolume(r) }.onSuccess { v -> _state.update { it.copy(volume = v) } }
        startPolling()
    }

    private fun embeddedUrl(m: Media, s: CastState, continuous: Boolean, base: String): String? {
        val srt = proxy.subtitle ?: return null
        if (continuous || s.isHls || !Library.embedSubs.value) return null
        val mp4 = Mime.ext(m.url) in setOf("mp4", "m4v", "mov") || Mime.ext(m.title) in setOf("mp4", "m4v", "mov") ||
            m.mime?.contains("mp4") == true || (m.isLocal && app.contentResolver.getType(Uri.parse(m.url))?.contains("mp4") == true)
        if (!mp4) return null
        val id = if (m.isLocal) proxy.registerLocal(Uri.parse(m.url)) else remoteId ?: return null
        val lang = m.subs.getOrNull(s.subIndex)?.let { langOf(it.name) } ?: "und"
        if (!proxy.prepareEmbedded(id, srt, lang)) return null
        return "$base/v/$id/video-st$subVersion.mp4"
    }

    /** Adresse de la vidéo en cours sur le relais du téléphone, telle quelle ([name] : nom de fichier vu par la télé). */
    private fun relayUrl(base: String, name: String) = "$base/r/$remoteId/$name"

    /** La vidéo en cours en flux continu (HLS ou DASH recollé par le relais), à partir de [start] secondes. */
    private fun continuousUrl(base: String, start: Double, mp4: Boolean) =
        "$base/ts/$remoteId/stream.${if (mp4) "mp4" else "ts"}?start=${start.toLong()}"

    /** Fichier du téléphone servi par le relais : (adresse, type). */
    private fun localUrl(m: Media, base: String): Pair<String, String> {
        val uri = Uri.parse(m.url)
        val type = app.contentResolver.getType(uri)?.takeIf { Mime.isMedia(it) } ?: m.mime ?: Mime.guess(m.title)
        return "$base/l/${proxy.registerLocal(uri)}/media.${Mime.ext(m.title).ifEmpty { "mp4" }}" to type
    }

    /** La vidéo part du PC relié tout droit vers la télé, sans passer par le téléphone. */
    private var pcDirect: Boolean
        get() = _state.value.direct
        set(v) = _state.update { it.copy(direct = v) }
    /** Télés qui n'ont pas réussi à lire directement sur le PC (Wi-Fi « invité » isolé…) : le téléphone relaie. */
    private val pcRelayed = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()

    /**
     * Vidéo d'un PC relié : le lien que la télé lira elle-même (le téléphone peut dormir, le Wi-Fi ne la porte qu'une
     * fois). Null : à relayer, quand la télé n'y arrive pas seule ou que le relais doit retoucher la vidéo.
     */
    private suspend fun pcUrl(m: Media, r: Renderer, tvMimes: List<String>? = null): Pair<String, String>? {
        if (!Pc.owns(m.url) || r.host in pcRelayed) return null
        val link = Pc.link(m.url, fresh = true)
        // DLNA : type que la télé n'accepte que sous un autre nom, ou Dolby Vision à masquer.
        if (tvMimes != null && (Dlna.adaptMime(link.mime, tvMimes) != link.mime || proxy.hidesDolbyVision(Uri.parse(m.url), link.mime))) return null
        pcDirect = true
        Log.i("TvCast", "${r.name} lit la vidéo directement sur le PC")
        return link.url to link.mime
    }

    /** Code de langue ISO 639-2 à partir du nom affiché (« Français » → fre). */
    private fun langOf(label: String): String = runCatching {
        java.util.Locale.getAvailableLocales().firstOrNull {
            it.getDisplayLanguage(java.util.Locale.getDefault()).equals(label.substringBefore(' '), true)
        }?.isO3Language
    }.getOrNull() ?: "und"

    /** Envoi vers un appareil Google Cast : vidéo par le relais, sous-titres en piste WebVTT, titre et affiche. */
    private suspend fun castViaGoogleCast(r: Renderer, s: CastState, m: Media, start: Double, base: String, paused: Boolean = false) {
        val (url, mime) = when {
            m.isLocal -> pcUrl(m, r) ?: localUrl(m, base)
            // DASH : le flux continu du relais (image et son recollés), en MP4.
            dash -> continuousUrl(base, start, mp4 = true) to "video/mp4"
            Streams.multicast(m.url) -> relayUrl(base, "stream.ts") to "video/mp2t"
            s.isHls -> relayUrl(base, "index.m3u8") to "application/x-mpegurl"
            else -> relayUrl(base, "video.${Mime.ext(m.url).ifEmpty { "mp4" }}") to
                (m.mime?.takeIf { Mime.isMedia(it) && it != "video/*" } ?: Mime.guess(m.url))
        }
        proxy.subtitleUrl = null
        proxy.mimeOverride = null
        val sub = proxy.subtitle?.let {
            val chosen = m.subs.getOrNull(s.subIndex)
            CastControl.Sub("$base/sub/$subVersion/subtitles.vtt", chosen?.name ?: "Sous-titres", null)
        }
        startOffset = 0.0
        CastControl.load(r, url, mime, m.title, m.posterUrl?.takeIf { it.startsWith("http") }, sub, start, live = s.isHls && hlsDuration <= 0.0, autoplay = !paused)
        castTime = System.currentTimeMillis()
        CastService.start(app)
        _state.update { it.copy(phase = if (paused) Phase.PAUSED else Phase.BUFFERING, position = start) }
        if (_state.value.volume == null) runCatching { CastControl.volume() }.onSuccess { v -> _state.update { it.copy(volume = v) } }
        // Journal (point de comparaison avec l'Ambiance) : ce que le lecteur Cast dit d'une vidéo ou d'une chaîne qui
        // marche (pistes trouvées, état), 6 et 15 s après l'envoi ; joint au rapport « Signaler un problème ».
        val sent = m.url
        scope.launch {
            for (wait in listOf(6000L, 9000L)) {
                kotlinx.coroutines.delay(wait)
                if (_state.value.media?.url != sent) break
                AmbLog.add("Cast (vidéo « ${m.title.take(40)} ») : " + runCatching { CastControl.describe() }.getOrElse { "illisible (${it.message})" })
            }
        }
        startPolling()
    }

    private fun startPolling() {
        pollJob?.cancel()
        pollJob = scope.launch {
            var stoppedTicks = 0
            var failures = 0
            var waitingSince = 0L
            var lastPlaying = 0.0 // dernière position vue en lecture, pour reconnaître la fin
            var sawPlaying = false // la télé a vraiment lu cette vidéo
            var playingSince = 0L // première lecture vue (pour reconnaître une télé qui coupe seule au bout d'une heure)
            while (isActive) {
                delay(if (failures >= 2) 10_000 else if (_state.value.live && !Power.saving.value) 1000 else 2000)
                if (busy) continue
                val r = target() ?: break
                // Direct : retard réel de la télé et plage enregistrée, d'après l'enregistrement du téléphone.
                if (_state.value.live) {
                    val b = liveClock.update(_state.value.phase == Phase.PLAYING)
                    val w = liveRecording()?.second
                    _state.update { it.copy(liveBehind = b, liveWindow = w ?: it.liveWindow) }
                }
                try {
                    val rel: Double
                    val dur: Double
                    val t: String?
                    if (r.cast) {
                        val snap = CastControl.snapshot()
                        rel = snap.first; dur = snap.second; t = snap.third
                        if (CastControl.lastError() != null) {
                            val fb = r.fallback
                            // (Seulement si elle n'a jamais démarré : une lecture quittée sur la télé ne doit pas revenir.)
                            if (pcDirect && !sawPlaying && !busy) {
                                Log.i("TvCast", "${r.name} n'a pas pu lire sur le PC : le téléphone relaie")
                                pcRelayed += r.host
                                val at = _state.value.position
                                exec { castAt(at, keepRetry = true) }
                                break
                            } else if (fb != null) {
                                // Le lecteur Cast refuse ce format : on repasse en DLNA, au même endroit.
                                Log.i("TvCastCast", "format refusé par Cast : repli sur le DLNA")
                                CastControl.disconnect()
                                val at = _state.value.position
                                exec { castAt(at, forceDlna = true) }
                                break
                            } else if (_state.value.notice?.res != R.string.err_cast_format) {
                                _state.update { it.copy(notice = Notice(R.string.err_cast_format, error = true)) }
                            }
                        }
                    } else {
                        val (p, d) = Dlna.position(r)
                        rel = p; dur = d; t = Dlna.transportState(r)
                    }
                    failures = 0
                    if (t == "PLAYING") { sawPlaying = true; if (playingSince == 0L) playingSince = System.currentTimeMillis() }
                    // Lecteur Cast fermé ou lecture arrêtée sur la télé (télécommande) : on s'arrête aussi, sans relance.
                    if ((t == "CLOSED" || t == "QUIT") && sawPlaying && !busy) { stoppedOnTv(if (t == "CLOSED") "lecteur Cast fermé" else "arrêtée sur la télé"); break }
                    // La télé se dit en lecture mais ne vient plus chercher la vidéo depuis 45 s : elle est partie sur
                    // une autre appli sans le dire (vu sur une LG : le téléphone restait « en lecture »).
                    // (Vidéo lue directement sur le PC : le relais n'en voit rien, on ne peut pas en juger.)
                    if (sawPlaying && !busy && !pcDirect && (t == "PLAYING" || t == "TRANSITIONING") && !_state.value.onPhone &&
                        System.currentTimeMillis() - castTime > 60_000 && proxy.idleForMs() > 45_000) {
                        stoppedOnTv("la télé ne lit plus la vidéo depuis 45 s ($t)"); break
                    }
                    if (pendingPause && !r.cast && t == "PLAYING" && !busy) {
                        runCatching { Dlna.pause(r) }.onSuccess { pendingPause = false }
                    }
                    if (t == "PLAYING" && rel > 0) lastPlaying = startOffset + rel
                    val grace = System.currentTimeMillis() - castTime < 12_000
                    _state.update { s ->
                        if (!s.active) return@update s
                        val phase = if (pendingPause) Phase.PAUSED else when (t) {
                            "PLAYING" -> Phase.PLAYING
                            "PAUSED_PLAYBACK", "PAUSED_RECORDING" -> Phase.PAUSED
                            "TRANSITIONING" -> Phase.BUFFERING
                            "STOPPED", "NO_MEDIA_PRESENT" -> if (grace) s.phase else Phase.STOPPED
                            else -> s.phase
                        }
                        s.copy(
                            phase = phase,
                            position = if (rel > 0 || t == "PLAYING") shownPosition(startOffset + rel, s.position) else s.position,
                            duration = when {
                                hlsDuration > 0 -> hlsDuration
                                dur > 0 -> dur
                                else -> s.duration
                            },
                        )
                    }
                    // La télé attend des données qui ne viennent pas, d'une appli du téléphone (Stremio…) :
                    // Android l'a très probablement mise en veille.
                    val st = _state.value
                    if (st.phase == Phase.BUFFERING) {
                        if (waitingSince == 0L) waitingSince = System.currentTimeMillis()
                        if (System.currentTimeMillis() - waitingSince > 15_000 && st.media?.fromPhoneApp == true &&
                            st.notice?.res != R.string.notice_source_asleep
                        ) {
                            _state.update { it.copy(notice = Notice(R.string.notice_source_asleep, sourceLabel(st.media))) }
                        }
                    } else waitingSince = 0L
                    // La télé n'a toujours pas démarré : souvent une télé en veille (elle répond sur le réseau, accepte
                    // la vidéo, mais reste « en transition » sans rien afficher). On le dit, sans rien couper.
                    if (!sawPlaying && !r.cast && System.currentTimeMillis() - castTime > 20_000 &&
                        (st.phase == Phase.BUFFERING || st.phase == Phase.SENDING) && st.notice == null
                    ) {
                        _state.update { it.copy(notice = Notice(R.string.notice_tv_not_starting, error = true)) }
                    }
                    if (sawPlaying && _state.value.notice?.res == R.string.notice_tv_not_starting) {
                        _state.update { it.copy(notice = null) }
                    }
                    // Arrivée au bout (la télé s'arrête près de la fin) : écran d'attente ou suite de l'album.
                    // Dans un album, la télé qui s'arrête après avoir lu la vidéo = fin : on enchaîne, même si
                    // elle n'a jamais annoncé de durée. Sinon, il faut être près de la fin connue (ou sans durée).
                    val total = _state.value.duration
                    val stopped = t == "STOPPED" || t == "NO_MEDIA_PRESENT"
                    val inAlbum = _state.value.slides?.isVideo == true
                    // Vidéo arrêtée loin de sa fin, ou dont on ignore la durée : quelqu'un l'a quittée à la télécommande. On
                    // ne renvoie rien (ni la suite de l'album, ni l'écran d'attente) : la télé reste où la personne l'a mise.
                    if (stopped && sawPlaying && !busy && !_state.value.live && !grace && quitEarly(lastPlaying, total, inAlbum)) {
                        stoppedOnTv("vidéo quittée à ${lastPlaying.toInt()} s sur ${total.toInt()}"); break
                    }
                    // Un direct ne finit jamais : si la télé l'arrête, on le renvoie une fois ; si elle l'arrête
                    // encore, on le dit (au lieu de basculer en silence sur l'écran d'attente).
                    // Direct arrêté par la télé après moins de 30 min de lecture : c'est quelqu'un qui l'a quitté à la
                    // télécommande, pas une télé qui coupe seule (vu sur une Philips, au bout d'une heure).
                    if (stopped && sawPlaying && !busy && _state.value.live && !inAlbum &&
                        System.currentTimeMillis() - playingSince < 30 * 60_000L) { stoppedOnTv("direct arrêté sur la télé"); break }
                    if (stopped && sawPlaying && !busy && _state.value.live && !inAlbum) {
                        Log.w("TvCast", "la télé a arrêté le direct (nouvel essai : ${!liveRetried})")
                        if (!liveRetried) {
                            liveRetried = true
                            val back = _state.value.liveBehind
                            exec { castAt(back, keepRetry = true) }
                        } else _state.update { it.copy(phase = Phase.STOPPED, notice = Notice(R.string.err_live_stopped, error = true)) }
                        break
                    }
                    if (stopped && sawPlaying && !busy &&
                        (inAlbum || total <= 0 || lastPlaying >= total - 20)
                    ) { onMediaEnded(); break }
                    // DLNA, durée connue : on passe à la suite juste avant la fin. Sinon la télé ferme son lecteur
                    // et repart sur sa dernière source (HDMI) avant qu'on lui envoie quoi que ce soit.
                    // (Jamais pour un direct : certaines télés lui donnent une durée qui ne veut rien dire.)
                    if (!r.cast && !_state.value.live && t == "PLAYING" && total > 5 && lastPlaying >= total - 2.5 && !busy &&
                        System.currentTimeMillis() >= holdPositionUntil
                    ) { onMediaEnded(); break }
                    // La télé a pris la vidéo mais reste coincée sans jamais la lire : en chargement, ou en pause sur la
                    // vidéo d'avant (celle d'un autre appareil). Seul un arrêt la débloque : arrêt, puis nouvel envoi, une fois.
                    val sinceCast = System.currentTimeMillis() - castTime
                    if (!sawPlaying && !busy && !r.cast && !stuckRetried && !castPaused && !pendingPause &&
                        (t == "TRANSITIONING" && sinceCast > 12_000 || t == "PAUSED_PLAYBACK" && sinceCast > 6_000)) {
                        stuckRetried = true
                        Log.w("TvCast", "la télé reste coincée ($t) sans lire la vidéo : arrêt puis nouvel envoi")
                        val again = lastCastStart
                        exec {
                            runCatching { Dlna.stop(r) }
                            delay(1500)
                            castAt(again, keepRetry = true)
                        }
                        break
                    }
                    // La télé a abandonné sans jamais lire (la Philips rate parfois le premier envoi, surtout en
                    // passant de l'écran d'attente au lecteur vidéo) : on renvoie une fois, comme on le ferait à la main.
                    if (stopped && !sawPlaying && !busy && !grace && !startRetried && !r.cast) {
                        startRetried = true
                        if (pcDirect) pcRelayed += r.host
                        Log.w("TvCast", "la télé n'a pas démarré la lecture : nouvel envoi")
                        val again = lastCastStart
                        exec { castAt(again, keepRetry = true) }
                        break
                    }
                    if (_state.value.phase == Phase.STOPPED) {
                        if (++stoppedTicks >= 3) { CastService.stop(app); break }
                    } else stoppedTicks = 0
                } catch (_: Exception) {
                    failures++
                    // La télé ne répond plus (partie sur une autre appli, éteinte) alors qu'elle lisait : on s'arrête.
                    if (failures >= 4 && sawPlaying && !busy) { stoppedOnTv("la télé ne répond plus"); break }
                }
            }
        }
    }

    /**
     * La télé s'est arrêtée à [last] secondes d'une vidéo de [total] (0 : inconnue) : quittée en route, ou finie ? Dans
     * un album, une vidéo sans durée ou sans position connue est tenue pour finie (on enchaîne).
     */
    internal fun quitEarly(last: Double, total: Double, inAlbum: Boolean): Boolean =
        if (total <= 0) !inAlbum else last > 0 && last < total - 20 && last < total * 0.9

    private fun sourceLabel(m: Media): String {
        val pkg = m.sourceApp ?: return app.getString(R.string.source_generic)
        return runCatching {
            val pm = app.packageManager
            pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString()
        }.getOrDefault(pkg)
    }


    // ------------------------------------------------------------------ commandes

    private fun sending() = _state.value.phase == Phase.SENDING || _state.value.phase == Phase.LOADING

    /** « Choisir une télé » depuis l'écran de lecture : la vidéo y partira dès la télé choisie. */
    fun castWhenTvChosen() {
        playOnTv = true
        if (_state.value.media != null) pendingCast = true
    }

    fun cast() {
        if (sending()) return
        if (!_state.value.onPhone) playOnTv = true
        exec { castAt(_state.value.media?.startSec ?: 0.0) }
    }

    /** Vrai si la vidéo passe par le DLNA de secours d'une télé Cast. */
    val usingFallback: Boolean get() = via != null

    /** Renvoie la vidéo par le DLNA de la télé (dépannage : format refusé par le lecteur Cast). */
    fun castWithDlna() {
        if (!sending()) exec {
            val at = if (_state.value.active) currentPosition() else _state.value.media?.startSec ?: 0.0
            if (_state.value.renderer?.cast == true) CastControl.disconnect()
            castAt(at, forceDlna = true)
        }
    }

    fun togglePlay() {
        remoteOn?.let { r ->
            _state.update { it.copy(phase = if (it.phase == Phase.PLAYING) Phase.PAUSED else Phase.PLAYING) }
            scope.launch { r.control("toggle") }
            return
        }
        pausedForPanel = false
        if (!sending()) exec { togglePlayNow() }
    }

    /** Vrai si l'appli a mis la vidéo en pause le temps d'un réglage (sous-titres). */
    @Volatile private var pausedForPanel = false

    /**
     * Juste avant de changer les sous-titres : la vidéo se met en pause (une fois), le temps du réglage.
     * Ouvrir le panneau sans rien changer ne coupe pas la lecture.
     */
    private fun pauseForAdjust() {
        val s = _state.value
        // Seulement si la vidéo joue vraiment : pendant le chargement, la télé refuse Pause (erreur 701).
        // Sur le téléphone, le changement est immédiat : rien à mettre en pause.
        if (pausedForPanel || s.onPhone || s.slides != null || s.phase != Phase.PLAYING) return
        pausedForPanel = true
        exec {
            val r = target() ?: return@exec
            runCatching { if (r.cast) CastControl.pause(r) else Dlna.pause(r) }
                .onSuccess { _state.update { it.copy(phase = Phase.PAUSED) } }
        }
    }

    /** Réglage refermé : la lecture reprend si c'est l'appli qui l'avait mise en pause. */
    fun panelClosed() {
        if (!pausedForPanel) return
        pausedForPanel = false
        delayJob?.let { j -> if (j.isActive) { scope.launch { j.join(); exec { resumeIfPaused() } }; return } }
        exec { resumeIfPaused() }
    }

    private suspend fun resumeIfPaused() {
        if (_state.value.phase == Phase.PAUSED) togglePlayNow()
    }

    private suspend fun togglePlayNow() {
        val s = _state.value
        if (s.onPhone) {
            when (s.phase) {
                Phase.PLAYING, Phase.BUFFERING -> { if (s.live) liveClock.update(true); PhoneEngine.pause() }
                Phase.PAUSED -> { if (s.live) liveClock.update(false); PhoneEngine.resume() }
                else -> castAt(if (s.phase == Phase.STOPPED && s.duration > 0 && s.position < s.duration - 5) s.position else 0.0)
            }
            return
        }
        val r = target() ?: throw NoTv()
        when (s.phase) {
            Phase.PLAYING, Phase.BUFFERING -> {
                if (r.cast) CastControl.pause(r) else pauseWhenReady(r)
                if (s.live) { livePausedAt = System.currentTimeMillis(); liveClock.update(true) }
                _state.update { it.copy(phase = Phase.PAUSED) }
            }
            Phase.PAUSED -> {
                if (pendingPause) {
                    // La pause n'avait pas encore été appliquée (télé en chargement) : on l'annule simplement.
                    pendingPause = false
                    _state.update { it.copy(phase = Phase.BUFFERING) }
                    return
                }
                if (r.cast) CastControl.play(r) else TvSteps.playWhenReady(r)
                // Direct : la lecture reprend là où elle s'était figée ; le retard sur le direct a grandi d'autant.
                livePausedAt = 0L
                // Direct : la télé reprend là où elle s'était figée ; la pause compte dans le retard.
                val b = if (s.live) liveClock.update(false) else s.liveBehind
                _state.update { it.copy(phase = Phase.PLAYING, liveBehind = b) }
            }
            else -> { playOnTv = true; castAt(if (s.phase == Phase.STOPPED && s.duration > 0 && s.position < s.duration - 5) s.position else 0.0) }
        }
    }

    // ------------------------------------------------------------------ déplacement dans la vidéo et direct

    internal var seekJob: Job? = null
    @Volatile private var holdPositionUntil = 0L
    /** Moment visé par le dernier déplacement : affiché tel quel jusqu'à ce que le lecteur y soit vraiment. */
    @Volatile private var seekTarget: Double? = null

    /**
     * Position à afficher : celle que donne le lecteur, sauf juste après un déplacement. Tant qu'il n'a pas rejoint
     * le moment visé (déplacement pas encore fait, ou ancien état reçu en retard), on garde le moment visé : pas
     * d'allers-retours « 50:33 → 50:43 → 50:33 » à l'écran.
     */
    private fun shownPosition(reported: Double, current: Double): Double {
        val t = seekTarget ?: return reported
        if (kotlin.math.abs(reported - t) < 2.5 || System.currentTimeMillis() > holdPositionUntil) {
            seekTarget = null
            return reported
        }
        return current
    }

    /**
     * Les appuis rapprochés (±10 s, glissement) sont regroupés : la télé refuse un déplacement
     * reçu pendant qu'elle traite le précédent (erreur UPnP 710 sur les Philips Titan OS).
     */
    fun seekTo(seconds: Double, debounceMs: Long = 350) {
        val s = _state.value
        val target = seconds.coerceIn(0.0, if (s.duration > 0) s.duration - 1 else Double.MAX_VALUE)
        remoteOn?.let { r ->
            _state.update { it.copy(position = target) }
            holdPositionUntil = System.currentTimeMillis() + 2500
            scope.launch { r.control("seek", target) }
            return
        }
        _state.update { it.copy(position = target) }
        seekTarget = target
        holdPositionUntil = System.currentTimeMillis() + debounceMs + 6000
        seekJob?.cancel()
        seekJob = scope.launch {
            delay(debounceMs)
            exec { doSeek(target) }
        }
    }

    fun skip(delta: Double) {
        val s = _state.value
        if (remoteOn != null) { seekTo(s.position + delta); return }
        if (!s.live) { seekTo(s.position + delta, debounceMs = 700); return }
        // Direct : on remonte (ou redescend) dans ce que garde le flux ; le flux est renvoyé avec ce retard.
        if (!s.active || !s.continuous) return
        // Par rapport à ce qu'on regarde à l'instant de l'appui (et pas une fois le chargement fait).
        liveSeek((currentBehind() - delta).coerceIn(0.0, maxLiveBack(s)), 700)
    }

    /** Direct : retour au direct. */
    fun goLive() {
        val s = _state.value
        if (!s.live || sending()) return
        seekJob?.cancel()
        exec { castAt(0.0) }
    }

    /** Direct : se placer à ce retard (en secondes) sur le direct, depuis la barre de lecture. */
    fun seekLive(behind: Double) {
        val s = _state.value
        if (!s.live || !s.active || !s.continuous) return
        liveSeek(behind.coerceIn(0.0, maxLiveBack(s)), 300)
    }

    /** Déplacement demandé dans le direct, pas encore envoyé : (retard voulu, moment de l'appui). */
    @Volatile private var pendingLive: Pair<Double, Long>? = null

    /** Retard de ce qu'on regarde, maintenant (y compris un déplacement demandé à l'instant). */
    private fun currentBehind(): Double = pendingLive?.let { (b, at) -> b + (System.currentTimeMillis() - at) / 1000.0 }
        ?: liveClock.update(_state.value.phase == Phase.PLAYING)

    private fun liveSeek(target: Double, debounceMs: Long) {
        val at = System.currentTimeMillis()
        pendingLive = target to at
        livePausedAt = 0L
        _state.update { it.copy(liveBehind = target) }
        seekJob?.cancel()
        seekJob = scope.launch {
            delay(debounceMs)
            // Le direct a avancé pendant l'attente : on vise toujours le même moment du programme.
            val (b, t) = pendingLive ?: return@launch
            pendingLive = null
            exec { castAt(b + (System.currentTimeMillis() - t) / 1000.0) }
        }
    }

    private val liveClock = LiveClock()

    /** On peut remonter dans tout ce que garde le flux (ou l'enregistrement), moins les derniers morceaux. */
    fun maxLiveBack(s: CastState) = (s.liveWindow - 5).coerceAtLeast(0.0)

    /** Direct enregistré par le téléphone : (retard de la télé, jusqu'où on peut remonter), en secondes. */
    private fun liveRecording(): Pair<Double, Double>? =
        if (_state.value.live) remoteId?.let { proxy.liveStatus(it) } else null

    /** Direct en pause : depuis quand (pour compter le retard pris). */
    @Volatile private var livePausedAt = 0L

    private suspend fun doSeek(target: Double) {
        val s = _state.value
        if (s.onPhone) { PhoneEngine.seekTo(target); return }
        val r = target() ?: throw NoTv()
        if (r.cast) {
            CastControl.seek(r, target)
            holdPositionUntil = maxOf(holdPositionUntil, System.currentTimeMillis() + 1500)
            return
        }
        if (s.isHls && s.continuous) { castAt(target); return }
        TvSteps.waitUntilSettled(r)
        try {
            Dlna.seek(r, target)
        } catch (e: TvError) {
            // Télé encore occupée : on attend qu'elle soit prête et on réessaie une fois.
            delay(800)
            TvSteps.waitUntilSettled(r)
            Dlna.seek(r, target)
        }
        castTime = System.currentTimeMillis()
        holdPositionUntil = maxOf(holdPositionUntil, System.currentTimeMillis() + 1500)
    }

    /** Pause demandée pendant que la télé chargeait : appliquée dès qu'elle lit (voir le suivi). */
    @Volatile private var pendingPause = false

    /**
     * Pause : pendant un chargement, certaines télés répondent « 701 Transition not available ». On attend
     * qu'elle soit prête ; si elle charge encore, la pause est mise de côté et appliquée dès qu'elle lit.
     */
    private suspend fun pauseWhenReady(r: Renderer) {
        try {
            Dlna.pause(r)
            pendingPause = false
        } catch (e: TvError) {
            TvSteps.waitUntilSettled(r, 5000)
            runCatching { Dlna.pause(r) }
                .onSuccess { pendingPause = false }
                .onFailure { pendingPause = true; Log.i("TvCast", "pause mise de côté : la télé charge encore") }
        }
    }

    /** Annule le chargement ou l'envoi en cours, et revient à l'arrêt. */
    fun cancel() {
        if (remoteOn != null) { stop(); return }
        pendingCast = false
        running?.cancel()
        // Tout de suite à l'écran, même si la télé ou la source met du temps à répondre à la demande annulée
        // (la commande annulée s'arrête dès qu'elle reprend la main ; l'arrêt de la télé suit derrière).
        pollJob?.cancel()
        _state.update { it.copy(phase = Phase.IDLE, notice = null, position = 0.0) }
        stop()
    }

    /**
     * Arrêter : la télé affiche l'écran d'attente de l'appli au lieu de quitter le lecteur (un vrai
     * « Stop » renvoie beaucoup de télés sur leur dernière source, HDMI…). « Se déconnecter » libère la télé.
     */
    /**
     * La lecture a été quittée sur la télé (télécommande) : l'appli s'arrête aussi, sans rien renvoyer à la télé
     * (ni relance, ni écran d'attente).
     */
    fun stoppedOnTv(why: String) = exec {
        Log.i("TvCast", "lecture quittée sur la télé : $why")
        AmbLog.add("lecture quittée sur la télé : $why")
        proxy.stopLive()
        Album.slideJob?.cancel(); seekJob?.cancel(); pollJob?.cancel()
        Album.stopStream()
        _state.update { it.copy(phase = Phase.STOPPED, notice = null, slides = it.slides?.copy(auto = false)) }
        CastService.stop(app)
    }

    /**
     * Le dernier qui lance gagne : un autre appareil (le PC relié) vient de lancer sa vidéo sur la télé [tv] (à [host]), celle où
     * ce téléphone passe la sienne. Il la lâche aussitôt, sans rien envoyer à la télé (ni arrêt, ni relance, ni écran
     * d'attente) ; l'écran de lecture montre ensuite celle du PC.
     */
    fun takenBack(host: String, tv: String, why: String) = exec {
        val s = _state.value
        val r = _state.value.renderer ?: return@exec
        if (!com.rollandostudio.universaltvcast.pc.PcRemote.sameTv(r, host, tv) && via?.let { com.rollandostudio.universaltvcast.pc.PcRemote.sameTv(it, host, tv) } != true) return@exec
        if (s.onPhone || remoteOn != null || !(s.active || sending())) return@exec
        Log.i("TvCast", "télé reprise par un autre appareil : $why")
        AmbLog.add("télé reprise par un autre appareil : $why")
        pendingCast = false
        proxy.stopLive()
        Album.slideJob?.cancel(); seekJob?.cancel(); pollJob?.cancel()
        Album.stopStream()
        _state.update { it.copy(phase = Phase.STOPPED, notice = null, idle = false, slides = it.slides?.copy(auto = false)) }
        CastService.stop(app)
    }

    fun stop(keepRecording: Boolean = false) = exec {
        remoteOn?.let { r ->
            remoteOn = null; remoteJob?.cancel()
            r.control("stop")
            _state.update { it.copy(phase = Phase.STOPPED, remote = null) }
            return@exec
        }
        // Passage télé → téléphone : l'enregistrement du direct continue (on garde de quoi revenir en arrière).
        if (!keepRecording) proxy.stopLive()
        if (_state.value.onPhone) {
            PhoneEngine.stop()
            _state.update { it.copy(phase = Phase.STOPPED) }
            return@exec
        }
        Album.slideJob?.cancel()
        seekJob?.cancel()
        _state.update { it.copy(slides = it.slides?.copy(auto = false)) }
        pollJob?.cancel()
        val r = target()
        if (r != null && runCatching { showIdle() }.isFailure) {
            Album.stopStream()
            if (r.cast) CastControl.stop(r) else runCatching { Dlna.stop(r) }
        }
        _state.update { it.copy(phase = Phase.STOPPED) }
        CastService.stop(app)
    }

    fun changeVolume(delta: Int) = exec {
        // Lecture pilotée par une autre appli (PC relié) : le volume passe par elle.
        if (remoteOn?.hasVolume == true) { _state.value.volume?.let { setVolume(it + delta) }; return@exec }
        val r = target() ?: throw NoTv()
        val current = _state.value.volume ?: if (r.cast) CastControl.volume() else Dlna.getVolume(r)
        val v = (current + delta).coerceIn(0, 100)
        _state.update { it.copy(volume = v) }
        if (r.cast) CastControl.setVolume(v) else Dlna.setVolume(r, v)
    }

    /**
     * Curseur de volume : la valeur affichée suit le doigt tout de suite ; la télé ne reçoit que la dernière demandée
     * (une seule commande à la fois, les intermédiaires sont sautées).
     */
    @Volatile private var wantedVolume = -1
    @Volatile private var volumeSending = false
    fun setVolume(v: Int) {
        val x = v.coerceIn(0, 100)
        _state.update { it.copy(volume = x) }
        wantedVolume = x
        if (volumeSending) return
        remoteOn?.takeIf { it.hasVolume }?.let { remote ->
            volumeSending = true
            scope.launch {
                try {
                    var sent = -1
                    while (wantedVolume != sent) { sent = wantedVolume; remote.control("volume", sent.toDouble()) }
                } finally { volumeSending = false }
            }
            return
        }
        val r = target() ?: return
        volumeSending = true
        scope.launch {
            try {
                var sent = -1
                while (wantedVolume != sent) {
                    sent = wantedVolume
                    runCatching { if (r.cast) CastControl.setVolume(sent) else Dlna.setVolume(r, sent) }
                        .onFailure { Log.i("TvCast", "volume refusé : ${it.message}") }
                }
            } finally { volumeSending = false }
        }
    }

    fun setContinuous(on: Boolean) = exec {
        Library.setContinuous(on)
        val s = _state.value
        _state.update { it.copy(continuous = on) }
        if (s.active && s.isHls && s.continuous != on) castAt(s.position)
    }

    // ------------------------------------------------------------------ langue et sous-titres (réglages)

    /** Choisit la piste son (langue) ; la vidéo reprend au même endroit avec elle. */
    fun selectAudio(index: Int) {
        val s = _state.value
        val t = s.audioTracks.getOrNull(index) ?: return
        if (index == s.audioIndex) return
        val fileVoice = !t.uri.startsWith("http") && !t.uri.startsWith(Dash.AUDIO)
        if (fileVoice && !s.onPhone) return // sur la télé, la voix d'un fichier se choisit avec sa télécommande
        if (!fileVoice) proxy.audioChoice = t.uri
        _state.update { it.copy(audioIndex = index) }
        if (s.onPhone) PhoneEngine.selectAudio(t.name, t.lang, index)
        else if (s.active) exec { castAt(currentPosition()) }
    }

    fun selectSubtitle(index: Int) {
        pauseForAdjust()
        selectSubtitleNow(index)
    }

    /** Lecture sur le téléphone : une piste de la vidéo elle-même ([PhoneEngine.textTracks]), ou aucune (-1). Rien à recharger. */
    fun selectPhoneText(index: Int) {
        PhoneEngine.selectText(index)
        exec { _state.update { it.copy(subIndex = -1) }; loadSubtitle() }
    }

    private fun selectSubtitleNow(index: Int) = exec {
        _state.update { it.copy(subIndex = index) }
        loadSubtitle()
        val s = _state.value
        if (s.active) castAt(currentPosition(), paused = pausedForPanel)
    }

    private var delayJob: Job? = null

    /**
     * Décale les sous-titres (±). Les appuis rapprochés sont regroupés : la télé ne recharge qu'une fois,
     * à l'endroit où elle en est.
     */
    fun shiftSubtitles(delta: Double) {
        val v = (Math.round((_state.value.subDelay + delta) * 10) / 10.0).coerceIn(-60.0, 60.0)
        if (v == _state.value.subDelay) return
        pauseForAdjust()
        _state.update { it.copy(subDelay = v) }
        delayJob?.cancel()
        delayJob = scope.launch {
            delay(1300)
            exec {
                applySubtitle()
                val s = _state.value
                if (s.active && rawSubtitle != null) castAt(currentPosition(), paused = pausedForPanel)
            }
        }
    }

    fun resetSubtitleDelay() = shiftSubtitles(-_state.value.subDelay)

    /** Position exacte de la lecture (le lecteur Cast la connaît à la seconde près). */
    private suspend fun currentPosition(): Double {
        val r = target()
        if (r?.cast == true) runCatching { CastControl.snapshot().first }.getOrNull()?.takeIf { it > 0 }?.let { return it }
        return _state.value.position
    }

    fun addSubtitle(uri: Uri, name: String) {
        pauseForAdjust()
        addSubtitleNow(uri, name)
    }

    private fun addSubtitleNow(uri: Uri, name: String) = exec {
        val m = _state.value.media ?: return@exec
        val subs = m.subs + SubSource(uri.toString(), name)
        _state.update { it.copy(media = m.copy(subs = subs), subIndex = subs.lastIndex) }
        loadSubtitle()
        val s = _state.value
        if (s.active && s.subIndex >= 0) castAt(currentPosition(), paused = pausedForPanel)
    }
}
