package com.rollandostudio.universaltvcast.ui

import com.rollandostudio.universaltvcast.data.Bookmark
import com.rollandostudio.universaltvcast.data.Recent
import com.rollandostudio.universaltvcast.data.ResumeItem
import com.rollandostudio.universaltvcast.ui.KidFilter.Action
import com.rollandostudio.universaltvcast.ui.KidFilter.Starter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Profil enfant : seulement les films et séries de son âge, sans chaînes ni services, partout sur le téléphone. */
class KidFilterTest {
    @Test fun `accueil d'un enfant sans tuile de chaines, de lien ni de sites`() {
        assertEquals(setOf(Action.PHOTOS, Action.AMBIANCE, Action.NETWORK, Action.FILES), KidFilter.actions(kid = true))
        assertEquals(KidFilter.actions(kid = true), KidFilter.actions(kid = true, lists = false))
        // Adulte : tout, la tuile des listes seulement si on la veut.
        assertEquals(Action.entries.toSet(), KidFilter.actions(kid = false))
        assertFalse(Action.LISTS in KidFilter.actions(kid = false, lists = false))
    }

    @Test fun `pas de carte Chaines TV gratuites ni de service pour un enfant`() {
        assertTrue(KidFilter.starters(kid = true, channels = true, films = true, sites = true).isEmpty())
        assertEquals(setOf(Starter.FREE_TV, Starter.FREE_FILMS, Starter.SITES),
            KidFilter.starters(kid = false, channels = true, films = true, sites = true))
        assertEquals(setOf(Starter.FREE_FILMS), KidFilter.starters(kid = false, channels = false, films = true, sites = false))
    }

    @Test fun `onglets d'un enfant sans navigateur, recherche seulement dans la videotheque`() {
        assertEquals(listOf(Tab.HOME, Tab.PLAYER), KidFilter.tabs(kid = true, services = true, lan = false))
        assertEquals(listOf(Tab.HOME, Tab.SEARCH, Tab.PLAYER), KidFilter.tabs(kid = true, services = false, lan = true))
        assertEquals(listOf(Tab.HOME, Tab.SEARCH, Tab.BROWSER, Tab.PLAYER), KidFilter.tabs(kid = false, services = true, lan = false))
        assertEquals(listOf(Tab.HOME, Tab.BROWSER, Tab.PLAYER), KidFilter.tabs(kid = false, services = false, lan = false))
    }

    @Test fun `reprendre d'un enfant sans pages de sites`() {
        fun recent(url: String, web: Boolean) = Recent(title = url, url = url, mime = null, headers = emptyMap(),
            pageUrl = if (web) "https://site.example/serie/1" else null, time = 1L)
        fun item(r: Recent?, b: Bookmark? = null) = ResumeItem(r?.url ?: "b", "t", null, "h", null, null, 1L, r, b, null)
        val film = item(recent("http://nas/film.mkv", web = false))
        val site = item(recent("https://cdn.example/v.m3u8", web = true))
        assertEquals(listOf(film), KidFilter.resume(listOf(film, site), kid = true))
        assertEquals(listOf(film, site), KidFilter.resume(listOf(film, site), kid = false))
    }
}
