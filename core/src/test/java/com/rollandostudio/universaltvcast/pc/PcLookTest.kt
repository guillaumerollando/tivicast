package com.rollandostudio.universaltvcast.pc

import com.rollandostudio.universaltvcast.data.Look
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PcLookTest {
    @Test fun requestUsesThePcNames() {
        val o = PcLook.request(Look.Accent.TURQUOISE, true, 42)
        assertEquals("turquoise", o.getString("accent"))
        assertEquals(true, o.getBoolean("oled"))
        assertEquals(42L, o.getLong("at"))
        // Les noms du PC sont ceux de config.Accents, en minuscules.
        assertEquals(listOf("amber", "coral", "mint", "azure", "lavender", "rose", "flame", "turquoise", "gold"),
            Look.Accent.entries.map { PcLook.request(it, false, 0).getString("accent") })
    }

    @Test fun onlyANewerChoiceOfThePcIsTaken() {
        val pc = JSONObject().put("accent", "azure").put("oled", true).put("at", 100L)
        assertEquals(PcLook.Choice(Look.Accent.AZURE, true, 100), PcLook.newer(pc, 99))
        // Le même (notre propre choix renvoyé) ou plus ancien : rien à reprendre.
        assertNull(PcLook.newer(pc, 100))
        assertNull(PcLook.newer(pc, 500))
        // PC jamais choisi, ou réponse d'avant : rien.
        assertNull(PcLook.newer(JSONObject().put("accent", "amber").put("oled", false).put("at", 0L), 0))
        assertNull(PcLook.newer(JSONObject(), 0))
    }

    @Test fun anUnknownColorKeepsOurs() {
        val c = PcLook.newer(JSONObject().put("accent", "neon").put("oled", false).put("at", 7L), 1)!!
        assertNull(c.accent)
        assertEquals(false, c.oled)
        assertEquals(7L, c.at)
    }
}
