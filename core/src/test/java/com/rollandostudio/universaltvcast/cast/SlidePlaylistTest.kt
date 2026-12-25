package com.rollandostudio.universaltvcast.cast

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SlidePlaylistTest {
    /** Google Cast : sans « EVENT », le lecteur bloquait toutes les 3 s au départ (LG, 25/12/2026). */
    @Test fun eventForCastOnly() {
        assertTrue(SlideStream.playlistHead(true).contains("\n#EXT-X-PLAYLIST-TYPE:EVENT\n"))
        assertFalse(SlideStream.playlistHead(false).contains("EVENT"))
        for (e in listOf(true, false)) assertTrue(SlideStream.playlistHead(e).startsWith("#EXTM3U\n#EXT-X-VERSION:3\n#EXT-X-TARGETDURATION:2\n"))
    }
}
