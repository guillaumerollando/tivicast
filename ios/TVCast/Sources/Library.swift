import Foundation
import SwiftUI

/// Un favori (marque-page) : un site, ou la page d'une série (équivalent de `Bookmark` d'Android).
struct Bookmark: Codable, Identifiable, Hashable {
    var title: String
    var url: String
    var image: String?
    var date: Date = Date()
    var id: String { url }

    var host: String { Self.host(url) }

    /// Accueil d'un site (« / », « /home », « /accueil »…) : rangé dans « Mes sites ».
    var isSite: Bool { Self.isHome(url) }

    static func isHome(_ url: String) -> Bool {
        let path = (URL(string: url)?.path ?? "").trimmingCharacters(in: CharacterSet(charactersIn: "/")).lowercased()
        return ["", "home", "accueil", "index", "index.html", "index.php", "fr", "en"].contains(path)
    }

    // MARK: Série suivie (la page d'un épisode, ou d'un film) : sa carte est dans « Reprendre »

    var isSeries: Bool { !isSite }
    var key: String { Episodes.seriesKey(url) }
    var episode: Int? { Episodes.find(url)?.number }
    /// Épisode lu dans le titre, pour les sites dont l'adresse n'a pas de numéro.
    var titleEpisode: Int? { PageTitle.episode(title) }
    /// Nom de la série seule (« Mon Anime – Épisode 8 » → « Mon Anime »).
    var seriesTitle: String { PageTitle.series(title) }

    /// Même série qu'une vidéo regardée (même adresse de série, même page, ou même nom sur le même site).
    func sameSeries(as r: HistoryItem) -> Bool {
        if key == r.key || url == r.page { return true }
        guard r.isWeb, host == Self.host(r.page ?? "") else { return false }
        return seriesTitle.caseInsensitiveCompare(r.seriesTitle) == .orderedSame
    }

    static func host(_ url: String) -> String {
        var h = URL(string: url)?.host ?? ""
        if h.hasPrefix("www.") { h.removeFirst(4) }
        return h
    }
}

/// Ce que l'appli retient sur le téléphone (favoris, choix, suggestions écartées). Rien ne quitte le téléphone.
@MainActor
final class Library: ObservableObject {
    static let shared = Library()
    private let d = UserDefaults.standard

    @Published private(set) var bookmarks: [Bookmark] = []
    /// Suggestions de « À découvrir » écartées (« Ne plus proposer »).
    @Published private(set) var dismissedStarters: Set<String> = []
    /// Source « Films libres » (désactivée par défaut, comme sur Android).
    @Published var freeFilms: Bool { didSet { d.set(freeFilms, forKey: "free_on") } }
    /// Sources ouvertes PeerTube et Internet Archive (désactivées par défaut).
    @Published var peertube: Bool { didSet { d.set(peertube, forKey: "src_peertube") } }
    @Published var archive: Bool { didSet { d.set(archive, forKey: "src_archive") } }
    /// Services gratuits du pays ajoutés (Arte, Plex…) ; aucun d'office.
    @Published var services: Set<FreeServices.Service> { didSet { d.set(services.map(\.rawValue).sorted(), forKey: "src_services") } }
    /// Les mêmes, dans l'ordre de l'appli.
    var serviceList: [FreeServices.Service] { FreeServices.Service.allCases.filter { services.contains($0) } }
    /// Économie d'énergie : ni flou ni animations de fond.
    @Published var powerSaver: Bool { didSet { d.set(powerSaver, forKey: "power_saver") } }

    /// Une source est active : l'onglet Rechercher apparaît, l'accueil passe en mode « habitué ».
    var anySource: Bool { freeFilms || peertube || archive || !services.isEmpty }
    /// Bloquer les pubs du navigateur (oui par défaut).
    @Published var adblock: Bool { didSet { d.set(adblock, forKey: "adblock") } }
    /// Choix fait site par site (« Bloquer les pubs sur ce site », menu du navigateur) : vrai = bloquer, faux = laisser.
    @Published private(set) var adSites: [String: Bool] = [:]
    /// Secouer le téléphone ouvre l'aide (oui par défaut).
    @Published var shakeHelp: Bool { didSet { d.set(shakeHelp, forKey: "shake_help") } }
    /// Conseils déjà écartés (« Ne plus afficher »).
    @Published private(set) var dismissedTips: Set<String> = []
    /// Ordre de « Mes favoris » sur l'accueil, choisi sur un PC relié (clés de `FavItem`) ; vide : l'ordre d'origine.
    @Published private(set) var favOrder: [String] = []

    init() {
        freeFilms = d.bool(forKey: "free_on")
        peertube = d.bool(forKey: "src_peertube")
        archive = d.bool(forKey: "src_archive")
        services = Set((d.stringArray(forKey: "src_services") ?? []).compactMap(FreeServices.Service.init(rawValue:)))
        powerSaver = d.bool(forKey: "power_saver")
        adblock = d.object(forKey: "adblock") as? Bool ?? true
        shakeHelp = d.object(forKey: "shake_help") as? Bool ?? true
        if let data = d.data(forKey: "bookmarks"), let v = try? JSONDecoder().decode([Bookmark].self, from: data) { bookmarks = v }
        dismissedStarters = Set(d.stringArray(forKey: "dismissed_starters") ?? [])
        dismissedTips = Set(d.stringArray(forKey: "dismissed_tips") ?? [])
        adSites = d.dictionary(forKey: "adblock_sites") as? [String: Bool] ?? [:]
        favOrder = d.stringArray(forKey: "fav_order") ?? []
    }

    // MARK: Pubs site par site

    /// Le nom sous lequel un site est retenu : celui du service gratuit (arte.tv pour www.arte.tv et ses sous-domaines),
    /// sinon l'adresse sans « www. ».
    func adSiteKey(_ host: String) -> String {
        if let s = FreeServices.added(host) { return s.site }
        return host.hasPrefix("www.") ? String(host.dropFirst(4)) : host
    }

    /// Les pubs sont bloquées sur ce site : bloqueur allumé, sauf choix contraire pour ce site ; chez un service gratuit
    /// ajouté aux sources (Arte, Plex…), elles sont laissées tant qu'on ne demande pas à les bloquer.
    func blocksAds(_ host: String?) -> Bool {
        guard adblock else { return false }
        guard let host, !host.isEmpty else { return true }
        if let v = adSites[adSiteKey(host)] { return v }
        return FreeServices.added(host) == nil
    }

    func setBlocksAds(_ host: String, _ on: Bool) {
        let k = adSiteKey(host)
        // Le choix par défaut n'est pas retenu : le site suit de nouveau le réglage général.
        if on == (FreeServices.added(host) == nil) { adSites[k] = nil } else { adSites[k] = on }
        d.set(adSites, forKey: "adblock_sites")
    }

    // MARK: Favoris

    var sites: [Bookmark] { bookmarks.filter(\.isSite) }

    func isBookmarked(_ url: String) -> Bool { bookmarks.contains { $0.url == url } }

    func toggleBookmark(url: String, title: String, image: String?) {
        if isBookmarked(url) { bookmarks.removeAll { $0.url == url } }
        else { bookmarks.insert(Bookmark(title: title.isEmpty ? Bookmark.host(url) : title, url: url, image: image), at: 0) }
        saveBookmarks()
    }

    func remove(_ b: Bookmark) { bookmarks.removeAll { $0.url == b.url }; saveBookmarks() }

    func move(_ b: Bookmark, by delta: Int) {
        guard let i = bookmarks.firstIndex(of: b), bookmarks.indices.contains(i + delta) else { return }
        bookmarks.swapAt(i, i + delta)
        saveBookmarks()
    }

    /// Nom d'un favori (changé sur le PC relié).
    func rename(_ b: Bookmark, _ name: String) {
        let n = name.trimmingCharacters(in: .whitespaces)
        guard !n.isEmpty else { return }
        bookmarks = bookmarks.map { x in var y = x; if y.url == b.url { y.title = n }; return y }
        saveBookmarks()
    }

    /// Le marque-page avance : on regarde un épisode d'une série suivie, son favori pointe alors sur cette page et
    /// remonte en tête. Un favori de site ne bouge jamais ; une série n'avance que vers un épisode de la même série.
    func advanceBookmark(_ url: String, image: String?) {
        let k = Episodes.seriesKey(url)
        guard Episodes.find(url) != nil, let i = bookmarks.firstIndex(where: { $0.isSeries && $0.key == k }) else { return }
        var b = bookmarks[i]
        if b.url != url { b.url = url; b.image = image ?? b.image }
        b.date = Date()
        bookmarks.remove(at: i)
        bookmarks.insert(b, at: 0)
        saveBookmarks()
    }

    func setFavOrder(_ keys: [String]) {
        guard keys != favOrder else { return }
        favOrder = keys
        d.set(keys, forKey: "fav_order")
    }

    private func saveBookmarks() {
        if let data = try? JSONEncoder().encode(bookmarks) { d.set(data, forKey: "bookmarks") }
        AppGroup.publish()
    }

    // MARK: Suggestions et conseils

    func dismissStarter(_ id: String) {
        dismissedStarters.insert(id)
        d.set(Array(dismissedStarters), forKey: "dismissed_starters")
    }

    func dismissTip(_ id: String) {
        dismissedTips.insert(id)
        d.set(Array(dismissedTips), forKey: "dismissed_tips")
    }

    /// Première source ajoutée : vrai une seule fois (la fenêtre « Source ajoutée » ne revient pas).
    func firstSourceAdded() -> Bool {
        if d.bool(forKey: "source_added_shown") { return false }
        d.set(true, forKey: "source_added_shown")
        return true
    }
}
