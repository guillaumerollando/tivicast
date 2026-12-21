package com.rollandostudio.universaltvcast.cast

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Quitter la lecture à la télécommande : l'appli ne doit rien renvoyer sur la télé. */
class QuitTvTest {
    @Test fun diaporamaQuitte() {
        val q = PhotoQuit()
        repeat(3) { assertFalse(q.check("PLAYING")) }
        q.photoDone()
        assertFalse(q.check("PLAYING"))
        assertFalse(q.check("STOPPED"))
        assertTrue("la photo suivante attend", q.doubt)
        assertTrue(q.check("STOPPED"))
    }

    /** Une télé qui se dit à l'arrêt en montrant la photo : le diaporama continue. */
    @Test fun teleQuiSeDitArretee() {
        val q = PhotoQuit()
        repeat(5) {
            assertFalse(q.check("PLAYING"))
            repeat(3) { assertFalse(q.check("STOPPED")) }
            assertFalse(q.doubt)
            q.photoDone()
        }
    }

    @Test fun castFerme() {
        val q = PhotoQuit()
        assertFalse(q.check("CLOSED")); assertTrue(q.check("CLOSED"))
    }

    @Test fun videoQuitteeOuFinie() {
        assertTrue(TvCast.quitEarly(60.0, 3600.0, false))
        assertTrue(TvCast.quitEarly(60.0, 3600.0, true))
        assertFalse("finie", TvCast.quitEarly(3590.0, 3600.0, false))
        assertFalse("courte vidéo d'album", TvCast.quitEarly(9.0, 10.0, true))
        assertTrue("durée inconnue", TvCast.quitEarly(60.0, 0.0, false))
        assertFalse("album, durée inconnue : on enchaîne", TvCast.quitEarly(60.0, 0.0, true))
    }

    /** Toucher une idée la marque comme choisie, quel que soit l'ordre de ses visualiseurs (Électro ne l'était jamais). */
    @Test fun ideesChoisissables() {
        AMBIANCE_IDEAS.forEach { i ->
            val set = i.viz?.let { v -> Visualizer.Style.entries.filter { it in v } } ?: listOf(Visualizer.Style.BARS)
            assertTrue(i.mood.name, i.matches(i.theme, i.mood, set))
            assertEquals(1, AMBIANCE_IDEAS.count { it.matches(i.theme, i.mood, set) })
        }
    }
}
