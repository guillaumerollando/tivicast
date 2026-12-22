package com.rollandostudio.universaltvcast.data

import android.content.Context
import android.content.SharedPreferences
import com.rollandostudio.universaltvcast.browser.Episodes
import com.rollandostudio.universaltvcast.browser.PageTitle
import com.rollandostudio.universaltvcast.cast.Media
import com.rollandostudio.universaltvcast.lan.LanStore
import com.rollandostudio.universaltvcast.pc.PcShare
import com.rollandostudio.universaltvcast.subs.SubtitleFinder
import com.rollandostudio.universaltvcast.util.DelayedWrite
import com.rollandostudio.universaltvcast.util.objects
import com.rollandostudio.universaltvcast.util.strings
import com.rollandostudio.universaltvcast.util.toStringMap
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import org.json.JSONArray
import org.json.JSONObject

data class Recent(
    val title: String, val url: String, val mime: String?, val headers: Map<String, String>, val pageUrl: String?, val time: Long,
    val poster: String? = null, val fileName: String? = null,
    /** Saison et épisode (fichier reconnu, ex. Stremio) ; pour un site, l'épisode est lu dans l'adresse de la page. */
    val season: Int? = null, val episode: Int? = null,
    /** Où l'on s'est arrêté (secondes) et durée totale ; [done] : la lecture est allée jusqu'au bout. */
    val pos: Double = 0.0, val dur: Double = 0.0, val done: Boolean = false,
    /** Page de l'épisode suivant, repérée sur le site (quand l'adresse ne dit pas le numéro). */
    val nextUrl: String? = null,
    /** Chaîne en direct (rangée « Chaînes », pas « Reprendre ») et le nom que l'utilisateur lui a donné. */
    val live: Boolean = false, val channel: String? = null,
) {
    /** Nom de la chaîne : celui choisi, sinon une chaîne connue (Arte…), sinon le titre, sinon le site. */
    val channelName: String get() = channel
        ?: Channels.find("$url $pageUrl $title")?.name
        ?: title.takeIf { t -> t.length > 2 && !t.contains(".m3u8") && t.lowercase() !in GENERIC_LIVE_TITLES }
        ?: Library.hostOf(pageUrl ?: url).substringBefore('.').replaceFirstChar { it.uppercase() }

    /** Fini, ou presque (le générique) : 5 minutes avant la fin d'un film, environ 8 % pour un épisode. */
    val finished: Boolean get() = Resume.finished(pos, dur, done)

    /** Où reprendre (la règle commune, [Resume]). */
    val resumeAt: Double get() = Resume.at(pos, dur, finished)

    /** Page d'un site (pas une vidéo d'une autre appli). */
    val isWeb: Boolean get() = web

    fun toMedia() = Media(url = url, title = title, mime = mime, headers = headers, pageUrl = pageUrl, posterUrl = poster, backdropUrl = if (live) null else poster, fileName = fileName, channel = channel, nextUrl = nextUrl,
        startSec = resumeAt)

    /** Avancement (0 à 1) si la vidéo est commencée et pas finie. */
    val progress: Float? get() = if (dur > 0 && pos >= Resume.MIN && !finished) (pos / dur).toFloat() else null

    private val web: Boolean get() = pageUrl?.startsWith("http") == true

    /** Une seule entrée par série : l'adresse de la page sans le numéro d'épisode, ou le nom de la série et sa saison. */
    val key: String get() = when {
        live -> "live:" + (pageUrl?.takeIf { web } ?: url.substringBefore('?'))
        // L'adresse ne dit pas l'épisode (site qui donne un identifiant par vidéo) : la série, d'après le titre.
        web && urlEpisode == null && titleEpisode != null ->
            "t:" + Library.hostOf(pageUrl!!) + "|" + PageTitle.series(title).lowercase()
        web -> Episodes.seriesKey(pageUrl!!)
        season != null && fileName != null ->
            "f:" + SubtitleFinder.parse(fileName).title.lowercase() + "#" + season
        else -> url
    }

    /** Épisode où l'on en est (pour la pastille), s'il est connu. */
    val episodeNumber: Int? get() = episode ?: urlEpisode ?: titleEpisode

    private val urlEpisode: Int? get() = pageUrl?.takeIf { web }?.let { Episodes.find(it)?.number }
    private val titleEpisode: Int? get() = if (web) PageTitle.episode(title) else null

    /** Page d'accueil d'un site (une vidéo d'aperçu, pas quelque chose qu'on reprend). */
    val isHomePage: Boolean get() = web && runCatching {
        android.net.Uri.parse(pageUrl).path.orEmpty().trim('/').lowercase() in HOME_PATHS
    }.getOrDefault(false)

    /** Autre épisode de la même série : même site, même nom de série, et un numéro d'épisode des deux côtés. */
    fun sameSeriesAs(o: Recent): Boolean = web && o.web && !live && !o.live &&
        episodeNumber != null && o.episodeNumber != null &&
        Library.hostOf(pageUrl!!) == Library.hostOf(o.pageUrl!!) &&
        seriesTitle.trim().equals(o.seriesTitle.trim(), ignoreCase = true) && seriesTitle.isNotBlank()

    /** Titre de la série seule (« Jujutsu Kaisen » plutôt que « Jujutsu Kaisen – Épisode 5 »). */
    val seriesTitle: String get() = when {
        season != null && fileName != null -> SubtitleFinder.parse(fileName).title
        episodeNumber != null -> PageTitle.series(title)
        else -> title
    }
}

/**
 * Favori = marque-page : [url] est la page où l'on en est (l'épisode en cours) ; il avance tout seul quand on
 * caste un autre épisode de la même série. [episode] : numéro lu dans l'adresse, si elle en a un.
 */
data class Bookmark(
    val title: String, val url: String, val episode: Int? = null, val time: Long = 0,
    /** Image de la page (affiche, vignette d'épisode), pour une carte plus parlante. */
    val image: String? = null,
    /** Nom choisi par l'utilisateur (« Renommer »), à la place du titre de la page. */
    val name: String? = null,
) {
    val host: String get() = runCatching { android.net.Uri.parse(url).host?.removePrefix("www.") }.getOrNull().orEmpty()
    val key: String get() = Episodes.seriesKey(url)
    /** Favori d'un site (sa page d'accueil) : il ne bouge jamais. Sinon, une série ou un film. */
    val isSite: Boolean get() =
        key == (runCatching { android.net.Uri.parse(url).authority }.getOrNull() ?: host).removePrefix("www.").lowercase()
    /** Série suivie (une page d'épisode) ; sinon c'est un site ou une page de site, rangé dans « Mes sites ». */
    val isSeries: Boolean get() = !isSite && (episode != null || titleEpisode != null || !isHomePage)

    /** Épisode lu dans le titre, pour les sites dont l'adresse n'a pas de numéro (« /watch/a8Kz93 »). */
    val titleEpisode: Int? get() = PageTitle.episode(title)
    /** Nom de la série seule (« Frieren – Épisode 8 » → « Frieren »). */
    val seriesTitle: String get() = PageTitle.series(title)

    /** Accueil d'un site (« /home », « /accueil »…) : rangé avec les sites. */
    private val isHomePage: Boolean get() = runCatching {
        android.net.Uri.parse(url).path.orEmpty().trim('/').lowercase() in HOME_PATHS
    }.getOrDefault(false)

    /** Même série qu'une entrée de « Reprendre » (même adresse de série, même page, ou même nom sur le même site). */
    fun sameSeries(r: Recent): Boolean = key == r.key || url == r.pageUrl ||
        (r.isWeb && host == Library.hostOf(r.pageUrl!!) && seriesTitle.equals(r.seriesTitle, ignoreCase = true))
}

private val GENERIC_LIVE_TITLES = setOf("live", "direct", "en direct", "en directo", "diretta", "ao vivo", "video", "vidéo", "vídeo", "index", "stream")

private val HOME_PATHS = setOf("", "home", "accueil", "index", "index.html", "index.php", "fr", "en")

/** Ce que l'appli a fait toute seule avec un favori, pour le dire à l'utilisateur. */
sealed class BookmarkEvent {
    data class Followed(val title: String, val series: Boolean) : BookmarkEvent()
    data class Advanced(val title: String, val episode: Int?) : BookmarkEvent()
}



/** Favoris, historique et réglages, gardés sur le téléphone uniquement. */
object Library {
    private lateinit var prefs: SharedPreferences
    private val _recents = MutableStateFlow<List<Recent>>(emptyList())
    private val _bookmarks = MutableStateFlow<List<Bookmark>>(emptyList())
    private val _adBlock = MutableStateFlow(true)
    private val _continuous = MutableStateFlow(true)
    val recents: StateFlow<List<Recent>> = _recents
    val bookmarks: StateFlow<List<Bookmark>> = _bookmarks
    val adBlock: StateFlow<Boolean> = _adBlock
    val continuousHls: StateFlow<Boolean> = _continuous

    fun init(ctx: Context) {
        if (::prefs.isInitialized) return
        Profiles.init(ctx)
        prefs = ctx.getSharedPreferences("library", Context.MODE_PRIVATE)
        _recents.value = runCatching { readRecents(JSONArray(prefs.getString(Profiles.key("recents"), "[]"))) }.getOrDefault(emptyList())
        // Autre profil : son « Reprendre » à lui.
        Profiles.onSwitch { recentsWrite.flush(); _recents.value = runCatching { readRecents(JSONArray(prefs.getString(Profiles.key("recents"), "[]"))) }.getOrDefault(emptyList()) }
        _bookmarks.value = runCatching { readBookmarks(JSONArray(prefs.getString("bookmarks", "[]"))) }.getOrDefault(emptyList())
        _adBlock.value = prefs.getBoolean("adblock", true)
        _continuous.value = prefs.getBoolean("continuous", true)
        _shakeHelp.value = prefs.getBoolean("shake_help", true)
        _dismissedStarters.value = prefs.getStringSet("starters_dismissed", emptySet()).orEmpty().toSet()
        _embedSubs.value = prefs.getBoolean("embed_subs", true)
        _smoothSlides.value = prefs.getBoolean("smooth_slides_v2", false)
        _powerSaver.value = prefs.getBoolean("power_saver", false)
        _favOrder.value = runCatching { JSONArray(prefs.getString("fav_order", "[]")).strings() }.getOrDefault(emptyList())
        _dismissedTips.value = prefs.getStringSet("tips_dismissed", emptySet()).orEmpty().toSet()
        _favChannels.value = runCatching {
            val a = JSONArray(prefs.getString("fav_channels", "[]"))
            a.objects().map { o ->
                FavChannel(o.getString("url"), o.getString("name"), o.optString("logo").ifEmpty { null },
                    o.optJSONObject("headers").toStringMap(), o.optString("page").ifEmpty { null })
            }
        }.getOrDefault(emptyList())
    }

    /** Chaîne mise en favori (★) : elle ressort dans « Mes favoris », comme un site ou un dossier du réseau. */
    data class FavChannel(val url: String, val name: String, val logo: String?, val headers: Map<String, String> = emptyMap(), val page: String? = null) {
        /** De quoi la lancer (sa page d'origine comprise), comme une chaîne d'une liste. */
        fun toMedia(): Media = Iptv.channelMedia(url, name, logo, headers, page)
    }
    private val _favChannels = MutableStateFlow<List<FavChannel>>(emptyList())
    val favChannels: StateFlow<List<FavChannel>> = _favChannels
    fun isFavChannel(url: String) = _favChannels.value.any { it.url == url }
    fun toggleFavChannel(f: FavChannel) {
        _favChannels.update { l -> if (l.any { it.url == f.url }) l.filter { it.url != f.url } else (l + f).takeLast(40) }
        saveFavChannels()
    }

    fun renameFavChannel(url: String, name: String) {
        if (name.isBlank()) return
        _favChannels.update { l -> l.map { if (it.url == url) it.copy(name = name.trim()) else it } }
        saveFavChannels()
    }

    fun renameBookmark(b: Bookmark, name: String) {
        _bookmarks.update { l -> l.map { if (it.url == b.url) it.copy(name = name.trim().takeIf { n -> n.isNotEmpty() }) else it } }
        saveBookmarks()
    }

    /**
     * Ordre de « Mes favoris » (dossiers du réseau, chaînes, sites mêlés), choisi par l'utilisateur. Les clés absentes
     * sont des favoris tout juste ajoutés : ils vont en tête (à gauche).
     */
    private val _favOrder = MutableStateFlow<List<String>>(emptyList())
    val favOrder: StateFlow<List<String>> = _favOrder
    fun setFavOrder(keys: List<String>) { _favOrder.value = keys; prefs.edit().putString("fav_order", JSONArray(keys).toString()).apply() }

    private fun saveFavChannels() {
        val a = JSONArray()
        _favChannels.value.forEach { c ->
            a.put(org.json.JSONObject().put("url", c.url).put("name", c.name).put("logo", c.logo ?: "")
                .put("headers", org.json.JSONObject(c.headers)).put("page", c.page ?: ""))
        }
        prefs.edit().putString("fav_channels", a.toString()).apply()
    }

    var lastTv: String?
        get() = prefs.getString("tv", null)
        set(v) { prefs.edit().putString("tv", v).apply() }

    /** Adresses de description des télés déjà vues : revérifiées en premier à chaque recherche. */
    val knownTvs: Set<String> get() = prefs.getStringSet("tvs", emptySet()).orEmpty()

    /**
     * Télés dont on a déjà vu le service Google Cast ouvert. Pour elles (Philips Titan OS), un service Cast fermé
     * veut dire « en veille » : le récepteur DLNA, lui, accepte encore une vidéo et ne la montre pas.
     */
    val castHosts: Set<String> get() = prefs.getStringSet("cast_hosts", emptySet()).orEmpty()

    fun rememberCastHost(host: String) {
        if (host.isBlank() || host in castHosts) return
        prefs.edit().putStringSet("cast_hosts", (castHosts + host).toList().takeLast(10).toSet()).apply()
    }

    fun rememberTv(location: String) {
        if (location.isBlank() || location in knownTvs) return
        prefs.edit().putStringSet("tvs", (knownTvs + location).toList().takeLast(10).toSet()).apply()
    }

    fun setAdBlock(on: Boolean) { _adBlock.value = on; prefs.edit().putBoolean("adblock", on).apply() }
    private val _embedSubs = MutableStateFlow(true)
    /** Intégrer les sous-titres au MP4 pour les télés DLNA (qui ignorent souvent les sous-titres externes). */
    val embedSubs: StateFlow<Boolean> = _embedSubs
    fun setEmbedSubs(on: Boolean) { _embedSubs.value = on; prefs.edit().putBoolean("embed_subs", on).apply() }

    private val _powerSaver = MutableStateFlow(false)
    /** Économie d'énergie choisie dans les Réglages (voir [Power]). */
    val powerSaver: StateFlow<Boolean> = _powerSaver
    fun setPowerSaver(on: Boolean) { _powerSaver.value = on; prefs.edit().putBoolean("power_saver", on).apply(); Power.refresh() }

    private val _smoothSlides = MutableStateFlow(false)
    /** Diaporama envoyé comme une seule vidéo (pas d'écran noir entre les photos). */
    val smoothSlides: StateFlow<Boolean> = _smoothSlides
    fun setSmoothSlides(on: Boolean) { _smoothSlides.value = on; prefs.edit().putBoolean("smooth_slides_v2", on).apply() }

    private val _shakeHelp = MutableStateFlow(true)
    /** Secouer le téléphone ouvre l'aide. */
    val shakeHelp: StateFlow<Boolean> = _shakeHelp
    fun setShakeHelp(on: Boolean) { _shakeHelp.value = on; prefs.edit().putBoolean("shake_help", on).apply() }

    /** Suggestions gratuites de « Pour commencer » que l'utilisateur ne veut plus voir (site, ou « free-tv »). */
    private val _dismissedStarters = MutableStateFlow<Set<String>>(emptySet())
    val dismissedStarters: StateFlow<Set<String>> = _dismissedStarters
    fun dismissStarter(id: String) {
        _dismissedStarters.update { l -> l + id }
        prefs.edit().putStringSet("starters_dismissed", _dismissedStarters.value).apply()
    }

    private val _dismissedTips = MutableStateFlow<Set<String>>(emptySet())
    /** Conseils que l'utilisateur a choisi de ne plus voir. */
    val dismissedTips: StateFlow<Set<String>> = _dismissedTips

    fun dismissTip(key: String) {
        _dismissedTips.update { l -> l + key }
        prefs.edit().putStringSet("tips_dismissed", _dismissedTips.value).apply()
    }

    fun setContinuous(on: Boolean) { _continuous.value = on; prefs.edit().putBoolean("continuous", on).apply() }

    fun addRecent(m0: Media, live: Boolean = false) {
        // Lu depuis sa copie téléchargée : c'est l'original qu'on retient (« Reprendre » marche aussi sans le NAS).
        val m = Downloads.original(m0)
        // Fichiers du téléphone : pas dans « Reprendre » ; ceux du réseau (NAS, ordinateur) : oui.
        if (m.isLocal && !LanStore.isLan(m.url)) return
        val r00 = Recent(m.title, m.url, m.mime, m.headers, m.pageUrl, System.currentTimeMillis(),
            m.backdropUrl ?: m.posterUrl, m.fileName, m.season, m.episode, live = live, nextUrl = m.nextUrl) // image large : elle remplit la carte
        val image = bookmarkFor(m.pageUrl ?: "")?.image
        _recents.update { cur ->
            // Une chaîne garde le nom qu'on lui a donné.
            val r0 = r00.copy(channel = cur.firstOrNull { it.key == r00.key || it.url == r00.url }?.channel ?: m.channel)
            // Même série : le nouvel épisode remplace l'ancien (et garde son image si celui-ci n'en a pas). Même clé,
            // même vidéo, ou même nom de série sur le même site (adresses qui changent d'un épisode à l'autre).
            val old = cur.filter { it.key == r0.key || it.url == r0.url || it.sameSeriesAs(r0) }
            val r1 = if (r0.poster == null) r0.copy(poster = old.firstNotNullOfOrNull { it.poster } ?: image) else r0
            // Reprise (même vidéo, ou même page avec une adresse renouvelée) : on garde où l'on en était tant que la
            // lecture n'a pas avancé ; sinon une reprise qui échoue effaçait l'endroit où l'on s'était arrêté.
            val prev = old.firstOrNull { it.url == r1.url } ?: old.firstOrNull { it.key == r1.key && it.season == r1.season && it.episode == r1.episode }
            val r = if (m.startSec > 0 && prev != null) r1.copy(pos = m.startSec, dur = prev.dur) else r1
            (listOf(r) + (cur - old.toSet())).take(60)
        }
        saveRecents()
    }

    fun renameChannel(key: String, name: String) {
        _recents.update { l -> l.map { if (it.key == key) it.copy(channel = name.trim().ifBlank { null }) else it } }
        saveRecents()
    }

    /**
     * Retire de « Reprendre » toute la série (et son favori, s'il y en a un, sinon elle y reviendrait). [tell] : le
     * retrait est noté pour les PC reliés ([LanStore.removed]) ; faux quand il vient de l'un d'eux.
     */
    fun removeRecent(key: String, tell: Boolean = true) {
        val gone = _recents.value.filter { it.key == key }
        _recents.update { l -> l.filter { it.key != key } }
        saveRecents()
        // Toujours noté pour la télé reliée, même quand le retrait vient d'un PC : il doit y partir aussi.
        noteGone(listOf(key))
        if (tell) gone.filter { !it.live }.let { l -> LanStore.removed(l.map { it.url }, l.mapNotNull(PcShare::shareKey)) }
        _bookmarks.value.filter { b -> b.isSeries && (b.key == key || gone.any { b.sameSeries(it) }) }.forEach { removeBookmark(it) }
    }
    fun removeRecent(r: Recent) = removeRecent(r.key)

    /** Avancement de la lecture en cours (noté régulièrement), pour ne pas proposer de reprendre ce qui est fini. */
    fun setProgress(url0: String, pos: Double, dur: Double) {
        val url = Downloads.sourceOf(url0) ?: url0
        ReviewPrompt.watched(url, pos, dur)
        // Carte à partager avec le PC relié (vidéo d'un site : par sa page ; lien direct) : notée elle aussi, datée.
        val share = _recents.value.firstOrNull { it.url == url && !it.live }?.let(PcShare::shareKey)
        LanStore.progress(url, pos, dur, track = share == url)
        if (share != null && share != url) LanStore.progress(share, pos, dur, track = true)
        if (_recents.value.none { it.url == url }) return
        _recents.update { l -> l.map { if (it.url == url) it.copy(pos = pos, dur = dur) else it } }
        // Pendant la lecture : en mémoire tout de suite, sur le disque au plus 30 s après (pas toutes les 15 s).
        saveRecents(later = true)
    }

    /** Position où reprendre la vidéo de cette page (quelques secondes avant l'arrêt), ou 0. */
    fun resumeAt(pageUrl: String): Double {
        val r = _recents.value.firstOrNull { it.pageUrl == pageUrl } ?: return 0.0
        return r.resumeAt
    }

    fun markFinished(url: String) {
        _recents.value.firstOrNull { it.url == url }?.let { ReviewPrompt.watched(url, it.pos, it.dur, finished = true) }
        LanStore.finished(url)
        _recents.value.firstOrNull { it.url == url && !it.live }?.let(PcShare::shareKey)?.takeIf { it != url }?.let(LanStore::finished)
        if (_recents.value.none { it.url == url }) return
        _recents.update { l -> l.map { if (it.url == url) it.copy(done = true) else it } }
        saveRecents()
    }

    fun clearRecents() {
        val gone = _recents.value.filter { !it.live }
        noteGone(_recents.value.map { it.key })
        _recents.value = emptyList(); saveRecents()
        LanStore.removed(gone.map { it.url }, gone.mapNotNull(PcShare::shareKey))
    }

    // ------------------------------------------------------------------ retraits (téléphone ↔ télé reliée)

    /**
     * Les cartes retirées de « Reprendre » (clé de la série → quand, en ms), une liste par profil (« gone »,
     * « gone:<profil> »). Elles passent à l'autre appareil avec l'historique : une entrée de l'historique plus ancienne
     * qu'un retrait de sa série ne revient pas par lui ; une lecture plus récente la remet.
     */
    private fun goneKey(recentsKey: String) = "gone" + recentsKey.removePrefix("recents")

    private fun noteGone(keys: Collection<String>, at: Long = System.currentTimeMillis()) {
        if (keys.isEmpty() || !::prefs.isInitialized) return
        val k = goneKey(Profiles.key("recents"))
        val cur = parseGone(prefs.getString(k, null))
        prefs.edit().putString(k, goneJson(mergeGone(cur, keys.associateWith { at }))).apply()
    }

    /** Les retraits de tous les profils, pour l'autre appareil. */
    fun allGoneJson(): JSONObject = JSONObject().apply {
        prefs.all.forEach { (k, v) -> if ((k == "gone" || k.startsWith("gone:")) && v is String) put(k, v) }
    }

    /** Les retraits venus de l'autre appareil (chaque profil) : gardés ici, et la carte disparaît d'ici aussi. */
    fun mergeAllGone(o: JSONObject?) {
        if (o == null) return
        val e = prefs.edit()
        o.keys().forEach { k ->
            if (k != "gone" && !k.startsWith("gone:")) return@forEach
            e.putString(k, mergeGoneJson(prefs.getString(k, null), o.optString(k)))
        }
        e.commit()
        // Les historiques des autres profils, tels qu'enregistrés.
        val mine = Profiles.key("recents")
        val e2 = prefs.edit()
        prefs.all.forEach { (k, v) ->
            if (k == mine || (k != "recents" && !k.startsWith("recents:")) || v !is String) return@forEach
            e2.putString(k, mergeRecentsJson(v, null, parseGone(prefs.getString(goneKey(k), null))))
        }
        e2.apply()
        val gone = gone()
        if (_recents.value.any { isGone(it, gone) }) { _recents.update { l -> l.filterNot { isGone(it, gone) } }; saveRecents() }
    }

    private fun gone(): Map<String, Long> = if (::prefs.isInitialized) parseGone(prefs.getString(goneKey(Profiles.key("recents")), null)) else emptyMap()

    /** Retirée après avoir été lancée : la carte ne revient pas. */
    fun isGone(r: Recent, gone: Map<String, Long>): Boolean = gone[r.key]?.let { r.time <= it } == true

    /** Deux listes de retraits en une : le plus récent par série ; les 300 plus récents gardés. */
    fun mergeGone(a: Map<String, Long>, b: Map<String, Long>): Map<String, Long> =
        (a.keys + b.keys).associateWith { maxOf(a[it] ?: 0L, b[it] ?: 0L) }
            .entries.sortedByDescending { it.value }.take(300).associate { it.key to it.value }

    fun mergeGoneJson(a: String?, b: String?): String = goneJson(mergeGone(parseGone(a), parseGone(b)))

    fun parseGone(json: String?): Map<String, Long> = runCatching {
        val o = JSONObject(json ?: return emptyMap())
        o.keys().asSequence().associateWith { o.getLong(it) }
    }.getOrDefault(emptyMap())

    private fun goneJson(m: Map<String, Long>): String = JSONObject().apply { m.forEach { (k, v) -> put(k, v) } }.toString()

    /** Historique au format enregistré (JSON), pour la télé reliée (voir link/Snapshot). */
    fun recentsJson(): String { flush(); return prefs.getString(Profiles.key("recents"), "[]") ?: "[]" }

    /** Les historiques de tous les profils (« recents », « recents:<profil> »), pour l'autre appareil. */
    fun allRecentsJson(): JSONObject = JSONObject().apply {
        flush()
        prefs.all.forEach { (k, v) -> if ((k == "recents" || k.startsWith("recents:")) && v is String) put(k, v) }
    }

    /** Les historiques de chaque profil venus de l'autre appareil, fusionnés avec ceux d'ici. */
    fun mergeAllRecents(o: JSONObject) {
        val mine = Profiles.key("recents")
        val e = prefs.edit()
        o.keys().forEach { k ->
            if (k != "recents" && !k.startsWith("recents:")) return@forEach
            if (k == mine) mergeRecents(o.getString(k))
            else e.putString(k, mergeRecentsJson(prefs.getString(k, "[]"), o.getString(k), parseGone(prefs.getString(goneKey(k), null))))
        }
        e.apply()
    }

    /** Deux historiques enregistrés (JSON) en un, sans les charger à l'écran ; sans ce qui a été retiré depuis ([gone]). */
    fun mergeRecentsJson(a: String?, b: String?, gone: Map<String, Long> = emptyMap()): String {
        val x = runCatching { readRecents(JSONArray(a ?: "[]")) }.getOrDefault(emptyList())
        val y = runCatching { readRecents(JSONArray(b ?: "[]")) }.getOrDefault(emptyList())
        val keep = mergeRecentLists(x, y, gone).map { it.url }.toSet()
        // Les entrées gardées, au format enregistré (on reprend l'objet JSON d'origine : rien de perdu).
        val raw = runCatching { JSONArray(a ?: "[]") }.getOrNull().objects() + runCatching { JSONArray(b ?: "[]") }.getOrNull().objects()
        return JSONArray(raw.filter { it.optString("url") in keep }.groupBy { it.optString("url") }.values
            .map { g -> g.maxBy { it.optLong("time") } }.sortedByDescending { it.optLong("time") }).toString()
    }

    /**
     * Fusionne l'historique d'un autre appareil (téléphone ↔ télé reliée) : pour chaque vidéo, l'entrée la plus
     * récente gagne (on garde où l'on s'est arrêté, sur l'un ou l'autre écran).
     */
    fun mergeRecents(json: String) {
        val other = runCatching { readRecents(JSONArray(json)) }.getOrDefault(emptyList())
        if (other.isEmpty()) return
        val gone = gone()
        _recents.update { l -> mergeRecentLists(l, other, gone) }
        saveRecents()
    }

    /**
     * Deux historiques en un : une entrée par adresse, la plus récente ; du plus récent au plus ancien. Sans les
     * entrées d'une série retirée de « Reprendre » après leur lecture ([gone] : clé → date du retrait).
     */
    fun mergeRecentLists(a: List<Recent>, b: List<Recent>, gone: Map<String, Long> = emptyMap()): List<Recent> =
        (a + b).filterNot { isGone(it, gone) }.groupBy { it.url }.values.map { e -> e.maxBy { it.time } }.sortedByDescending { it.time }.take(60)

    /** La page appartient-elle à une série (ou un site) déjà en favori ? */
    fun bookmarkFor(url: String): Bookmark? {
        val k = Episodes.seriesKey(url)
        return _bookmarks.value.firstOrNull { it.url == url || it.key == k }
    }

    fun isBookmarked(url: String) = bookmarkFor(url) != null

    fun removeBookmark(b: Bookmark) { _bookmarks.update { l -> l - b }; saveBookmarks() }

    /**
     * Le marque-page avance : on caste (ou on ouvre un épisode plus loin de) une série suivie. Le favori pointe
     * alors sur cette page et remonte en tête de liste. [onlyForward] : seulement si l'épisode est plus loin.
     */
    fun advanceBookmark(url: String, onlyForward: Boolean = false, image: String? = null) {
        val b = bookmarkFor(url) ?: return
        // Un favori de site ne bouge jamais ; une série n'avance que vers un épisode de la même série.
        if (b.isSite || b.key != Episodes.seriesKey(url)) return
        val ep = Episodes.find(url)?.number ?: return
        if (b.url == url) { if (!onlyForward) touchBookmark(b); return }
        if (onlyForward && (b.episode == null || ep <= b.episode)) return
        _bookmarks.update { l -> listOf(b.copy(url = url, episode = ep, time = System.currentTimeMillis(), image = image ?: b.image)) + (l - b) }
        saveBookmarks()
        _events.tryEmit(BookmarkEvent.Advanced(b.title, ep))
    }

    /** Image trouvée après coup pour une carte « Reprendre » qui n'en avait pas (`RecentArt`). */
    fun setRecentPoster(key: String, image: String) {
        fun missing(r: Recent) = r.key == key && (r.poster == null || r.poster.endsWith("null"))
        if (_recents.value.none(::missing)) return
        _recents.update { l -> l.map { if (missing(it)) it.copy(poster = image) else it } }
        saveRecents()
    }

    /**
     * L'image de la carte « Reprendre » du PC relié (« art » de /v1/history) : elle remplace celle d'ici, pour que les
     * deux cartes soient les mêmes (retour du 22/12 : l'affiche d'un film libre ici, son image de fond TMDB sur le PC).
     */
    fun setRecentArt(key: String, image: String) {
        if (withArt(_recents.value, key, image) === _recents.value) return
        _recents.update { l -> withArt(l, key, image) }
        saveRecents()
    }

    /** [setRecentArt] sur une liste : la même liste si rien ne change. */
    fun withArt(l: List<Recent>, key: String, image: String): List<Recent> {
        fun other(r: Recent) = r.key == key && !r.live && r.poster != image
        return if (l.none(::other)) l else l.map { if (other(it)) it.copy(poster = image) else it }
    }

    fun setRecentImage(page: String, image: String) {
        if (_recents.value.none { it.pageUrl == page && it.poster == null }) return
        _recents.update { l -> l.map { if (it.pageUrl == page && it.poster == null) it.copy(poster = image) else it } }
        saveRecents()
    }

    /** L'image de la page arrive après coup : on illustre le favori qui pointe sur cette page, s'il n'en a pas. */
    fun setBookmarkImage(url: String, image: String) {
        // La carte « Reprendre » de cette page en profite aussi.
        if (_recents.value.any { it.pageUrl == url && it.poster == null }) {
            _recents.update { l -> l.map { if (it.pageUrl == url && it.poster == null) it.copy(poster = image) else it } }
            saveRecents()
        }
        val b = _bookmarks.value.firstOrNull { it.url == url && it.image == null } ?: return
        _bookmarks.update { l -> l.map { if (it === b) it.copy(image = image) else it } }
        saveBookmarks()
    }

    private fun touchBookmark(b: Bookmark) {
        _bookmarks.update { l -> listOf(b.copy(time = System.currentTimeMillis())) + (l - b) }
        saveBookmarks()
    }

    private fun saveBookmarks() {
        onChanged?.invoke()
        prefs.edit().putString("bookmarks", JSONArray().apply {
            _bookmarks.value.forEach {
                put(JSONObject().put("title", it.title).put("url", it.url).put("ep", it.episode ?: -1).put("time", it.time).put("img", it.image ?: "")
                    .put("name", it.name ?: ""))
            }
        }.toString()).apply()
    }

    /** Le site d'une adresse, ou le nom de l'ordinateur ou du NAS d'où vient la vidéo. */
    fun hostOf(url: String): String = if (url.startsWith("content:")) LanStore.sharedBy(url) else runCatching { android.net.Uri.parse(url).host?.removePrefix("www.") }.getOrNull().orEmpty()

    private val _events = kotlinx.coroutines.flow.MutableSharedFlow<BookmarkEvent>(extraBufferCapacity = 4)
    val events: kotlinx.coroutines.flow.SharedFlow<BookmarkEvent> = _events

    fun toggleBookmark(title: String, url: String, image: String? = null) {
        val existing = bookmarkFor(url)
        if (existing != null) {
            _bookmarks.update { l -> l - existing }
        } else {
            val ep = Episodes.find(url)
            val b = Bookmark(title.ifBlank { url }, url, ep?.number ?: PageTitle.episode(title),
                System.currentTimeMillis(), image)
            _bookmarks.update { l -> listOf(b) + l }
            _events.tryEmit(BookmarkEvent.Followed(b.title, series = !b.isSite && b.episode != null))
        }
        saveBookmarks()
    }

    /** Appelé quand l'historique ou les favoris changent (le widget se redessine). */
    @Volatile var onChanged: (() -> Unit)? = null

    /** Avancement noté pendant la lecture, pas encore écrit (au plus 30 s). */
    private val recentsWrite = DelayedWrite(30_000)

    /** Écrit tout de suite ce qui attend (avant une sauvegarde, une recopie vers la télé). */
    fun flush() = recentsWrite.flush()

    /** [later] : avancement de la lecture, regroupé ; sinon écrit tout de suite (et remplace ce qui attendait). */
    private fun saveRecents(later: Boolean = false) {
        onChanged?.invoke()
        // Clé et liste prises maintenant : un changement de profil d'ici l'écriture ne les mélange pas.
        val key = Profiles.key("recents")
        val list = _recents.value
        val write = { prefs.edit().putString(key, recentsJson(list)).apply() }
        if (later) recentsWrite.later(write) else recentsWrite.now(write)
    }

    private fun recentsJson(list: List<Recent>): String {
        val arr = JSONArray()
        for (r in list) arr.put(JSONObject().apply {
            put("title", r.title); put("url", r.url); put("mime", r.mime ?: ""); put("page", r.pageUrl ?: ""); put("poster", r.poster ?: ""); put("file", r.fileName ?: "")
            put("season", r.season ?: -1); put("ep", r.episode ?: -1)
            put("pos", r.pos); put("dur", r.dur); put("done", r.done)
            put("live", r.live); put("channel", r.channel ?: ""); put("next", r.nextUrl ?: "")
            put("time", r.time); put("headers", JSONObject(r.headers as Map<*, *>))
        })
        return arr.toString()
    }

    private fun readRecents(a: JSONArray) = a.objects().map { o ->
        Recent(
            title = o.getString("title"),
            url = o.getString("url"),
            mime = o.optString("mime").ifEmpty { null },
            headers = o.optJSONObject("headers").toStringMap(),
            pageUrl = o.optString("page").ifEmpty { null },
            poster = o.optString("poster").ifEmpty { null },
            fileName = o.optString("file").ifEmpty { null },
            time = o.optLong("time"),
            season = o.optInt("season", -1).takeIf { it >= 0 },
            episode = o.optInt("ep", -1).takeIf { it >= 0 },
            pos = o.optDouble("pos", 0.0), dur = o.optDouble("dur", 0.0), done = o.optBoolean("done", false),
            live = o.optBoolean("live", false), channel = o.optString("channel").ifEmpty { null },
            nextUrl = o.optString("next").ifEmpty { null },
        )
    }.distinctBy { it.key } // anciennes listes : un épisode par entrée

    private fun readBookmarks(a: JSONArray) = a.objects().map { o ->
        Bookmark(o.getString("title"), o.getString("url"), o.optInt("ep", -1).takeIf { it >= 0 }, o.optLong("time"),
            o.optString("img").ifEmpty { null }, o.optString("name").ifEmpty { null })
    }
}
