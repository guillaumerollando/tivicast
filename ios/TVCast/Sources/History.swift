import Foundation
import SwiftUI

/// Une vidéo regardée : de quoi la relancer là où on s'était arrêté (« Reprendre »).
struct HistoryItem: Codable, Identifiable, Hashable {
    var url: String
    var title: String
    var headers: [String: String]
    var image: String?
    var position: Double
    var duration: Double
    var date: Date
    /// Page d'où vient la vidéo d'un site (sa clé commune avec un PC relié : l'adresse de la vidéo ne dure pas).
    var page: String?
    /// Saison et épisode d'un fichier reconnu ; pour un site, l'épisode est lu dans l'adresse de la page.
    var season: Int?
    var episode: Int?
    /// Page de l'épisode suivant, repérée sur le site (quand l'adresse ne dit pas le numéro).
    var nextUrl: String?
    /// Nom du fichier (vidéo du réseau) et type de la vidéo.
    var file: String?
    var mime: String?
    var id: String { url }

    /// La clé commune avec un PC relié d'une carte qui n'a pas d'autre relevé (`PcShare.shareKey` d'Android) : la page
    /// d'une vidéo de site, ou un lien direct qui se lit sans en-têtes ni serveur du téléphone. nil : rien que le PC
    /// puisse rouvrir (les vidéos du réseau et du PC ont leur propre relevé, voir `LanStore.watched`).
    var shareKey: String? {
        if let page, page.hasPrefix("http") { return page }
        guard headers.isEmpty, url.hasPrefix("http://") || url.hasPrefix("https://"),
              let h = URL(string: url)?.host?.lowercased().trimmingCharacters(in: CharacterSet(charactersIn: "[]")) else { return nil }
        if h == "localhost" || h.hasSuffix(".localhost") || h.hasPrefix("127.") || h == "::1" || h == "0.0.0.0" { return nil }
        return url
    }

    var progress: Double { duration > 0 ? min(1, position / duration) : 0 }

    // MARK: Série, épisode, reprise (`Recent` d'Android)

    /// Page d'un site (pas un fichier, ni un lien direct).
    var isWeb: Bool { page?.hasPrefix("http") == true }

    /// Fini, ou presque (le générique) : la règle commune.
    var finished: Bool { ResumeRule.finished(position, duration, done: false) }

    /// Où reprendre (quelques secondes avant l'arrêt), ou 0.
    var resumeAt: Double { ResumeRule.at(position, duration, finished: finished) }

    private var urlEpisode: Int? { isWeb ? Episodes.find(page ?? "")?.number : nil }
    private var titleEpisode: Int? { isWeb ? PageTitle.episode(title) : nil }

    /// Épisode où l'on en est (pour la pastille), s'il est connu.
    var episodeNumber: Int? { episode ?? urlEpisode ?? titleEpisode }

    /// Titre de la série seule (« Mon Anime » plutôt que « Mon Anime – Épisode 5 »).
    var seriesTitle: String {
        if season != nil, let file { return FileName.parse(file).title }
        return episodeNumber != nil ? PageTitle.series(title) : title
    }

    /// Page d'accueil d'un site (une vidéo d'aperçu, pas quelque chose qu'on reprend).
    var isHomePage: Bool { isWeb && Bookmark.isHome(page ?? "") }

    /// Une seule entrée par série : l'adresse de la page sans le numéro d'épisode, ou le nom de la série et sa saison.
    var key: String {
        if let page, isWeb {
            // L'adresse ne dit pas l'épisode (un identifiant par vidéo) : la série, d'après le titre.
            if urlEpisode == nil && titleEpisode != nil {
                return "t:" + Bookmark.host(page) + "|" + PageTitle.series(title).lowercased()
            }
            return Episodes.seriesKey(page)
        }
        if let season, let file { return "f:" + FileName.parse(file).title.lowercased() + "#" + String(season) }
        return url
    }

    /// Autre épisode de la même série : même site, même nom de série, et un numéro d'épisode des deux côtés.
    func sameSeries(as o: HistoryItem) -> Bool {
        guard isWeb, o.isWeb, episodeNumber != nil, o.episodeNumber != nil else { return false }
        guard Bookmark.host(page ?? "") == Bookmark.host(o.page ?? "") else { return false }
        let a = seriesTitle.trimmingCharacters(in: .whitespaces), b = o.seriesTitle.trimmingCharacters(in: .whitespaces)
        return !a.isEmpty && a.caseInsensitiveCompare(b) == .orderedSame
    }
}

/// Historique local (rien ne quitte le téléphone), 30 vidéos au plus, la plus récente d'abord.
@MainActor
final class History: ObservableObject {
    static let shared = History()
    @Published private(set) var items: [HistoryItem] = []
    /// Chaque profil a son « Reprendre ».
    private var key: String { Profiles.shared.key("history") }

    init() {
        load()
        Profiles.shared.onSwitch { [weak self] in self?.load() }
    }

    private func load() {
        let kept = UserDefaults.standard.data(forKey: key).flatMap { try? JSONDecoder().decode([HistoryItem].self, from: $0) } ?? []
        // Les images tirées des vidéos sont retrouvées là où elles sont aujourd'hui (voir `RecentArt.current`).
        items = kept.map { x in
            var y = x
            y.image = RecentArt.current(x.image)
            return y
        }
    }

    func started(url: String, title: String, headers: [String: String], image: String?, page: String? = nil) {
        var it = items.first { $0.url == url } ?? HistoryItem(url: url, title: title, headers: headers, image: image, position: 0, duration: 0, date: Date())
        it.title = title
        it.headers = headers
        it.image = image ?? it.image
        it.page = page ?? it.page
        it.date = Date()
        // Vidéo du réseau : saison, épisode et fichier, pour ne garder qu'une carte par série.
        if let lan = LanStore.shared.mediaFor(url) {
            it.season = lan.season
            it.episode = lan.episode
            it.file = lan.fileName
            it.mime = lan.mime
        }
        // Même série : le nouvel épisode remplace l'ancien (et garde son image si celui-ci n'en a pas).
        let fresh = it
        let old = items.filter { $0.url == url || $0.key == fresh.key || $0.sameSeries(as: fresh) }
        if it.image == nil { it.image = old.lazy.compactMap(\.image).first }
        // Même page avec une adresse renouvelée : on garde où l'on en était tant que la lecture n'a pas avancé.
        if it.position == 0, let p = old.first(where: { $0.key == fresh.key && $0.season == fresh.season && $0.episodeNumber == fresh.episodeNumber && !$0.finished }) {
            it.position = p.position
            it.duration = p.duration
        }
        let gone = Set(old.map(\.url)).union([url])
        items.removeAll { gone.contains($0.url) }
        items.insert(it, at: 0)
        if let page = it.page, it.isWeb { Library.shared.advanceBookmark(page, image: it.image) }
        if items.count > 30 { items.removeLast(items.count - 30) }
        save()
    }

    /// Position atteinte (appelée régulièrement pendant la lecture, et à l'arrêt).
    func progress(url: String, position: Double, duration: Double) {
        guard let i = items.firstIndex(where: { $0.url == url }), position > 5 else { return }
        items[i].position = position
        if duration > 0 { items[i].duration = duration }
        ReviewPrompt.watched(url, position: position, duration: duration, finished: items[i].finished)
        save()
    }

    /// La page de l'épisode suivant, repérée sur le site : gardée avec la carte de cette page.
    func setNext(page: String, _ next: String) {
        guard page.hasPrefix("http"), next.hasPrefix("http"),
              let i = items.firstIndex(where: { $0.page == page }), items[i].nextUrl != next else { return }
        items[i].nextUrl = next
        save()
    }

    /// Où reprendre la vidéo de cette page (l'adresse de la vidéo change d'une fois à l'autre), ou 0.
    func resumeAt(page: String) -> Double {
        guard let it = items.first(where: { $0.page == page }), it.duration > 60 else { return 0 }
        return it.resumeAt
    }

    /// Retire de « Reprendre » toute la série (et son favori, sinon elle y reviendrait) : « Série terminée ».
    func remove(_ card: ResumeItem) {
        let all = items.filter { it in
            it.key == card.key || it.url == card.recent?.url || (card.recent.map { it.sameSeries(as: $0) } ?? false)
        }
        if !all.isEmpty { LanStore.shared.removed(all.map { $0.shareKey ?? $0.url }) }
        let gone = Set(all.map(\.url))
        items.removeAll { gone.contains($0.url) }
        if let b = card.bookmark { Library.shared.remove(b) }
        save()
    }

    /// Retire une carte. Le retrait est noté (daté) pour le PC relié, qui la retire aussi ; [tell] faux : il vient de lui.
    func remove(_ url: String, tell: Bool = true) {
        if tell, let it = items.first(where: { $0.url == url }) { LanStore.shared.removed([it.shareKey ?? it.url]) }
        items.removeAll { $0.url == url }
        save()
    }

    /// « Effacer l'historique de lecture ».
    func clear() {
        LanStore.shared.removed(items.map { $0.shareKey ?? $0.url })
        items = []
        save()
    }

    /// L'image d'une carte : [onlyIfMissing] pour une carte qui n'en a pas (ou l'image vide « …null » de TMDB).
    func setImage(_ url: String, _ image: String, onlyIfMissing: Bool) {
        guard let i = items.firstIndex(where: { $0.url == url }) else { return }
        if onlyIfMissing, let old = items[i].image, !old.hasSuffix("null") { return }
        guard items[i].image != image else { return }
        items[i].image = image
        save()
    }

    /// Une vidéo commencée sur le PC relié : sa carte avance (ou arrive) ici, à sa date.
    func merge(url: String, title: String, image: String?, page: String?, position: Double, duration: Double, date: Date) {
        let old = items.first { $0.url == url }
        if let old, old.date >= date { return }  // plus récent ici
        var it = old ?? HistoryItem(url: url, title: title, headers: [:], image: image, position: 0, duration: 0, date: date, page: page)
        if it.title.isEmpty { it.title = title }
        if it.image == nil { it.image = image }
        it.position = position
        if duration > 0 { it.duration = duration }
        it.date = date
        items.removeAll { $0.url == url }
        items.append(it)
        items.sort { $0.date > $1.date }
        if items.count > 30 { items.removeLast(items.count - 30) }
        save()
    }

    /// Les cartes « Reprendre » du profil, sans les directs (rangée « Chaînes ») ni, pour un enfant, les pages de sites.
    var cards: [ResumeItem] {
        let live = Set(IptvStore.shared.recents.map(\.url))
        let all = ResumeItem.list(items.filter { !live.contains($0.url) }, Library.shared.bookmarks)
        return KidFilter.resume(all, kid: Profiles.shared.kid)
    }

    /// Les vidéos de ces cartes (pour leur trouver une image).
    var resumable: [HistoryItem] { cards.compactMap(\.recent) }

    private func save() {
        if let d = try? JSONEncoder().encode(items) { UserDefaults.standard.set(d, forKey: key) }
        AppGroup.publish()
    }
}

/// Une carte « Reprendre » (`ResumeItem` d'Android) : une série (ou un film) avec l'épisode où l'on en est. Réunit
/// l'historique (une entrée par série) et les séries en favori, qui y restent même sans avoir été regardées récemment.
struct ResumeItem: Identifiable {
    var key: String
    var title: String
    var image: String?
    var host: String
    var season: Int?
    var episode: Int?
    var date: Date
    var recent: HistoryItem?
    var bookmark: Bookmark?
    /// La page à rouvrir (vidéo d'un site : son lien a souvent expiré) ; nil : la vidéo se relance directement.
    var openUrl: String?
    /// Avancement (0 à 1) si la vidéo est commencée et pas finie.
    var progress: Double?
    var id: String { key }

    /// « S1 · Ép. 3 », « Ép. 3 », ou rien.
    var badge: String? {
        guard let episode else { return nil }
        if let season { return tr("resume_season_episode", season, episode) }
        return tr("bookmark_episode", episode)
    }

    /// Reprend la vidéo : la page d'un site est rouverte pour y retrouver la vidéo (son lien a souvent expiré) ; un fichier
    /// ou un lien direct repart là où l'on s'était arrêté.
    @MainActor
    func open(cast: CastController) {
        let nav = Nav.shared
        if let page = openUrl {
            nav.pageResume = Nav.PageResume(page: page, at: History.shared.resumeAt(page: page))
            return
        }
        guard let r = recent else { return }
        if Presence.shared.hides(url: r.url) {
            PcLink.shared.say(tr("net_unreachable", LanStore.shared.deviceName(r.url)))
            return
        }
        // Vidéo du réseau : avec son fichier, sa saison et son épisode (sous-titres, épisode suivant).
        if let m = LanStore.shared.mediaFor(r.url) {
            var item = m.item
            item.startAt = r.resumeAt
            if item.image == nil { item.image = r.image }
            cast.playNow(item)
            return
        }
        cast.playNow(MediaItem(url: r.url, title: r.title, headers: r.headers, image: r.image, season: r.season, episode: r.episode,
                               mime: r.mime, pageUrl: r.page, startAt: r.resumeAt))
    }

    static func list(_ recents: [HistoryItem], _ bookmarks: [Bookmark]) -> [ResumeItem] {
        let series = bookmarks.filter(\.isSeries)
        // Une seule carte par série : l'épisode regardé en dernier (l'historique va du plus récent au plus ancien).
        var latest: [HistoryItem] = []
        var keys = Set<String>()
        for r in recents {
            if keys.contains(r.key) || latest.contains(where: { $0.sameSeries(as: r) }) { continue }
            keys.insert(r.key)
            latest.append(r)
        }
        var out: [ResumeItem] = latest.compactMap { r in card(r, series.first { $0.sameSeries(as: r) }) }
        for b in series where !recents.contains(where: { b.sameSeries(as: $0) }) {
            out.append(ResumeItem(key: b.key, title: b.seriesTitle, image: b.image, host: b.host, episode: b.episode ?? b.titleEpisode,
                                  date: b.date, bookmark: b, openUrl: b.url))
        }
        // Deux favoris de la même série : une seule carte.
        var seen = Set<String>()
        return out.sorted { $0.date > $1.date }.filter { seen.insert($0.key).inserted }
    }

    private static func card(_ r: HistoryItem, _ b: Bookmark?) -> ResumeItem? {
        // Page de site sans épisode : on la garde (film, vidéo à identifiant), sauf l'accueil d'un site et les vidéos
        // courtes (bande-annonce, aperçu), dont le titre ne dirait rien.
        if r.isWeb && r.episodeNumber == nil && b == nil {
            if r.isHomePage || (r.duration >= 1 && r.duration <= 600) { return nil }
        }
        var ep = r.episodeNumber
        var open: String? = r.isWeb ? r.page : nil
        if r.finished {
            // Épisode fini : on propose le suivant ; un film (ou un épisode sans suite connue) fini disparaît.
            let cur: Episodes.Ep? = r.isWeb ? Episodes.find(r.page ?? "") : nil
            if let next = r.nextUrl {
                // Le lien repéré sur la page (fiable) avant celui déduit de l'adresse.
                ep = cur.map { $0.number + 1 }
                open = next
            } else if let cur, !cur.next.isEmpty {
                ep = cur.number + 1
                open = cur.next
            } else if b == nil && ep == nil {
                return nil
            }
        }
        // Le favori a pu avancer plus loin (épisode ouvert sans être casté) : on reprend au plus loin.
        let marked: Int = b.flatMap { $0.episode ?? $0.titleEpisode } ?? 0
        let ahead = b != nil && marked > (ep ?? 0)
        let host = Bookmark.host(r.page ?? r.url)
        let local = host == "127.0.0.1" || host == "localhost"
        let started = r.duration > 0 && r.position >= ResumeRule.min && !r.finished
        return ResumeItem(key: r.key, title: b?.seriesTitle ?? r.seriesTitle, image: r.image ?? b?.image, host: local ? "" : host,
                          season: r.season, episode: ahead ? marked : ep, date: max(r.date, b?.date ?? .distantPast),
                          recent: r, bookmark: b, openUrl: ahead ? b?.url : open, progress: started && !ahead ? r.progress : nil)
    }
}
