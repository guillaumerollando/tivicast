package com.rollandostudio.universaltvcast.lan

import org.junit.Assert.assertEquals
import org.junit.Test

class PresenceTest {
    private fun root(kind: LanDevice.Kind, host: String, name: String, ref: String = "", on: Boolean = true) =
        Videotheque.Root(kind, host, -1, name, ref, name, on = on)
    private fun item(url: String, r: Videotheque.Root) = Videotheque.Item(url, url, url, r.key, null, null, null, null, null, url, null,
        null, null, null, emptyList(), null, true)

    private val pc = root(LanDevice.Kind.PC, "abc", "Bureau")
    private val nas = root(LanDevice.Kind.SHARE, "192.168.1.2", "NAS", "Films")
    private val other = root(LanDevice.Kind.SHARE, "192.168.1.20", "Autre", "Films")
    private val all = listOf(item("p1", pc), item("p2", pc), item("n1", nas), item("o1", other))
    private fun shown(away: Set<String>, copies: Set<String> = emptySet()) = Presence.filter(all, away, copies).map { it.url }

    @Test fun `un appareil absent cache ses films, sauf ceux telecharges`() {
        assertEquals(listOf("p1", "p2", "n1", "o1"), shown(emptySet()))
        assertEquals(listOf("n1", "o1"), shown(setOf(Presence.key(pc.kind, pc.host))))
        assertEquals(listOf("p2", "n1", "o1"), shown(setOf(Presence.key(pc.kind, pc.host)), setOf("p2")))
    }

    @Test fun `une adresse qui en commence une autre ne la cache pas`() =
        assertEquals(listOf("p1", "p2", "o1"), shown(setOf(Presence.key(nas.kind, nas.host))))

    @Test fun `on ne nomme que les appareils allumes dans Sources et qui avaient des films`() {
        val away = setOf(Presence.key(pc.kind, pc.host), Presence.key(nas.kind, nas.host), Presence.key(other.kind, other.host))
        assertEquals(listOf("Bureau", "NAS"), Presence.names(all.filter { it.url != "o1" }, away, listOf(pc, nas, other)))
        assertEquals(listOf("NAS"), Presence.names(all, away, listOf(pc.copy(on = false), nas)))
    }
}
