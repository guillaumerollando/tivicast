package com.rollandostudio.universaltvcast.ui

import com.rollandostudio.universaltvcast.data.ResumeItem

/**
 * Profil enfant : seulement les films et séries de son âge (la vidéothèque filtrée par âge, son « Reprendre »), sans
 * chaînes ni services : ni listes de chaînes, ni sites web, ni abonnements, ni sources ouvertes. Ce qui se montre à un
 * profil enfant, en un seul endroit, pour l'accueil (habitué et nouveau venu), la barre d'onglets et les widgets.
 */
internal object KidFilter {
    /** Les tuiles d'action de l'accueil (« Caster autre chose », grandes tuiles du nouveau venu). */
    enum class Action { WEB, PHOTOS, AMBIANCE, NETWORK, LINK, LISTS, FILES }

    /** Les cartes de « Pour commencer ». */
    enum class Starter { FREE_TV, FREE_FILMS, SITES }

    /**
     * Les tuiles d'action à montrer. [lists] : la tuile des listes de chaînes est voulue (pas encore de chaîne récente).
     * Enfant : ni sites web, ni lien à coller (il ouvre aussi les listes de chaînes), ni listes de chaînes.
     */
    fun actions(kid: Boolean, lists: Boolean = true): Set<Action> =
        Action.entries.filterTo(LinkedHashSet()) { a ->
            when (a) {
                Action.LISTS -> lists && !kid
                Action.WEB, Action.LINK -> !kid
                else -> true
            }
        }

    /** Les cartes « Pour commencer » à montrer : chaînes gratuites, films libres, sites ; aucune pour un enfant. */
    fun starters(kid: Boolean, channels: Boolean, films: Boolean, sites: Boolean): Set<Starter> =
        if (kid) emptySet() else buildSet {
            if (channels) add(Starter.FREE_TV)
            if (films) add(Starter.FREE_FILMS)
            if (sites) add(Starter.SITES)
        }

    /**
     * Les onglets : « Rechercher » avec des films à chercher ([services] : abonnement, source ouverte ; [lan] : la
     * vidéothèque du réseau), « Navigateur » sauf pour un enfant (les sites sont des services). Enfant : on ne cherche
     * que dans la vidéothèque.
     */
    fun tabs(kid: Boolean, services: Boolean, lan: Boolean): List<Tab> = listOfNotNull(
        Tab.HOME,
        Tab.SEARCH.takeIf { lan || services && !kid },
        Tab.BROWSER.takeIf { !kid },
        Tab.PLAYER,
    )

    /** « Reprendre » d'un enfant : sans les pages de sites (épisodes d'un site, films d'un service). */
    fun resume(items: List<ResumeItem>, kid: Boolean): List<ResumeItem> =
        if (!kid) items else items.filter { it.recent?.isWeb != true && it.bookmark == null }
}
