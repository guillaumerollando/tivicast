package com.rollandostudio.universaltvcast.data

import android.content.Context
import android.telephony.TelephonyManager
import com.rollandostudio.universaltvcast.lan.Tmdb
import com.rollandostudio.universaltvcast.net.Http
import com.rollandostudio.universaltvcast.net.HttpError
import com.rollandostudio.universaltvcast.util.JsonFileCache
import com.rollandostudio.universaltvcast.util.objects
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.text.Normalizer
import java.util.Locale

/**
 * Services gratuits et légaux (Arte, Plex…) dont on connaît le catalogue du moment par TMDB (données JustWatch, à
 * citer) : l'appli demande en direct « les films gratuits de ce service dans ce pays », sans liste à tenir à jour.
 * TMDB ne donne pas l'adresse du film chez le service : on ouvre sa page, ou la recherche du service sur ce titre, dans
 * le navigateur de l'appli ; la vidéo part ensuite sur la télé comme depuis n'importe quel site.
 *
 * N'y mettre qu'un service essayé jusqu'à la télé : sans compte, et dont la vidéo n'est pas protégée.
 */
object FreeServices {
    /** [id] : numéro chez TMDB ; [site] : son site ; [ads] : payé par la pub (alors laissée) ; [countries] : où il existe. */
    class Service(val name: String, val id: Int, val site: String, val ads: Boolean, val countries: Set<String>,
                  internal val page: suspend (Title) -> String?)

    /** Un film ou une série du catalogue : [english] sert aux adresses des sites, qui l'écrivent en anglais. */
    class Title internal constructor(val name: String, val year: Int?, val series: Boolean, internal val english: suspend () -> String?)

    private var app: Context? = null
    fun init(ctx: Context) {
        app = ctx.applicationContext
        val p = ctx.getSharedPreferences("sources", Context.MODE_PRIVATE)
        _blockAds.value = p.getBoolean("block_service_ads", false)
        _logos.value = runCatching { JSONObject(p.getString("service_logos", "{}")!!).let { o -> o.keys().asSequence().associate { it.toInt() to o.getString(it) } } }.getOrDefault(emptyMap())
    }

    /** Logo de chaque service (numéro TMDB → image), donné par TMDB et gardé ici : repère de la source sur les affiches. */
    private val _logos = kotlinx.coroutines.flow.MutableStateFlow<Map<Int, String>>(emptyMap())
    val logos: kotlinx.coroutines.flow.StateFlow<Map<Int, String>> = _logos

    private suspend fun loadLogos(region: String) {
        if (OpenSources.Source.entries.all { it.service == null || _logos.value.containsKey(it.service.id) }) return
        val got = runCatching { Tmdb.raw("watch/providers/movie?watch_region=$region").optJSONArray("results").objects() }.getOrNull() ?: return
        val ids = OpenSources.Source.entries.mapNotNull { it.service?.id }.toSet()
        val m = _logos.value.toMutableMap()
        got.forEach { o -> val id = o.optInt("provider_id"); val path = o.optString("logo_path")
            if (id in ids && path.startsWith("/")) m[id] = "https://image.tmdb.org/t/p/w92$path" }
        _logos.value = m
        app?.getSharedPreferences("sources", Context.MODE_PRIVATE)?.edit()
            ?.putString("service_logos", JSONObject(m.mapKeys { it.key.toString() }).toString())?.apply()
    }

    /**
     * Bloquer aussi les pubs des services payés par la pub (Arte, Plex) : non par défaut, par respect pour eux ;
     * l'utilisateur peut le choisir (Plex refuse alors de lire).
     */
    private val _blockAds = kotlinx.coroutines.flow.MutableStateFlow(false)
    val blockAds: kotlinx.coroutines.flow.StateFlow<Boolean> = _blockAds
    fun setBlockAds(on: Boolean) {
        _blockAds.value = on
        app?.getSharedPreferences("sources", Context.MODE_PRIVATE)?.edit()?.putBoolean("block_service_ads", on)?.apply()
    }

    /**
     * Pays du téléphone, sans autorisation ni réseau : le réseau mobile où l'on se trouve d'abord (ces services
     * regardent où l'on est), la carte SIM, puis les réglages de langue.
     */
    fun countries(ctx: Context): List<String> {
        val tm = ctx.getSystemService(TelephonyManager::class.java)
        return listOfNotNull(
            runCatching { tm?.networkCountryIso }.getOrNull(),
            runCatching { tm?.simCountryIso }.getOrNull(),
            Locale.getDefault().country,
        ).filter { it.length == 2 }.map { it.uppercase() }.distinct()
    }

    /** Les services proposés ici : seulement ceux du pays, et seulement si TMDB est là pour dire leur catalogue. */
    fun available(ctx: Context): List<OpenSources.Source> {
        if (!Tmdb.enabled) return emptyList()
        val here = countries(ctx)
        return OpenSources.Source.entries.filter { s -> s.service?.countries?.any { it in here } == true }
    }

    /** Vrai si [site] est un service payé par la pub, que l'utilisateur a ajouté : ses pubs sont laissées, sauf s'il a choisi de les bloquer. */
    fun needsAds(site: String?): Boolean = !_blockAds.value &&
        site != null && OpenSources.on.value.any { it.service?.ads == true && it.service.site == site }

    private fun region(s: Service): String? = app?.let { countries(it).firstOrNull { c -> c in s.countries } }

    // ---- Où chaque titre est gratuit ----
    private val cache = JsonFileCache({ app?.let { File(it.filesDir, "free-services.json") } }, max = 3000)
    private const val FRESH = 24 * 3600_000L

    /** Services (numéros TMDB) où ce titre est gratuit dans [region] : gratuit, ou gratuit avec pub. */
    private suspend fun freeOn(id: Int, series: Boolean, region: String): Set<Int> {
        val key = "${if (series) "s" else "m"}|$id|$region"
        cache[key]?.takeIf { System.currentTimeMillis() - it.optLong("t") < FRESH }?.let { return ids(it) }
        val r = Tmdb.raw("${if (series) "tv" else "movie"}/$id/watch/providers").optJSONObject("results")?.optJSONObject(region)
        val o = JSONObject().put("t", System.currentTimeMillis()).put("p", JSONArray(freeProviders(r)))
        cache[key] = o
        return ids(o)
    }
    private fun ids(o: JSONObject) = o.optJSONArray("p")?.let { a -> (0 until a.length()).map { a.getInt(it) }.toSet() }.orEmpty()

    /**
     * Une recherche « ce service + gratuit » de TMDB ne lie pas les deux (un film à louer chez l'un et gratuit chez
     * l'autre ressort) : seul le détail du titre dit chez qui il est gratuit.
     */
    internal fun freeProviders(country: JSONObject?): List<Int> = listOf("free", "ads")
        .flatMap { country?.optJSONArray(it).objects() }.map { it.getInt("provider_id") }.distinct()

    /** Les titres de [found] gratuits chez un des services ajoutés, avec les endroits où les voir. */
    private suspend fun hits(found: List<JSONObject>, on: List<OpenSources.Source>): List<OpenSources.Hit> = coroutineScope {
        val regions = on.associateWith { region(it.service!!) }
        found.map { t ->
            async { gate.withPermit {
                val series = t.optString("media_type") == "tv"
                val id = t.getInt("id")
                val at = on.filter { s -> regions[s]?.let { r -> runCatching { s.service!!.id in freeOn(id, series, r) }.getOrDefault(false) } == true }
                if (at.isEmpty()) null else hit(t, id, series, at)
            } }
        }.awaitAll().filterNotNull()
    }

    /** Pas plus de 8 demandes à la fois : TMDB refuse les rafales (le catalogue d'un service en fait des centaines). */
    private val gate = kotlinx.coroutines.sync.Semaphore(8)

    private fun hit(t: JSONObject, id: Int, series: Boolean, at: List<OpenSources.Source>): OpenSources.Hit? {
        val name = t.optString(if (series) "name" else "title").ifEmpty { return null }
        if (OpenSources.UNSAFE.containsMatchIn(name)) return null
        val year = t.optString(if (series) "first_air_date" else "release_date").take(4).toIntOrNull()
        val poster = t.optString("poster_path").takeIf { it.startsWith("/") }?.let { "https://image.tmdb.org/t/p/w342$it" }
        val title = Title(name, year, series) {
            Tmdb.raw("${if (series) "tv" else "movie"}/$id?language=en-US").optString(if (series) "name" else "title").ifEmpty { null }
        }
        val genres = t.optJSONArray("genre_ids")?.let { a -> (0 until a.length()).mapNotNull { Tmdb.genreCode(a.optInt(it)) } }.orEmpty().distinct()
        return OpenSources.Hit("fs:${if (series) "s" else "m"}$id", name, poster, at.joinToString(" · ") { it.service!!.name }, wide = false,
            caption = poster == null, genres = genres, year = year, rating = t.optDouble("vote_average").takeIf { it > 0 && t.optInt("vote_count") >= 20 },
            series = series, plot = t.optString("overview").ifEmpty { null }, source = at.first(), tmdb = id, places = at.map { s -> OpenSources.Place(s) {
                withContext(Dispatchers.IO) { s.service!!.page(title) ?: null.also { gone(id, series, s) } }
            } }) { null }
    }

    /** Films et séries dont le titre contient [query], gratuits chez un des services [on]. */
    suspend fun search(query: String, on: List<OpenSources.Source>): List<OpenSources.Hit> = withContext(Dispatchers.IO) {
        if (on.isEmpty() || !Tmdb.enabled) return@withContext emptyList()
        val res = Tmdb.raw("search/multi?include_adult=false&language=${Tmdb.locale}&query=${Http.enc(query)}").optJSONArray("results").objects()
        hits(res.filter { it.optString("media_type") in setOf("movie", "tv") }, on)
    }

    /**
     * Le catalogue d'un service pour l'accueil et Rechercher : ses films et séries gratuits les plus connus (TMDB), avec
     * leurs genres, pour qu'ils se mêlent aux autres sources dans les rangées « Comédie », « Séries »…
     */
    suspend fun catalog(s: OpenSources.Source, on: List<OpenSources.Source>): List<OpenSources.Hit> = withContext(Dispatchers.IO) {
        val service = s.service ?: return@withContext emptyList()
        val region = region(service) ?: return@withContext emptyList()
        loadLogos(region)
        suspend fun list(kind: String, pages: Int): List<OpenSources.Hit> {
            val out = ArrayList<OpenSources.Hit>()
            for (page in 1..pages) {
                val r = Tmdb.raw("discover/$kind?language=${Tmdb.locale}&watch_region=$region&with_watch_providers=${service.id}" +
                    "&with_watch_monetization_types=free%7Cads&sort_by=popularity.desc&include_adult=false&page=$page")
                val l = r.optJSONArray("results").objects().filter { it.optString("poster_path").startsWith("/") }.map { it.put("media_type", kind) }
                out += hits(l, on).filter { h -> h.places.any { it.source == s } }
                if (page >= r.optInt("total_pages")) break
            }
            return out
        }
        coroutineScope {
            val f = async { list("movie", 6) }
            val t = async { runCatching { list("tv", 3) }.getOrDefault(emptyList()) }
            f.await() + t.await()
        }
    }

    // ---- Adresses ----
    /** « The Man from Earth » → « the-man-from-earth ». */
    internal fun slug(s: String): String = Normalizer.normalize(s, Normalizer.Form.NFD).replace(Regex("\\p{M}+"), "").lowercase()
        .replace(Regex("['’.]"), "").replace("&", "and").replace(Regex("[^a-z0-9]+"), "-").trim('-')

    /**
     * La page du film chez Plex (« /movie/rashomon-1950 »), sinon sa recherche ; null si Plex ne le montre plus
     * gratuitement (son titre le dit : « Full Movie Free on Plex », sinon « Where to Watch »). TMDB se trompe rarement
     * (1 film sur 25), et Plex refuse les demandes en rafale : vérifié seulement au toucher, jamais en série.
     */
    internal suspend fun plexPage(t: Title): String? {
        val lang = when (val l = Locale.getDefault().toLanguageTag().lowercase()) {
            "pt-br" -> "/pt-br"
            else -> l.substringBefore('-').takeIf { it in setOf("fr", "de", "es", "it", "pt", "nl") }?.let { "/$it" }.orEmpty()
        }
        val name = runCatching { t.english() }.getOrNull() ?: t.name
        val path = "/${if (t.series) "show" else "movie"}/${slug(name)}"
        // Avec l'année d'abord : sans elle, un autre film du même titre peut répondre.
        for (p in listOfNotNull(t.year?.let { "$path-$it" }, path)) {
            val title = try { pageTitle("https://watch.plex.tv$p") } catch (e: HttpError) {
                if (e.code == 404) continue else return "https://watch.plex.tv$lang$p"
            }
            if (t.year == null || title.contains("(${t.year})")) return if (freeOnPlex(title)) "https://watch.plex.tv$lang$p" else null
        }
        return "https://watch.plex.tv$lang/search?q=${Http.enc(name)}"
    }

    internal fun freeOnPlex(englishTitle: String) = !englishTitle.trim().startsWith("Where", true) &&
        Regex("(?i)\\bfree\\b.*\\bplex\\b").containsMatchIn(englishTitle)

    /** Le titre d'une page, sans la lire en entier (celles de Plex font 1 Mo). */
    private fun pageTitle(url: String): String {
        val c = Http.open(url, emptyMap(), connectTimeout = 8000)
        try {
            if (c.responseCode >= 400) throw HttpError(c.responseCode)
            val html = StringBuilder()
            c.inputStream.reader().use { r ->
                val buf = CharArray(8192)
                while (html.length < 400_000 && !html.contains("</title>")) { val n = r.read(buf); if (n < 0) break; html.append(buf, 0, n) }
            }
            return html.toString().substringAfter("<title", "").substringBefore("</title>").substringAfter('>')
        } finally { c.disconnect() }
    }

    /** Le service ne montre plus ce titre gratuitement : retiré jusqu'à la prochaine mise à jour des données. */
    private fun gone(id: Int, series: Boolean, s: OpenSources.Source) {
        val key = "${if (series) "s" else "m"}|$id|${region(s.service!!)}"
        val o = JSONObject().put("t", System.currentTimeMillis()).put("p", JSONArray(cache[key]?.let { ids(it) }.orEmpty() - s.service.id))
        cache[key] = o
        OpenSources.forgetRows()
    }

    /**
     * La recherche d'Arte sur ce titre. Un sous-titre ajouté par la traduction (« Flow, le chat qui n'avait plus peur de
     * l'eau ») la perd : le titre court, celui d'origine, tombe juste.
     */
    internal suspend fun artePage(t: Title): String {
        val name = shortName(t.name, runCatching { t.english() }.getOrNull())
        val l = Locale.getDefault().language.takeIf { it in setOf("fr", "de", "en", "es", "it", "pl") } ?: "en"
        return "https://www.arte.tv/$l/search/?q=${Http.enc(name)}"
    }

    internal fun shortName(name: String, english: String?): String =
        if (english != null && english.length >= 3 && Regex("(?i)^" + Regex.escape(english) + "\\s*[,:(–-].*").matches(name)) english else name

    /** Plex : presque partout ; les pays où TMDB lui connaît un catalogue. */
    internal val PLEX_COUNTRIES = setOf("FR", "BE", "CH", "LU", "MC", "DE", "AT", "ES", "IT", "PT", "NL", "GB", "IE", "US", "CA", "MX",
        "BR", "AR", "CL", "CO", "PE", "AU", "NZ", "PL", "CZ", "SK", "HU", "RO", "SE", "NO", "DK", "FI", "GR", "JP")
}
