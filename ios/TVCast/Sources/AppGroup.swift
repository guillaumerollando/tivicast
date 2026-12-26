import Foundation
import SwiftUI
import WidgetKit
import UniformTypeIdentifiers
import TVCastKit

/// Ce que l'appli partage avec l'extension de partage et les widgets (dossier commun du groupe d'applis).
enum AppGroup {
    static let id = "group.com.rollandostudio.universaltvcast"
    static var defaults: UserDefaults? { UserDefaults(suiteName: id) }

    // MARK: Widgets

    /// Une case d'un widget : [id] la retrouve dans l'appli (clé de « Reprendre », adresse de la chaîne ou du site).
    private struct Cell: Codable { let id: String; let title: String; let sub: String; let progress: Double?; let image: String? }
    private struct Feed: Codable { let resume: [Cell]; let channels: [Cell]; let sites: [Cell] }

    @MainActor private static var lastPublish = Date.distantPast
    @MainActor private static var pending: Task<Void, Never>?

    /// Met les widgets à jour. L'avancement s'écrit souvent pendant la lecture : au plus toutes les 30 s, et le dernier
    /// état part toujours (à la fin du délai, ou quand l'appli quitte l'écran).
    @MainActor
    static func publish() {
        guard pending == nil else { return }
        let wait = max(1, 30 - Date().timeIntervalSince(lastPublish))
        pending = Task {
            try? await Task.sleep(nanoseconds: UInt64(wait * 1_000_000_000))
            if Task.isCancelled { return }
            publishNow()
        }
    }

    /// Tout de suite : l'appli quitte l'écran, ou le profil change (les widgets d'un enfant n'ont ni chaînes ni sites).
    @MainActor
    static func publishNow() {
        pending?.cancel()
        pending = nil
        lastPublish = Date()
        let kid = Profiles.shared.kid
        let resume = History.shared.cards.prefix(12).map { r -> Cell in
            let sub = [r.badge, r.host.isEmpty ? nil : r.host].compactMap { $0 }.joined(separator: " · ")
            return Cell(id: r.key, title: r.title, sub: sub, progress: r.progress, image: shared(r.image))
        }
        let channels = kid ? [] : IptvStore.shared.recents.prefix(16).map { c in
            Cell(id: c.url, title: c.name, sub: "", progress: nil, image: c.logo)
        }
        let sites = kid ? [] : Library.shared.sites.prefix(4).map { b in
            Cell(id: b.url, title: b.shortTitle, sub: b.host, progress: nil, image: "https://" + b.host + "/apple-touch-icon.png")
        }
        let feed = Feed(resume: Array(resume), channels: Array(channels), sites: Array(sites))
        let encoder = JSONEncoder()
        encoder.outputFormatting = .sortedKeys
        guard let data = try? encoder.encode(feed), data != defaults?.data(forKey: "widget_feed") else { return }
        defaults?.set(data, forKey: "widget_feed")
        defaults?.removeObject(forKey: "widget_resume")
        WidgetCenter.shared.reloadAllTimelines()
    }

    /// L'image d'une carte, lisible par le widget : une image gardée par l'appli est copiée dans le dossier commun
    /// (« group:nom.jpg ») ; une image du web reste une adresse.
    private static func shared(_ image: String?) -> String? {
        guard let image, let u = URL(string: image), u.isFileURL else { return image }
        let fm = FileManager.default
        guard let root = fm.containerURL(forSecurityApplicationGroupIdentifier: id) else { return nil }
        let dir = root.appendingPathComponent("widget-art", isDirectory: true)
        let out = dir.appendingPathComponent(u.lastPathComponent)
        if !fm.fileExists(atPath: out.path) {
            try? fm.createDirectory(at: dir, withIntermediateDirectories: true)
            guard (try? fm.copyItem(at: u, to: out)) != nil else { return nil }
        }
        return "group:" + u.lastPathComponent
    }

    /// Lien ouvert par l'appli (extension de partage, widgets, Contrechamp) : « universaltvcast://… ».
    @MainActor
    static func handle(_ url: URL, cast: CastController, nav: Nav) {
        guard url.scheme == "universaltvcast" else { return }
        let query = URLComponents(url: url, resolvingAgainstBaseURL: false)?.queryItems ?? []
        switch url.host {
        case "share": takeShare(cast: cast, nav: nav)
        case "photos": nav.pickPhotos = true
        case "resume":
            // Même règle que la carte de l'accueil : la page d'un site est rouverte, son lien vidéo a souvent expiré.
            let key = query.first { $0.name == "key" }?.value
            if let key, let card = History.shared.cards.first(where: { $0.key == key }) { card.open(cast: cast) } else { nav.tab = .home }
        case "channel":
            let u = query.first { $0.name == "url" }?.value
            if !Profiles.shared.kid, let u, let c = IptvStore.shared.recents.first(where: { $0.url == u }) {
                IptvStore.shared.play(c, cast: cast)
            } else { nav.tab = .home }
        case "site":
            if let u = query.first(where: { $0.name == "url" })?.value { nav.browse(u) }
        case "home": nav.tab = .home
        case "title":
            // Contrechamp : « universaltvcast://title/movie/603 » ou « …/show/1396 » (identifiant TMDB). La fiche s'ouvre
            // si le titre est dans la vidéothèque ; sinon on passe à Rechercher.
            let parts = url.pathComponents.filter { $0 != "/" }
            if parts.count >= 2, let id = Int(parts[1]),
               let tile = Videotheque.shared.browse().first(where: { $0.first?.tmdb == id && $0.isSeries == (parts[0] == "show") }) {
                nav.openTitle = LibDetail.of(tile, cast: cast)
            } else {
                nav.tab = nav.tabs.contains(.search) ? .search : .home
            }
        case "open":
            if let u = query.first(where: { $0.name == "url" })?.value { open(u, cast: cast, nav: nav) }
        default: break
        }
    }

    /// Ce que l'extension de partage a laissé (un lien, ou une vidéo copiée dans le dossier commun).
    @MainActor
    static func takeShare(cast: CastController, nav: Nav) {
        guard let d = defaults, let p = d.dictionary(forKey: "pending_share") as? [String: String] else { return }
        d.removeObject(forKey: "pending_share")
        if let f = p["file"] {
            let u = URL(fileURLWithPath: f)
            let mime = UTType(filenameExtension: u.pathExtension)?.preferredMIMEType ?? "video/mp4"
            cast.playNow(MediaItem(url: u.absoluteString, title: p["title"] ?? u.lastPathComponent, filePath: f, mime: mime), toTv: true)
        } else if let u = p["url"] {
            open(u, cast: cast, nav: nav)
        }
    }

    /// Une vidéo (fichier, flux) part sur la télé ; une page web s'ouvre dans le navigateur de l'appli, qui y repère
    /// la vidéo (comme « Caster sur la télé » d'Android).
    @MainActor
    static func open(_ u: String, cast: CastController, nav: Nav) {
        let ext = (URL(string: u)?.pathExtension ?? "").lowercased()
        if ["mp4", "m4v", "mov", "mkv", "webm", "avi", "ts", "m3u8", "mp3", "aac", "m4a"].contains(ext) {
            cast.playNow(MediaItem(url: u, title: Media.titleFromUrl(u)), toTv: true)
        } else {
            nav.browse(u)
        }
    }
}
