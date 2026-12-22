package com.rollandostudio.universaltvcast

import com.rollandostudio.universaltvcast.data.Library
import com.rollandostudio.universaltvcast.data.Recent
import org.json.JSONArray
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Retraits de « Reprendre » entre le téléphone et la télé reliée : un retrait plus récent que la lecture gagne (la
 * carte ne revient pas par l'autre appareil) ; une lecture plus récente que le retrait gagne (la carte revient).
 */
class GoneMergeTest {
    private fun r(url: String, time: Long, file: String? = null, season: Int? = null) =
        Recent(title = url, url = url, mime = null, headers = emptyMap(), pageUrl = null, time = time, fileName = file, season = season)

    @Test fun retraitPlusRecentGagne() {
        // Retirée sur le téléphone à 300 ; la télé l'avait encore, lue à 200.
        val tv = listOf(r("a", 200), r("b", 150))
        val m = Library.mergeRecentLists(emptyList(), tv, mapOf("a" to 300L))
        assertEquals(listOf("b"), m.map { it.url })
    }

    @Test fun lecturePlusRecenteGagne() {
        // Retirée à 300, relancée sur la télé à 400 : elle revient.
        val tv = listOf(r("a", 400))
        assertEquals(listOf("a"), Library.mergeRecentLists(emptyList(), tv, mapOf("a" to 300L)).map { it.url })
    }

    @Test fun retraitDeLaSerieEntiere() {
        // La série (clé « f:titre#saison ») retirée : l'autre épisode, plus ancien, gardé sur la télé, ne revient pas.
        val ep2 = r("smb://nas/serie.s01e02.mkv", 100, file = "Serie.S01E02.mkv", season = 1)
        val ep3 = r("smb://nas/serie.s01e03.mkv", 200, file = "Serie.S01E03.mkv", season = 1)
        assertEquals(ep2.key, ep3.key)
        val m = Library.mergeRecentLists(emptyList(), listOf(ep2, ep3), mapOf(ep3.key to 250L))
        assertTrue(m.isEmpty())
    }

    @Test fun retraitsFusionnesLePlusRecent() {
        val a = mapOf("x" to 100L, "y" to 500L)
        val b = mapOf("x" to 300L, "z" to 50L)
        assertEquals(mapOf("x" to 300L, "y" to 500L, "z" to 50L), Library.mergeGone(a, b))
        assertEquals(mapOf("x" to 300L, "y" to 500L, "z" to 50L), Library.parseGone(Library.mergeGoneJson("""{"x":100,"y":500}""", """{"x":300,"z":50}""")))
    }

    @Test fun retraitsBornes() {
        val many = (1..400).associate { "k$it" to it.toLong() }
        val m = Library.mergeGone(many, emptyMap())
        assertEquals(300, m.size)
        assertTrue("k400" in m && "k100" !in m)
    }

    @Test fun historiqueEnregistreSansLesRetraits() {
        // Format enregistré (JSON), comme dans la recopie vers la télé.
        val tv = """[{"title":"a","url":"a","time":200},{"title":"b","url":"b","time":150}]"""
        val phone = """[{"title":"c","url":"c","time":350}]"""
        val out = JSONArray(Library.mergeRecentsJson(tv, phone, mapOf("a" to 300L)))
        assertEquals(listOf("c", "b"), (0 until out.length()).map { out.getJSONObject(it).getString("url") })
    }

    @Test fun retraitsIllisibles() {
        assertEquals(emptyMap<String, Long>(), Library.parseGone(null))
        assertEquals(emptyMap<String, Long>(), Library.parseGone("pas du json"))
    }
}
