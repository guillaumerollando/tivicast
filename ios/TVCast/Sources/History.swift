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
        items = UserDefaults.standard.data(forKey: key).flatMap { try? JSONDecoder().decode([HistoryItem].self, from: $0) } ?? []
    }

    func started(url: String, title: String, headers: [String: String], image: String?, page: String? = nil) {
        var it = items.first { $0.url == url } ?? HistoryItem(url: url, title: title, headers: headers, image: image, position: 0, duration: 0, date: Date())
        it.title = title
        it.headers = headers
        it.image = image ?? it.image
        it.page = page ?? it.page
        it.date = Date()
        items.removeAll { $0.url == url }
        items.insert(it, at: 0)
        if items.count > 30 { items.removeLast(items.count - 30) }
        save()
    }

    /// Position atteinte (appelée régulièrement pendant la lecture, et à l'arrêt).
    func progress(url: String, position: Double, duration: Double) {
        guard let i = items.firstIndex(where: { $0.url == url }), position > 5 else { return }
        items[i].position = position
        if duration > 0 { items[i].duration = duration }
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

    /// À reprendre : commencées, pas finies (moins de 95 %).
    var resumable: [HistoryItem] { items.filter { $0.position > 30 && ($0.duration == 0 || $0.progress < 0.95) } }

    private func save() {
        if let d = try? JSONEncoder().encode(items) { UserDefaults.standard.set(d, forKey: key) }
        AppGroup.publishResume()
    }
}
