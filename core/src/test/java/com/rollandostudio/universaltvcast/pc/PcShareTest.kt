package com.rollandostudio.universaltvcast.pc

import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PcShareTest {
    /** Le pack soutien part avec « /v1/library » : le PC (internal/pack) ouvre ce que le téléphone lui réserve. */
    @Test fun lePackPartAvecLaBibliotheque() {
        val on = PcShare.library(emptyList(), emptyList(), emptyList(), pack = true)
        val off = PcShare.library(emptyList(), emptyList(), emptyList(), pack = false)
        assertTrue(on.getBoolean("pack"))
        assertFalse(off.getBoolean("pack"))
        // Acheté ou remboursé : l'empreinte change, le téléphone renvoie.
        assertNotEquals(on.getString("hash"), off.getString("hash"))
        assertFalse(PcShare.library(emptyList(), emptyList(), emptyList()).has("pack"))
    }
}

class PcSharePostersTest {
    /**
     * « posters » de /v1/history : l'image du PC pour une vidéo envoyée sans image, même quand le PC ne rend pas son
     * relevé (lue en dernier sur le téléphone). Seulement des adresses http utilisables ; rien avec un PC d'avant.
     */
    @Test fun imagesDuPC() {
        val r = org.json.JSONObject("""{"entries":[],"posters":{"https://site.example/v/1":"https://img.example/1.jpg","k2":"https://image.tmdb.org/t/p/w1280null","k3":"/local.jpg"}}""")
        org.junit.Assert.assertEquals(mapOf("https://site.example/v/1" to "https://img.example/1.jpg"), PcShare.posters(r))
        org.junit.Assert.assertEquals(emptyMap<String, String>(), PcShare.posters(org.json.JSONObject("""{"entries":[]}""")))
    }

    /** L'image vide de TMDB (« …null ») ne part pas au PC. */
    @Test fun pasDImageVideAuPC() {
        val w = com.rollandostudio.universaltvcast.lan.LanStore.Watch(10.0, 100.0, false, 1L)
        assertFalse(PcShare.entry("k", w, "T", "https://image.tmdb.org/t/p/w1280null").has("poster"))
        assertTrue(PcShare.entry("k", w, "T", "https://img.example/1.jpg").has("poster"))
    }
}
