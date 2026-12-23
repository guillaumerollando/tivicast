package com.rollandostudio.universaltvcast.pc

import com.rollandostudio.universaltvcast.data.Watchlist
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PcWatchlistTest {
    @Test fun clesDuTelephoneVersProfilsDuPc() {
        val l = Watchlist.write(listOf(Watchlist.Entry("movie:1", "Film", added = 1, at = 1)))
        val all = JSONObject().put("list", l).put("list:k3f", "[]").put("autre", "[]").put("list:../x", "[]")
        val lists = PcWatchlist.request(all).getJSONObject("lists")
        assertEquals(setOf("", "k3f"), lists.keys().asSequence().toSet())
        assertEquals("movie:1", lists.getJSONArray("").getJSONObject(0).getString("id"))
    }

    @Test fun profilsDuPcVersClesDuTelephone() {
        val reply = JSONObject("""{"lists": {"": [{"id": "show:9", "title": "S", "series": true, "added": 2, "at": 2}], "k3f": [], "../x": []}}""")
        val back = PcWatchlist.merged(reply)!!
        assertEquals(setOf("list", "list:k3f"), back.keys().asSequence().toSet())
        assertEquals("show:9", Watchlist.read(back.getString("list")).single().id)
        assertNull(PcWatchlist.merged(JSONObject()))
    }
}
