import Foundation

/// Profil enfant (`ui/KidFilter.kt`) : seulement les films et séries de son âge (la vidéothèque filtrée par âge, son
/// « Reprendre »), sans chaînes ni services : ni listes de chaînes, ni sites web, ni abonnements, ni sources ouvertes.
/// Ce qui se montre à un profil enfant, en un seul endroit : accueil (habitué et nouveau venu), onglets, widgets.
enum KidFilter {
    /// Les tuiles d'action de l'accueil (« Caster autre chose », grandes tuiles du nouveau venu).
    enum Action: CaseIterable, Hashable { case web, photos, ambiance, network, link, lists, files }

    /// Les tuiles d'action à montrer. [lists] : la tuile des listes de chaînes est voulue (pas encore de chaîne récente).
    /// Enfant : ni sites web, ni lien à coller (il ouvre aussi les listes de chaînes), ni listes de chaînes.
    static func actions(kid: Bool, lists: Bool = true) -> Set<Action> {
        var out = Set(Action.allCases)
        if kid || !lists { out.remove(.lists) }
        if kid { out.remove(.web); out.remove(.link) }
        return out
    }

    /// Les cartes « Pour commencer » (chaînes gratuites, films libres, sites) : aucune pour un enfant.
    static func starters(kid: Bool) -> Bool { !kid }

    /// Les sources (abonnements, films libres, services) : ni montrées, ni à choisir pour un enfant.
    static func sources(kid: Bool) -> Bool { !kid }

    /// Les onglets : « Rechercher » avec des films à chercher ([services] : abonnement, source ouverte ; [lan] : les
    /// vidéos du réseau), « Navigateur » sauf pour un enfant (les sites sont des services).
    static func tabs(kid: Bool, services: Bool, lan: Bool) -> [Tab] {
        var out: [Tab] = [.home]
        if lan || (services && !kid) { out.append(.search) }
        if !kid { out.append(.browser) }
        out.append(.player)
        return out
    }

    /// « Reprendre » d'un enfant : sans les pages de sites (épisodes d'un site, films d'un service).
    static func resume(_ items: [ResumeItem], kid: Bool) -> [ResumeItem] {
        guard kid else { return items }
        return items.filter { $0.recent?.isWeb != true && $0.bookmark == nil }
    }
}
