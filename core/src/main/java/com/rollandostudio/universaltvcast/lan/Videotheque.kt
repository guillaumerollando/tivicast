package com.rollandostudio.universaltvcast.lan

import android.content.Context
import android.util.Log
import com.rollandostudio.universaltvcast.cast.Media
import com.rollandostudio.universaltvcast.data.Downloads
import com.rollandostudio.universaltvcast.data.Available
import com.rollandostudio.universaltvcast.data.Profiles
import com.rollandostudio.universaltvcast.pc.Pc
import com.rollandostudio.universaltvcast.util.Text
import com.rollandostudio.universaltvcast.util.objects
import com.rollandostudio.universaltvcast.util.strings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * La vidéothèque de l'accueil : les dossiers du réseau choisis (« Afficher sur l'accueil », ou tout un NAS) sont
 * inventoriés en arrière-plan, et leurs films et séries remontent sur l'accueil en rangées d'affiches, comme Netflix.
 *
 * L'inventaire est gardé sur le téléphone (l'accueil s'affiche tout de suite, même avec des milliers de films, même
 * NAS éteint) ; on ne cherche l'affiche que des vidéos nouvelles. Ne sont gardées que les vraies vidéos (pas les
 * extraits, bandes-annonces, fichiers minuscules), et pas les dossiers techniques des NAS (corbeille, @eaDir…).
 */
object Videotheque {
    private const val TAG = "TvCastVideotheque"

    /** Un dossier qui alimente l'accueil ([on] : interrupteur dans Sources, sans l'oublier). */
    data class Root(val kind: LanDevice.Kind, val host: String, val port: Int, val deviceName: String, val ref: String,
                    val title: String, val share: String? = null, val location: String? = null, val on: Boolean = true) {
        val key: String get() = "${kind.name}:$host:$port:$ref"
        fun device() = LanDevice(kind, deviceName, host, port, location = location, share = share)
    }

    /** Une vidéo inventoriée. [series] : nom de la série (épisode) ; [known] : reconnue par l'annuaire (affiche…). */
    data class Item(
        val url: String, val ref: String, val name: String, val root: String, val mime: String?, val date: Long?,
        val series: String?, val seriesRef: String?, val seriesTitle: String?,
        val title: String, val year: Int?, val poster: String?, val backdrop: String?, val logo: String?,
        val genres: List<String>, val rating: Double?, val known: Boolean,
        /** Identifiant IMDb, et langue dans laquelle [title] (ou [seriesTitle]) a été traduit. */
        val imdb: String? = null, val lang: String? = null,
        /** Durée (s), quand le serveur la donne. */
        val dur: Double? = null,
        /**
         * Ce que le propriétaire a rangé à côté sur le NAS (adresses « content:// ») : fiche « .nfo », affiche, fond,
         * logo. Ses images passent avant celles de l'annuaire, sa fiche dit de quel film il s'agit.
         */
        val nfo: String? = null, val lp: String? = null, val lb: String? = null, val ll: String? = null,
        /** Âge conseillé (demandé seulement s'il y a un profil enfant) ; -1 : demandé, inconnu. */
        val age: Int? = null,
        /** Identifiant TMDB (film, ou la série entière pour un épisode), quand TMDB ou la fiche « .nfo » le donne. */
        val tmdb: Int? = null,
    ) {
        val local: List<String?> get() = listOf(nfo, lp, lb, ll)
    }

    private lateinit var app: Context
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val prefs get() = app.getSharedPreferences("videotheque", Context.MODE_PRIVATE)
    private val file get() = File(app.filesDir, "videotheque.json")

    private val _roots = MutableStateFlow<List<Root>>(emptyList())
    val roots: StateFlow<List<Root>> = _roots
    private val _items = MutableStateFlow<List<Item>>(emptyList())
    val items: StateFlow<List<Item>> = _items
    private val _scanning = MutableStateFlow(false)
    val scanning: StateFlow<Boolean> = _scanning

    fun init(ctx: Context) {
        app = ctx.applicationContext
        _roots.value = readRoots()
        scope.launch {
            _items.value = readItems()
            Available.onLan(_items.value, _roots.value)
            // Titres pas encore traduits dans la langue du téléphone (inventaire d'avant, langue changée) : tout de suite.
            if (_items.value.any { it.lang != Localized.tag } && !_scanning.value) {
                _scanning.value = true
                try { enrich() } finally { writeItems(_items.value); _scanning.value = false }
            }
            runCatching { ensureAges() }
        }
    }

    // ------------------------------------------------------------------ dossiers choisis

    fun isRoot(d: LanDevice, ref: String?) = _roots.value.any { it.key == "${d.kind.name}:${d.host}:${d.port}:${ref.orEmpty()}" }

    /** Ajoute ce dossier à l'accueil (ou le retire), puis met l'inventaire à jour. */
    @Synchronized
    fun toggle(d: LanDevice, ref: String?, title: String) {
        val r = Root(d.kind, d.host, d.port, d.name, ref.orEmpty(), title, d.share, d.location)
        val cur = _roots.value
        saveRoots(if (cur.any { it.key == r.key }) cur.filter { it.key != r.key } else cur + r)
        refresh(force = true)
    }

    /** Interrupteur de Sources : un dossier éteint ne nourrit plus l'accueil, mais reste dans la liste. */
    @Synchronized
    fun setOn(key: String, on: Boolean) {
        saveRoots(_roots.value.map { if (it.key == key) it.copy(on = on) else it })
        if (on) refresh(force = true) else Available.onLan(_items.value, _roots.value)
    }

    @Synchronized
    fun remove(key: String) {
        saveRoots(_roots.value.filter { it.key != key })
        _items.update { l -> l.filter { it.root != key } }; writeItems(_items.value)
    }

    /** Ce que montre l'accueil : les vidéos des dossiers allumés. */
    fun visible(all: List<Item>, roots: List<Root>): List<Item> {
        val on = roots.filter { it.on }.map { it.key }.toSet()
        // Profil enfant : seulement ce dont l'âge conseillé est connu et de son âge.
        return all.filter { it.root in on && Profiles.allows(it.age) }
    }

    /**
     * L'âge conseillé de chaque film et série reconnus, pour les profils enfants (rien n'est demandé sans profil
     * enfant). Une demande à TMDB par titre, gardée ensuite.
     */
    suspend fun ensureAges() {
        if (!::app.isInitialized || !Tmdb.enabled || Profiles.all.value.none { it.kid }) return
        val todo = _items.value.filter { it.age == null && it.known }
        if (todo.isEmpty()) return
        val ages = HashMap<String, Int>()
        for ((_, g) in todo.groupBy { it.series?.let { s -> it.root + "|" + s } ?: it.url }) {
            val f = g.first()
            val series = f.series != null
            val p = Catalog.parse(f.name)
            val meta = runCatching {
                f.imdb?.let { Tmdb.pin(null, it, series, emptyList()) } ?: Tmdb.find(p.title, if (series) null else f.year ?: p.year, series)
            }.getOrNull()
            // Pas trouvé ou réseau coupé : on réessaiera (et en attendant, caché au profil enfant).
            // Le plus strict de la classification du pays et de celle des États-Unis (la française met presque tout en
            // « tous publics ») ; aucune des deux : inconnu (caché au profil enfant).
            val age = if (meta == null) continue else runCatching { Tmdb.certs(meta.id, series) }.getOrNull()?.let { (here, us) ->
                listOfNotNull(Profiles.ageOf(here), Profiles.ageOf(us)).maxOrNull() ?: -1
            } ?: continue
            g.forEach { ages[it.url] = age }
            if (ages.size % 40 == 0) _items.update { l -> l.map { i -> ages[i.url]?.let { i.copy(age = it) } ?: i } }
        }
        _items.update { l -> l.map { i -> ages[i.url]?.let { i.copy(age = it) } ?: i } }
        writeItems(_items.value)
    }

    /** Un profil enfant vient d'être ajouté : les âges, en arrière-plan. */
    fun refreshAges() { if (::app.isInitialized) scope.launch { runCatching { ensureAges() } } }

    private fun readRoots(): List<Root> = runCatching {
        val a = JSONArray(prefs.getString("roots", "[]"))
        a.objects().map { o ->
            Root(LanDevice.Kind.valueOf(o.getString("kind")), o.getString("host"), o.optInt("port", -1), o.getString("device"),
                o.optString("ref"), o.getString("title"), o.optString("share").ifEmpty { null }, o.optString("location").ifEmpty { null },
                o.optBoolean("on", true))
        }
    }.getOrDefault(emptyList())

    private fun saveRoots(next: List<Root>) {
        _roots.value = next
        val a = JSONArray()
        next.forEach { r ->
            a.put(JSONObject().put("kind", r.kind.name).put("host", r.host).put("port", r.port).put("device", r.deviceName)
                .put("ref", r.ref).put("title", r.title).put("share", r.share.orEmpty()).put("location", r.location.orEmpty()).put("on", r.on))
        }
        prefs.edit().putString("roots", a.toString()).apply()
    }

    // ------------------------------------------------------------------ inventaire

    /**
     * Met l'inventaire à jour : au plus toutes les 6 heures, sauf [force] (dossier ajouté, « Actualiser »).
     * [only] : seulement les dossiers dont la clé commence ainsi (un PC qui vient de changer) ; les autres attendent leur tour.
     */
    fun refresh(force: Boolean = false, only: String = "") {
        if (!::app.isInitialized) return
        if (_scanning.value) { if (only.isNotEmpty()) again += only; return }
        if (!force && System.currentTimeMillis() - prefs.getLong("scannedAt", 0L) < 6 * 3_600_000L) return
        val roots = _roots.value.filter { it.on && it.key.startsWith(only) }
        if (roots.isEmpty()) return
        _scanning.value = true
        scope.launch {
            try {
                val old = _items.value.associateBy { it.url }
                val next = ArrayList(_items.value.filter { i -> roots.none { it.key == i.root } && _roots.value.any { it.key == i.root } })
                for (root in roots) {
                    val found = runCatching { walk(root) }.onFailure { Log.i(TAG, "dossier ${root.title} illisible : ${it.message}") }.getOrNull()
                    // Appareil éteint ou hors de la maison : on garde ce qu'on savait de lui.
                    if (found == null) { next += _items.value.filter { it.root == root.key }; continue }
                    next += found.map { f ->
                        val o = old[f.url] ?: return@map f
                        // Fiche ou image posée (ou retirée) depuis : à refaire.
                        if (o.local != f.local) o.copy(date = f.date, dur = f.dur ?: o.dur, nfo = f.nfo, lp = f.lp, lb = f.lb, ll = f.ll, lang = null)
                        else o.copy(date = f.date, dur = f.dur ?: o.dur)
                    }
                }
                _items.value = next.toList()
                // Affiches et genres des vidéos nouvelles, par paquets (l'accueil se remplit au fur et à mesure).
                enrich()
                ensureAges()
                if (only.isEmpty()) prefs.edit().putLong("scannedAt", System.currentTimeMillis()).apply()
            } catch (e: Exception) {
                Log.w(TAG, "inventaire", e)
            } finally {
                writeItems(_items.value)
                _scanning.value = false
                // Un PC a changé pendant l'inventaire : on le relit.
                again.firstOrNull()?.let { again -= it; refresh(force = true, only = it) }
            }
        }
    }
    private val again = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()

    /** Dossier technique d'un NAS (corbeille, @eaDir, miniatures…) : ni parcouru ni montré (vidéothèque, télé). */
    fun technicalFolder(name: String) = SKIP_DIR.containsMatchIn(name)
    private val SKIP_DIR = Regex("^(\\.|@|#|\\$)|recycle|corbeille|snapshot|lost\\+found|system volume information|\\bthumbs?\\b|\\bextras?\\b|featurettes?|behind the scenes|bonus", RegexOption.IGNORE_CASE)
    private val NOT_FILM = Regex("\\bsample\\b|trailer|bande[ ._-]?annonce|teaser|featurette|making[ ._-]?of", RegexOption.IGNORE_CASE)
    private val SEASON_DIR = Regex("^(season|saison|staffel|temporada|stagione|seizoen|s)\\s*\\d{1,2}\\b|^specials?$", RegexOption.IGNORE_CASE)

    /** Les vidéos d'un dossier et de ses sous-dossiers (sans leurs affiches : [enrich] s'en charge). */
    private suspend fun walk(root: Root): List<Item> {
        var d = root.device()
        if (d.kind == LanDevice.Kind.MEDIA_SERVER) {
            d = MediaServers.resolve(d)
        }
        val out = ArrayList<Item>()
        // (dossier, chaîne de ses parents : nom et référence), en largeur, jusqu'à 12 niveaux et 30 000 vidéos.
        val queue = ArrayDeque<Pair<String, List<Pair<String, String>>>>()
        queue += root.ref to listOf(root.title to root.ref)
        var listed = 0
        // Fiches et images de chaque dossier parcouru (nom en minuscules → adresse), pour les films et les séries.
        val share = d.kind == LanDevice.Kind.SHARE
        val side = HashMap<String, Map<String, String>>()
        while (queue.isNotEmpty() && out.size < 30_000 && listed < 20_000) {
            val (ref, parents) = queue.removeFirst()
            val entries = runCatching {
                if (d.kind == LanDevice.Kind.MEDIA_SERVER) MediaServers.browse(d, ref.ifEmpty { "0" })
                else if (d.kind == LanDevice.Kind.PC) Pc.list(d, ref, all = true)
                else if (ref.isEmpty()) Smb.shares(d) else Smb.list(d, ref, sidecars = true)
            }.getOrElse { if (listed == 0) throw it else emptyList() }
            listed++
            val here = if (!share) emptyMap() else entries.filter { !it.folder && (it.kind == LanEntry.Kind.PHOTO || it.name.endsWith(".nfo", true)) }
                .associate { e -> e.name.lowercase() to Smb.contentUri(d, e.ref).toString().let { u -> e.date?.let { "$u?t=$it" } ?: u } }
            side[ref] = here
            // Un dossier qui ne contient qu'un film : ses « poster.jpg », « movie.nfo »… sont à lui.
            val alone = entries.count { !it.folder && it.kind == LanEntry.Kind.VIDEO && !NOT_FILM.containsMatchIn(it.name) } == 1
            for (e in entries) {
                if (e.folder) {
                    if (parents.size < 12 && !SKIP_DIR.containsMatchIn(e.name)) queue += e.ref to (parents + (e.name to e.ref))
                    continue
                }
                if (e.kind != LanEntry.Kind.VIDEO || NOT_FILM.containsMatchIn(e.name)) continue
                // Assez gros (100 Mo) ou assez long (15 min) pour être un film ou un épisode, quand on le sait.
                if (e.size != null && e.size in 1 until 100L * 1024 * 1024) continue
                if (e.duration != null && e.duration in 1.0..900.0) continue
                val p = Catalog.parse(e.name)
                // Un épisode : sa série est le dossier qui le contient (ou celui au-dessus d'un dossier « Saison 2 »).
                val seriesDir = if (p.isEpisode) {
                    val parent = parents.last()
                    if (SEASON_DIR.containsMatchIn(parent.first) && parents.size >= 2) parents[parents.size - 2] else parent
                } else null
                val url = LanBrowser.playUrl(e, d)
                // Conventions de Kodi et Jellyfin : « Film-poster.jpg » ou « poster.jpg » (film seul dans son dossier),
                // « tvshow.nfo » et « poster.jpg » dans le dossier de la série.
                val base = e.name.substringBeforeLast('.').lowercase()
                val own = if (p.isEpisode) side[seriesDir?.second].orEmpty() else here
                fun art(vararg names: String): String? = names.firstNotNullOfOrNull { n ->
                    val mine = if (p.isEpisode) null else listOf("jpg", "png", "webp").firstNotNullOfOrNull { x -> own["$base-$n.$x"] }
                    mine ?: if (p.isEpisode || alone) listOf("jpg", "png", "webp").firstNotNullOfOrNull { x -> own["$n.$x"] } else null
                }
                val nfo = if (p.isEpisode) own["tvshow.nfo"] else here["$base.nfo"] ?: if (alone) here["movie.nfo"] else null
                out += Item(url, e.ref, e.name, root.key, e.mime, e.date,
                    series = if (p.isEpisode) p.title.lowercase() else null, seriesRef = seriesDir?.second,
                    seriesTitle = seriesDir?.first ?: if (p.isEpisode) p.title else null,
                    title = p.title, year = p.year, poster = null, backdrop = null, logo = null, genres = emptyList(), rating = null,
                    known = false, dur = e.duration, nfo = nfo, lp = art("poster", "folder", "cover"),
                    lb = art("fanart", "backdrop", "landscape"), ll = art("clearlogo", "logo"))
            }
        }
        Log.i(TAG, "${root.title} : ${out.size} vidéos ($listed dossiers)")
        return out
    }

    /** Ce qu'on a demandé à l'annuaire, par vidéo (même sans réponse) : on ne redemande pas à chaque inventaire. */
    private val asked = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()

    private suspend fun enrich() {
        val all = _items.value
        // Films : chacun son affiche ; séries : une fois par série (le nom de son dossier, sinon celui des fichiers).
        // À faire : ce qui n'est pas encore reconnu, et ce qui l'est mais pas encore dans la langue du téléphone.
        fun todo(i: Item) = i.lang != Localized.tag || (!i.known && i.url !in asked)
        val todo = all.filter { it.series == null && todo(it) }
        val shows = all.filter { it.series != null && todo(it) }.groupBy { it.series!! }
        var done = 0
        val patch = HashMap<String, Item>()
        fun publish() {
            if (patch.isEmpty()) return
            _items.update { l -> l.map { patch[it.url] ?: it } }
            patch.clear()
        }
        // Par lots de 4 en parallèle (le réseau en laisse passer 4 à la fois) ; les réponses sont appliquées dans l'ordre.
        for (batch in todo.chunked(BATCH)) {
            val got = coroutineScope { batch.map { async { movie(it) } }.awaitAll() }
            for ((i, item) in batch.zip(got)) {
                patch[i.url] = item ?: continue
                if (++done % 25 == 0) { publish(); writeItems(_items.value) }
            }
        }
        for (batch in shows.values.chunked(BATCH)) {
            val got = coroutineScope { batch.map { async { show(it) } }.awaitAll() }
            for (eps in got) {
                eps?.forEach { patch[it.url] = it } ?: continue
                if (++done % 10 == 0) publish()
            }
        }
        publish()
    }

    private const val BATCH = 4

    /** Un film : sa fiche (affiche, titre dans la langue…) ; null : rien de neuf (on garde ce qu'on savait). */
    private suspend fun movie(i: Item): Item? {
        asked += i.url
        // Fiche « .nfo » : le bon film (identifiant), cherché sous son titre et son année plutôt que le nom du fichier.
        val nfo = i.nfo?.let { Nfo.read(app, it) }
        val name = nfo?.title?.let { t -> nfo.year?.let { "$t ($it)" } ?: t } ?: i.name
        if (nfo?.hasId == true) runCatching {
            val p = Catalog.parse(i.name)
            Tmdb.pin(nfo.tmdb, nfo.imdb, false, listOf(p.title to p.year, p.title to nfo.year, Catalog.parse(name).let { it.title to it.year }))
        }
        val info = runCatching { Catalog.info(name, asSeries = false) }.getOrNull() ?: return null
        // Rien obtenu (réseau coupé) pour un film déjà reconnu : on garde ce qu'on savait, on réessaiera.
        if (info.poster == null && i.known && i.lp == null) return null
        val local = runCatching { Localized.title(info.imdb) }.getOrNull()
        return i.copy(title = nfo?.title ?: local ?: info.title, year = nfo?.year ?: info.year,
            poster = i.lp ?: info.poster, backdrop = i.lb ?: info.backdrop, logo = i.ll ?: info.logo,
            genres = info.genres, rating = info.rating, known = info.poster != null || i.lp != null || !Catalog.online, imdb = info.imdb ?: nfo?.imdb,
            tmdb = nfo?.tmdb ?: info.tmdb ?: i.tmdb,
            // Pas trouvé (ou réseau coupé) : sans marque, il sera réessayé à la prochaine ouverture.
            lang = Localized.tag.takeIf { info.poster != null })
    }

    /** Une série (tous ses épisodes) : une seule demande, d'après le nom de son dossier ; null : rien de neuf. */
    private suspend fun show(eps: List<Item>): List<Item>? {
        eps.forEach { asked += it.url }
        val f = eps.first()
        // « tvshow.nfo » dans le dossier de la série : la bonne série, retenue aussi sous les noms de ses fichiers.
        val nfo = f.nfo?.let { Nfo.read(app, it) }
        val folder = f.seriesTitle ?: f.title
        val name = nfo?.title?.let { t -> nfo.year?.let { "$t ($it)" } ?: t } ?: folder
        if (nfo?.hasId == true) runCatching {
            val names = (listOf(folder, name) + eps.map { it.name }.distinct().take(50)).map { Catalog.parse(it).let { p -> p.title to p.year } }
            Tmdb.pin(nfo.tmdb, nfo.imdb, true, names.distinct())
        }
        val info = runCatching { Catalog.series(name) }.getOrNull()
        if (info == null && f.known && f.lp == null) return null
        val local = runCatching { Localized.title(info?.imdb) }.getOrNull()
        return eps.map { e -> e.copy(seriesTitle = nfo?.title ?: local ?: info?.title ?: folder,
            poster = e.lp ?: info?.poster, backdrop = e.lb ?: info?.backdrop, logo = e.ll ?: info?.logo,
            known = info?.poster != null || e.lp != null || !Catalog.online, imdb = info?.imdb ?: nfo?.imdb, lang = Localized.tag.takeIf { info?.poster != null },
            tmdb = nfo?.tmdb ?: info?.tmdb ?: e.tmdb) }
    }

    // ------------------------------------------------------------------ rangées de l'accueil (téléphone et télé)

    /** Une tuile : un film (lu d'un appui) ou une série (ses épisodes ; ouvre son dossier). */
    data class Tile(val key: String, val title: String, val poster: String?, val rating: Double?, val date: Long,
                    val movie: Item?, val episodes: List<Item>?)

    /** Sorte de rangée (son titre est donné par l'écran, dans sa langue) ; [genre] : code de l'annuaire (« Drama »). */
    enum class RowKind { RECENT, MOVIES, SERIES, GENRE, RANDOM, OTHER }
    data class Row(val kind: RowKind, val tiles: List<Tile>, val genre: String? = null)

    /**
     * Les rangées, comme Netflix : ajoutés récemment (sans ce qui est déjà vu), films, séries, les trois genres les
     * plus fournis (6 titres au moins), au hasard (change chaque jour), puis les vidéos non reconnues.
     */
    /** Les films (une tuile chacun) et les séries (une tuile pour tous leurs épisodes). */
    private fun tiles(items: List<Item>): Pair<List<Tile>, List<Tile>> {
        // Un même film en plusieurs fichiers (« Spirited.Away.mkv » et « Le Voyage de Chihiro.mkv », deux qualités) : une
        // seule tuile, le fichier le plus récent.
        val movies = items.filter { it.series == null }.groupBy { it.imdb ?: it.url }.values.map { g -> g.maxBy { it.date ?: 0L } }
            .map { Tile(it.url, it.title, it.poster, it.rating, it.date ?: 0L, it, null) }
        val shows = items.filter { it.series != null }.groupBy { it.root + "|" + it.series }.map { (k, eps) ->
            val f = eps.first()
            Tile(k, f.seriesTitle ?: f.title, f.poster, null, eps.maxOf { it.date ?: 0L }, null, eps)
        }
        return movies to shows
    }

    private fun fold(s: String) = Text.fold(s)

    /** Recherche dans la vidéothèque (instantanée, sans réseau) : titre du film ou de la série, ou nom du fichier. */
    fun search(query: String, all: List<Item>, roots: List<Root>): List<Tile> {
        val q = fold(query.trim()); if (q.length < 2) return emptyList()
        val (movies, shows) = tiles(visible(all, roots))
        fun hit(t: Tile) = fold(t.title).contains(q) || (t.movie?.name?.let { fold(it).contains(q) } ?: false)
        return (movies.filter(::hit) + shows.filter(::hit)).sortedWith(compareBy<Tile> { !fold(it.title).startsWith(q) }.thenBy { it.title })
    }

    /** Toute la vidéothèque (films et séries), par titre : la page « Rechercher » avant qu'on tape. */
    fun browse(all: List<Item>, roots: List<Root>): List<Tile> {
        val (movies, shows) = tiles(visible(all, roots))
        val coll = java.text.Collator.getInstance()
        return (movies + shows).sortedWith { a, b -> coll.compare(a.title, b.title) }
    }

    fun homeRows(all: List<Item>, roots: List<Root>, watched: Map<String, LanStore.Watch>): List<Row> {
        val items = visible(all, roots)
        if (items.isEmpty()) return emptyList()
        val coll = java.text.Collator.getInstance()
        val (movies, shows) = tiles(items)
        fun known(t: Tile) = (t.movie ?: t.episodes!!.first()).known
        fun seen(t: Tile) = t.movie?.let { watched[it.url]?.finished == true } ?: t.episodes!!.all { watched[it.url]?.finished == true }
        val byTitle = Comparator<Tile> { a, b -> coll.compare(a.title, b.title) }
        val k = (movies + shows).filter(::known)
        val out = ArrayList<Row>()
        k.filterNot(::seen).sortedByDescending { it.date }.take(30).takeIf { it.isNotEmpty() }?.let { out += Row(RowKind.RECENT, it) }
        movies.filter(::known).sortedWith(byTitle).takeIf { it.isNotEmpty() }?.let { out += Row(RowKind.MOVIES, it) }
        shows.filter(::known).sortedWith(byTitle).takeIf { it.isNotEmpty() }?.let { out += Row(RowKind.SERIES, it) }
        val genres = movies.filter(::known).flatMap { it.movie!!.genres }.groupingBy { it }.eachCount()
            .filterValues { it >= 6 }.entries.sortedByDescending { it.value }.take(3).map { it.key }
        for (g in genres) out += Row(RowKind.GENRE, movies.filter { known(it) && g in it.movie!!.genres }.sortedByDescending { it.date }, g)
        if (k.size >= 8) out += Row(RowKind.RANDOM, k.shuffled(java.util.Random(System.currentTimeMillis() / 86_400_000L)).take(30))
        (movies + shows).filterNot(::known).sortedByDescending { it.date }.takeIf { it.isNotEmpty() }?.let { out += Row(RowKind.OTHER, it) }
        return out
    }

    /** De quoi lire un film de la vidéothèque (reprise où on en était), et l'appareil qui le sert. */
    fun play(i: Item): Pair<Media, LanDevice>? {
        val root = _roots.value.firstOrNull { it.key == i.root } ?: return null
        // Téléchargé : la copie du téléphone (plus rapide, et sans réseau).
        val dl = Downloads.local(i.url)
        return Media(url = dl?.url ?: i.url, title = i.title,
            mime = if (dl != null) Lan.mimeOf(java.io.File(dl.file).name) else i.mime ?: Lan.mimeOf(i.name), fileName = dl?.let { java.io.File(it.file).name } ?: i.name,
            posterUrl = i.poster, backdropUrl = i.backdrop, logoUrl = i.logo,
            startSec = LanStore.resumeAt(i.url)) to root.device()
    }

    // ------------------------------------------------------------------ séries

    /** Les épisodes d'une série dans l'ordre : saison, épisode, puis nom. */
    fun episodes(t: Tile): List<Item> = t.episodes.orEmpty().sortedWith(
        compareBy<Item>({ Catalog.parse(it.name).season ?: 0 }, { Catalog.parse(it.name).episode ?: 0 })
            .then { a, b -> Lan.natural(a.name, b.name) })

    /** Saisons, épisodes, durée moyenne d'un épisode (s, quand le serveur la donne). */
    data class SeriesFacts(val seasons: Int, val episodes: Int, val avgSec: Double?)
    fun facts(t: Tile): SeriesFacts {
        val eps = t.episodes.orEmpty()
        val durs = eps.mapNotNull { it.dur?.takeIf { d -> d > 60 } }
        return SeriesFacts(eps.mapNotNull { Catalog.parse(it.name).season }.distinct().size.coerceAtLeast(1), eps.size,
            durs.takeIf { it.isNotEmpty() }?.average())
    }

    /**
     * L'épisode à lancer : celui en cours s'il y en a un, sinon celui qui suit le dernier vu, sinon le premier
     * (et le premier aussi quand tout est vu, pour revoir).
     */
    fun nextEpisode(t: Tile, watched: Map<String, LanStore.Watch>): Item? {
        val eps = episodes(t)
        val last = eps.indexOfLast { watched[it.url]?.let { w -> w.finished || w.progress != null } == true }
        if (last < 0) return eps.firstOrNull()
        val w = watched[eps[last].url]
        return if (w?.finished == true) eps.getOrNull(last + 1) ?: eps.first() else eps[last]
    }

    /** De quoi lire [from] et enchaîner les suivants (« Épisode suivant ») : toutes les vidéos de la série, et l'appareil. */
    fun playEpisodes(t: Tile, from: Item): Triple<List<Media>, Int, LanDevice>? {
        val root = _roots.value.firstOrNull { it.key == from.root } ?: return null
        val eps = episodes(t)
        val medias = eps.mapIndexed { n, e ->
            val p = Catalog.parse(e.name)
            val dl = Downloads.local(e.url)
            Media(url = dl?.url ?: e.url, title = "${t.title} S%02dE%02d".format(p.season ?: 1, p.episode ?: n + 1),
                mime = if (dl != null) Lan.mimeOf(java.io.File(dl.file).name) else e.mime ?: Lan.mimeOf(e.name), fileName = dl?.let { java.io.File(it.file).name } ?: e.name, posterUrl = e.poster, backdropUrl = e.backdrop, logoUrl = e.logo,
                season = p.season, episode = p.episode, nextUrl = eps.getOrNull(n + 1)?.let { Downloads.local(it.url)?.url ?: it.url },
                startSec = LanStore.resumeAt(e.url))
        }
        return Triple(medias, eps.indexOf(from).coerceAtLeast(0), root.device())
    }

    /** Le dossier d'une série (ses saisons et épisodes), à ouvrir dans le navigateur du réseau. */
    fun seriesFolder(t: Tile): LanStore.Folder? {
        val first = t.episodes?.firstOrNull() ?: return null
        val root = _roots.value.firstOrNull { it.key == first.root } ?: return null
        val ref = first.seriesRef ?: return null
        return LanStore.Folder(root.kind, root.host, root.port, root.deviceName, ref, t.title, root.share, root.location)
    }

    // ------------------------------------------------------------------ fichier

    private fun readItems(): List<Item> = runCatching {
        if (!file.exists()) return emptyList()
        val a = JSONArray(file.readText())
        a.objects().map { o ->
            fun s(n: String) = o.optString(n).ifEmpty { null }
            Item(o.getString("u"), o.getString("r"), o.getString("n"), o.getString("root"), s("m"), o.optLong("d").takeIf { it > 0 },
                s("s"), s("sr"), s("st"), o.getString("t"), o.optInt("y").takeIf { it > 0 }, s("p"), s("b"), s("l"),
                o.optJSONArray("g").strings(),
                o.optDouble("ra").takeIf { !it.isNaN() }, o.optBoolean("k"), s("im"), s("lg"), o.optDouble("du").takeIf { !it.isNaN() },
                s("nf"), s("lp"), s("lb"), s("ll"), o.optInt("ag2", -2).takeIf { it >= -1 }, o.optInt("tm").takeIf { it > 0 })
        }.also { list -> list.filter { it.known || it.poster != null }.forEach { asked += it.url } }
    }.getOrDefault(emptyList())

    @Synchronized
    private fun writeItems(list: List<Item>) {
        if (!::app.isInitialized) return
        val a = JSONArray()
        list.forEach { i ->
            val o = JSONObject().put("u", i.url).put("r", i.ref).put("n", i.name).put("root", i.root).put("t", i.title).put("k", i.known)
            i.mime?.let { o.put("m", it) }; i.date?.let { o.put("d", it) }; i.series?.let { o.put("s", it) }
            i.seriesRef?.let { o.put("sr", it) }; i.seriesTitle?.let { o.put("st", it) }; i.year?.let { o.put("y", it) }
            i.poster?.let { o.put("p", it) }; i.backdrop?.let { o.put("b", it) }; i.logo?.let { o.put("l", it) }
            if (i.genres.isNotEmpty()) o.put("g", JSONArray(i.genres)); i.rating?.let { o.put("ra", it) }
            i.imdb?.let { o.put("im", it) }; i.lang?.let { o.put("lg", it) }; i.dur?.let { o.put("du", it) }
            i.nfo?.let { o.put("nf", it) }; i.lp?.let { o.put("lp", it) }; i.lb?.let { o.put("lb", it) }; i.ll?.let { o.put("ll", it) }
            i.age?.let { o.put("ag2", it) }; i.tmdb?.let { o.put("tm", it) }
            a.put(o)
        }
        runCatching { val tmp = File(file.path + ".tmp"); tmp.writeText(a.toString()); tmp.renameTo(file) }
        // Liste des titres disponibles (Contrechamp) : recomptée à chaque passage, jamais vidée par un NAS éteint.
        Available.onLan(list, _roots.value)
    }
}
