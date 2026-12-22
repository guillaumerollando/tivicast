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
