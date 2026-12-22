package com.rollandostudio.universaltvcast.pc

import com.rollandostudio.universaltvcast.data.Recent
import com.rollandostudio.universaltvcast.lan.LanStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * « Reprendre » du téléphone vers le PC (retour du 22/12 : un film lu sur le téléphone n'arrivait pas sur le PC) : les
 * vidéos d'un site et les liens directs, qui n'avaient pas de relevé, partent aussi.
 */
class PcResumeShareTest {
    private val page = "https://site.example/film/shaolin-soccer"
    private val site = Recent("Shaolin Soccer", "https://cdn.example/v/abc.m3u8?t=1", null, emptyMap(), page, time = 5000, pos = 1800.0, dur = 6600.0)
    private val lien = Recent("Lien", "https://videos.example/film.mp4", null, emptyMap(), null, time = 4000, pos = 600.0, dur = 5000.0)
    private val local = Recent("Autre appli", "http://127.0.0.1:11470/x/film.mkv", null, emptyMap(), null, time = 3000, pos = 600.0, dur = 5000.0)
    private val entetes = Recent("Protégé", "https://cdn.example/y.mp4", null, mapOf("Referer" to "https://site.example/"), null, time = 3000)
    private val chaine = Recent("Chaîne", "https://live.example/c.m3u8", null, emptyMap(), null, time = 6000, live = true)
    private val nas = Recent("NAS", "content://x.smb/nas/films/a.mkv", null, emptyMap(), null, time = 2000)

    private fun out(mine: Map<String, LanStore.Watch>, recents: List<Recent>, kid: Boolean = false) =
        PcShare.outgoing(mine, recents, kid, key = { u -> if (u.startsWith("http")) u else "smb:" + u.substringAfter(".smb/") }) { null to null }
            .let { a -> (0 until a.length()).map { a.getJSONObject(it) }.associateBy { it.getString("key") } }

    @Test fun lesCartesSansReleveAussi() {
        val sent = out(emptyMap(), listOf(site, lien, local, entetes, chaine, nas))
        // La vidéo d'un site part par sa page (l'adresse de la vidéo ne dure pas), avec où l'on en est et sa date.
        val s = sent.getValue(page)
        assertTrue(s.getBoolean("web"))
        assertEquals("Shaolin Soccer", s.getString("title"))
        assertEquals(1800.0, s.getDouble("pos"), 0.0)
        assertEquals(5000L, s.getLong("at"))
        assertFalse(s.has("series")) // un film : pas d'épisode
        // Un lien direct part aussi, que le PC peut lire lui-même.
        assertTrue(sent.getValue(lien.url).getBoolean("link"))
        // Rien que le téléphone sache ouvrir : serveur d'une autre appli sur le téléphone, en-têtes du site, chaîne en direct.
        assertEquals(setOf(page, lien.url), sent.keys)
    }

    @Test fun leReleveNoteGagneEtLAdressePassagereNePartPas() {
        val mine = mapOf(
            page to LanStore.Watch(2400.0, 6600.0, false, 9000),
            site.url to LanStore.Watch(2400.0, 6600.0, false, 9000), // noté avant (« vu » à la main) : pas pour le PC
            nas.url to LanStore.Watch(100.0, 2000.0, false, 2000),
        )
        val sent = out(mine, listOf(site, nas))
        assertEquals(setOf(page, "smb:nas/films/a.mkv"), sent.keys)
        assertEquals(9000L, sent.getValue(page).getLong("at"))
        assertEquals(2400.0, sent.getValue(page).getDouble("pos"), 0.0)
        assertTrue(sent.getValue(page).getBoolean("web"))
        assertFalse(sent.getValue("smb:nas/films/a.mkv").has("web"))
        assertFalse(sent.getValue("smb:nas/films/a.mkv").has("link"))
    }

    @Test fun commeLAccueilDIci() {
        val accueil = site.copy(pageUrl = "https://site.example/", url = "https://cdn.example/trailer.mp4")
        val courte = site.copy(pageUrl = "https://site.example/bande-annonce", url = "https://cdn.example/b.mp4", dur = 120.0)
        val episode = Recent("Frieren – Épisode 8", "https://cdn.example/e8.m3u8", null, emptyMap(), "https://site.example/frieren/episode-8", time = 7000)
        val sent = out(emptyMap(), listOf(courte, episode))
        assertEquals(setOf(episode.pageUrl), sent.keys) // la vidéo courte reste ici, comme sur l'accueil d'ici
        val e = sent.getValue(episode.pageUrl!!)
        assertEquals("Frieren", e.getString("series"))
        assertEquals(8, e.getInt("ep"))
        // Profil enfant : pas de vidéos de sites (le PC n'a pas de navigateur pour lui).
        assertEquals(setOf(lien.url), out(emptyMap(), listOf(site, lien), kid = true).keys)
        assertNull(PcShare.shareKey(chaine))
        assertEquals(accueil.pageUrl, PcShare.shareKey(accueil))
    }

    @Test fun leRetraitDuPcPorteSurLaPage() {
        // Le PC rend le retrait sous la clé commune (la page) : la carte, enregistrée sous l'adresse de la vidéo, s'en va.
        assertEquals(setOf(site.key), PcShare.removedKeys(listOf(site), mapOf(page to 6000L)))
        assertTrue(PcShare.removedKeys(listOf(site), mapOf(page to 4000L)).isEmpty()) // relancée ici depuis
    }
}
