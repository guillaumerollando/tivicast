package com.rollandostudio.universaltvcast.data

import com.rollandostudio.universaltvcast.lan.Catalog
import com.rollandostudio.universaltvcast.lan.LanStore
import com.rollandostudio.universaltvcast.lan.Videotheque
import com.rollandostudio.universaltvcast.util.Text

/**
 * Le contenu de l'accueil, toutes sources mêlées, comme Canal+ : la vidéothèque du réseau (NAS, ordinateur), les
 * films libres et les services de chaînes nourrissent les mêmes rangées (récents, films, séries, genres…). Une seule
 * logique pour le téléphone et la télé ; l'écran ne fait que dessiner, et donne le nom des genres dans sa langue.
 */
object HomeFeed {
    /** Une tuile : un film ou une série, de la vidéothèque ([Lib]) ou d'un catalogue ([Vod]). */
    sealed interface Item {
        val key: String; val title: String; val poster: String?; val rating: Double?
        /** Date d'ajout (ms), 0 si inconnue. */
        val date: Long
        /** Une série (de la vidéothèque ou d'un service) plutôt qu'un film. */
        val isSeries: Boolean get() = when (this) {
            is Lib -> tile.episodes != null
            is Vod -> series != null
            is Web -> hit.series
        }
        /** Note sur 10 ([Ratings]) ; null si absente. */
        val rating10: Double? get() = Ratings.normalize(rating)
    }
    data class Lib(val tile: Videotheque.Tile) : Item {
        override val key get() = "l" + tile.key
        override val title get() = tile.title
        override val poster get() = tile.poster
        override val rating get() = tile.rating
        override val date get() = tile.date
    }
    data class Vod(val account: Xtream.Account, val movie: Xtream.Movie?, val series: Xtream.Series?, val categoryName: String?) : Item {
        override val key get() = "v" + account.key + (movie?.id?.let { "m$it" } ?: "s${series?.id}")
        override val title get() = movie?.name ?: series?.name.orEmpty()
        override val poster get() = movie?.poster ?: series?.cover
        override val rating get() = movie?.rating ?: series?.rating
        // Les services donnent la date en secondes ; la vidéothèque en millisecondes.
        override val date get() = (movie?.added ?: 0L).let { if (it in 1 until 100_000_000_000L) it * 1000 else it }
    }

    /** Un titre d'une source ouverte (Arte, Plex, Blender, Internet Archive…) : s'ouvre chez elle. */
    data class Web(val hit: OpenSources.Hit) : Item {
        override val key get() = "w" + hit.key
        override val title get() = hit.title
        override val poster get() = hit.image
        override val rating get() = hit.rating
        override val date get() = 0L
    }

    enum class Kind { MINE, RECENT, MOVIES, SERIES, GENRE, SERIES_GENRE, CATEGORY, RANDOM, OTHER }
    /**
     * Une rangée : [genre] code de l'annuaire (« Comedy ») ; [label] nom d'une catégorie d'un service ; [sources] les
     * clés du filtre de Rechercher qui la montrent en entier (« Tout voir »), quand elle vient d'une seule source.
     */
    data class Row(val kind: Kind, val items: List<Item>, val genre: String? = null, val label: String? = null,
                   val sources: Set<String>? = null) {
        val key: String get() = kind.name + (genre ?: label ?: "")
    }

    /** Les films et séries des services de chaînes et des films libres, avec le nom de leur catégorie. */
    data class VodData(val movies: List<Vod>, val series: List<Vod>) {
        companion object { val EMPTY = VodData(emptyList(), emptyList()) }
    }

    suspend fun vod(accounts: List<Xtream.Account>): VodData {
        val movies = ArrayList<Vod>(); val series = ArrayList<Vod>()
        for (a in accounts) runCatching {
            val mc = Xtream.categories(a, Xtream.Kind.MOVIES).associate { it.id to it.name }
            val sc = Xtream.categories(a, Xtream.Kind.SERIES).associate { it.id to it.name }
            Xtream.movies(a).forEach { movies += Vod(a, it, null, mc[it.category]) }
            Xtream.series(a).forEach { series += Vod(a, null, it, sc[it.category]) }
        }
        return VodData(movies, series)
    }

    private fun fold(s: String) = Text.fold(s).trim()

    /** Les films libres : leur genre → le code de l'annuaire, pour les mêler aux genres des autres sources. */
    private val FREE_CODES = mapOf("comedy" to "Comedy", "horror" to "Horror", "scifi" to "Sci-Fi", "western" to "Western",
        "adventure" to "Adventure", "drama" to "Drama", "animation" to "Animation", "blender" to "Animation", "noir" to "Crime")

    /** Genres d'une tuile en codes de l'annuaire (« Comedy ») ; vide pour un service de chaînes (il a ses catégories). */
    fun codes(i: Item): List<String> = when (i) {
        is Lib -> (i.tile.movie?.genres ?: i.tile.episodes?.firstOrNull()?.genres).orEmpty()
        is Vod -> if (i.account == Xtream.FREE) listOfNotNull(FREE_CODES[i.movie?.category]) else emptyList()
        is Web -> i.hit.genres
    }

    /** Clé du filtre de Rechercher d'une tuile (« videos », « free », « services », « ARTE », « pt », « ia »). */
    fun filterKeys(i: Item): Set<String> = when (i) {
        is Lib -> setOf("videos")
        is Vod -> setOf(if (i.account == Xtream.FREE) "free" else "services")
        is Web -> OpenSources.filterKeys(i.hit)
    }

    /** Ajoutés il y a moins de 30 jours : « Ajouté récemment » ne montre que du vraiment nouveau. */
    private const val RECENT_MS = 30L * 86_400_000L

    /**
     * Les rangées, dans l'ordre : mes vidéos (NAS, ordinateur : la source choisie par l'utilisateur, en tête),
     * ajoutés récemment (seulement des dates vraies et récentes), films, séries, puis les genres — toutes sources
     * mêlées, mes vidéos remontées —, les autres catégories, au hasard, puis les vidéos non reconnues.
     * [web] : les titres des sources ouvertes (Arte, Plex…) ; [genreName] : nom d'un genre dans la langue de l'écran.
     */
    fun rows(lib: List<Videotheque.Row>, vod: VodData, genreName: (String) -> String, web: List<OpenSources.Hit> = emptyList(),
             now: Long = System.currentTimeMillis()): List<Row> {
        fun libOf(k: Videotheque.RowKind) = lib.filter { it.kind == k }.flatMap { r -> r.tiles.map { Lib(it) } }
        val byDate = compareByDescending<Item> { it.date }
        val out = ArrayList<Row>()
        val libMovies = libOf(Videotheque.RowKind.MOVIES); val libSeries = libOf(Videotheque.RowKind.SERIES)
        val webs = web.map { Web(it) }
        val webMovies = webs.filter { !it.isSeries }; val webSeries = webs.filter { it.isSeries }
        // Récents : la vidéothèque (sans le déjà vu) et les nouveautés des abonnements, ajoutées il y a moins d'un mois.
        // Pas les films libres (leur « date » n'est que leur rang dans le catalogue), ni les services (date inconnue).
        val recent = (libOf(Videotheque.RowKind.RECENT) + vod.movies.filter { it.account != Xtream.FREE })
            .filter { it.date > 0 && now - it.date < RECENT_MS }.sortedWith(byDate).take(30)
        // Mes vidéos en tête : ce que l'utilisateur a choisi de garder (les plus récentes d'abord, les mieux notées
        // quand « Ajouté récemment » les montre déjà).
        (libMovies + libSeries).sortedWith(if (recent.isEmpty()) byDate else BEST).take(40).takeIf { it.isNotEmpty() }
            ?.let { out += Row(Kind.MINE, it, sources = setOf("videos")) }
        if (recent.isNotEmpty()) out += Row(Kind.RECENT, recent)
        mix(libMovies + vod.movies + webMovies).takeIf { it.isNotEmpty() }?.let { out += Row(Kind.MOVIES, it) }
        mix(libSeries + vod.series + webSeries).takeIf { it.isNotEmpty() }?.let { out += Row(Kind.SERIES, it) }
        // Genres de toutes les sources : « Comédie » du NAS, des films libres, d'Arte et la catégorie « Comédie » d'un
        // service ne font qu'une rangée. Les plus fournis d'abord, 6 titres au moins.
        val pool: List<Item> = libMovies + libSeries + vod.movies + webs
        val cats = (vod.movies + vod.series).filter { it.account != Xtream.FREE && it.categoryName != null }
            .groupBy { fold(it.categoryName!!) }.toMutableMap()
        val byCode = LinkedHashMap<String, MutableList<Item>>()
        pool.forEach { i -> codes(i).distinct().forEach { c -> byCode.getOrPut(c) { ArrayList() } += i } }
        val withCats = byCode.mapValues { (g, l) -> l + cats[fold(genreName(g))].orEmpty() + cats[fold(g)].orEmpty() }
        // Séries par genre (« Séries : Drame »), glissées une rangée sur deux entre les genres, pour ne pas montrer que
        // des films : 6 séries au moins, les 4 genres les plus fournis.
        val seriesByCode = LinkedHashMap<String, MutableList<Item>>()
        (libSeries + vod.series + webSeries).forEach { i -> codes(i).distinct().forEach { c -> seriesByCode.getOrPut(c) { ArrayList() } += i } }
        val seriesRows = ArrayDeque(seriesByCode.filter { it.value.size >= 6 }.entries.sortedByDescending { it.value.size }.take(4)
            .map { (g, l) -> Row(Kind.SERIES_GENRE, mix(l.distinctBy { it.key }), genre = g) })
        for ((n, e) in withCats.filter { it.value.size >= 6 }.entries.sortedByDescending { it.value.size }.take(10).withIndex()) {
            val (g, l) = e
            cats.remove(fold(genreName(g))); cats.remove(fold(g))
            out += Row(Kind.GENRE, mix(l.distinctBy { it.key }), genre = g)
            if (n % 2 == 1) seriesRows.removeFirstOrNull()?.let { out += it }
        }
        out += seriesRows
        // Les autres catégories : des services de chaînes (4 titres au moins), des films libres sans genre de l'annuaire
        // (« Classiques »), des sources ouvertes sans genre connu (« Films muets »).
        cats.values.filter { it.size >= 4 }.sortedByDescending { it.size }.forEach { l ->
            out += Row(Kind.CATEGORY, l.sortedWith(byDate), label = l.first().categoryName)
        }
        vod.movies.filter { it.account == Xtream.FREE && codes(it).isEmpty() && it.categoryName != null }.groupBy { it.categoryName!! }
            .filter { it.value.size >= 4 }.forEach { (name, l) -> out += Row(Kind.CATEGORY, l, label = name, sources = setOf("free")) }
        webs.filter { codes(it).isEmpty() && it.hit.category != null }.groupBy { it.hit.category!! }
            .filter { it.value.size >= 4 }.forEach { (name, l) -> out += Row(Kind.CATEGORY, l, label = name, sources = filterKeys(l.first())) }
        val random = libOf(Videotheque.RowKind.RANDOM)
        if (random.isNotEmpty()) {
            val day = now / 86_400_000L
            out += Row(Kind.RANDOM, (random + (vod.movies + vod.series + webs).shuffled(java.util.Random(day)).take(10)).shuffled(java.util.Random(day)))
        }
        libOf(Videotheque.RowKind.OTHER).takeIf { it.isNotEmpty() }?.let { out += Row(Kind.OTHER, it) }
        return out
    }

    /** Les mieux notés d'abord (puis les plus récents) : « Films » ne répète pas « Ajoutés récemment ». */
    private val BEST = compareByDescending<Item> { it.rating ?: 0.0 }.thenByDescending { it.date }

    /**
     * Une rangée de plusieurs sources : les mieux notés d'abord, mais les sources se relaient (une tuile de chacune
     * à tour de rôle) pour qu'aucune ne cache les autres au début de la rangée.
     */
    internal fun mix(items: List<Item>, order: Comparator<Item> = BEST): List<Item> {
        val mine = ArrayDeque(items.filterIsInstance<Lib>().sortedWith(order))
        val groups = items.filter { it !is Lib }.groupBy { i ->
            when (i) { is Vod -> i.account.key; is Web -> i.hit.source?.name ?: "web"; else -> "" }
        }.values.map { g -> ArrayDeque(g.sortedWith(order)) }
        val out = ArrayList<Item>(items.size)
        // Mes vidéos remontées : une tuile sur deux tant qu'il en reste ; les autres sources se relaient entre elles
        // pour qu'aucune ne cache les autres au début de la rangée.
        var turn = 0
        while (mine.isNotEmpty() || groups.any { it.isNotEmpty() }) {
            mine.removeFirstOrNull()?.let { out += it }
            val live = groups.filter { it.isNotEmpty() }
            if (live.isNotEmpty()) out += live[turn++ % live.size].removeFirst()
        }
        return out
    }

    // --- Parcourir (onglet « Rechercher » avant de taper) : trier, choisir un genre, comme dans un dossier du réseau. ---

    /**
     * Année d'un film ou d'une série : celle de l'annuaire ou du service, sinon celle écrite dans le titre
     * (« Big Buck Bunny (2008) »), sinon la date de sortie d'une série d'un service (« 2008-05-20 »).
     */
    fun year(i: Item): Int? = when (i) {
        is Lib -> i.tile.movie?.year ?: i.tile.episodes?.firstNotNullOfOrNull { it.year }
        is Vod -> i.movie?.year ?: Catalog.parse(i.title).year ?: i.series?.year?.take(4)?.toIntOrNull()
        is Web -> i.hit.year
    }

    /** Genres d'une tuile, dans la langue de l'écran : ceux de l'annuaire (vidéothèque), la catégorie (services, films libres). */
    fun genres(i: Item, genreName: (String) -> String): List<String> = when (i) {
        is Lib -> (i.tile.movie?.genres ?: i.tile.episodes?.firstOrNull()?.genres).orEmpty().map(genreName)
        is Vod -> codes(i).map(genreName).ifEmpty { listOfNotNull(i.categoryName?.trim()?.takeIf { it.isNotEmpty() }) }
        is Web -> i.hit.genres.map(genreName).ifEmpty { listOfNotNull(i.hit.category) }
    }

    /** Les genres présents (deux titres au moins), les plus fournis d'abord ; « Comédie » de deux sources n'en fait qu'un. */
    fun genreList(items: List<Item>, genreName: (String) -> String): List<String> =
        items.flatMap { i -> genres(i, genreName).distinctBy(::fold) }.groupBy(::fold).values
            .filter { it.size >= 2 }.sortedByDescending { it.size }.map { it.first() }

    fun hasGenre(i: Item, genre: String, genreName: (String) -> String): Boolean = genres(i, genreName).any { fold(it) == fold(genre) }

    /**
     * Trié par [sort] : « recent » (ajout), « name », « year », « rating » ; [desc] inverse (les plus récents, les mieux
     * notés d'abord par défaut). Ce qui n'a pas la valeur (pas d'année, pas de note) va à la fin, dans les deux sens.
     */
    fun sorted(items: List<Item>, sort: String, desc: Boolean): List<Item> {
        // Clés calculées une fois par élément (pas à chaque comparaison : des milliers de titres à replier).
        class Keyed(val item: Item, val title: String, val value: Double?)
        val value: (Item) -> Double? = when (sort) {
            "recent" -> { i -> i.date.takeIf { d -> d > 0 }?.toDouble() }
            "year" -> { i -> year(i)?.toDouble() }
            "rating" -> { i -> i.rating?.let(Ratings::scale) }
            else -> { _ -> null }
        }
        val keyed = items.map { Keyed(it, fold(it.title), value(it)) }
        val byTitle = compareBy<Keyed> { it.title }
        val order: Comparator<Keyed> = when (sort) {
            "recent", "year", "rating" -> Comparator { a, b ->
                val x = a.value; val y = b.value
                when {
                    x == null && y == null -> byTitle.compare(a, b)
                    x == null -> 1
                    y == null -> -1
                    x == y -> byTitle.compare(a, b)
                    else -> if (desc) y.compareTo(x) else x.compareTo(y)
                }
            }
            else -> if (desc) byTitle.reversed() else byTitle
        }
        return keyed.sortedWith(order).map { it.item }
    }

    /** Une série de la vidéothèque est vue quand tous ses épisodes le sont (pour l'écran : coche, rangée des récents). */
    fun seen(i: Item, watched: Map<String, LanStore.Watch>): Boolean = (i as? Lib)?.tile?.let { t ->
        t.movie?.let { watched[it.url]?.finished == true } ?: t.episodes.orEmpty().all { watched[it.url]?.finished == true }
    } ?: false
}
