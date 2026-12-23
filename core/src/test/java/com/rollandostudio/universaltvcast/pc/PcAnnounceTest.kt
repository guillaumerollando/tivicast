package com.rollandostudio.universaltvcast.pc

import com.rollandostudio.universaltvcast.cast.Ambiance
import com.rollandostudio.universaltvcast.cast.CastState
import com.rollandostudio.universaltvcast.cast.Media
import com.rollandostudio.universaltvcast.cast.Phase
import com.rollandostudio.universaltvcast.dlna.Renderer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PcAnnounceTest {
    private val tv = Renderer(name = "Salon", udn = "uuid:1", avUrl = "http://192.168.1.66:49152/av", avType = "urn:av", rcUrl = null,
        rcType = null, manufacturer = "Philips", model = "55OLED760/12", location = "http://192.168.1.66:49152/desc.xml")
    private val chaine = Media(url = "http://tv.test/f2.m3u8", title = "France 2", posterUrl = "https://img.test/f2.png")

    @Test fun annonceDeCeQuePasseLeTelephone() {
        val o = PcAnnounce.of(CastState(renderer = tv, media = chaine, phase = Phase.BUFFERING, live = true))
        assertTrue(o.getBoolean("playing"))
        assertEquals("France 2", o.getString("title"))
        assertEquals("loading", o.getString("state"))
        assertEquals("Salon", o.getString("tv"))
        assertEquals("192.168.1.66", o.getString("host"))
        assertTrue(o.getBoolean("live"))
        assertEquals("https://img.test/f2.png", o.getString("poster"))
        assertEquals("playing", PcAnnounce.of(CastState(renderer = tv, media = chaine, phase = Phase.PLAYING)).getString("state"))
        assertEquals("paused", PcAnnounce.of(CastState(renderer = tv, media = chaine, phase = Phase.PAUSED)).getString("state"))
    }

    @Test fun rienQuandLaTeleNeLitPasPourLui() {
        // Arrêté, lu sur le téléphone, lecture du PC pilotée d'ici, sans télé : rien à annoncer.
        for (s in listOf(CastState(renderer = tv, media = chaine, phase = Phase.STOPPED),
            CastState(renderer = tv, media = chaine, phase = Phase.PLAYING, onPhone = true),
            CastState(renderer = tv, media = chaine, phase = Phase.PLAYING, remote = "Salon"),
            CastState(media = chaine, phase = Phase.PLAYING))) {
            assertFalse(PcAnnounce.of(s).getBoolean("playing"))
        }
    }

    @Test fun ambianceAnnonceeCommeUnDirect() {
        // Une ambiance n'a pas de « media » : elle s'annonçait « rien sur la télé » et le PC ne la voyait pas (2026-12-23).
        val now = Ambiance.Now(Ambiance.Theme.LANDSCAPES, Ambiance.Mood.LOUNGE, "Radio Douce", null)
        val o = PcAnnounce.of(CastState(renderer = tv, phase = Phase.PLAYING, ambiance = now)) { "Ambiance · Paysages · ${it.station}" }
        assertTrue(o.getBoolean("playing"))
        assertEquals("Ambiance · Paysages · Radio Douce", o.getString("title"))
        assertEquals("playing", o.getString("state"))
        assertTrue(o.getBoolean("live"))
        assertEquals("192.168.1.66", o.getString("host"))
        assertFalse(o.has("poster"))
        // Sur le téléphone lui-même, ou arrêtée : rien.
        assertFalse(PcAnnounce.of(CastState(renderer = tv, phase = Phase.PLAYING, ambiance = now, onPhone = true)) { "x" }.getBoolean("playing"))
        assertFalse(PcAnnounce.of(CastState(renderer = tv, phase = Phase.STOPPED, ambiance = now)) { "x" }.getBoolean("playing"))
    }
}
