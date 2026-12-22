package com.rollandostudio.universaltvcast.lan

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test

/** Ce qui a été vu sur la télé et sur le téléphone : fusionné, le plus récent gagne. */
class WatchedMergeTest {
    private fun at(json: String, url: String) = JSONObject(json).getJSONArray(url)

    @Test fun newestWins() {
        val tv = """{"a":[1200,3600,false,2000],"b":[3500,3600,true,1000]}"""
        val phone = """{"a":[300,3600,false,1000],"b":[0,3600,false,3000],"c":[60,1800,false,500]}"""
        val m = LanStore.mergeWatchedJson(tv, phone)
        assertEquals(1200.0, at(m, "a").getDouble(0), 0.0)      // la télé est allée plus loin, plus récemment
        assertEquals(false, at(m, "b").getBoolean(2))            // « non vu » remis ensuite sur le téléphone
        assertEquals(60.0, at(m, "c").getDouble(0), 0.0)         // ce que seule l'une connaît reste
    }

    @Test fun oldEntriesWithoutDate() {
        val m = LanStore.mergeWatchedJson("""{"a":[100,3600,false]}""", """{"a":[3590,3600,true]}""")
        assertEquals(true, at(m, "a").getBoolean(2))
    }
}

class WatchedRemovedTest {
    @Test fun leRetraitSeGardeALaFusion() {
        val m = LanStore.mergeWatchedJson("""{"a":[1200,3600,false,1000]}""", """{"a":[0,3600,false,2000,true]}""")
        assertEquals(true, JSONObject(m).getJSONArray("a").optBoolean(4))
        // Relancée ensuite : le relevé plus récent l'emporte, sans le retrait.
        val n = LanStore.mergeWatchedJson(m, """{"a":[300,3600,false,3000]}""")
        assertEquals(false, JSONObject(n).getJSONArray("a").optBoolean(4))
    }
}
