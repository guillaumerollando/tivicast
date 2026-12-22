package com.rollandostudio.universaltvcast.data

import com.rollandostudio.universaltvcast.lan.Videotheque
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** L'accueil, toutes sources mêlées : Arte et les films libres dans les mêmes rangées que mes vidéos (retour du 22/12). */
class HomeFeedRowsTest {
    private val now = 1_800_000_000_000L
    private val day = 86_400_000L
    private val name = { code: String -> code }

    private fun lib(title: String, genres: List<String>, date: Long = now - 400 * day): Videotheque.Tile {
        val i = Fixtures.item(title).copy(genres = genres, date = date)
        return Videotheque.Tile("m$title", title, null, null, date, i, null)
    }
    private fun web(title: String, genres: List<String>, series: Boolean = false, source: OpenSources.Source = OpenSources.Source.ARTE) =
        OpenSources.Hit("fs:$title", title, null, null, wide = false, genres = genres, series = series, source = source) { null }
    private fun free(title: String, cat: String) =
        HomeFeed.Vod(Xtream.FREE, Xtream.Movie(title, title, null, null, cat, "mp4", 3L), null, "cat-$cat")

    private fun libRows(tiles: List<Videotheque.Tile>) = listOf(
        Videotheque.Row(Videotheque.RowKind.MOVIES, tiles),
        Videotheque.Row(Videotheque.RowKind.RECENT, tiles.filter { now - it.date < 30 * day }))

    @Test fun genresMixAllSources() {
        val mine = (1..3).map { lib("Mine$it", listOf("Western")) }
        val arte = (1..3).map { web("Arte$it", listOf("Western")) }
        val rows = HomeFeed.rows(libRows(mine), HomeFeed.VodData.EMPTY, name, arte, now)
        val western = rows.first { it.kind == HomeFeed.Kind.GENRE && it.genre == "Western" }
        assertEquals(6, western.items.size)
        // Mes vidéos remontées : une tuile sur deux.
        assertTrue(western.items[0] is HomeFeed.Lib)
        assertTrue(western.items[1] is HomeFeed.Web)
        assertTrue(western.items[2] is HomeFeed.Lib)
    }

    @Test fun genreRowWithoutAnyNasFilm() {
        // Sans NAS : Arte et les films libres font quand même leurs rangées par genre.
        val arte = (1..4).map { web("A$it", listOf("Comedy")) }
        val films = HomeFeed.VodData((1..2).map { free("F$it", "comedy") }, emptyList())
        val rows = HomeFeed.rows(emptyList(), films, name, arte, now)
        assertEquals(6, rows.first { it.kind == HomeFeed.Kind.GENRE && it.genre == "Comedy" }.items.size)
        assertNull(rows.firstOrNull { it.kind == HomeFeed.Kind.MINE })
    }

    @Test fun seriesGenreRowsBetweenGenres() {
        // Deux genres de films, puis « Séries : Drame » ; seulement des séries dedans.
        val films = (1..8).map { web("C$it", listOf("Comedy")) } + (1..7).map { web("H$it", listOf("Horror")) }
        val series = (1..6).map { web("S$it", listOf("Drama"), series = true) } + (1..2).map { web("T$it", listOf("Crime"), series = true) }
        val rows = HomeFeed.rows(emptyList(), HomeFeed.VodData.EMPTY, name, films + series, now)
        val kinds = rows.map { it.kind }
        val sg = rows.single { it.kind == HomeFeed.Kind.SERIES_GENRE }
        assertEquals("Drama", sg.genre)
        assertEquals(6, sg.items.size)
        assertEquals(true, sg.items.all { it.isSeries })
        assertEquals(HomeFeed.Kind.GENRE, kinds[kinds.indexOf(HomeFeed.Kind.SERIES_GENRE) - 1])
    }

    @Test fun arteSeriesInSeriesRow() {
        val rows = HomeFeed.rows(emptyList(), HomeFeed.VodData.EMPTY, name, listOf(web("Série", listOf("Drama"), series = true)), now)
        assertEquals("Série", rows.first { it.kind == HomeFeed.Kind.SERIES }.items.single().title)
    }

    @Test fun recentOnlyRealRecentDates() {
        // Films libres (fausse date) et vieux fichiers du NAS : pas de « Ajouté récemment ».
        val old = listOf(lib("Vieux", listOf("Drama")))
        val films = HomeFeed.VodData(listOf(free("Nosferatu", "horror")), emptyList())
        val rows = HomeFeed.rows(libRows(old), films, name, emptyList(), now)
        assertNull(rows.firstOrNull { it.kind == HomeFeed.Kind.RECENT })
        // Un film copié sur le NAS la semaine dernière : la rangée revient, sans les films libres.
        val fresh = listOf(lib("Neuf", listOf("Drama"), date = now - 7 * day)) + old
        val r2 = HomeFeed.rows(libRows(fresh), films, name, emptyList(), now)
        assertEquals(listOf("Neuf"), r2.first { it.kind == HomeFeed.Kind.RECENT }.items.map { it.title })
    }

    @Test fun mineFirstAndFiltersForSeeAll() {
        val rows = HomeFeed.rows(libRows(listOf(lib("Mine", listOf("Drama")))), HomeFeed.VodData.EMPTY, name, emptyList(), now)
        assertEquals(HomeFeed.Kind.MINE, rows.first().kind)
        assertEquals(setOf("videos"), rows.first().sources)
    }

    @Test fun ungenredArchiveKeepsItsRow() {
        val silent = (1..4).map { web("Muet$it", emptyList(), source = OpenSources.Source.ARCHIVE).copy(category = "Films muets") }
        val rows = HomeFeed.rows(emptyList(), HomeFeed.VodData.EMPTY, name, silent, now)
        val row = rows.first { it.kind == HomeFeed.Kind.CATEGORY && it.label == "Films muets" }
        assertNotNull(row.sources)
        assertEquals(setOf("ia"), row.sources)
    }
}
