package com.rollandostudio.universaltvcast.cast

import org.junit.Assert.assertEquals
import org.junit.Test

/** Une brève coupure de la liaison Cast n'arrête pas la lecture ; une session finie, si. */
class CastLinkTest {
    @Test fun coupureBreve() {
        val l = CastLink()
        l.seen(120.0, 0.0, "PLAYING")
        assertEquals(Triple(120.0, 0.0, "TRANSITIONING"), l.lost(true, 1_000))
        assertEquals("TRANSITIONING", l.lost(true, 50_000).third)
        assertEquals("PLAYING", l.seen(170.0, 0.0, "PLAYING").third)
        assertEquals("nouvelle coupure, nouveau délai", "TRANSITIONING", l.lost(true, 70_000).third)
    }

    @Test fun coupureQuiDure() {
        val l = CastLink()
        l.lost(true, 1_000)
        assertEquals("CLOSED", l.lost(true, 61_000).third)
    }

    @Test fun lecteurFerme() {
        val l = CastLink()
        l.seen(120.0, 0.0, "PLAYING")
        assertEquals("CLOSED", l.lost(false, 1_000).third)
    }
}
