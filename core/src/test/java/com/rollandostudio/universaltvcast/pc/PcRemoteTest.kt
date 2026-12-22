package com.rollandostudio.universaltvcast.pc

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PcRemoteTest {
    @Test fun etatDeLaTeleDuPc() {
        val o = JSONObject("""{"playing":true,"title":"Dune","state":"playing","pos":100,"dur":6000,"at":1000,"volume":30,"live":false,"tv":"Salon"}""")
        val s = PcRemote.status(o, 3000)
        assertTrue(s.active); assertTrue(s.playing)
        assertEquals(102.0, s.position, 0.001) // la place avance du temps écoulé
        assertEquals(105.0, PcRemote.status(o, 60_000).position, 0.001) // pas plus de 5 s : horloges différentes
        assertEquals(100.0, PcRemote.status(o, 0).position, 0.001)
        assertEquals(30, s.volume)
        val paused = PcRemote.status(JSONObject(o.toString()).put("state", "paused"), 3000)
        assertFalse(paused.playing); assertEquals(100.0, paused.position, 0.001)
        assertFalse(PcRemote.status(JSONObject(o.toString()).put("state", "failed"), 3000).active)
        assertFalse(PcRemote.status(JSONObject("""{"playing":false,"pos":0,"dur":0,"at":0,"volume":-1,"live":false}"""), 3000).active)
    }

    @Test fun ceQueMontreLEcran() {
        val m = PcRemote.media("pc1", JSONObject("""{"playing":true,"title":"Dune","poster":"https://image.tmdb.org/a.jpg","pos":12}"""))
        assertEquals("Dune", m.title); assertEquals("https://image.tmdb.org/a.jpg", m.posterUrl); assertEquals(12.0, m.startSec, 0.0)
        assertEquals(PcRemote("pc1", "Salon"), PcRemote("pc1", "Chambre")) // même PC : même lecture suivie
        assertNotEquals(PcRemote("pc1", "Salon"), PcRemote("pc2", "Salon"))
        // Le téléphone ne sait pas la lire lui-même : une adresse qui ne sert qu'à la reconnaître, et pas de reprise ici.
        assertTrue(m.url.startsWith(PcRemote.PREFIX)); assertFalse(PcRemote("pc1", "Salon").canHandOff)
        // Un fichier du PC (clé « pc: ») : son adresse sur le téléphone, la même que dans la collection.
        val mine = PcRemote.media("pc1", JSONObject("""{"playing":true,"title":"Dune","pos":12}"""), "content://x.pc/pc1/v1/Dune.mkv")
        assertEquals("content://x.pc/pc1/v1/Dune.mkv", mine.url)
        // Une adresse (abonnement, site) n'est jamais une clé que le téléphone lit lui-même.
        assertEquals(null, PcRemote.url("pc1", "http://abo/movie/u/p/1.mkv")); assertEquals(null, PcRemote.url("pc1", ""))
    }

    @Test fun memeLectureDuPc() {
        val o = JSONObject("""{"playing":true,"title":"Dune","state":"paused","pos":100,"since":1700000000000,"tv":"Salon"}""")
        val id = PcRemote.offerId("pc1", o)
        // Pause, avance : toujours la même lecture (bandeau écarté : pas reproposé).
        assertEquals(id, PcRemote.offerId("pc1", JSONObject(o.toString()).put("state", "playing").put("pos", 900)))
        // Relancée (autre début), autre télé, autre PC : une autre lecture, proposée à nouveau.
        assertNotEquals(id, PcRemote.offerId("pc1", JSONObject(o.toString()).put("since", 1700000099000)))
        assertNotEquals(id, PcRemote.offerId("pc1", JSONObject(o.toString()).put("tv", "Chambre")))
        assertNotEquals(id, PcRemote.offerId("pc2", o))
        // Programme du PC d'avant « since » : la télé et le titre.
        val old = JSONObject("""{"playing":true,"title":"Dune","tv":"Salon"}""")
        assertEquals(PcRemote.offerId("pc1", old), PcRemote.offerId("pc1", JSONObject(old.toString()).put("pos", 50)))
        assertNotEquals(PcRemote.offerId("pc1", old), PcRemote.offerId("pc1", JSONObject(old.toString()).put("title", "Alien")))
    }

    @Test fun chainesRegardeesDansLEmpreinte() {
        val a = com.rollandostudio.universaltvcast.data.Iptv.Channel("Arte", "https://a/arte.m3u8")
        val h = PcChannels.hash(listOf(a), emptySet(), PcChannels.Extra(seen = mapOf(a.url to 5L)))
        assertNotEquals(h, PcChannels.hash(listOf(a), emptySet(), PcChannels.Extra(seen = mapOf(a.url to 6L))))
        val o = PcChannels.json(listOf(a), emptySet(), h, PcChannels.Extra(seen = mapOf(a.url to 5L)))
        assertEquals(5L, o.getJSONArray("channels").getJSONObject(0).getLong("seen"))
        assertFalse(PcChannels.json(listOf(a), emptySet(), h).getJSONArray("channels").getJSONObject(0).has("seen"))
    }
}
