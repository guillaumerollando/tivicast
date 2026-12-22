package com.rollandostudio.universaltvcast.pc

import com.rollandostudio.universaltvcast.data.Recent
import com.rollandostudio.universaltvcast.lan.LanStore
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** « Retirer de Reprendre » en commun avec le PC : un relevé daté « removed », le plus récent gagne. */
class PcRemovedTest {
    @Test fun leRetraitFaitIciPartAuPc() {
        val w = LanStore.tombstone(LanStore.Watch(1200.0, 3600.0, false, 1000), now = 5000)
        assertEquals(0.0, w.pos, 0.0) // un PC d'avant « removed » la voit revenue au début : hors de « Reprendre » aussi
        val e = PcShare.entry("pc:abc", w, "Film", null)
        assertTrue(e.getBoolean("removed"))
        assertEquals(5000L, e.getLong("at"))
        assertEquals(0.0, e.getDouble("pos"), 0.0)
        // « Vu » reste vu ; une vidéo non retirée n'envoie pas le champ.
        assertTrue(LanStore.tombstone(LanStore.Watch(3590.0, 3600.0, true, 1000), 5000).done)
        assertFalse(PcShare.entry("pc:abc", LanStore.Watch(1200.0, 3600.0, false, 1000), null, null).has("removed"))
    }

    @Test fun leRetraitDuPcEnleveLaCarte() {
        val film = Recent("Film", "content://pc/x/1/film.mkv", null, emptyMap(), null, time = 1000)
        val autre = Recent("Autre", "content://pc/x/2/autre.mkv", null, emptyMap(), null, time = 1000)
        val relance = Recent("Relancé", "content://pc/x/3/relance.mkv", null, emptyMap(), null, time = 9000)
        val w = PcShare.watch(JSONObject("""{"key":"pc:1","pos":0,"dur":3600,"at":5000,"removed":true}"""))
        assertTrue(w.removed)
        val keys = PcShare.removedKeys(listOf(film, autre, relance), mapOf(film.url to 5000L, relance.url to 5000L))
        assertEquals(setOf(film.key), keys) // relancée ici après le retrait : elle reste
        assertFalse(PcShare.watch(JSONObject("""{"key":"pc:1","pos":10,"at":1}""")).removed) // PC d'avant le champ
    }
}
