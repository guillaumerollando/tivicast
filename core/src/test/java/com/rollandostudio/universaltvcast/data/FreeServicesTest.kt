package com.rollandostudio.universaltvcast.data

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test

class FreeServicesTest {
    @Test fun plexAddresses() {
        assertEquals("the-man-from-earth", FreeServices.slug("The Man from Earth"))
        assertEquals("rashomon", FreeServices.slug("Rashōmon"))
        assertEquals("oceans-eleven", FreeServices.slug("Ocean's Eleven"))
        assertEquals("21-jump-street", FreeServices.slug("21 Jump Street"))
    }

    @Test fun shortTitleForArte() {
        assertEquals("Flow", FreeServices.shortName("Flow, le chat qui n'avait plus peur de l'eau", "Flow"))
        assertEquals("Le Mépris", FreeServices.shortName("Le Mépris", "Contempt"))
        assertEquals("Flowers", FreeServices.shortName("Flowers", "Flow"))
    }

    @Test fun plexSaysIfItIsFree() {
        assertEquals(true, FreeServices.freeOnPlex("Watch Rashomon (1950) Full Movie Free on Plex"))
        assertEquals(false, FreeServices.freeOnPlex("Where to Watch Journey to the Center of the Earth (2008) - Plex"))
        assertEquals(false, FreeServices.freeOnPlex("Where to Watch Free Guy (2021) - Plex"))
    }

    /** Un film à louer chez l'un et gratuit chez l'autre : seul le second compte. */
    @Test fun onlyWhereItIsFree() {
        val r = JSONObject("""{"rent":[{"provider_id":35}],"flatrate":[{"provider_id":8}],"free":[{"provider_id":234}],"ads":[{"provider_id":538},{"provider_id":234}]}""")
        assertEquals(listOf(234, 538), FreeServices.freeProviders(r))
        assertEquals(emptyList<Int>(), FreeServices.freeProviders(null))
    }
}
