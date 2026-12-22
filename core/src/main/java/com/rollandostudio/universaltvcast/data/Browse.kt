package com.rollandostudio.universaltvcast.data

import android.content.Context
import com.rollandostudio.universaltvcast.lan.LanStore

/**
 * Parcourir les films et séries de toutes les sources (onglet « Rechercher » avant de taper), la même chose sur le
 * téléphone et la télé : films ou séries, un genre, sans le déjà vu, trié comme dans un dossier du réseau, au hasard,
 * ou rangé par source. Les réglages sont retenus ([BrowsePrefs]).
 */
object Browse {
    /** Les tris proposés, dans l'ordre du menu : par source (sections), ajout, nom, année, note. */
    val SORTS = listOf("source", "recent", "name", "year", "rating")

    /** Le tri choisi, son sens ([desc] : les plus récents ou les mieux notés d'abord), et « masquer les vus ». */
    data class Settings(val sort: String = "source", val desc: Boolean = true, val hideWatched: Boolean = false) {
        /**
         * Toucher un tri, comme dans l'explorateur de Windows : retoucher celui choisi inverse le sens ; un nouveau
         * part dans son sens naturel (nom de A à Z ; ajout, année et note : les plus récents ou les mieux notés d'abord).
         */
        fun pick(key: String): Settings = if (sort == key) copy(desc = !desc) else copy(sort = key, desc = key != "name")
        fun toggleHideWatched(): Settings = copy(hideWatched = !hideWatched)
        /** Rangé par source (sections), pas mêlé. */
        val bySource: Boolean get() = sort == "source"
        /** Un réglage changé (le bouton reste allumé). */
        val changed: Boolean get() = sort != "source" || hideWatched
    }

    /** Films seulement, séries seulement, ou tout ([kind] null). */
    fun ofKind(items: List<HomeFeed.Item>, kind: Xtream.Kind?): List<HomeFeed.Item> = when (kind) {
        Xtream.Kind.MOVIES -> items.filter { !it.isSeries }
        Xtream.Kind.SERIES -> items.filter { it.isSeries }
        null -> items
    }

    /** Ce qui s'affiche : le genre choisi (ou tous), sans le déjà vu si demandé, dans l'ordre du tri. */
    fun browse(items: List<HomeFeed.Item>, genre: String?, s: Settings, watched: Map<String, LanStore.Watch>,
               genreName: (String) -> String): List<HomeFeed.Item> =
        items.filter { i -> genre == null || HomeFeed.hasGenre(i, genre, genreName) }
            .filter { !s.hideWatched || !HomeFeed.seen(it, watched) }
            .let { if (s.bySource) it else HomeFeed.sorted(it, s.sort, s.desc) }

    /** Sur l'affiche, ce qui sert au tri : l'année ou la note (brute : l'écran l'écrit) ; rien pour les autres tris. */
    data class Badge(val year: Int? = null, val rating: Double? = null)
    fun badge(i: HomeFeed.Item, sort: String): Badge? = when (sort) {
        "year" -> HomeFeed.year(i)?.let { Badge(year = it) }
        "rating" -> i.rating?.let { Badge(rating = it) }
        else -> null
    }

    /** Au hasard : un titre pas encore vu parmi ceux affichés (tous vus : n'importe lequel). */
    fun random(shown: List<HomeFeed.Item>, watched: Map<String, LanStore.Watch>, rnd: kotlin.random.Random = kotlin.random.Random): HomeFeed.Item? =
        shown.filter { !HomeFeed.seen(it, watched) }.ifEmpty { shown }.randomOrNull(rnd)

    /** Les sources, dans l'ordre des sections : mes vidéos (réseau), films libres, mes services, sources ouvertes. */
    enum class Source { VIDEOS, FREE, SERVICES, OPEN }

    fun sourceOf(i: HomeFeed.Item): Source = when {
        i is HomeFeed.Lib -> Source.VIDEOS
        i is HomeFeed.Web -> Source.OPEN
        (i as HomeFeed.Vod).account == Xtream.FREE -> Source.FREE
        else -> Source.SERVICES
    }

    /** Rangé par source, dans l'ordre des sections ; une source vide n'apparaît pas. */
    fun groupBySource(items: List<HomeFeed.Item>): List<Pair<Source, List<HomeFeed.Item>>> {
        val g = items.groupBy(::sourceOf)
        return Source.entries.mapNotNull { s -> g[s]?.takeIf { it.isNotEmpty() }?.let { s to it } }
    }
}

/** Les réglages du parcours, retenus d'une fois sur l'autre (mêmes clés sur le téléphone et la télé). */
class BrowsePrefs(ctx: Context) {
    private val prefs = ctx.applicationContext.getSharedPreferences("search", Context.MODE_PRIVATE)

    fun load(): Browse.Settings = Browse.Settings(
        prefs.getString("sort", "source") ?: "source", prefs.getBoolean("desc", true), prefs.getBoolean("hide_watched", false))

    fun save(s: Browse.Settings) {
        prefs.edit().putString("sort", s.sort).putBoolean("desc", s.desc).putBoolean("hide_watched", s.hideWatched).apply()
    }
}
