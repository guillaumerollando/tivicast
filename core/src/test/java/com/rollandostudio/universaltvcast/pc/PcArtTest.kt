package com.rollandostudio.universaltvcast.pc

import com.rollandostudio.universaltvcast.data.Library
import com.rollandostudio.universaltvcast.data.Recent
import com.rollandostudio.universaltvcast.data.resumeItems
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Retour du 22/12 : « L'Homme de la rue » (film libre) avait sur le PC l'image de fond de sa fiche TMDB, ici l'affiche
 * du film libre recadrée en 16:9. Le PC rend l'image de sa carte (« art » de /v1/history) : la carte d'ici prend la même.
 */
class PcArtTest {
    private val film = "https://archive.org/download/meet_john_doe/meet_john_doe_512kb.mp4"
    private val affiche = "https://upload.wikimedia.org/wikipedia/commons/thumb/3/38/Poster.jpg/500px-Poster.jpg"
    private val fond = "https://image.tmdb.org/t/p/w780/fy2hkQgAWj1st3FWBzqc27JlytC.jpg"

    private fun recent(url: String, poster: String?, time: Long) =
        Recent(title = "Meet John Doe", url = url, mime = null, headers = emptyMap(), pageUrl = null, time = time, poster = poster, pos = 1677.0, dur = 7371.0)

    @Test fun laCarteAlImageDuPC() {
        val reply = JSONObject("""{"entries":[],"art":{"$film":"$fond","k2":"https://image.tmdb.org/t/p/w1280null","k3":"/local.jpg"}}""")
        val arts = PcShare.arts(reply)
        assertEquals(mapOf(film to fond), arts)
        var recents = listOf(recent(film, affiche, 2L), recent("https://videos.example/autre.mp4", "https://img.example/a.jpg", 1L))
        arts.forEach { (url, img) -> recents.firstOrNull { it.url == url }?.let { recents = Library.withArt(recents, it.key, img) } }
        val cards = resumeItems(recents, emptyList())
        assertEquals(fond, cards.first { it.recent?.url == film }.image)
        // Les autres cartes gardent leur image ; rien ne change quand la carte a déjà celle du PC.
        assertEquals("https://img.example/a.jpg", cards.first { it.recent?.url != film }.image)
        val same = Library.withArt(recents, recents[0].key, fond)
        assert(same === recents)
    }

    /** Un PC d'avant « art » : rien. */
    @Test fun pcDAvant() {
        assertEquals(emptyMap<String, String>(), PcShare.arts(JSONObject("""{"entries":[]}""")))
    }
}
