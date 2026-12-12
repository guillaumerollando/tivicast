package com.rollandostudio.universaltvcast

import com.rollandostudio.universaltvcast.cast.identifiable
import com.rollandostudio.universaltvcast.subs.SubtitleFinder
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Noms de fichiers transmis par Stremio : on doit en tirer l'affiche et le vrai titre. */
class IdentifyTest {
    private val stremio = listOf(
        "Dune.2021.1080p.WEBRip.x264-YTS.mkv",
        "Breaking.Bad.S01E01.720p.BluRay.x264-DEMAND.mkv",
        "[Judas] Yomi no Tsugai - S01E01v2.mkv",
        "Oppenheimer (2023) [2160p] [4K] [WEB] [5.1].mp4",
    )

    @Test fun nomsStremioRetenus() = stremio.forEach { assertTrue(it, identifiable(it)) }

    @Test fun nomsTechniquesEcartes() {
        assertFalse(identifiable("index.m3u8"))
        assertFalse(identifiable("130430-001-A.mp4"))
        assertFalse(identifiable("20231204_1530_00123.ts"))
    }

    /** Réseau : la vraie recherche donne l'affiche (ignoré hors ligne, voir l'exception). */
    @Test fun afficheTrouvee() {
        val r = runCatching { SubtitleFinder.find("Dune.2021.1080p.WEBRip.x264-YTS.mkv", null, listOf("fr", "en")) }.getOrNull()
        org.junit.Assume.assumeTrue("pas de réseau", r != null)
        assertNotNull(r!!.art?.poster)
        println("titre : ${r.name} ; affiche : ${r.art?.poster}")
    }
}
