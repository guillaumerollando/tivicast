package com.rollandostudio.universaltvcast.pc

import com.rollandostudio.universaltvcast.data.Library
import com.rollandostudio.universaltvcast.lan.LanDevice
import com.rollandostudio.universaltvcast.lan.LanStore
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PcHomeTest {
    @Test fun lectureDesOrdres() {
        // Réponse de « GET /v1/home » telle que la donne le programme du PC (internal/home).
        val o = PcHome.parse(JSONObject("""{"items":[
            {"at":5,"kind":"remove","key":"s:arte.tv/fr","url":"https://www.arte.tv/fr/"},
            {"at":2,"kind":"order","keys":["c:http://tv.test/tf1.m3u8","f:SHARE:nas:-1:Films"]},
            {"at":3,"kind":"style","key":"f:SHARE:nas:-1:Films","style":{"name":"Cinéma","icon":"movie","color":"#FF7043"}},
            {"at":4,"kind":"site","key":"s:france.tv","url":"https://www.france.tv/","name":"France TV"},
            {"at":6,"kind":"inconnu"}]}"""))
        assertEquals(listOf("order", "style", "site", "remove"), o.map { it.kind })
        assertEquals(listOf("c:http://tv.test/tf1.m3u8", "f:SHARE:nas:-1:Films"), o[0].keys)
        assertEquals(PcHome.Style("Cinéma", "movie", "#FF7043"), o[1].style)
        assertEquals("https://www.arte.tv/fr/", o[3].url)
    }

    @Test fun ordresDesChaines() {
        // Choix faits sur les chaînes du PC (internal/home, ChannelFav et ChannelOrder).
        val o = PcHome.parse(JSONObject("""{"items":[
            {"at":1,"kind":"channel","key":"c:http://tv.test/tf1.m3u8","url":"http://tv.test/tf1.m3u8","name":"TF1",
             "logo":"http://tv.test/tf1.png","headers":{"Referer":"http://tv.test/","Cookie":"non"},"page":"javascript:x"},
            {"at":2,"kind":"hide","url":"http://tv.test/m6.m3u8"},
            {"at":3,"kind":"unhide","url":"http://tv.test/m6.m3u8"},
            {"at":4,"kind":"forget","url":"http://tv.test/tf1.m3u8"},
            {"at":5,"kind":"rename","url":"http://tv.test/tf1.m3u8","name":"La une"}]}"""))
        assertEquals(listOf("channel", "hide", "unhide", "forget", "rename"), o.map { it.kind })
        assertEquals(mapOf("Referer" to "http://tv.test/"), o[0].headers)
        assertEquals("http://tv.test/tf1.png", o[0].logo)
        assertNull(o[0].page)
        assertEquals("La une", o[4].name)
    }

    @Test fun couleursEtOrdre() {
        assertEquals("#FF7043", PcHome.hex(0xFFFF7043))
        assertNull(PcHome.hex(0L))
        assertEquals(0xFFFF7043, PcHome.argb("#ff7043"))
        assertNull(PcHome.argb("rouge"))
        // Les favoris que le PC ne montre pas (serveur DLNA) gardent leur place après les siens.
        assertEquals(listOf("c:1", "f:a", "f:dlna"), PcHome.merge(listOf("c:1", "f:a"), listOf("f:a", "f:dlna", "c:1")))
    }

    @Test fun ceQueLeTelephoneDonne() {
        val folder = LanStore.Folder(LanDevice.Kind.SHARE, "nas", -1, "NAS", "Films", "Films", label = "Mes films", icon = "movie", color = 0xFFFF7043)
        val plain = LanStore.Folder(LanDevice.Kind.SHARE, "nas", -1, "NAS", "Séries", "Séries")
        val r = PcHome.report(listOf(folder, plain), listOf(Library.FavChannel("http://tv.test/tf1.m3u8", "TF1", null)),
            listOf(PcHome.Site("france.tv", "https://www.france.tv/", "France TV")), listOf(PcHome.Preset("x1", "Paysages", null, null)),
            listOf("a:x1", "f:SHARE:nas:-1:Films"), 42)
        assertEquals(42L, r.getLong("seen"))
        val f = r.getJSONArray("folders").getJSONObject(0)
        assertEquals(listOf("SHARE:nas:-1:Films", "SHARE", "nas", -1, "Films"), listOf(f.get("key"), f.get("kind"), f.get("host"), f.get("port"), f.get("ref")))
        val st = r.getJSONObject("styles")
        assertEquals("#FF7043", st.getJSONObject("f:SHARE:nas:-1:Films").getString("color"))
        assertFalse(st.has("f:SHARE:nas:-1:Séries")) // rien de choisi
        assertEquals("TF1", st.getJSONObject("c:http://tv.test/tf1.m3u8").getString("name"))
        assertEquals("Paysages", st.getJSONObject("a:x1").getString("name"))
        assertEquals("x1", r.getJSONArray("ambiances").getString(0))
        assertEquals("france.tv", r.getJSONArray("sites").getJSONObject(0).getString("key"))
    }

    @Test fun dossierMisEnFavoriSurLePc() {
        // Étoile de l'écran Réseau du PC (internal/home, FolderFav) : ni mot de passe ni identifiant.
        val o = PcHome.parse(JSONObject("""{"items":[
            {"at":1,"kind":"folder","key":"f:SHARE:192.168.1.40:-1:Films/Action","name":"Action",
             "folder":{"key":"SHARE:192.168.1.40:-1:Films/Action","kind":"SHARE","host":"192.168.1.40","port":-1,"device":"NAS","ref":"/Films/Action/","title":"Action"}},
            {"at":2,"kind":"folder","key":"f:x","folder":{"kind":"MEDIA_SERVER","host":"h","ref":"0"}},
            {"at":3,"kind":"folder","key":"f:y"}]}"""))
        assertEquals(1, o.size)
        val f = o[0].folder!!
        assertEquals(PcHome.Folder("192.168.1.40", -1, "NAS", "Films/Action", "Action"), f)

        // Le NAS tel que le téléphone l'a retenu (port 445 écrit à la main, partage donné, identifiant) : c'est lui qui sert.
        val saved = LanStore.Saved(LanDevice.Kind.SHARE, "Mon NAS", "192.168.1.40", 445, user = "guillaume", share = "\\\\NAS\\Films")
        val add = PcHome.folderToAdd(o[0], saved, emptyList())!!
        assertEquals(listOf<Any?>(LanDevice.Kind.SHARE, "192.168.1.40", 445, "Mon NAS", "Films/Action", "Action", saved.share),
            listOf(add.kind, add.host, add.port, add.deviceName, add.ref, add.title, add.share))
        // Pas de doublon, même au port habituel près.
        assertNull(PcHome.folderToAdd(o[0], saved, listOf(add)))
        assertNull(PcHome.folderToAdd(o[0], saved, listOf(add.copy(port = -1))))
        // NAS inconnu du téléphone, ou autre appareil : rien.
        assertNull(PcHome.folderToAdd(o[0], null, emptyList()))
        assertNull(PcHome.folderToAdd(o[0], saved.copy(host = "192.168.1.41"), emptyList()))

        // L'ordre « remove » du PC retrouve ce favori.
        assertTrue(PcHome.sameFolder("f:SHARE:192.168.1.40:-1:Films/Action", add))
        assertTrue(PcHome.sameFolder("f:" + add.key, add))
        assertFalse(PcHome.sameFolder("f:SHARE:192.168.1.40:-1:Films", add))
        assertFalse(PcHome.sameFolder("f:SHARE:192.168.1.40:4450:Films/Action", add))
    }
}
