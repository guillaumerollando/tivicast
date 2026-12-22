package com.rollandostudio.universaltvcast.lan

import android.content.Context
import android.util.Log
import com.rollandostudio.universaltvcast.core.BuildConfig
import com.rollandostudio.universaltvcast.net.Http
import com.rollandostudio.universaltvcast.util.JsonFileCache
import com.rollandostudio.universaltvcast.util.JsonFileCacheByKey
import com.rollandostudio.universaltvcast.util.entryList
import com.rollandostudio.universaltvcast.util.objects
import com.rollandostudio.universaltvcast.util.strings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.Locale

/**
 * TMDB (The Movie Database) : titre, affiche, logo, fond, résumé, durée, genres et note d'un film ou d'une série, dans
 * la langue du téléphone (affiche et logo de la langue s'il y en a, sinon l'anglais). Séries : saisons, épisodes,
 * durée d'un épisode, et titre et image de chaque épisode. La clé vient de la compilation (gradle.properties, ou local.properties) : sans
 * clé, [enabled] est faux et l'appli garde l'annuaire Cinemeta et Wikidata/Wikipédia.
 * « This product uses the TMDB API but is not endorsed or certified by TMDB » (mention dans l'appli).
 */
object Tmdb {
    private const val TAG = "TvCastTmdb"
    private const val IMG = "https://image.tmdb.org/t/p/"
    val enabled: Boolean get() = BuildConfig.TMDB_KEY.isNotEmpty()

    /** Ce qu'on sait d'un film ou d'une série. [runtime] : minutes (film) ou minutes d'un épisode (série). */
    data class Meta(
        val id: Int, val series: Boolean, val title: String, val year: Int?, val poster: String?, val backdrop: String?,
        val logo: String?, val overview: String?, val runtime: Int?, val genres: List<String>, val rating: Double?,
        val imdb: String?, val seasons: Int?, val episodes: Int?,
    )

    private lateinit var app: Context
    private val gate = Semaphore(4)
    fun init(ctx: Context) { app = ctx.applicationContext }

    /** « fr-FR » pour les textes, « fr » pour les images. */
    internal val locale: String get() = Locale.getDefault().let { l -> l.language.let { if (it == "in") "id" else it } + (l.country.takeIf { it.isNotEmpty() }?.let { "-$it" } ?: "") }
    private val lang: String get() = locale.substringBefore('-')
    /** Marque de ce qui a été fait avec TMDB dans cette langue (pour refaire ce qui ne l'a pas été). */
    val tag: String get() = "tmdb3-$locale"

    /** Erreur de réseau (TMDB injoignable) : à distinguer de « rien trouvé » (on ne retombe pas sur l'annuaire anglais). */
    class Unreachable(cause: Throwable) : Exception(cause)

    /**
     * Fiches déjà demandées (trouvées ou non), une langue par fichier. Avant : une seule clé des préférences, réécrite
     * en entier à chaque réponse ; reprise une fois, puis effacée.
     */
    private val prefs get() = app.getSharedPreferences("tmdb", Context.MODE_PRIVATE)
    private val caches = JsonFileCacheByKey { l ->
        JsonFileCache({ if (::app.isInitialized) File(app.filesDir, "tmdb-$l.json") else null }, max = 8000,
            legacy = { JSONObject(prefs.getString("v3-$l", "{}")!!).entryList() },
            dropLegacy = { prefs.edit().remove("v3-$l").remove(l).apply() })
    }
    private val cache: JsonFileCache get() = caches.of(locale)

    private fun get(path: String): JSONObject {
        val sep = if (path.contains('?')) "&" else "?"
        return JSONObject(String(Http.fetch("https://api.themoviedb.org/3/$path${sep}api_key=${BuildConfig.TMDB_KEY}", emptyMap(), connectTimeout = 8000).bytes))
    }

    /** Demande libre (catalogues des services gratuits, `data/FreeServices`), avec la même limite que le reste. */
    internal suspend fun raw(path: String): JSONObject = withContext(Dispatchers.IO) { gate.withPermit { get(path) } }

    /** Genres de TMDB → codes de l'appli (ceux qu'elle sait traduire : « Drama », « Sci-Fi »…). */
    private val GENRES = mapOf(28 to "Action", 12 to "Adventure", 16 to "Animation", 35 to "Comedy", 80 to "Crime", 99 to "Documentary",
        18 to "Drama", 10751 to "Family", 14 to "Fantasy", 36 to "History", 27 to "Horror", 10402 to "Music", 9648 to "Mystery",
        10749 to "Romance", 878 to "Sci-Fi", 53 to "Thriller", 10752 to "War", 37 to "Western",
        10759 to "Action", 10762 to "Family", 10765 to "Sci-Fi", 10768 to "War")

    /** Code de genre de l'annuaire (« Comedy ») d'après le numéro de TMDB, ou null. */
    fun genreCode(id: Int): String? = GENRES[id]

    /** L'image dans la langue du téléphone, sinon sans texte (affiche) ou en anglais, sinon la première. */
    private fun pick(a: JSONArray?, size: String, noTextFirst: Boolean = false): String? {
        if (a == null || a.length() == 0) return null
        val all = a.objects()
        fun of(l: String?) = all.firstOrNull { (it.optString("iso_639_1").ifEmpty { null }) == l }
        // Fond : sans texte d'abord (une affiche écrite ne fait pas un fond) ; affiche, logo : la langue d'abord.
        val best = (if (noTextFirst) of(null) else null) ?: of(lang) ?: of("en") ?: all.first()
        return IMG + size + best.getString("file_path")
    }

    /**
     * Le film ou la série [title] ([year] si connue) : cherché, puis sa fiche complète. Gardé (même « rien trouvé »,
     * pour ne pas redemander) ; une erreur de réseau n'est pas gardée.
     */
    private fun keyOf(title: String, year: Int?, series: Boolean) = "${if (series) "s" else "m"}|${title.lowercase()}|${year ?: ""}"

    /** Déjà demandé (trouvé ou non) : [cached] répond sans réseau. */
    fun known(title: String, year: Int?, series: Boolean): Boolean = cache.contains(keyOf(title, year, series))
    fun cached(title: String, year: Int?, series: Boolean): Meta? = cache[keyOf(title, year, series)]?.toMeta()

    suspend fun find(title: String, year: Int?, series: Boolean): Meta? {
        if (!enabled || title.length < 2) return null
        val key = keyOf(title, year, series)
        cache[key]?.let { return it.toMeta() }
        return withContext(Dispatchers.IO) {
            gate.withPermit {
                cache[key]?.let { return@withPermit it.toMeta() }
                runCatching {
                    val kind = if (series) "tv" else "movie"
                    fun search(y: Int?) = get("search/$kind?language=$locale&query=${Http.enc(title)}" +
                        (y?.let { if (series) "&first_air_date_year=$it" else "&year=$it" } ?: "")).optJSONArray("results")
                    // Avec l'année d'abord ; sans, si rien (année du fichier parfois fausse d'un an).
                    val res = search(year)?.takeIf { it.length() > 0 } ?: if (year != null) search(null) else null
                    val hit = res?.takeIf { it.length() > 0 }?.getJSONObject(0)
                    val o = hit?.let { sheet(series, it.getInt("id"), it.optString("poster_path").ifEmpty { null }) } ?: JSONObject()
                    cache[key] = o
                    o.toMeta()
                }.getOrElse { Log.i(TAG, "« $title » : ${it.message}"); throw Unreachable(it) }
            }
        }
    }

    /**
     * Le premier résultat d'une recherche par titre et année : identifiant et année trouvée, sans la fiche et sans
     * rien garder ici (la liste des titres disponibles, `data/Available`, garde ses propres correspondances : des
     * milliers de titres d'un abonnement ne doivent pas chasser du cache les fiches de la vidéothèque).
     */
    suspend fun searchId(title: String, year: Int, series: Boolean): Pair<Int, Int?>? {
        if (!enabled || title.length < 2) return null
        return withContext(Dispatchers.IO) {
            gate.withPermit {
                runCatching {
                    val kind = if (series) "tv" else "movie"
                    val res = get("search/$kind?language=$locale&query=${Http.enc(title)}" +
                        if (series) "&first_air_date_year=$year" else "&year=$year").optJSONArray("results")
                    res?.takeIf { it.length() > 0 }?.getJSONObject(0)?.let { h ->
                        h.getInt("id") to h.optString(if (series) "first_air_date" else "release_date").take(4).toIntOrNull()
                    }
                }.getOrElse { throw Unreachable(it) }
            }
        }
    }

    /** Fiche complète du film ou de la série [id] ([searchPoster] : l'affiche de la recherche, déjà dans la langue). */
    private fun sheet(series: Boolean, id: Int, searchPoster: String?): JSONObject {
        val kind = if (series) "tv" else "movie"
        val o = JSONObject()
        val d = get("$kind/$id?language=$locale&append_to_response=images,external_ids&include_image_language=$lang,null,en")
        o.put("id", id).put("tv", series)
            .put("title", d.optString(if (series) "name" else "title"))
            .put("year", d.optString(if (series) "first_air_date" else "release_date").take(4))
            .put("overview", d.optString("overview"))
            .put("rating", d.optDouble("vote_average", 0.0))
            .put("imdb", d.optJSONObject("external_ids")?.optString("imdb_id").orEmpty())
            .put("genres", JSONArray(d.optJSONArray("genres").objects().mapNotNull { GENRES[it.getInt("id")] }.distinct()))
        val img = d.optJSONObject("images")
        // Affiche : celle de la recherche (ou de la fiche) est déjà celle de la langue ; sinon la meilleure des images.
        ((searchPoster ?: d.optString("poster_path").takeIf { it.startsWith("/") })?.let { IMG + "w500" + it }
            ?: pick(img?.optJSONArray("posters"), "w500"))?.let { o.put("poster", it) }
        (pick(img?.optJSONArray("backdrops"), "w1280", noTextFirst = true)
            ?: d.optString("backdrop_path").takeIf { it.startsWith("/") }?.let { IMG + "w1280" + it })?.let { o.put("backdrop", it) }
        pick(img?.optJSONArray("logos"), "w500")?.let { o.put("logo", it) }
        if (series) {
            o.put("seasons", d.optInt("number_of_seasons")).put("episodes", d.optInt("number_of_episodes"))
            d.optJSONArray("episode_run_time")?.takeIf { it.length() > 0 }?.let { o.put("runtime", it.getInt(0)) }
        } else d.optInt("runtime").takeIf { it > 0 }?.let { o.put("runtime", it) }
        return o
    }

    /**
     * Le film ou la série désigné sans ambiguïté par une fiche « .nfo » (identifiant TMDB ou IMDb) : retenu pour
     * tous les [names] (titre et année sous lesquels l'appli le cherchera ensuite, aussi avec l'année trouvée), au
     * lieu de ce que la recherche par titre aurait choisi. Déjà fait : rien de plus.
     */
    suspend fun pin(tmdbId: Int?, imdb: String?, series: Boolean, names: List<Pair<String, Int?>>): Meta? {
        if (!enabled || (tmdbId == null && imdb == null)) return null
        val mark = "id|${if (series) "s" else "m"}|${tmdbId ?: imdb}"
        val o = cache[mark] ?: withContext(Dispatchers.IO) {
            gate.withPermit {
                cache[mark] ?: runCatching {
                    val id = tmdbId ?: get("find/$imdb?external_source=imdb_id").optJSONArray(if (series) "tv_results" else "movie_results")
                        ?.takeIf { it.length() > 0 }?.getJSONObject(0)?.getInt("id")
                    val o = id?.let { sheet(series, it, null) } ?: JSONObject()
                    cache[mark] = o; o
                }.onFailure { Log.i(TAG, "fiche $tmdbId $imdb : ${it.message}") }.getOrNull()
            }
        } ?: return null
        val meta = o.toMeta() ?: return null
        for ((t, y) in names) for (yy in setOf(y, meta.year)) if (t.length >= 2) cache[keyOf(t, yy, series)] = o
        return meta
    }

    /** Une personne de la distribution : nom, rôle (personnage, ou « director » / « creator »), photo. */
    data class Person(val name: String, val role: String?, val photo: String?)
    /**
     * Ce que la fiche de la télé ajoute : [tagline] (l'accroche), [trailer] (identifiant YouTube de la bande-annonce,
     * dans la langue du téléphone sinon en anglais), [age] (âge conseillé dans le pays du téléphone, sinon aux
     * États-Unis : « 12 », « PG-13 »…), [cast] (réalisation ou création d'abord, puis les premiers rôles).
     */
    data class Extras(val tagline: String?, val trailer: String?, val age: String?, val cast: List<Person>)

    /** Les [Extras] du film ou de la série [id], demandés une fois (à l'ouverture de sa fiche) et gardés à part. */
    suspend fun extras(id: Int, series: Boolean): Extras? {
        if (!enabled) return null
        val key = "x|${if (series) "s" else "m"}|$id"
        val o = cache[key] ?: withContext(Dispatchers.IO) {
            gate.withPermit {
                cache[key] ?: runCatching {
                    val kind = if (series) "tv" else "movie"
                    val d = get("$kind/$id?language=$locale&append_to_response=videos,credits," +
                        (if (series) "content_ratings" else "release_dates") + "&include_video_language=$lang,en")
                    val o = JSONObject().put("tg", d.optString("tagline"))
                    // Bande-annonce : YouTube, « Trailer » d'abord, la langue du téléphone d'abord.
                    val vids = d.optJSONObject("videos")?.optJSONArray("results").objects()
                        .filter { it.optString("site") == "YouTube" && it.optString("type") in setOf("Trailer", "Teaser") }
                    vids.sortedWith(compareBy({ it.optString("type") != "Trailer" }, { it.optString("iso_639_1") != lang }, { !it.optBoolean("official") }))
                        .firstOrNull()?.let { o.put("yt", it.optString("key")) }
                    // Âge conseillé : le pays du téléphone, sinon les États-Unis.
                    val country = Locale.getDefault().country.ifEmpty { "US" }
                    fun ageIn(c: String): String? = if (series)
                        d.optJSONObject("content_ratings")?.optJSONArray("results").objects()
                            .firstOrNull { it.optString("iso_3166_1") == c }?.optString("rating")?.ifEmpty { null }
                    else d.optJSONObject("release_dates")?.optJSONArray("results").objects()
                        .firstOrNull { it.optString("iso_3166_1") == c }?.optJSONArray("release_dates")
                        ?.objects()?.map { it.optString("certification") }?.firstOrNull { it.isNotBlank() }
                    (ageIn(country) ?: ageIn("US"))?.let { o.put("age", it) }
                    // Distribution : réalisation (film) ou création (série), puis les premiers rôles.
                    val cast = JSONArray()
                    fun person(n: String, r: String?, p: String?) = JSONObject().put("n", n).put("r", r.orEmpty()).put("p", p.orEmpty())
                    if (series) d.optJSONArray("created_by").objects().take(2).forEach {
                        cast.put(person(it.optString("name"), "creator", it.optString("profile_path"))) }
                    else d.optJSONObject("credits")?.optJSONArray("crew").objects()
                        .filter { it.optString("job") == "Director" }.take(2).forEach { cast.put(person(it.optString("name"), "director", it.optString("profile_path"))) }
                    d.optJSONObject("credits")?.optJSONArray("cast").objects().take(8).forEach {
                        cast.put(person(it.optString("name"), it.optString("character"), it.optString("profile_path"))) }
                    o.put("cast", cast)
                    cache[key] = o; o
                }.onFailure { Log.i(TAG, "extras $id : ${it.message}") }.getOrNull()
            }
        } ?: return null
        val c = o.optJSONArray("cast")
        return Extras(o.optString("tg").ifEmpty { null }, o.optString("yt").ifEmpty { null }, o.optString("age").ifEmpty { null },
            c.objects().map { Person(it.optString("n"), it.optString("r").ifEmpty { null },
                it.optString("p").ifEmpty { null }?.let { p -> IMG + "w185" + p }) })
    }

    /** Un épisode d'une saison : titre, image, résumé, durée (minutes). */
    data class Ep(val name: String?, val still: String?, val overview: String?, val runtime: Int?)

    /** Les épisodes de la saison [season] de la série [tvId] (page série de la télé), demandés une fois. */
    suspend fun season(tvId: Int, season: Int): Map<Int, Ep> {
        if (!enabled) return emptyMap()
        val key = "e2|$tvId|$season"
        val o = cache[key] ?: withContext(Dispatchers.IO) {
            gate.withPermit {
                cache[key] ?: runCatching {
                    val eps = get("tv/$tvId/season/$season?language=$locale").optJSONArray("episodes") ?: JSONArray()
                    val m = JSONObject()
                    for (e in eps.objects()) m.put(e.optInt("episode_number").toString(), JSONObject().put("n", e.optString("name"))
                        .put("s", e.optString("still_path")).put("o", e.optString("overview")).put("r", e.optInt("runtime")))
                    cache[key] = m; m
                }.onFailure { Log.i(TAG, "saison $tvId/$season : ${it.message}") }.getOrNull()
            }
        } ?: return emptyMap()
        return o.keys().asSequence().mapNotNull { k -> k.toIntOrNull()?.let { n -> o.getJSONObject(k).let { e ->
            n to Ep(e.optString("n").ifEmpty { null }, e.optString("s").ifEmpty { null }?.let { IMG + "w500" + it },
                e.optString("o").ifEmpty { null }, e.optInt("r").takeIf { it > 0 }) } } }.toMap()
    }

    /**
     * Classifications d'un film ou d'une série : celle du pays du téléphone et celle des États-Unis (pour les profils
     * enfants, qui retiennent la plus stricte). Demandées une fois, gardées ; null : TMDB injoignable.
     */
    suspend fun certs(id: Int, series: Boolean): Pair<String?, String?>? {
        if (!enabled) return null
        val key = "r|${if (series) "s" else "m"}|$id"
        val o = cache[key] ?: withContext(Dispatchers.IO) {
            gate.withPermit {
                cache[key] ?: runCatching {
                    val a = get(if (series) "tv/$id/content_ratings" else "movie/$id/release_dates").optJSONArray("results") ?: JSONArray()
                    val all = a.objects()
                    fun of(c: String): String? = all.firstOrNull { it.optString("iso_3166_1") == c }?.let { r ->
                        if (series) r.optString("rating").ifEmpty { null }
                        else r.optJSONArray("release_dates").objects().map { it.optString("certification") }
                            .firstOrNull { it.isNotBlank() }
                    }
                    val o = JSONObject()
                    of(Locale.getDefault().country.ifEmpty { "US" })?.let { o.put("here", it) }
                    of("US")?.let { o.put("us", it) }
                    cache[key] = o; o
                }.getOrNull()
            }
        } ?: return null
        return o.optString("here").ifEmpty { null } to o.optString("us").ifEmpty { null }
    }

    /** Titre et image d'un épisode (saison demandée une fois). */
    suspend fun episode(tvId: Int, season: Int, episode: Int): Pair<String?, String?>? {
        if (!enabled) return null
        val key = "e|$tvId|$season"
        val o = cache[key] ?: withContext(Dispatchers.IO) {
            gate.withPermit {
                cache[key] ?: runCatching {
                    val eps = get("tv/$tvId/season/$season?language=$locale").optJSONArray("episodes") ?: JSONArray()
                    val m = JSONObject()
                    for (e in eps.objects()) m.put(e.optInt("episode_number").toString(), JSONObject().put("n", e.optString("name")).put("s", e.optString("still_path")))
                    cache[key] = m; m
                }.getOrNull()
            }
        } ?: return null
        val e = o.optJSONObject(episode.toString()) ?: return null
        return e.optString("n").ifEmpty { null } to e.optString("s").ifEmpty { null }?.let { IMG + "w780" + it }
    }

    private fun JSONObject.toMeta(): Meta? {
        if (!has("id")) return null
        fun s(k: String) = optString(k).ifEmpty { null }
        val g = optJSONArray("genres")
        return Meta(getInt("id"), optBoolean("tv"), getString("title"), s("year")?.toIntOrNull(), s("poster"), s("backdrop"), s("logo"),
            s("overview"), optInt("runtime").takeIf { it > 0 }, g.strings(),
            optDouble("rating").takeIf { !it.isNaN() && it > 0 }, s("imdb"), optInt("seasons").takeIf { it > 0 }, optInt("episodes").takeIf { it > 0 })
    }
}
