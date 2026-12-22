package com.rollandostudio.universaltvcast.data

import com.rollandostudio.universaltvcast.cast.Media
import com.rollandostudio.universaltvcast.lan.Catalog
import com.rollandostudio.universaltvcast.lan.LanStore
import com.rollandostudio.universaltvcast.lan.Videotheque

/**
 * La fiche d'un film ou d'une série, la même sur le téléphone et la télé : ce qu'on sait de la série (saisons,
 * épisodes, durée), ce que dit le grand bouton (« Reprendre E3 », « Épisode suivant »…), ce qu'on cherche dans
 * l'annuaire, et ce que lance le bouton. Des nombres et des listes, pas de texte : chaque écran écrit dans sa langue.
 */
object Details {
    /** Ce qu'on a d'une série (vidéothèque ou service) : saisons, épisodes, durée moyenne d'un épisode (s). */
    data class Have(val seasons: Int, val episodes: Int, val avgSec: Double? = null)

    /**
     * La ligne d'une série : [seasons] et [episodes] de la série entière (d'après l'annuaire quand on n'en a qu'une
     * partie, « 8 saisons · 73 épisodes »), [available] ce qu'on en a alors (« 3 disponibles »), sinon null ;
     * [avgMin] durée moyenne d'un épisode (celle du serveur), sinon [runtime], celle de l'annuaire, telle qu'il l'écrit.
     */
    data class Facts(val seasons: Int, val episodes: Int, val available: Int?, val avgMin: Int?, val runtime: String?)

    fun facts(have: Have, overview: Catalog.Overview?): Facts {
        val avg = have.avgSec?.let { (it / 60).toInt() }
        // Ce qu'on a peut n'être qu'une partie de la série (3 épisodes de Game of Thrones sur le NAS) : la série
        // entière d'après l'annuaire, et combien d'épisodes sont là.
        val allEps = overview?.episodes?.takeIf { it > have.episodes }
        val allSeasons = overview?.seasons?.takeIf { allEps != null && it >= have.seasons } ?: have.seasons
        return Facts(allSeasons, allEps ?: have.episodes, have.episodes.takeIf { allEps != null }, avg,
            overview?.runtime.takeIf { avg == null })
    }

    /** La ligne d'une série ; null pour un film, ou une série d'un service dont les épisodes ne sont pas encore là. */
    fun facts(item: HomeFeed.Item, overview: Catalog.Overview?, loaded: VodSeries? = null): Facts? =
        have(item, loaded)?.let { facts(it, overview) }

    fun have(item: HomeFeed.Item, loaded: VodSeries? = null): Have? = when (item) {
        is HomeFeed.Lib -> item.tile.takeIf { it.movie == null }?.let { t ->
            Videotheque.facts(t).let { Have(it.seasons, it.episodes, it.avgSec) }
        }
        is HomeFeed.Vod -> loaded?.info?.episodes?.takeIf { item.series != null }
            ?.let { e -> Have(e.map { it.season }.distinct().size, e.size) }
        is HomeFeed.Web -> null
    }

    /** L'épisode que lance le bouton : saison, épisode ; [resume] s'il est commencé ; [started] si un épisode a été vu. */
    data class Next(val season: Int, val episode: Int, val resume: Boolean, val started: Boolean)

    /**
     * Vidéothèque : celui en cours, sinon celui qui suit le dernier vu, sinon le premier ([Videotheque.nextEpisode]).
     * Service : le premier, une fois ses épisodes chargés. Null pour un film.
     */
    fun next(item: HomeFeed.Item, watched: Map<String, LanStore.Watch>, loaded: VodSeries? = null): Next? = when (item) {
        is HomeFeed.Lib -> item.tile.takeIf { it.movie == null }?.let { t ->
            val e = Videotheque.nextEpisode(t, watched) ?: return@let null
            val p = Catalog.parse(e.name)
            Next(p.season ?: 1, p.episode ?: 1, resume = watched[e.url]?.progress != null,
                started = t.episodes.orEmpty().any { watched[it.url]?.let { w -> w.finished || w.progress != null } == true })
        }
        is HomeFeed.Vod -> loaded?.info?.episodes?.firstOrNull()?.takeIf { item.series != null }
            ?.let { Next(it.season, it.number, resume = false, started = false) }
        is HomeFeed.Web -> null
    }

    /** L'adresse d'un film qui sert à suivre où l'on en est (« vu », reprise) ; null pour une série. */
    fun watchUrl(item: HomeFeed.Item): String? = when (item) {
        is HomeFeed.Lib -> item.tile.movie?.url
        is HomeFeed.Vod -> item.movie?.let { Xtream.movieUrl(item.account, it) }
        is HomeFeed.Web -> null
    }

    /** Ce que dit le grand bouton. */
    enum class Play {
        /** « Reprendre S1 E3 » */ RESUME_EPISODE,
        /** « Épisode suivant S1 E4 » */ NEXT_EPISODE,
        /** « Lire S1 E1 » */ PLAY_EPISODE,
        /** « Épisodes » (série dont on ne sait pas encore quoi lancer) */ EPISODES,
        /** « Reprendre à N min » */ RESUME,
        /** « Lire » */ PLAY,
    }
    data class PlayAction(val kind: Play, val season: Int = 0, val episode: Int = 0, val minutes: Int = 0)

    /** Le bouton d'une série ([next]) ou d'un film ([watch] : où l'on en est). */
    fun playAction(series: Boolean, next: Next?, watch: LanStore.Watch?): PlayAction {
        if (series) return when {
            next == null -> PlayAction(Play.EPISODES)
            next.resume -> PlayAction(Play.RESUME_EPISODE, next.season, next.episode)
            next.started -> PlayAction(Play.NEXT_EPISODE, next.season, next.episode)
            else -> PlayAction(Play.PLAY_EPISODE, next.season, next.episode)
        }
        // Reprendre à la minute où l'on s'était arrêté (pas sous la minute : « Lire »).
        val min = watch?.progress?.let { (watch.pos / 60).toInt() }
        return if (min != null && min >= 1) PlayAction(Play.RESUME, minutes = min) else PlayAction(Play.PLAY)
    }

    fun playAction(item: HomeFeed.Item, watched: Map<String, LanStore.Watch>, loaded: VodSeries? = null): PlayAction =
        playAction(item.isSeries, next(item, watched, loaded), watchUrl(item)?.let { watched[it] })

    /**
     * Le titre et l'année à chercher dans l'annuaire (résumé, durée, genres) : tirés du nom du fichier pour la
     * vidéothèque (le titre affiché peut être déjà traduit), du titre pour un service. Null : rien à chercher
     * (vidéo non reconnue).
     */
    fun lookup(item: HomeFeed.Item): Pair<String, Int?>? = when (item) {
        is HomeFeed.Lib -> {
            val movie = item.tile.movie
            (movie ?: item.tile.episodes?.firstOrNull())?.takeIf { it.known }
                ?.let { f -> Catalog.parse(f.name).let { p -> p.title to (movie?.year ?: p.year) } }
        }
        is HomeFeed.Vod -> Catalog.parse(item.title).let { p -> p.title.takeIf { it.isNotBlank() }?.let { it to (item.movie?.year ?: p.year) } }
        is HomeFeed.Web -> null
    }

    /** Ce que lance le bouton : les vidéos dans l'ordre (épisodes qui s'enchaînent), et celle par où commencer. */
    data class Playlist(val medias: List<Media>, val start: Int) {
        val first: Media get() = medias[start]
    }

    /**
     * Ce que lance la fiche : un film, ou l'épisode [from] (par défaut celui où l'on en est) et les suivants. Chacun
     * repris selon [Resume]. Tous les épisodes sont retenus ([LanStore.remember]) : « Épisode suivant » et
     * « Reprendre » les rouvrent sans repasser par le dossier. Série d'un service : il faut ses épisodes ([loaded]).
     */
    fun play(item: HomeFeed.Item, from: Videotheque.Item? = null, loaded: VodSeries? = null): Playlist? = when (item) {
        is HomeFeed.Lib -> {
            val t = item.tile
            val movie = t.movie
            if (movie != null) Videotheque.play(movie)?.let { (m, d) -> LanStore.remember(m, d); Playlist(listOf(m), 0) }
            else {
                val start = from ?: Videotheque.nextEpisode(t, LanStore.watched.value) ?: t.episodes?.firstOrNull()
                start?.let { Videotheque.playEpisodes(t, it) }?.let { (medias, at, d) ->
                    medias.forEach { LanStore.remember(it, d) }
                    medias.getOrNull(at)?.let { Playlist(medias, at) }
                }
            }
        }
        is HomeFeed.Vod -> when {
            item.movie != null -> Playlist(listOf(Xtream.movieMedia(item.account, item.movie)), 0)
            else -> loaded?.medias?.takeIf { it.isNotEmpty() }?.let { Playlist(it, 0) }
        }
        // Un titre d'une source ouverte s'ouvre chez elle (son site, ou sa vidéo cherchée au toucher) : voir l'écran.
        is HomeFeed.Web -> null
    }

    /** Une série d'un service : ses saisons et épisodes, et de quoi lancer chacun (avec l'adresse du suivant). */
    data class VodSeries(val info: Xtream.SeriesInfo, val medias: List<Media>)

    /** Demande au service les épisodes d'une série ; null s'il n'en donne pas (ou ne répond pas). Réseau. */
    suspend fun loadVodSeries(a: Xtream.Account, s: Xtream.Series): VodSeries? = runCatching {
        val si = Xtream.seriesInfo(a, s)
        if (si.episodes.isEmpty()) null else VodSeries(si, Xtream.episodeMedias(a, s, si)).takeIf { it.medias.isNotEmpty() }
    }.getOrNull()

    suspend fun loadVodSeries(v: HomeFeed.Vod): VodSeries? = v.series?.let { loadVodSeries(v.account, it) }
}
