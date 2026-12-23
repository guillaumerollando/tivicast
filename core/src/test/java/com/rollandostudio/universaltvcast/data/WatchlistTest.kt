package com.rollandostudio.universaltvcast.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class WatchlistTest {
    private val day = 86_400_000L
    private fun e(id: String, at: Long, gone: Boolean = false, added: Long = at) =
        Watchlist.Entry(id, "Titre $id", added = added, at = at, gone = gone)
    private fun web(key: String, tmdb: Int? = null, series: Boolean = false) =
        HomeFeed.Web(OpenSources.Hit(key, "Film $key", "img-$key", null, wide = false, year = 2020, series = series, tmdb = tmdb) { null })

    @Test fun identifiants() {
        assertEquals("movie:27205", Watchlist.idOf(Available.Type.MOVIE, 27205, "wfs:x"))
        assertEquals("show:1399", Watchlist.idOf(Available.Type.SHOW, 1399, null))
        // Sans TMDB : la clé de la tuile (source et adresse), quelle que soit la source.
        assertEquals("k:wfs:x", Watchlist.idOf(Available.Type.MOVIE, null, "wfs:x"))
        assertEquals("k:vhttp://a|m1", Watchlist.idOf(null, null, "vhttp://a|m1"))
    }

    @Test fun lectureEcriture() {
        val l = listOf(Watchlist.Entry("movie:1", "Inception", 2010, "p.jpg", false, Available.Type.MOVIE, 1, "lmx", 5, 6),
            Watchlist.Entry("k:wy", "Sans TMDB", series = true, key = "wy", added = 3, at = 9, gone = true))
        assertEquals(l, Watchlist.read(Watchlist.write(l)))
        assertEquals(emptyList<Watchlist.Entry>(), Watchlist.read("pas du json"))
        assertEquals(emptyList<Watchlist.Entry>(), Watchlist.read(null))
    }

    @Test fun leChangementLePlusRecentGagne() {
        val now = 100 * day
        // Ajouté sur le téléphone, retiré plus tard sur la télé : retiré partout.
        val m = Watchlist.merge(listOf(e("a", 10)), listOf(e("a", 20, gone = true)), now)
        assertTrue(m.single().gone)
        // Retiré puis remis plus tard de l'autre côté : il revient.
        val back = Watchlist.merge(listOf(e("a", 20, gone = true)), listOf(e("a", 30)), now)
        assertTrue(!back.single().gone)
        // Dans les deux sens, même résultat.
        assertEquals(Watchlist.merge(listOf(e("a", 10), e("b", 5)), listOf(e("a", 20, gone = true)), now).toSet(),
            Watchlist.merge(listOf(e("a", 20, gone = true)), listOf(e("a", 10), e("b", 5)), now).toSet())
    }

    @Test fun ordreEtRetraitsOublies() {
        val now = 800 * day
        val m = Watchlist.merge(listOf(e("vieux", 1 * day, added = 1 * day), e("ancienRetrait", 2 * day, gone = true)),
            listOf(e("neuf", 700 * day), e("retraitRecent", 600 * day, gone = true)), now)
        // Le retrait de plus d'un an est oublié ; celui de l'année reste (l'autre appareil ne le remettra pas).
        assertEquals(listOf("neuf", "retraitRecent", "vieux"), m.map { it.id })
    }

    @Test fun ajouterRetirerRemettre() {
        var l = Watchlist.added(emptyList(), e("a", 0), now = 1000)
        assertEquals(1000L, l.single().added)
        l = Watchlist.removed(l, "a", now = 1000) // même milliseconde : le retrait passe quand même
        assertTrue(l.single().gone && l.single().at > 1000)
        l = Watchlist.added(l, e("a", 0), now = 1000)
        assertTrue(!l.single().gone)
        assertEquals(l, Watchlist.removed(l, "inconnu", 2000))
    }

    @Test fun entreeDUneTuile() {
        val withId = Watchlist.entryOf(web("wfs:a", tmdb = 27205))
        assertEquals("movie:27205", withId.id); assertEquals(Available.Type.MOVIE, withId.type); assertEquals("wwfs:a", withId.key) // « w » : tuile d'une source ouverte
        assertEquals("Film wfs:a", withId.title); assertEquals(2020, withId.year); assertEquals("img-wfs:a", withId.poster)
        // Série sans identifiant de la source, trouvé par la fiche.
        assertEquals("show:1399", Watchlist.entryOf(web("wfs:b", series = true), tmdb = 1399).id)
        // Rien de TMDB : la clé de la tuile.
        assertEquals("k:wwfs:c", Watchlist.entryOf(web("wfs:c")).id)
    }

    @Test fun retrouverDansLesSources() {
        val byKey = web("wfs:a")
        val other = web("wfs:z", tmdb = 42)
        val entries = listOf(Watchlist.entryOf(byKey), Watchlist.Entry("movie:42", "Ailleurs", type = Available.Type.MOVIE, tmdb = 42, key = "vparti"),
            Watchlist.Entry("k:wdisparu", "Disparu", key = "wdisparu"))
        val r = Watchlist.resolve(entries, listOf(byKey, other), tmdbOf = { i -> (i as HomeFeed.Web).hit.tmdb?.let { Available.Type.MOVIE to it } })
        assertSame(byKey, r[0].second)
        // Plus dans sa source d'origine, mais une autre le donne (même identifiant TMDB).
        assertSame(other, r[1].second)
        // Plus nulle part : gardé, sans tuile (« plus disponible »).
        assertNull(r[2].second)
        assertEquals("Disparu", r[2].first.title)
    }

    @Test fun trouverUneTuileDansLaListe() {
        val i = web("wfs:a", tmdb = 7)
        val l = listOf(Watchlist.Entry("movie:7", "x", type = Available.Type.MOVIE, tmdb = 7, key = "autre"))
        assertEquals("movie:7", Watchlist.find(l, i)?.id)
        assertNull(Watchlist.find(l, web("wfs:b")))
    }
}
