package com.rollandostudio.universaltvcast

import com.rollandostudio.universaltvcast.cast.TsMuxer
import com.rollandostudio.universaltvcast.proxy.KeyEcho
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import java.io.File

/**
 * Morceaux qui finissent par l'image clé du suivant (6ter) : le doublon est retiré, une fois la source reconnue ;
 * une source saine n'est jamais touchée.
 */
class KeyEchoTest {
    @Before fun clear() = KeyEcho.reset()

    private fun seg(mux: TsMuxer, start: Long, echo: Boolean): ByteArray {
        var b = mux.tables()
        for (i in 0 until 5) b += mux.frame(ByteArray(300) { i.toByte() }, start + i * 3600L, i == 0)
        if (echo) b += mux.frame(ByteArray(300) { 9 }, start + 5 * 3600L, true)
        return b
    }

    private fun videoFrames(d: ByteArray): Int {
        var n = 0
        for (p in d.indices step 188) {
            val pid = ((d[p + 1].toInt() and 0x1F) shl 8) or (d[p + 2].toInt() and 0xFF)
            if (pid == 0x100 && d[p + 1].toInt() and 0x40 != 0) n++
        }
        return n
    }

    @Test fun doublonRetireApresReconnaissance() {
        val mux = TsMuxer()
        val url = { n: Int -> "https://cdn.example/live/6ter/live.livx/fragment.ts?startTime=$n" }
        val a = seg(mux, 90_000, true)
        val b = seg(mux, 90_000 + 5 * 3600L, true)
        val c = seg(mux, 90_000 + 10 * 3600L, true)
        // Premier morceau : rien de connu, intact.
        assertArrayEquals(a, KeyEcho.process(url(1), a))
        // Le deuxième commence par l'image finale du premier : source reconnue, son image finale retirée.
        assertEquals(5, videoFrames(KeyEcho.process(url(2), b)))
        assertEquals(5, videoFrames(KeyEcho.process(url(3), c)))
    }

    @Test fun sourceSaineIntacte() {
        val mux = TsMuxer()
        val url = "http://tv.example/hls/m6/seg.ts"
        for (k in 0 until 4) {
            val s = seg(mux, 90_000 + k * 5 * 3600L, false)
            assertArrayEquals(s, KeyEcho.process(url, s))
        }
    }

    /** Vrais morceaux de 6ter (dossier KEYECHO_SAMPLES, fichiers d0.ts, d1.ts… dans l'ordre). */
    @Test fun vraisMorceaux() {
        val dir = System.getenv("KEYECHO_SAMPLES")?.let(::File)
        assumeTrue(dir != null && File(dir, "d0.ts").exists())
        val files = generateSequence(0) { it + 1 }.map { File(dir, "d$it.ts") }.takeWhile { it.exists() }.toList()
        files.forEachIndexed { i, f ->
            val out = KeyEcho.process("https://n.example/live/6ter_fr/live.livx/fragment.ts?t=$i", f.readBytes())
            File(dir, "propre$i.ts").writeBytes(out)
        }
    }
}
