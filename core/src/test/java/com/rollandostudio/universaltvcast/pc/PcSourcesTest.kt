package com.rollandostudio.universaltvcast.pc

import com.rollandostudio.universaltvcast.data.IptvStore
import com.rollandostudio.universaltvcast.data.OpenSources.Source
import com.rollandostudio.universaltvcast.lan.LanDevice
import com.rollandostudio.universaltvcast.lan.Videotheque
import com.rollandostudio.universaltvcast.pc.PcSources.Step
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PcSourcesTest {
    // Réponse de « GET /v1/sources » telle que la donne le programme du PC (internal/sources).
    private val reply = JSONObject("""{"items":[
        {"id":"lXHFpHK5jUhAtN-2Z","kind":"list","at":3,"name":"Chaînes du salon","url":"http://tv.test/b.m3u","guide":"http://tv.test/guide.xml"},
        {"id":"fAbc","kind":"list","at":1,"name":"Fichier du PC","file":true},
        {"id":"sfRlbMlNRm9YWyro_","kind":"share","at":2,"name":"Action","host":"192.168.1.9","device":"NAS","ref":"Films/Action","user":"moi","pass":"secret"},
        {"id":"lOld","kind":"list","at":4,"removed":true,"url":"http://tv.test/vieille.m3u"},
        {"id":"x","kind":"autre","at":5},
        {"kind":"list","at":6}
    ]}""")

    @Test fun lectureDesOrdres() {
        val o = PcSources.parse(reply)
        assertEquals(listOf(1L, 2L, 3L, 4L), o.map { it.at }) // dans l'ordre, les inconnus écartés
        assertTrue(o[0].file)
        assertEquals("secret", o[1].pass)
        assertEquals(-1, PcSources.port(o[1].port))
        assertEquals("SHARE:192.168.1.9:-1:Films/Action", PcSources.rootKey(o[1]))
        assertTrue(o[3].removed)
    }

    @Test fun premiereLiaison() {
        val orders = PcSources.parse(reply)
        val old = IptvStore.Playlist("p1", "Vieille", "http://tv.test/vieille.m3u", 10, 0)
        val plan = PcSources.plan(orders, 0, listOf(old), emptyMap(), emptyList())
        assertEquals(4, plan.size)
        assertTrue(plan[0].second.single() is Step.Import)
        assertEquals(Step.AddShare(orders[1], false), plan[1].second.single())
        assertTrue(plan[2].second.single() is Step.Import)
        // Un PC jamais suivi ne fait rien retirer ici.
        assertTrue(plan[3].second.isEmpty())
    }

    @Test fun suiteDesOrdres() {
        val orders = PcSources.parse(reply)
        val lists = listOf(
            IptvStore.Playlist("p1", "Vieille", "http://tv.test/vieille.m3u", 10, 0),
            IptvStore.Playlist("p2", "Ancien nom", "http://tv.test/b.m3u", 3, 0, "http://tv.test/guide.xml"),
            IptvStore.Playlist("p3", "Fichier du PC", "file:///data/pc-lists/fAbc.m3u", 3, 0),
        )
        val roots = listOf(Videotheque.Root(LanDevice.Kind.SHARE, "192.168.1.9", -1, "NAS", "Films/Action", "Action"))
        val plan = PcSources.plan(orders, 1, lists, mapOf("p3" to "fAbc"), roots).associate { it.first.id to it.second }
        assertFalse("fAbc" in plan) // déjà vu
        assertEquals(listOf(Step.AddShare(orders[1], true)), plan["sfRlbMlNRm9YWyro_"])
        assertEquals(listOf(Step.Rename("p2", "Chaînes du salon")), plan["lXHFpHK5jUhAtN-2Z"]) // même adresse, même guide
        assertEquals(listOf(Step.RemoveList("p1")), plan["lOld"])
        // Retrait d'un dossier, et d'une liste du téléphone renommée puis retirée sur le PC.
        val more = PcSources.parse(JSONObject("""{"items":[
            {"id":"sfRlbMlNRm9YWyro_","kind":"share","at":7,"removed":true,"host":"192.168.1.9","port":445,"ref":"/Films/Action/"},
            {"id":"pZ","kind":"list","at":8,"name":"Mes chaînes","ref":"p3"},
            {"id":"pZ","kind":"list","at":9,"removed":true,"ref":"p3"}]}"""))
        val next = PcSources.plan(more, 6, lists, emptyMap(), roots).map { it.second }
        assertEquals(listOf(listOf(Step.RemoveShare("SHARE:192.168.1.9:-1:Films/Action")), listOf(Step.Rename("p3", "Mes chaînes")),
            listOf(Step.RemoveList("p3"))), next)
    }

    @Test fun ceQueLeTelephoneDitAuPc() {
        val lists = PcSources.lists(listOf(
            IptvStore.Playlist("p1", "Salon", "http://tv.test/b.m3u", 3, 0, "http://tv.test/g.xml"),
            IptvStore.Playlist("p3", "Fichier", "content://x/y.m3u", 2, 0),
        ), mapOf("p3" to "fAbc"))
        val a = lists.getJSONObject(0)
        assertEquals(listOf("p1", "Salon", 3, "http://tv.test/b.m3u", "http://tv.test/g.xml", false),
            listOf(a.get("id"), a.get("name"), a.get("count"), a.get("url"), a.get("guide"), a.has("pc")))
        // Un fichier du téléphone : pas d'adresse, mais l'identifiant du PC s'il vient de lui.
        assertFalse(lists.getJSONObject(1).has("url"))
        assertEquals("fAbc", lists.getJSONObject(1).getString("pc"))
        val roots = PcSources.roots(listOf(
            Videotheque.Root(LanDevice.Kind.SHARE, "nas", 4450, "NAS", "Films", "Films"),
            Videotheque.Root(LanDevice.Kind.PC, "abc", -1, "PC", "", "PC"),
            Videotheque.Root(LanDevice.Kind.SHARE, "nas", 4450, "NAS", "", "Tout le NAS"),
        )) { 0 }
        assertEquals(1, roots.length())
        val r = roots.getJSONObject(0)
        assertEquals(listOf(0, "Films", "Films"), listOf(r.get("host"), r.get("ref"), r.get("title")))
    }

    // Ordres « open » tels que les donne le PC (internal/sources/open.go) : un par source, FREE pour les films libres.
    private val open = JSONObject("""{"items":[
        {"id":"open:ARTE","kind":"open","at":11,"source":"ARTE","on":true},
        {"id":"open:PLEX","kind":"open","at":12,"source":"PLEX","on":false},
        {"id":"open:FREE","kind":"open","at":13,"source":"FREE","on":true},
        {"id":"open:ARCHIVE","kind":"open","at":14,"source":"ARCHIVE","on":true},
        {"id":"open:NETFLIX","kind":"open","at":15,"source":"NETFLIX","on":true},
        {"id":"open:ZDF","kind":"open","at":16,"source":"ZDF"}
    ]}""")

    @Test fun lectureDesOrdresOpen() {
        val o = PcSources.parse(open)
        assertEquals(6, o.size)
        assertEquals(listOf("ARTE", "PLEX", "FREE", "ARCHIVE", "NETFLIX", "ZDF"), o.map { it.source })
        assertEquals(listOf(true, false, true, true, true, null), o.map { it.on })
        assertTrue(o.all { it.kind == "open" })
    }

    @Test fun applicationDesOrdresOpen() {
        val o = PcSources.parse(open)
        // Déjà suivi : Arte ajoutée, Plex retirée, films libres ouverts ; Internet Archive déjà là ; source inconnue
        // et ordre sans « on » écartés.
        val plan = PcSources.plan(o, 10, emptyList(), emptyMap(), emptyList(), setOf(Source.PLEX, Source.ARCHIVE), free = false)
            .associate { it.first.source to it.second }
        assertEquals(listOf(Step.Open(Source.ARTE, true)), plan["ARTE"])
        assertEquals(listOf(Step.Open(Source.PLEX, false)), plan["PLEX"])
        assertEquals(listOf(Step.Open(null, true)), plan["FREE"])
        assertTrue(plan["ARCHIVE"]!!.isEmpty())
        assertTrue(plan["NETFLIX"]!!.isEmpty())
        assertTrue(plan["ZDF"]!!.isEmpty())
        // Films libres déjà ouverts : rien à faire ; fermés sur le PC : fermés ici.
        val off = PcSources.parse(JSONObject("""{"items":[{"id":"open:FREE","kind":"open","at":20,"source":"FREE","on":false}]}"""))
        assertEquals(listOf(Step.Open(null, false)), PcSources.plan(off, 10, emptyList(), emptyMap(), emptyList(), free = true).single().second)
        assertTrue(PcSources.plan(off, 10, emptyList(), emptyMap(), emptyList(), free = false).single().second.isEmpty())
        // Déjà vus : rien.
        assertTrue(PcSources.plan(o, 16, emptyList(), emptyMap(), emptyList()).isEmpty())
    }

    @Test fun premiereLiaisonOpen() {
        // Un PC jamais suivi ajoute, mais ne retire rien d'ici.
        val plan = PcSources.plan(PcSources.parse(open), 0, emptyList(), emptyMap(), emptyList(), setOf(Source.PLEX))
            .associate { it.first.source to it.second }
        assertEquals(listOf(Step.Open(Source.ARTE, true)), plan["ARTE"])
        assertTrue(plan["PLEX"]!!.isEmpty())
        assertEquals(listOf(Step.Open(null, true)), plan["FREE"])
    }

    @Test fun sourcesOuvertesDitesAuPc() {
        val o = PcSources.open(setOf(Source.ZDF, Source.ARTE, Source.PEERTUBE), true)
        val on = o.getJSONArray("on")
        assertEquals(listOf("PEERTUBE", "ARTE", "ZDF"), (0 until on.length()).map { on.getString(it) }) // ordre des sources
        assertTrue(o.getBoolean("free"))
        val none = PcSources.open(emptySet(), false)
        assertEquals(0, none.getJSONArray("on").length())
        assertFalse(none.getBoolean("free"))
        // Dans « /v1/library », et le changement change l'empreinte (le téléphone renvoie).
        val a = PcShare.library(emptyList(), emptyList(), emptyList(), open = o)
        val b = PcShare.library(emptyList(), emptyList(), emptyList(), open = none)
        assertEquals(o.toString(), a.getJSONObject("open").toString())
        assertFalse(a.getString("hash") == b.getString("hash"))
        assertFalse(PcShare.library(emptyList(), emptyList(), emptyList()).has("open"))
    }
}
