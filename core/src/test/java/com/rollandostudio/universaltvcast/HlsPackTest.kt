package com.rollandostudio.universaltvcast

import com.rollandostudio.universaltvcast.cast.HlsPack
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

/**
 * Emballages de l'ambiance (MP4 fragmenté, son « packed audio ») à partir d'une vraie vidéo H.264 et d'un vrai son
 * AAC (dossier HLSPACK_SAMPLES : v.h264 Annex-B avec AUD, a.aac ADTS 48 kHz). Écrit les morceaux dans out/ pour les
 * vérifier ensuite avec ffprobe et les lecteurs Google Cast.
 */
class HlsPackTest {
    @Test fun nalsEtParametres() {
        val au = byteArrayOf(0, 0, 0, 1, 9, 0xF0.toByte(), 0, 0, 0, 1, 0x67, 0x64, 0, 0x1F, 0x11, 0, 0, 1, 0x68, 0x22, 0, 0, 1, 0x65, 1, 2, 3)
        val n = HlsPack.nals(au)
        assertEquals(4, n.size)
        val (sps, pps) = HlsPack.paramSets(au)!!
        assertEquals("avc1.64001F", HlsPack.avcCodec(sps))
        assertEquals(0x68, pps[0].toInt())
        // Format MP4 : seulement la tranche (IDR), précédée de sa longueur.
        val m = HlsPack.avcc(au)
        assertEquals(4 + 4, m.size)
        assertEquals(4, m[3].toInt())
    }

    @Test fun vraiFlux() {
        val dir = System.getenv("HLSPACK_SAMPLES")?.let(::File)
        assumeTrue(dir != null && File(dir, "v.h264").exists())
        val out = File(dir, "out").apply { mkdirs() }
        // Images : une unité d'accès par AUD, 25 i/s.
        val v = File(dir, "v.h264").readBytes()
        val starts = ArrayList<Int>()
        var i = 0
        while (i + 4 < v.size) {
            if (v[i].toInt() == 0 && v[i + 1].toInt() == 0 && v[i + 2].toInt() == 0 && v[i + 3].toInt() == 1 && (v[i + 4].toInt() and 0x1F) == 9) starts += i
            i++
        }
        val frames = starts.mapIndexed { k, s ->
            val e = if (k + 1 < starts.size) starts[k + 1] else v.size
            val d = v.copyOfRange(s, e)
            HlsPack.Sample(d, 90_000L + k * 3600L, HlsPack.nals(d).any { (it[0].toInt() and 0x1F) == 5 })
        }
        val (sps, pps) = HlsPack.paramSets(frames.first { it.key }.data)!!
        File(out, "vinit.mp4").writeBytes(HlsPack.videoInit(sps, pps, 1280, 720))
        File(out, "codec.txt").writeText(HlsPack.avcCodec(sps))
        // Son : trames ADTS, 1024 échantillons à 48 kHz (1920 en 90 kHz).
        val a = File(dir, "a.aac").readBytes()
        val aac = ArrayList<HlsPack.Sample>()
        var p = 0
        while (p + 7 <= a.size) {
            val len = ((a[p + 3].toInt() and 3) shl 11) or ((a[p + 4].toInt() and 0xFF) shl 3) or ((a[p + 5].toInt() and 0xFF) ushr 5)
            if (len <= 7 || p + len > a.size) break
            aac += HlsPack.Sample(a.copyOfRange(p, p + len), 90_000L + aac.size * 1920L, true)
            p += len
        }
        File(out, "ainit.mp4").writeBytes(HlsPack.audioInit())
        // Morceaux de 2 s.
        val segs = (0 until 4)
        for (n in segs) {
            val s0 = 90_000L + n * 180_000L; val s1 = s0 + 180_000L
            val vs = frames.filter { it.pts in s0 until s1 }
            val au = aac.filter { it.pts in s0 until s1 }
            assertNotNull(vs.firstOrNull { it.key })
            File(out, "v$n.m4s").writeBytes(HlsPack.fragment(HlsPack.VIDEO_TRACK, n + 1, vs, s1))
            File(out, "a$n.m4s").writeBytes(HlsPack.fragment(HlsPack.AUDIO_TRACK, n + 1, au, s1))
            File(out, "a$n.aac").writeBytes(HlsPack.packedAudio(au))
        }
    }

    /** Les premiers morceaux de l'ambiance n'avaient aucune trame son : le lecteur Google Cast restait muet. */
    @org.junit.Test fun premierMorceauAvecSon() {
        org.junit.Assert.assertFalse("aucune trame", HlsPack.startsWithSound(90_000, null))
        org.junit.Assert.assertFalse("son arrivé en cours de morceau", HlsPack.startsWithSound(90_000, 90_000 + 18_000))
        org.junit.Assert.assertTrue(HlsPack.startsWithSound(90_000, 90_000 - 1_600))
        org.junit.Assert.assertTrue(HlsPack.startsWithSound(90_000, 90_000 + 1_900))
    }
}
