package com.rollandostudio.universaltvcast.browser

import android.net.Uri
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.WebResourceRequest
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import com.rollandostudio.universaltvcast.cast.Media
import com.rollandostudio.universaltvcast.cast.SubSource
import com.rollandostudio.universaltvcast.cast.TvCast
import com.rollandostudio.universaltvcast.data.Library
import com.rollandostudio.universaltvcast.net.Http
import com.rollandostudio.universaltvcast.net.Mime
import com.rollandostudio.universaltvcast.net.Parallel
import com.rollandostudio.universaltvcast.proxy.Bytes
import com.rollandostudio.universaltvcast.util.Io

/** Une vidéo repérée dans la page. */
data class Found(
    val url: String, val hls: Boolean, val headers: Map<String, String>, val pageTitle: String, val pageUrl: String,
    /** Pour un flux HLS « principal » : nombre de qualités et la meilleure (ex. 5 et 1080). */
    val qualities: Int = 0, val maxHeight: Int = 0,
    /** Image sans son (le site sert le son à part) et son pas encore trouvé : proposée, mais signalée. */
    val silent: Boolean = false,
    /** Liste HLS du son servi à part, recollé à l'image par le relais. */
    val audio: String? = null,
    /** Durée en secondes si on la connaît (null : inconnue ; 0 : direct). */
    val duration: Double? = null,
) {
    /** Très courte : presque toujours une pub ou une bande-annonce. */
    val short: Boolean get() = duration != null && duration in 0.5..60.0
    /**
     * Nom à montrer : le titre de la page (« Prisonnière 951 (1/4) ») quand le nom du fichier est technique
     * (« 130430-001-A.m3u8 », « index.m3u8 », identifiant…) ; sinon le nom du fichier (« Vacances.mp4 »).
     */
    val label: String
        get() {
            val name = Uri.decode(url.substringBefore('?').substringAfterLast('/'))
            val base = name.substringBeforeLast('.').lowercase()
            // Technique aussi : un nom en un seul bloc avec des tirets bas (« charlie_chaplin_film_fest_512k »).
            // Un nom qui reprend l'identifiant de la page (« xjfs17.m3u8 » de …/video/xjfs17) est technique aussi.
            val pageId = base.length >= 4 && Uri.parse(pageUrl).pathSegments.any { it.equals(base, ignoreCase = true) }
            val technical = !name.contains('.') || base in TECHNICAL || name.count { it.isDigit() } >= 5 || pageId ||
                (base.contains('_') && !base.contains(' ')) ||
                Regex("[a-z0-9]{20,}").containsMatchIn(base)
            // Sans les fins de titre du genre « – Regarder le film complet » / « – Watch now ».
            val title = PageTitle.display(pageTitle, Uri.parse(pageUrl).host.orEmpty())
            return (if (technical && title.isNotBlank()) title else name).take(60).ifEmpty { url.take(60) }
        }

    private companion object {
        val TECHNICAL = setOf("index", "master", "playlist", "manifest", "stream", "video", "chunklist", "main", "live", "prog_index", "media", "play", "get")
    }
    val host: String get() = runCatching { Uri.parse(url).host?.removePrefix("www.") }.getOrNull() ?: ""
}

/** Repère les vidéos que la page charge (réseau et balises <video>). */
// Expressions compilées une fois : elles servent pour chaque requête de la page et chaque vidéo candidate.
private val ARCHIVED = Regex("/\\d{14}(!|%21)")
private val HEIGHT_IN_NAME = Regex("(?<![0-9])(2160|1440|1080|720|576|480|360|240|144)p?(?![0-9])")
private val FOUR_K = Regex("(?<![a-z0-9])4k(?![a-z0-9])")
private val URI_ATTR = Regex("URI=\"([^\"]+)\"")
private val RESOLUTION = Regex("RESOLUTION=\\d+x(\\d+)")
private val EXTINF = Regex("#EXTINF:([0-9.]+)")

class VideoSniffer {
    private val _found = MutableStateFlow<List<Found>>(emptyList())
    val found: StateFlow<List<Found>> = _found

    @Volatile var pageUrl: String = ""
    /** Titre de la page, sans le nom du site quand la page le déclare (og:site_name, ex. « Maternelle Éducatif »). */
    @Volatile var pageTitle: String = ""
        set(v) {
            field = PageTitle.withoutSite(v, siteName)
            // Titre arrivé (ou changé) après la vidéo (sites qui chargent leur titre ensuite : Dailymotion…).
            val page = pageUrl
            synchronized(this) {
                if (_found.value.any { it.pageUrl == page && it.pageTitle != field })
                    _found.value = _found.value.map { if (it.pageUrl == page) it.copy(pageTitle = field) else it }
            }
        }
    /** Nom du site déclaré par la page (og:site_name). */
    @Volatile private var siteName: String? = null
    /** Image de la page (og:image, affiche de la vidéo) : illustre le favori. */
    @Volatile var pageImage: String? = null
    /** Lien « épisode suivant » trouvé dans la page (lien marqué suivant, ou « Épisode suivant », « Next »…). */
    @Volatile var nextEpisode: String? = null
    @Volatile var userAgent: String = ""
    /** L'utilisateur vient de lancer une vidéo dans la page (lecteur du site, avec le son) : passer au lecteur de l'appli. */
    @Volatile var onUserPlay: (() -> Unit)? = null
    /** Appui long sur une vidéo de la page (pas sur du texte : la sélection reste celle du téléphone). */
    @Volatile var onVideoPress: (() -> Unit)? = null

    private val fileExt = setOf("mp4", "webm", "mkv", "m4v", "mov", "avi", "mp3", "m4a")

    /** La page a demandé une protection DRM (Netflix, Disney+…) : sa vidéo ne peut être lue que dans le site. */
    @Volatile var drm = false

    fun reset() {
        drm = false
        inlineKey = null; inlineText = null; inlineDone.clear()
        _found.value = emptyList(); hidden.clear(); probed.clear(); misses.clear(); audioList = null; pageImage = null; nextEpisode = null; lastLogged = -1
        siteName = null
        _tracks.clear()
    }

    /** Sous-titres déclarés par le lecteur de la page (balises <track> : Wikimedia Commons, PeerTube…). */
    private val _tracks = java.util.concurrent.CopyOnWriteArrayList<SubSource>()
    /** Langue du téléphone d'abord (« français (fr) » avant les 40 autres de Wikimedia). */
    val tracks: List<SubSource>
        get() {
            val lang = java.util.Locale.getDefault().language
            return _tracks.sortedByDescending { trackLang[it.uri] == lang }
        }
    private val trackLang = java.util.concurrent.ConcurrentHashMap<String, String>()

    /** Dernière piste son seule repérée sur la page (pour la recoller à l'image). */
    @Volatile private var audioList: String? = null

    /** Extensions qui ne sont jamais des vidéos : inutile de les vérifier. */
    private val notMedia = setOf("js", "css", "png", "jpg", "jpeg", "gif", "webp", "svg", "ico", "woff", "woff2", "ttf",
        "json", "html", "htm", "php", "xml", "txt", "vtt", "srt", "ts", "m4s", "aac", "key", "wasm", "map")
    /** Mots qui trahissent une vidéo servie sans extension (lecteurs de streaming). */
    private val hint = Regex("(?i)(m3u8|/hls|playlist|master|manifest|/video|/stream|/play|/get_?file|/mp4|/media)")
    private val probed = java.util.Collections.synchronizedSet(HashSet<String>())
    /** Adresse « jeton » opaque (ex. /v/kPZ3OslEkQ5-qlc_…) : beaucoup de lecteurs servent ainsi leurs listes HLS. */
    private val token = Regex("^/[A-Za-z0-9_-]{1,12}/[A-Za-z0-9_-]{24,}$|^/[A-Za-z0-9_-]{32,}$")
    /** Préfixes déjà vérifiés : réponses non vidéo (morceaux, API…) et vidéo trouvée. Au-delà, on ne vérifie plus. */
    private val misses = java.util.concurrent.ConcurrentHashMap<String, Int>()
    private fun prefixOf(u: Uri) = (u.host ?: "") + "/" + (u.pathSegments.firstOrNull() ?: "")

    fun inspect(req: WebResourceRequest) {
        val url = req.url.toString()
        if (!url.startsWith("http") || req.isForMainFrame) return
        val ext = Mime.ext(url)
        // Une liste HLS se termine par .m3u8 dans son chemin ; pas « m3u8 » au milieu des paramètres (mesures
        // d'audience d'Arte, journaux de lecteurs…), qui faisaient apparaître des dizaines de fausses vidéos.
        val hls = ext == "m3u8" || ext == "mpd" || req.url.path.orEmpty().endsWith(".m3u8", ignoreCase = true)
        if (AdBlock.isAd(req.url)) return
        if (hls || ext in fileExt) { add(url, hls, req.requestHeaders); return }
        // Adresse sans extension connue : un lecteur vidéo qui demande « à partir de l'octet 0 », ou une adresse
        // qui y ressemble. On vérifie ce que c'est (quelques octets) avant de la proposer.
        if (ext in notMedia) return
        val range = req.requestHeaders.entries.firstOrNull { it.key.equals("range", true) }?.value
        val path = req.url.path ?: ""
        if (path.contains("/api/")) return
        if (range?.startsWith("bytes=0-") == true || hint.containsMatchIn(path) || token.matches(path)) {
            val prefix = prefixOf(req.url)
            if ((misses[prefix] ?: 0) >= 4) return
            probe(url, req.requestHeaders, prefix)
        }
    }

    /** Regarde les premiers octets : liste HLS (#EXTM3U), MP4 (ftyp), WebM/MKV, ou type annoncé vidéo. */
    private fun probe(url: String, headers: Map<String, String>, prefix: String) {
        if (probed.size > 80 || !probed.add(url) || _found.value.any { it.url == url }) return
        Parallel.background {
            runCatching {
                val clean = headers.filterKeys { !it.equals("range", true) && !it.equals("accept-encoding", true) }
                val c = Http.open(url, clean, "bytes=0-1023", connectTimeout = 6000, readTimeout = 6000)
                try {
                    val type = c.contentType.orEmpty().lowercase()
                    val head = c.inputStream.use { ins -> ByteArray(1024).let { b -> val n = ins.read(b); if (n > 0) b.copyOf(n) else ByteArray(0) } }
                    val text = String(head, Charsets.ISO_8859_1)
                    val isHls = type.contains("mpegurl") || text.trimStart().startsWith("#EXTM3U") ||
                        type.contains("dash+xml") || text.contains("<MPD")
                    val isFile = type.startsWith("video/") || (head.size > 8 && text.substring(4, 8) == "ftyp") ||
                        (head.size > 4 && head[0] == 0x1A.toByte() && head[1] == 0x45.toByte() && head[2] == 0xDF.toByte())
                    // Morceaux d'un flux déjà trouvé (listes de variantes, fragments vidéo), ou fichier trop petit pour
                    // être un épisode : ce n'est pas une vidéo à proposer. Au bout de 4, on laisse ce préfixe.
                    val sameAsHls = _found.value.any { it.hls && prefixOf(Uri.parse(it.url)) == prefix }
                    val total = c.getHeaderField("Content-Range")?.substringAfterLast('/')?.toLongOrNull()
                    val tiny = total != null && total < 8_000_000
                    val keep = (isHls && !(sameAsHls && text.contains("#EXTINF"))) || (isFile && !sameAsHls && !tiny)
                    if (keep) add(url, isHls, headers)
                    else misses.merge(prefix, 1, Int::plus)
                } finally { c.disconnect() }
            }
        }
    }


    fun add(url0: String, hls: Boolean, reqHeaders: Map<String, String> = emptyMap()) {
        // Le « #… » final (« …_h264_aac.m3u8#cell=cf3 ») n'est jamais envoyé au serveur : même adresse sans lui.
        val url = url0.substringBefore('#')
        // Manifestes DASH / Smooth Streaming (Wikimedia, certains lecteurs) : ni le lecteur du téléphone ni les télés
        // DLNA ne les lisent ; la même vidéo est presque toujours proposée aussi en fichier ou en HLS.
        // Smooth Streaming et HDS (Flash) : abandonnés par les sites, ni le téléphone ni les télés ne les lisent.
        // Le DASH (.mpd), lui, est gardé : traité comme une liste HLS (flux continu vers la télé).
        if (Mime.ext(url) in setOf("ism", "f4m")) return
        // Ogg Theora (vieux fichiers de Wikimedia) : ni les télés ni le lecteur du téléphone ne le lisent ; le site
        // en propose presque toujours une version WebM ou MP4.
        if (Mime.ext(url) in setOf("ogv", "ogg")) return
        // Ancienne version archivée d'un fichier (Wikimedia : « …/archive/…/20120806143806!Film.ogv »).
        if (ARCHIVED.containsMatchIn(url)) return
        // Morceaux d'un flux découpé (DASH, MSE : « init-1.3x1080p.vp9.webm », « chunk-0-00001… », « segment_12.mp4 ») :
        // pas une vidéo à part entière.
        val file = url.substringBefore('?').substringAfterLast('/')
        if (SEGMENT.containsMatchIn(file)) return
        // En-têtes de pistes (« video_init.mp4 ») et vidéo muette d'essai de la lecture automatique (Plex).
        if (NOT_A_VIDEO.containsMatchIn(file)) return
        // La page elle-même (« …/wiki/File:Film.webm ») n'est pas la vidéo.
        if (url.substringBefore('#') == pageUrl.substringBefore('#')) return
        // Plusieurs fils peuvent trouver la même vidéo en même temps : une seule fois dans la liste, et pas plus de 15.
        synchronized(this) {
            if (_found.value.any { it.url == url } || _found.value.size >= 15) return
            // La même liste HLS demandée deux fois avec d'autres paramètres (jetons, mesures : Dailymotion) : une seule.
            // Y compris depuis un autre serveur du même site (cdndirector.dailymotion.com / dmxleo.dailymotion.com).
            if (hls && _found.value.any { it.hls && sameStream(it.url, url) }) return
            // Déjà couvert par une liste maîtresse du même dossier (morceau, piste, variante) : rien de plus à proposer.
            val dir = url.substringBefore('?').substringBeforeLast('/')
            if (_found.value.any { it.qualities > 0 && it.url.substringBefore('?').substringBeforeLast('/') == dir }) return
            // Piste ou variante d'une liste déjà repérée (« 130430-001-A_aud_VF… » de « 130430-001-A.m3u8 »), même si
            // cette liste n'est pas encore examinée : on ne la montre jamais seule.
            if (_found.value.any { it.hls && baseOf(url).startsWith(baseOf(it.url) + "_") }) return
            // Morceaux d'une liste HLS servis en un seul fichier (PeerTube : « …-720-fragmented.mp4 », parfois depuis
            // un miroir) : la liste les contient déjà.
            val fragment = !hls && FRAGMENT.containsMatchIn(url.substringBefore('?'))
            if (fragment && _found.value.any { it.hls }) return
            // La liste qui regroupe arrive après ses pistes : elle les remplace tout de suite.
            if (hls) _found.value = _found.value.filter { !baseOf(it.url).startsWith(baseOf(url) + "_") && !FRAGMENT.containsMatchIn(it.url.substringBefore('?')) }
            // La même vidéo en plusieurs qualités (Wikimedia : 240p, 480p, 1080p, original ; PeerTube : -360, -720…) :
            // une seule proposition, la meilleure pour la télé.
            if (!hls) {
                val stem = stemOf(url)
                val twin = _found.value.firstOrNull { !it.hls && it.host == Uri.parse(url).host?.removePrefix("www.") && stemOf(it.url) == stem }
                if (twin != null && stem.isNotEmpty()) {
                    if (fileScore(url) <= fileScore(twin.url)) { hidden += url; return }
                    hidden += twin.url
                    _found.value = _found.value.filter { it.url != twin.url }
                }
            }
            addLocked(url, hls, reqHeaders)
        }
    }

    private fun addLocked(url: String, hls: Boolean, reqHeaders: Map<String, String>) {
        val headers = LinkedHashMap<String, String>()
        for ((k, v) in reqHeaders) {
            if (k.equals("range", true) || k.equals("accept-encoding", true)) continue
            headers[k] = v
        }
        if (headers.keys.none { it.equals("user-agent", true) } && userAgent.isNotEmpty()) headers["User-Agent"] = userAgent
        if (headers.keys.none { it.equals("referer", true) } && pageUrl.isNotEmpty()) headers["Referer"] = pageUrl
        if (headers.keys.none { it.equals("origin", true) }) {
            val ref = headers.entries.firstOrNull { it.key.equals("referer", true) }?.value
            runCatching { Uri.parse(ref) }.getOrNull()?.let { u -> if (u.scheme != null && u.host != null) headers["Origin"] = "${u.scheme}://${u.host}" }
        }
        CookieManager.getInstance().getCookie(url)?.takeIf { it.isNotBlank() }?.let { headers["Cookie"] = it }
        if (url in hidden) return
        val f = Found(url, hls, headers, pageTitle, pageUrl)
        // Une liste HLS « maître » passe avant le reste ; les fichiers après.
        _found.value = sorted(_found.value + f)
        if (hls) inspectHls(f) else inspectFile(f)
    }

    /** Les plus longues d'abord (le film avant les pubs de 12 s) ; durée inconnue : les HLS d'abord. */
    /** Nom de fichier sans extension (« 127960-000-A »). */
    private fun baseOf(u: String) = Uri.decode(u.substringBefore('?').substringAfterLast('/')).substringBeforeLast('.')

    /** Même chemin sur le même site (domaine principal), quels que soient le serveur et les paramètres. */
    private fun sameStream(a: String, b: String): Boolean {
        val ua = Uri.parse(a); val ub = Uri.parse(b)
        fun site(h: String?) = h.orEmpty().split('.').takeLast(2).joinToString(".")
        return ua.path == ub.path && site(ua.host) == site(ub.host)
    }

    private val NOT_A_VIDEO = Regex("(?i)_init\\.(mp4|m4a|webm)$|^auto-?play-(sample|test)\\.")
    private val FRAGMENT = Regex("(?i)-fragmented\\.mp4$")
    private val SEGMENT = Regex("(?i)^(init|chunk|segment|seg|frag|fragment)[-_.]?\\d*([-_.]\\d+)*[-_.]")

    /** Repères de qualité ou de format dans un nom de fichier (« .480p.vp9.webm », « -720.mp4 », « _1080p_h264 »). */
    private val QUALITY_TOKEN = Regex("^((144|240|360|400|480|540|576|720|1080|1440|2160)p?|\\d{3,5}k|[248]k|uhd|fhd|hd|sd|low|lo|high|hi|medium|mid|vp8|vp9|av1|h264|h265|hevc|x264|x265|mpeg4|fragmented|webm|ogv|ogg|mp4|m4v|mov|mkv)$")

    /** Nom de la vidéo sans ses repères de qualité : deux qualités d'une même vidéo ont le même. */
    internal fun stemOf(u: String): String = runCatching { java.net.URLDecoder.decode(u.substringBefore('?').substringAfterLast('/').replace("+", "%2B"), "UTF-8") }
        .getOrDefault(u.substringBefore('?').substringAfterLast('/')).lowercase()
        .split('.', '_', '-', ' ').filter { it.isNotEmpty() && !QUALITY_TOKEN.matches(it) }.joinToString(" ")

    /**
     * Préférence entre deux qualités d'une même vidéo : la plus haute jusqu'à 1080 (au-delà, trop lourde pour le Wi-Fi
     * et bien des télés), MP4 de préférence (lu par toutes les télés).
     */
    internal fun fileScore(u: String): Int {
        val name = u.substringBefore('?').substringAfterLast('/').lowercase()
        val h = HEIGHT_IN_NAME.findAll(name).lastOrNull()?.groupValues?.get(1)?.toInt()
            ?: if (FOUR_K.containsMatchIn(name)) 2160 else 700
        val size = if (h <= 1080) h else 1080 - (h - 1080) / 4
        val mp4 = if (Mime.ext(u) in setOf("mp4", "m4v")) 100 else 0
        return size + mp4
    }

    /** Morceau, piste ou variante d'une vidéo déjà proposée par sa liste maîtresse (« 127960-000-A_v1080… »). */
    private fun partOf(it: Found, master: Found): Boolean =
        it.url != master.url && baseOf(it.url).startsWith(baseOf(master.url) + "_")

    /** La vidéo complète (liste maîtresse, plusieurs qualités) d'abord, puis la plus longue. */
    private fun sorted(l: List<Found>) = l.sortedWith(compareByDescending<Found> { it.qualities > 0 }.thenByDescending { it.duration ?: if (it.hls) 1.0 else 0.5 })
        .also { r -> if (r.size != lastLogged) { lastLogged = r.size; android.util.Log.i("TvCastWeb", "vidéos proposées : ${r.size} ${r.joinToString { it.label.take(30) + " [" + it.host + "…" + it.url.substringBefore('?').takeLast(40) + "]" }}") } }

    @Volatile private var lastLogged = -1

    private fun update(url: String, change: (Found) -> Found) {
        synchronized(this) { _found.value = sorted(_found.value.map { if (it.url == url) change(it) else it }) }
    }

    /** Durée d'un MP4 : lue dans l'en-tête (« mvhd ») s'il est au début du fichier. */
    private fun inspectFile(f0: Found) {
        Parallel.background {
            val f = betterQuality(f0)
            runCatching {
                val c = Http.open(f.url, f.headers, "bytes=0-262143", connectTimeout = 6000, readTimeout = 8000)
                val b = try { c.inputStream.use { it.readBytes() } } finally { c.disconnect() }
                Mp4Duration.of(b)?.let { d -> update(f.url) { it.copy(duration = d) } }
            }
        }
    }

    /**
     * Le lecteur du site démarre souvent en petite qualité (« ….480p.vp9.webm », « film_360p.mp4 ») : si le même nom
     * existe en 1080p ou 720p, c'est celle-là qu'on propose (deux petites vérifications, sans rien télécharger).
     */
    private fun betterQuality(f: Found): Found {
        val path = f.url.substringBefore('?')
        val m = HEIGHT_TOKEN.findAll(path.substringAfterLast('/')).lastOrNull() ?: return f
        val h = m.groupValues[2].toInt()
        val dir = path.substringBeforeLast('/') + "/"
        val name = path.substringAfterLast('/')
        for (target in listOf(1080, 720)) {
            if (target <= h) break
            val url = dir + name.replaceRange(m.groups[2]!!.range, target.toString()) + f.url.removePrefix(path)
            val ok = runCatching {
                val c = Http.open(url, f.headers, "bytes=0-0", connectTimeout = 5000, readTimeout = 5000)
                try { c.responseCode in 200..299 && !c.contentType.orEmpty().startsWith("text/") } finally { c.disconnect() }
            }.getOrDefault(false)
            if (ok) {
                android.util.Log.i("TvCastWeb", "même vidéo en ${target}p : proposée à la place de ${h}p")
                val better = f.copy(url = url)
                synchronized(this) {
                    hidden += f.url
                    _found.value = sorted(_found.value.map { if (it.url == f.url) better else it })
                }
                return better
            }
        }
        return f
    }

    /** Hauteur d'image écrite dans un nom de fichier : « .480p. », « _720p », ou « -480.mp4 » (PeerTube). */
    private val HEIGHT_TOKEN = Regex("(?i)(^|[._-])(240|360|480|540|576|720)(?:p(?=[._-]|$)|(?=\\.(mp4|m4v|webm)$))")

    /** Appelé par le script de la page : durée connue du lecteur. */
    fun durationFromPage(url: String, d: Double) {
        if (d.isFinite() && d > 0) update(url) { if (it.duration == null) it.copy(duration = d) else it }
    }

    /** Variantes de qualité déjà couvertes par une liste principale : on ne les montre pas en double. */
    private val hidden = java.util.Collections.synchronizedSet(HashSet<String>())

    /** Lit la liste HLS : si c'est une liste principale, on masque ses variantes et on note les qualités. */
    private fun inspectHls(f: Found) {
        Parallel.background {
            val text = runCatching { String(Http.fetch(f.url, f.headers, connectTimeout = 8000).bytes) }.getOrNull()
                ?: return@background
            if (!text.contains("#EXT-X-STREAM-INF")) {
                // Liste « média » directe : on regarde ce que contient son premier morceau. Une piste son seule
                // (image et son séparés par le lecteur du site) ne se caste pas : on ne la propose pas.
                val kind = runCatching { HlsKind.of(text, f.url, f.headers) }.getOrNull()
                android.util.Log.i("TvCastWeb", "liste HLS ${f.url.takeLast(24)} : $kind")
                if (kind == HlsKind.Kind.AUDIO) {
                    // Le son à part : pas proposé seul, mais recollé aux images sans son de la page.
                    hidden += f.url
                    audioList = f.url
                    synchronized(this) {
                        _found.value = sorted(_found.value.filter { it.url != f.url }
                            .map { if (it.silent) it.copy(silent = false, audio = f.url) else it })
                    }
                    return@background
                }
                val sound = if (kind == HlsKind.Kind.VIDEO) audioList else null
                update(f.url) { it.copy(duration = hlsDuration(text), silent = kind == HlsKind.Kind.VIDEO && sound == null, audio = sound) }
                return@background
            }
            val lines = text.lines().map { it.trim() }
            val variants = mutableListOf<String>()
            var maxH = 0
            for ((i, l) in lines.withIndex()) {
                // Pistes son et sous-titres de la liste maîtresse (« aud_VF », « aud_VO »…) : comprises dans la vidéo.
                if (l.startsWith("#EXT-X-MEDIA")) {
                    URI_ATTR.find(l)?.groupValues?.get(1)?.let { u ->
                        runCatching { Http.resolve(f.url, u).substringBefore('#') }.getOrNull()?.let(variants::add)
                    }
                    continue
                }
                if (!l.startsWith("#EXT-X-STREAM-INF")) continue
                RESOLUTION.find(l)?.groupValues?.get(1)?.toIntOrNull()?.let { maxH = maxOf(maxH, it) }
                lines.drop(i + 1).firstOrNull { it.isNotEmpty() && !it.startsWith("#") }?.let { u ->
                    runCatching { Http.resolve(f.url, u).substringBefore('#') }.getOrNull()?.let(variants::add)
                }
            }
            hidden += variants
            // Durée : celle de la première variante.
            val d = variants.firstOrNull()?.let { v ->
                runCatching { hlsDuration(String(Http.fetch(v, f.headers, connectTimeout = 8000).bytes)) }.getOrNull()
            }
            // Tout ce qui vient du même dossier que la liste maîtresse (pistes, morceaux, variantes) est déjà dedans :
            // une seule ligne « Auto · N qualités » pour cette vidéo.
            val dir = f.url.substringBefore('?').substringBeforeLast('/')
            synchronized(this) {
                _found.value = sorted(_found.value
                    .filter { it.url !in variants && (it.url == f.url || (it.url.substringBefore('?').substringBeforeLast('/') != dir && !partOf(it, f))) }
                    .map { if (it.url == f.url) it.copy(qualities = variants.count { v -> !v.contains("aud", true) }.coerceAtLeast(1), maxHeight = maxH, duration = d ?: it.duration) else it })
            }
        }
    }

    // ------------------------------------------------------------------ listes fabriquées dans la page

    /**
     * Clé AES-128 donnée au navigateur par la page (crypto.subtle.importKey) : certains lecteurs (xtremestream…)
     * chiffrent eux-mêmes leurs morceaux HLS, sans « #EXT-X-KEY » dans la liste, et les déchiffrent dans la page.
     */
    @Volatile private var inlineKey: ByteArray? = null
    /** Dernière liste HLS montée en mémoire par la page (blob:), et l'adresse du cadre qui l'a faite. */
    @Volatile private var inlineText: Pair<String, String>? = null
    private val inlineDone = java.util.Collections.synchronizedSet(HashSet<Int>())

    /**
     * Liste HLS fabriquée dans la page (blob:, variantes en data:) : rien ne passe sur le réseau, l'appli ne la voyait
     * pas (retour du 22/12, pervtube.net). Elle est servie par le relais ; si ses morceaux sont chiffrés par la page,
     * la clé y est ajoutée (« #EXT-X-KEY ») après vérification sur le premier morceau : une liste HLS ordinaire, que
     * la télé et le lecteur du téléphone savent lire.
     */
    private fun buildInline(text: String, frame: String) {
        val key = inlineKey
        if (!inlineDone.add(text.hashCode() * 31 + (key?.contentHashCode() ?: 0))) return
        Parallel.background {
            runCatching {
                val referer = frame.takeIf { it.startsWith("http") } ?: pageUrl
                val headers = buildMap {
                    put("Referer", referer)
                    runCatching { Uri.parse(referer) }.getOrNull()?.let { u -> if (u.host != null) put("Origin", "${u.scheme}://${u.host}") }
                    if (userAgent.isNotEmpty()) put("User-Agent", userAgent)
                }
                val proxy = TvCast.proxy
                var keyUrl: String? = null
                fun media(t: String): String? {
                    if (!t.contains("#EXTINF")) return null
                    val lines = t.lines().map { l ->
                        if (l.isNotBlank() && !l.startsWith("#")) runCatching { Http.resolve(referer, l.trim()) }.getOrDefault(l) else l
                    }
                    if (t.contains("#EXT-X-KEY")) return lines.joinToString("\n")
                    val seq = lines.firstOrNull { it.startsWith("#EXT-X-MEDIA-SEQUENCE:") }?.substringAfter(':')?.trim()?.toLongOrNull() ?: 0L
                    val first = lines.firstOrNull { it.startsWith("http") } ?: return null
                    val head = runCatching { Http.fetch(first, headers, connectTimeout = 8000, range = "bytes=0-4095").bytes }
                        .onFailure { android.util.Log.i("TvCastWeb", "liste fabriquée : premier morceau illisible (${it.message})") }.getOrNull() ?: return null
                    if (looksLikeMedia(head)) return lines.joinToString("\n")
                    // Morceaux illisibles tels quels : chiffrés par la page. Sans sa clé (pas encore là), on attend.
                    if (key == null || !decryptsTo(head, key, seq)) {
                        android.util.Log.i("TvCastWeb", "liste fabriquée : morceaux chiffrés, ${if (key == null) "clé pas encore là" else "la clé ne les déchiffre pas"}")
                        return null
                    }
                    val k = keyUrl ?: proxy.putInline(key, "application/octet-stream", "key.bin").also { keyUrl = it }
                    val at = lines.indexOfFirst { it.startsWith("#EXTINF") }
                    return (lines.take(at) + "#EXT-X-KEY:METHOD=AES-128,URI=\"$k\"" + lines.drop(at)).joinToString("\n")
                }
                val url = if (text.contains("#EXT-X-STREAM-INF")) {
                    var n = 0
                    val out = text.lines().map { l ->
                        if (!l.startsWith("data:")) return@map l
                        val variant = decodeDataUrl(l) ?: return@map l
                        val m = media(variant) ?: return@map l
                        n++
                        proxy.putInline(m.toByteArray(), "application/vnd.apple.mpegurl", "index.m3u8")
                    }
                    if (n == 0) return@runCatching
                    proxy.putInline(out.joinToString("\n").toByteArray(), "application/vnd.apple.mpegurl", "master.m3u8")
                } else {
                    val m = media(text) ?: return@runCatching
                    proxy.putInline(m.toByteArray(), "application/vnd.apple.mpegurl", "master.m3u8")
                }
                android.util.Log.i("TvCastWeb", "liste HLS fabriquée dans la page${if (keyUrl != null) " (morceaux chiffrés par la page, clé ajoutée)" else ""}")
                add(url, true, headers)
            }.onFailure { android.util.Log.w("TvCastWeb", "liste fabriquée dans la page illisible", it) }
        }
    }

    private fun decodeDataUrl(u: String): String? = runCatching {
        val meta = u.substringBefore(',')
        val data = u.substringAfter(',')
        if (meta.endsWith(";base64")) String(android.util.Base64.decode(data, android.util.Base64.DEFAULT)) else Uri.decode(data)
    }.getOrNull()

    /**
     * Le début du premier morceau [b], illisible tel quel, est-il chiffré avec cette clé (AES-128-CBC, vecteur = numéro
     * du morceau, comme en HLS) ? Oui s'il devient une vidéo une fois déchiffré (MPEG-TS, ou MP4 fragmenté).
     */
    private fun decryptsTo(b: ByteArray, key: ByteArray, seq: Long): Boolean {
        if (b.size < 32) return false
        val iv = ByteArray(16).also { for (i in 0 until 8) it[15 - i] = (seq ushr (8 * i)).toByte() }
        val c = javax.crypto.Cipher.getInstance("AES/CBC/NoPadding")
        c.init(javax.crypto.Cipher.DECRYPT_MODE, javax.crypto.spec.SecretKeySpec(key, "AES"), javax.crypto.spec.IvParameterSpec(iv))
        return looksLikeMedia(c.doFinal(b, 0, b.size / 16 * 16))
    }

    private fun looksLikeMedia(b: ByteArray): Boolean {
        if (b.isEmpty()) return false
        if (b[0] == 0x47.toByte() && (b.size < 189 || b[188] == 0x47.toByte())) return true
        if (b.size >= 8) {
            val box = String(b, 4, 4, Charsets.ISO_8859_1)
            if (box in setOf("ftyp", "styp", "moof", "sidx", "moov")) return true
        }
        // AAC (ADTS) ou ID3 en tête d'un morceau de son.
        return (b[0] == 0xFF.toByte() && (b[1].toInt() and 0xF0) == 0xF0) || (b[0] == 'I'.code.toByte() && b[1] == 'D'.code.toByte() && b[2] == '3'.code.toByte())
    }

    /** Somme des segments d'une liste HLS ; 0 pour un direct (pas de fin). */
    private fun hlsDuration(text: String): Double? {
        if (!text.contains("#EXTINF")) return null
        if (!text.contains("#EXT-X-ENDLIST")) return 0.0
        return EXTINF.findAll(text).sumOf { it.groupValues[1].toDoubleOrNull() ?: 0.0 }
    }

    /** Appelée par le script injecté dans la page. */
    inner class Bridge {
        /** Lien vers l'épisode suivant, repéré dans la page principale. */
        @JavascriptInterface
        fun nextEpisode(url: String?) {
            if (url.isNullOrBlank() || !url.startsWith("http") || url == pageUrl) return
            nextEpisode = url
        }

        /** Piste de sous-titres du lecteur (<track kind="subtitles|captions">) : proposée avec la vidéo. */
        @JavascriptInterface
        fun track(url: String?, label: String?, lang: String?) {
            if (url.isNullOrBlank() || !url.startsWith("http") || _tracks.size >= 40 || _tracks.any { it.uri == url }) return
            lang?.substringBefore('-')?.lowercase()?.takeIf { it.isNotBlank() }?.let { trackLang[url] = it }
            // Sans les marques de sens d'écriture invisibles (« ‪(ar)‬ »).
            val name = label?.replace(Regex("[\\u200e\\u200f\\u202a-\\u202e\\u2066-\\u2069]"), "")?.trim()?.takeIf { it.isNotEmpty() }
                ?: lang?.let { l -> java.util.Locale.forLanguageTag(l).let { it.getDisplayLanguage(it) }.replaceFirstChar { c -> c.titlecase() } }
                ?: "?"
            _tracks += SubSource(url, name)
            if (_tracks.size == 1) android.util.Log.i("TvCastWeb", "sous-titres proposés par la page : $name…")
        }

        /**
         * Lecture lancée dans la page par l'utilisateur (le site a reçu un vrai geste, son non coupé) : pas un aperçu
         * muet qui démarre tout seul. Les vidéos d'une minute ou moins (pubs) ne comptent pas.
         */
        @JavascriptInterface
        fun videoPress() { onVideoPress?.invoke() }

        /** Le lecteur de la page demande une clé de déchiffrement (DRM). */
        @JavascriptInterface
        fun drm() {
            if (!drm) android.util.Log.i("TvCastWeb", "vidéo protégée (DRM) sur la page")
            drm = true
        }

        @JavascriptInterface
        fun played(duration: Double) {
            if (duration > 0.5 && duration <= 60.0) return
            onUserPlay?.invoke()
        }

        /** Nom du site (og:site_name) : retiré des titres (« Le loup (documentaire) - Maternelle Éducatif »). */
        @JavascriptInterface
        fun siteName(name: String?) {
            val n = name?.trim()?.takeIf { it.length in 2..60 } ?: return
            siteName = n
            pageTitle = pageTitle
            synchronized(this@VideoSniffer) {
                _found.value = _found.value.map { it.copy(pageTitle = PageTitle.withoutSite(it.pageTitle, n)) }
            }
        }

        /** Image de la page principale (balise og:image ou affiche du lecteur). */
        @JavascriptInterface
        fun pageImage(url: String?) {
            if (url.isNullOrBlank() || !url.startsWith("http")) return
            if (pageImage == null) {
                pageImage = url
                Library.setBookmarkImage(pageUrl, url)
                TvCast.setPageImage(pageUrl, url)
            }
        }

        /**
         * Liste HLS reconnue à son contenu (« #EXTM3U ») ou à son type, dont l'adresse ne finit pas par .m3u8
         * (« /manifest », « /playlist?id=… ») : le lecteur du site l'a chargée en coulisse (fetch, XHR).
         */
        @JavascriptInterface
        fun hls(url: String?) {
            if (url.isNullOrBlank() || !url.startsWith("http")) return
            if (AdBlock.isAd(Uri.parse(url))) return
            add(url, true)
        }

        /** Liste HLS montée en mémoire par le lecteur de la page (blob:) : son texte, et l'adresse du cadre. */
        @JavascriptInterface
        fun inlineHls(text: String?, frame: String?) {
            if (text.isNullOrBlank() || !text.startsWith("#EXTM3U") || text.length > 4_000_000) return
            val f = frame.orEmpty()
            android.util.Log.i("TvCastWeb", "liste HLS en mémoire dans la page (${text.length} car.) : ${Uri.parse(f).host}")
            inlineText = text to f
            buildInline(text, f)
        }

        /** Clé AES-128 (16 octets, en hexadécimal) que la page vient de donner au navigateur. */
        @JavascriptInterface
        fun inlineKey(hex: String?) {
            if (hex == null || !hex.matches(Regex("[0-9a-f]{32}"))) return
            val k = ByteArray(16) { hex.substring(it * 2, it * 2 + 2).toInt(16).toByte() }
            if (inlineKey?.contentEquals(k) == true) return
            android.util.Log.i("TvCastWeb", "clé AES donnée au navigateur par la page")
            inlineKey = k
            // Clé arrivée après la liste : on la reprend avec la clé.
            inlineText?.let { (t, f) -> buildInline(t, f) }
        }

        /** Le script tourne aussi dans les cadres des lecteurs intégrés (autre site que la page). */
        @JavascriptInterface
        fun found(url: String?, duration: Double) {
            if (url.isNullOrBlank() || !url.startsWith("http")) return
            if (AdBlock.isAd(Uri.parse(url))) return
            add(url, url.contains(".m3u8"))
            durationFromPage(url, duration)
        }
    }

    companion object {
        /**
         * Lance la lecture dans la page, son coupé : vidéos déjà là, sinon le bouton de lecture du lecteur (vidéo.js, JW Player,
         * Plyr, boutons « Lecture / Play »). Dans la page et dans les cadres du même site.
         */
        const val NUDGE = """(function(){if(window.__tvcastNudge){window.__tvcastNudge();return}function go(d){try{
var vs=d.querySelectorAll('video');vs.forEach(function(v){try{v.muted=true;var p=v.play();if(p&&p.catch)p.catch(function(){})}catch(e){}});
var b=d.querySelector('.vjs-big-play-button,.jw-display-icon-container,.plyr__control--overlaid,[data-plyr="play"],button[aria-label*="play" i],button[aria-label*="lecture" i],button[title*="play" i],button[title*="lecture" i],.play-button,.playButton,.btn-play');
if(b&&!vs.length)b.click();
d.querySelectorAll('iframe').forEach(function(f){try{go(f.contentDocument)}catch(e){}});
}catch(e){}}go(document)})()"""

        const val SCRIPT = """
(function(){
  if (window.__tvcast) return; window.__tvcast = true;
  if (typeof TvCastBridge === 'undefined') return;
  // Coup de pouce de l'appli (reprise d'un épisode) : lancer la lecture ici, son coupé, puis dans chaque cadre en
  // dessous. Un message passe aussi dans les lecteurs venant d'un autre site, où la page ne peut pas entrer.
  var PLAY_BTN = '.vjs-big-play-button,.jw-display-icon-container,.jw-icon-display,.plyr__control--overlaid,[data-plyr="play"],' +
    '.fp-play,.fp-ui,.dplayer-mobile-play,.art-control-play,.art-state-play,.mejs__overlay-button,.mejs-overlay-button,.vjs-poster,' +
    'button[aria-label*="play" i],button[aria-label*="lecture" i],button[title*="play" i],button[title*="lecture" i],.play-button,.playButton,.btn-play,#play';
  function nudge(){ try {
    var vs = document.querySelectorAll('video'), any = false;
    vs.forEach(function(v){ try { if (!v.paused) { any = true; return; } v.muted = true; var p = v.play(); if (p && p.catch) p.catch(function(){}); } catch(e){} });
    // Jamais un vrai lien (il emmènerait ailleurs) : seulement un bouton du lecteur.
    if (!any) { var b = document.querySelector(PLAY_BTN), h = b && b.closest && b.closest('a[href]');
      if (b && !(h && (h.getAttribute('href') || '#').charAt(0) !== '#')) b.click(); }
    for (var i = 0; i < window.frames.length; i++) try { window.frames[i].postMessage('__tvcast_nudge', '*'); } catch(e){}
  } catch(e){} }
  window.__tvcastNudge = nudge;
  window.addEventListener('message', function(e){ if (e.data === '__tvcast_nudge') nudge(); });
  function report(v){ try { var s = v.currentSrc || v.src; if (s && s.indexOf('http') === 0) TvCastBridge.found(s, isFinite(v.duration) ? v.duration : 0); } catch(e){} }
  function tracks(){ try { if (!TvCastBridge.track) return; document.querySelectorAll('track').forEach(function(tr){
    var k = (tr.kind || 'subtitles').toLowerCase(); if (k !== 'subtitles' && k !== 'captions') return;
    var s = tr.src; if (s && s.indexOf('http') === 0) TvCastBridge.track(s, tr.label || '', tr.srclang || ''); }); } catch(e){} }
  // Lecteurs rangés dans un « shadow DOM » (Internet Archive…) : leurs événements de lecture ne remontent pas jusqu'à
  // la page ; on écoute aussi chaque racine cachée, dès sa création.
  var roots = [document];
  function scan(){ roots.forEach(function(r){ try { r.querySelectorAll('video, audio, video source').forEach(report); } catch(e){} }); tracks(); }
  function listen(r){
    // Appui long sur une vidéo (ou sur ce qui la recouvre : commandes du lecteur) : l'appli propose de la lancer.
    r.addEventListener('contextmenu', function(e){ try { if (!TvCastBridge.videoPress) return;
      var t = e.target, v = t && (t.tagName === 'VIDEO' ? t : (t.closest ? t.closest('video') : null));
      if (!v && document.elementsFromPoint) { var els = document.elementsFromPoint(e.clientX, e.clientY);
        for (var i = 0; i < els.length && i < 6; i++) if (els[i].tagName === 'VIDEO') { v = els[i]; break; } }
      if (v) { e.preventDefault(); TvCastBridge.videoPress(); } } catch(x){} }, true);
    r.addEventListener('play', function(e){ report(e.target); tracks();
      try { var v = e.target, act = navigator.userActivation ? navigator.userActivation.hasBeenActive : true;
        if (act && !v.muted && TvCastBridge.played) TvCastBridge.played(isFinite(v.duration) ? v.duration : 0); } catch(x){} }, true);
    r.addEventListener('loadedmetadata', function(e){ report(e.target); }, true);
    r.addEventListener('durationchange', function(e){ report(e.target); }, true);
  }
  listen(document);
  // Vidéo protégée (DRM) : le lecteur demande une clé au navigateur. On le note pour le dire à l'utilisateur.
  try { if (navigator.requestMediaKeySystemAccess) { var rk = navigator.requestMediaKeySystemAccess.bind(navigator);
    navigator.requestMediaKeySystemAccess = function(){ try { TvCastBridge.drm && TvCastBridge.drm(); } catch(e){} return rk.apply(null, arguments); }; } } catch(e){}
  // Liste HLS montée en mémoire par le lecteur (blob:, variantes en data:) et morceaux chiffrés par la page elle-même
  // (clé AES donnée au navigateur) : rien ne passe sur le réseau ; la liste et la clé sont transmises à l'appli.
  // Enveloppes (Proxy) et non remplacements : certains lecteurs vérifient que ces fonctions sont restées d'origine et
  // quittent la vidéo sinon (xtremestream renvoie vers son accueil).
  try { if (TvCastBridge.inlineHls && window.Proxy && window.Reflect) {
    URL.createObjectURL = new Proxy(URL.createObjectURL, { apply: function(t, self, args){ var b = args[0];
      try { if (b && b.size > 20 && b.size < 4000000 && b.text && !/^(video|audio|image)\//i.test(b.type || '') && !/javascript|css|html/i.test(b.type || ''))
        b.text().then(function(x){ if (x.lastIndexOf('#EXTM3U', 0) === 0) TvCastBridge.inlineHls(x, location.href); }).catch(function(){}); } catch(e){}
      return Reflect.apply(t, self, args); } });
    var sub = window.crypto && window.crypto.subtle;
    if (sub && sub.importKey) sub.importKey = new Proxy(sub.importKey, { apply: function(t, self, args){
      try { var f = args[0], k = args[1], a = args[2], n = a && (a.name || a);
        if (f === 'raw' && /^AES-CBC$/i.test(String(n)) && k && k.byteLength === 16) {
          var by = k instanceof ArrayBuffer ? new Uint8Array(k) : new Uint8Array(k.buffer, k.byteOffset || 0, 16), h = '';
          for (var i = 0; i < 16; i++) h += ('0' + by[i].toString(16)).slice(-2);
          TvCastBridge.inlineKey(h); } } catch(e){}
      return Reflect.apply(t, self, args); } });
  } } catch(e){}
  // Listes HLS chargées en coulisse par le lecteur du site, sans « .m3u8 » dans l'adresse : reconnues à leur
  // contenu (« #EXTM3U ») ou à leur type. Les adresses en .m3u8 sont déjà vues par l'appli.
  function hlsSeen(u){ try { if (u && TvCastBridge.hls && !/\.(m3u8|mpd)(\?|$)/i.test(u.split('#')[0])) TvCastBridge.hls(new URL(u, location.href).href); } catch(e){} }
  try { var xo = XMLHttpRequest.prototype.open, xs = XMLHttpRequest.prototype.send;
    XMLHttpRequest.prototype.open = function(m, u){ this.__tvcastUrl = u; return xo.apply(this, arguments); };
    XMLHttpRequest.prototype.send = function(){ var x = this;
      x.addEventListener('load', function(){ try { if ((x.responseType === '' || x.responseType === 'text') &&
        typeof x.responseText === 'string' && (x.responseText.lastIndexOf('#EXTM3U', 0) === 0 || x.responseText.indexOf('<MPD') >= 0)) hlsSeen(x.responseURL || x.__tvcastUrl); } catch(e){} });
      return xs.apply(this, arguments); };
  } catch(e){}
  try { var fo = window.fetch; if (fo) window.fetch = function(){ return fo.apply(this, arguments).then(function(r){
      try { var ct = (r.headers.get('content-type') || '').toLowerCase();
        if (ct.indexOf('mpegurl') >= 0 || ct.indexOf('dash+xml') >= 0) hlsSeen(r.url);
        else if (ct.indexOf('text') >= 0 || ct === '' || ct.indexOf('octet') >= 0) r.clone().text().then(function(t){
          if (t.lastIndexOf('#EXTM3U', 0) === 0 || t.indexOf('<MPD') >= 0) hlsSeen(r.url); }).catch(function(){}); } catch(e){}
      return r; }); };
  } catch(e){}
  try { var attach = Element.prototype.attachShadow;
    Element.prototype.attachShadow = function(o){ var r = attach.call(this, o); try { roots.push(r); listen(r); } catch(e){} return r; };
  } catch(e){}
  function image(){ try { if (window !== window.top) return;
    var m = document.querySelector('meta[property="og:image"],meta[name="og:image"],meta[name="twitter:image"],meta[property="twitter:image"]');
    var u = m && m.content; if (!u) { var v = document.querySelector('video[poster]'); u = v && v.poster; }
    if (u) TvCastBridge.pageImage(new URL(u, location.href).href);
    var ov = document.querySelectorAll('meta[property="og:video"],meta[property="og:video:url"],meta[property="og:video:secure_url"],meta[property="twitter:player:stream"],meta[name="twitter:player:stream"]');
    for (var k = 0; k < ov.length; k++) { var vu = ov[k].content;
      if (vu && /\.(mp4|m4v|webm|m3u8)(\?|$)/i.test(vu.split('#')[0])) TvCastBridge.found(new URL(vu, location.href).href, 0); }
    var sn = document.querySelector('meta[property="og:site_name"],meta[name="og:site_name"],meta[name="application-name"]');
    if (sn && sn.content && TvCastBridge.siteName) TvCastBridge.siteName(sn.content); } catch(e){} }
  function nextEp(){ try { if (window !== window.top || !TvCastBridge.nextEpisode) return;
    var u = null, l = document.querySelector('a[rel~="next"][href],link[rel~="next"][href]'); if (l) u = l.href;
    var re = /((é|e)pisode|ep\.?)\s*(suivant|next)|next\s*(episode|ep)|prochain\s*(é|e)pisode|^\s*(suivant|next)\s*[›»>→]?\s*$/i;
    if (!u) { var as = document.querySelectorAll('a[href]'); for (var i = 0; i < as.length; i++) { var a = as[i];
      var t = ((a.textContent || '') + ' ' + (a.getAttribute('aria-label') || '') + ' ' + (a.title || '')).trim();
      if (t.length < 60 && (re.test(a.textContent || '') || re.test(a.getAttribute('aria-label') || '') || re.test(a.title || ''))
          && a.href.indexOf('http') === 0 && a.host === location.host) { u = a.href; break; } } }
    if (u) TvCastBridge.nextEpisode(u); } catch(e){} }
  if (document.readyState === 'loading') document.addEventListener('DOMContentLoaded', function(){ scan(); image(); nextEp(); }); else { scan(); image(); nextEp(); }
  setTimeout(image, 2500); setTimeout(nextEp, 2500); setInterval(nextEp, 6000);
  setInterval(scan, 3000);
})();"""
    }
}

/**
 * Bloqueur de pubs : une liste courte de régies écrite ici, plus les domaines publicitaires d'EasyList et de la Liste FR
 * (listes de Brave, uBlock, Adblock Plus ; licence GPL-3.0 comme l'appli), ramenés à de simples domaines par
 * `tools/adblock.py` et rangés dans `assets/adblock-hosts.txt.gz` (~54 000 domaines). Chargée une fois, en arrière-plan.
 */
object AdBlock {
    @Volatile private var listed: Set<String> = emptySet()
    @Volatile private var loading = false

    /** Charge la grande liste (une seule fois, hors du fil principal). */
    fun load(ctx: android.content.Context) {
        if (loading) return
        loading = true
        val app = ctx.applicationContext
        Thread {
            runCatching {
                val set = HashSet<String>(60_000)
                // L'outil de construction décompresse les « .gz » des assets et retire l'extension (l'APK contient
                // « adblock-hosts.txt ») ; la version compressée reste lue si elle est là telle quelle.
                val ins = runCatching { app.assets.open("adblock-hosts.txt") }
                    .getOrElse { java.util.zip.GZIPInputStream(app.assets.open("adblock-hosts.txt.gz")) }
                ins.bufferedReader().useLines { lines ->
                    lines.forEach { if (it.isNotBlank()) set.add(it.trim()) }
                }
                listed = set
                android.util.Log.i("TvCastWeb", "liste de pubs chargée : ${set.size} domaines")
            }.onFailure { android.util.Log.w("TvCastWeb", "liste de pubs illisible", it) }
        }.apply { isDaemon = true; priority = Thread.MIN_PRIORITY }.start()
    }

    /**
     * Le « site » d'une adresse (domaine enregistrable, à peu près) : « video.example.co.uk » → « example.co.uk ».
     * Sert à reconnaître ce qui vient du site visité lui-même (jamais bloqué) et les sauts vers un autre site.
     */
    fun site(host: String?): String? {
        val h = host?.lowercase()?.removePrefix("www.") ?: return null
        if (h.all { it.isDigit() || it == '.' } || h.contains(':')) return h // adresse IP : elle-même
        val p = h.split('.')
        if (p.size <= 2) return h
        val two = p.takeLast(2).joinToString(".")
        val second = p[p.size - 2]
        return if (second.length <= 3 && second in SECOND_LEVEL) p.takeLast(3).joinToString(".") else two
    }
    private val SECOND_LEVEL = setOf("co", "com", "net", "org", "gov", "edu", "ac", "or", "ne", "go", "gob", "nic")

    /** Même chose que [isAd], sauf pour ce qui vient du site visité lui-même (son lecteur, ses images…). */
    fun isAd(url: Uri, pageSite: String?): Boolean =
        (pageSite == null || site(url.host) != pageSite) && isAd(url)

    private val hosts = setOf(
        "doubleclick.net", "googlesyndication.com", "googleadservices.com", "adservice.google.com",
        "google-analytics.com", "googletagmanager.com", "adnxs.com", "adsrvr.org", "amazon-adsystem.com",
        "popads.net", "popcash.net", "propellerads.com", "adsterra.com", "exoclick.com", "juicyads.com",
        "trafficjunky.net", "hilltopads.net", "adcash.com", "clickadu.com", "onclickads.net", "onclkds.com",
        "a-ads.com", "mgid.com", "taboola.com", "outbrain.com", "revcontent.com", "zedo.com", "yllix.com",
        "admaven.com", "ad-maven.com", "galaksion.com", "monetag.com", "richpush.co", "pushame.com",
        "pushwhy.com", "ad.plus", "adskeeper.com", "bidvertiser.com", "infolinks.com", "criteo.com",
        "pubmatic.com", "rubiconproject.com", "openx.net", "smartadserver.com", "scorecardresearch.com",
        "hotjar.com", "mc.yandex.ru", "histats.com", "dtscout.com", "disqusads.com",
        // Régies de publicité vidéo (les pubs avant ou pendant les vidéos)
        "imasdk.googleapis.com", "pubads.g.doubleclick.net", "securepubads.g.doubleclick.net", "ad.doubleclick.net",
        "static.doubleclick.net", "tpc.googlesyndication.com", "pagead2.googlesyndication.com", "s0.2mdn.net",
        "fwmrm.net", "freewheel.tv", "spotxchange.com", "spotx.tv", "springserve.com", "teads.tv", "aniview.com",
        "vidoomy.com", "connatix.com", "primis.tech", "sekindo.com", "adform.net", "adsafeprotected.com",
        "moatads.com", "doubleverify.com", "innovid.com", "tremorhub.com", "lkqd.net", "videohub.tv",
        "unrulymedia.com", "smartclip.net", "stickyadstv.com", "adition.com", "yieldmo.com", "ads.yahoo.com",
        "adtech.com", "serving-sys.com", "flashtalking.com", "jwpltx.com", "adskeeper.co.uk", "exdynsrv.com",
        "realsrv.com", "magsrv.com", "tsyndicate.com", "trafficfactory.biz",
    )

    /** Motifs d'adresses typiques des pubs, même sur un site par ailleurs autorisé. */
    private val paths = listOf("/pagead/", "/pubads", "/adview", "/ads/vast", "/vast.xml", "/vmap", "/ad_break", "/api/stats/ads", "/get_midroll", "/adserver")

    /** Vraie si l'adresse ressemble à une pub (régie connue ou motif typique). */
    fun isAd(url: Uri): Boolean {
        if (blocked(url)) return true
        val p = (url.path ?: "") + "?" + (url.query ?: "")
        return paths.any { p.contains(it, ignoreCase = true) }
    }

    fun blocked(url: Uri): Boolean {
        var h = url.host?.lowercase() ?: return false
        val list = listed
        while (true) {
            if (h in hosts || h in list) return true
            val i = h.indexOf('.')
            if (i < 0 || h.indexOf('.', i + 1) < 0) return false
            h = h.substring(i + 1)
        }
    }
}

/** Durée d'un MP4 d'après sa boîte « mvhd » (si elle est dans les premiers octets lus). */
object Mp4Duration {
    fun of(b: ByteArray): Double? {
        val i = indexOf(b, "mvhd".toByteArray()) ?: return null
        val p = i + 4
        if (p + 32 > b.size) return null
        val version = b[p].toInt()
        fun u32(o: Int) = Bytes.u32(b, o)
        return if (version == 1) {
            val ts = u32(p + 20); val d = (u32(p + 24) shl 32) or u32(p + 28)
            if (ts > 0) d.toDouble() / ts else null
        } else {
            val ts = u32(p + 12); val d = u32(p + 16)
            if (ts > 0) d.toDouble() / ts else null
        }
    }

    private fun indexOf(b: ByteArray, pat: ByteArray): Int? {
        outer@ for (i in 0..b.size - pat.size) {
            for (j in pat.indices) if (b[i + j] != pat[j]) continue@outer
            return i
        }
        return null
    }
}

/**
 * Ce que contient une liste HLS : image et son, image seule ou son seul. On lit le début du premier morceau
 * (déchiffré s'il est en AES-128) et on regarde les types de pistes annoncés (PMT du MPEG-TS).
 */
object HlsKind {
    enum class Kind { BOTH, VIDEO, AUDIO }

    fun of(playlist: String, base: String, headers: Map<String, String>): Kind? {
        val lines = playlist.lines().map { it.trim() }
        val segLine = lines.firstOrNull { it.isNotEmpty() && !it.startsWith("#") } ?: return null
        val keyLine = lines.takeWhile { it != segLine }.lastOrNull { it.startsWith("#EXT-X-KEY") }
        val seg = Http.resolve(base, segLine)
        val c = Http.open(seg, headers, null, connectTimeout = 6000, readTimeout = 8000)
        var data = try {
            c.inputStream.use { Io.readUpTo(it, 32 * 1024) }
        } finally { c.disconnect() }
        if (keyLine != null && keyLine.contains("AES-128")) {
            val keyUri = URI_ATTR.find(keyLine)?.groupValues?.get(1) ?: return null
            val key = Http.fetch(Http.resolve(base, keyUri), headers, connectTimeout = 6000).bytes
            val ivHex = Regex("IV=0[xX]([0-9a-fA-F]+)").find(keyLine)?.groupValues?.get(1)
            val iv = ivHex?.padStart(32, '0')?.chunked(2)?.map { it.toInt(16).toByte() }?.toByteArray() ?: ByteArray(16)
            val n = data.size / 16 * 16
            val cipher = javax.crypto.Cipher.getInstance("AES/CBC/NoPadding")
            cipher.init(javax.crypto.Cipher.DECRYPT_MODE, javax.crypto.spec.SecretKeySpec(key, "AES"), javax.crypto.spec.IvParameterSpec(iv))
            data = cipher.doFinal(data, 0, n)
        } else if (keyLine != null && !keyLine.contains("NONE")) return null
        return fromTs(data)
    }

    /** Types de pistes de la table PMT d'un début de MPEG-TS. */
    fun fromTs(d: ByteArray): Kind? {
        val start = Bytes.tsStart(d, 188 * 4, confirm = 1) ?: return null
        var pmtPid = -1
        var p = start
        while (p + 188 <= d.size) {
            val pid = ((d[p + 1].toInt() and 0x1F) shl 8) or (d[p + 2].toInt() and 0xFF)
            val pusi = d[p + 1].toInt() and 0x40 != 0
            val afc = (d[p + 3].toInt() ushr 4) and 3
            var q = p + 4
            if (afc == 2 || afc == 3) q += 1 + (d[q].toInt() and 0xFF)
            if (pusi && q < p + 188) {
                q += 1 + (d[q].toInt() and 0xFF) // pointer_field
                if (pid == 0 && pmtPid < 0 && q + 12 < p + 188) {
                    pmtPid = ((d[q + 10].toInt() and 0x1F) shl 8) or (d[q + 11].toInt() and 0xFF)
                } else if (pid == pmtPid && q + 12 < p + 188 && d[q].toInt() == 2) {
                    val sectionEnd = q + 3 + (((d[q + 1].toInt() and 0x0F) shl 8) or (d[q + 2].toInt() and 0xFF)) - 4
                    val infoLen = ((d[q + 10].toInt() and 0x0F) shl 8) or (d[q + 11].toInt() and 0xFF)
                    var e = q + 12 + infoLen
                    var video = false; var audio = false
                    while (e + 5 <= minOf(sectionEnd, p + 188)) {
                        when (d[e].toInt() and 0xFF) {
                            0x01, 0x02, 0x10, 0x1B, 0x24, 0x42, 0xEA -> video = true
                            0x03, 0x04, 0x0F, 0x11, 0x81, 0x87 -> audio = true
                        }
                        e += 5 + (((d[e + 3].toInt() and 0x0F) shl 8) or (d[e + 4].toInt() and 0xFF))
                    }
                    return when { video && audio -> Kind.BOTH; video -> Kind.VIDEO; audio -> Kind.AUDIO; else -> null }
                }
            }
            p += 188
        }
        return null
    }
}

/** La vidéo repérée, prête pour le lecteur de l'appli : titre de la page, en-têtes, son à part, sous-titres, reprise. */
fun Found.toMedia(s: VideoSniffer) = Media(
    url = url,
    title = pageTitle.takeIf { it.isNotBlank() }?.let { PageTitle.display(it, Uri.parse(pageUrl).host.orEmpty()) } ?: label,
    mime = if (hls) "application/vnd.apple.mpegurl" else null,
    headers = headers,
    pageUrl = pageUrl,
    nextUrl = s.nextEpisode ?: Episodes.find(pageUrl)?.next?.takeIf { it.isNotEmpty() },
    audioUrl = audio,
    // Sous-titres que le lecteur du site propose (choisis ensuite dans « Sous-titres »).
    subs = s.tracks,
    // Même épisode déjà commencé : on reprend là où on s'était arrêté.
    startSec = Library.resumeAt(pageUrl),
    // L'image de la page (celle du favori) : en-tête du lecteur, fond, « Reprendre », notification.
    posterUrl = s.pageImage ?: Library.bookmarkFor(pageUrl)?.image,
    backdropUrl = s.pageImage ?: Library.bookmarkFor(pageUrl)?.image,
)
