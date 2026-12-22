import Foundation
import SwiftUI

/// Sources ouvertes qu'on ajoute d'un toucher (écran « Sources »), comme `OpenSources` d'Android : des catalogues
/// publics, sans clé ni compte, et légaux :
/// - PeerTube : vidéos libres, par le moteur Sepia Search (Framasoft, instances modérées) ;
/// - Internet Archive : seulement ses collections tenues, sous licence domaine public ou Creative Commons.
enum OpenSources {
    enum Source: String { case peertube, archive }

    /// Un résultat : de quoi l'afficher, et de quoi le lancer (adresse trouvée au toucher).
    struct Hit: Identifiable {
        let id: String
        let title: String
        let image: String?
        let sub: String?
        var wide: Bool
        /// L'image manque : la carte écrit le titre.
        var caption = false
        /// Les services gratuits où le voir (leur site s'ouvre) ; vide : la vidéo se lance directement par [open].
        var places: [Place] = []
        /// Codes des genres (ceux de TMDB : « Comedy », « Animation »…), pour les rangées de l'accueil ; vide : inconnu.
        var genres: [String] = []
        var series = false
        let open: () async -> MediaItem?
    }

    /// Un service où voir le film, et l'adresse à ouvrir (cherchée au toucher ; nil : plus gratuit).
    struct Place: Identifiable {
        let service: FreeServices.Service
        let url: () async -> String?
        var id: String { service.rawValue }
    }

    struct Row: Identifiable {
        let title: String
        let hits: [Hit]
        var id: String { title }
    }

    private static let unsafe = try! NSRegularExpression(pattern: "(?i)\\b(sex|nude|nudi|naked|erotic|porn|xxx|nazi|nymph)")
    static func isUnsafe(_ s: String) -> Bool {
        unsafe.firstMatch(in: s, range: NSRange(s.startIndex..., in: s)) != nil
    }

    private static func json(_ url: String) async throws -> [String: Any] {
        guard let u = URL(string: url) else { return [:] }
        var r = URLRequest(url: u, timeoutInterval: 12)
        r.setValue("UniversalTVCast-iOS", forHTTPHeaderField: "User-Agent")
        let (data, _) = try await URLSession.shared.data(for: r)
        return (try JSONSerialization.jsonObject(with: data)) as? [String: Any] ?? [:]
    }

    static func enc(_ s: String) -> String {
        s.addingPercentEncoding(withAllowedCharacters: .alphanumerics) ?? s
    }

    // MARK: PeerTube

    static func peertube(_ query: String) async -> [Hit] {
        // Licence libre obligatoire, et pas la catégorie « Films » (là se glissent les films sans droits).
        let licences = (1...7).map { "&licenceOneOf=\($0)" }.joined()
        let base = "https://sepiasearch.org/api/v1/search/videos?search=\(enc(query))&count=40&nsfw=false&isLive=false\(licences)"
        let lang = Locale.current.language.languageCode?.identifier ?? "en"
        var data = (try? await json("\(base)&languageOneOf=\(lang)&languageOneOf=_unknown"))?["data"] as? [[String: Any]] ?? []
        if data.count < 6 { data = (try? await json(base))?["data"] as? [[String: Any]] ?? [] }
        return data.compactMap { v in
            if (v["category"] as? [String: Any])?["id"] as? Int == 2 { return nil }
            let name = (v["name"] as? String ?? "").trimmingCharacters(in: .whitespaces)
            let uuid = v["uuid"] as? String ?? ""
            guard let host = (v["account"] as? [String: Any])?["host"] as? String, !host.isEmpty,
                  !name.isEmpty, !uuid.isEmpty, !isUnsafe(name) else { return nil }
            let channel = (v["channel"] as? [String: Any])?["displayName"] as? String
            let dur = (v["duration"] as? Int).flatMap { $0 > 0 ? String(format: "%d:%02d", $0 / 60, $0 % 60) : nil }
            let thumb = (v["thumbnailUrl"] as? String).flatMap { $0.isEmpty ? nil : $0 }
            let page = v["url"] as? String
            return Hit(id: "pt:\(uuid)", title: name, image: thumb, sub: [channel, dur].compactMap { $0 }.joined(separator: " · "), wide: true) {
                await peertubeMedia(host: host, uuid: uuid, name: name, thumb: thumb, page: page)
            }
        }
    }

    /// L'adresse de la vidéo chez son instance : la liste HLS (toutes qualités), sinon le meilleur fichier.
    private static func peertubeMedia(host: String, uuid: String, name: String, thumb: String?, page: String?) async -> MediaItem? {
        guard let v = try? await json("https://\(host)/api/v1/videos/\(uuid)") else { return nil }
        let hls = ((v["streamingPlaylists"] as? [[String: Any]])?.first?["playlistUrl"] as? String).flatMap { $0.isEmpty ? nil : $0 }
        let file = (v["files"] as? [[String: Any]])?.max { a, b in
            ((a["resolution"] as? [String: Any])?["id"] as? Int ?? 0) < ((b["resolution"] as? [String: Any])?["id"] as? Int ?? 0)
        }?["fileUrl"] as? String
        guard let src = hls ?? file else { return nil }
        return MediaItem(url: src, title: name, image: thumb, mime: hls != nil ? "application/vnd.apple.mpegurl" : nil, pageUrl: page)
    }

    private static func peertubeChannel(host: String, path: String) async -> [Hit] {
        let data = (try? await json("https://\(host)\(path)"))?["data"] as? [[String: Any]] ?? []
        return data.compactMap { v in
            guard let uuid = v["uuid"] as? String, !uuid.isEmpty else { return nil }
            let name = (v["name"] as? String ?? "").trimmingCharacters(in: .whitespaces)
            let thumb = (v["thumbnailPath"] as? String).flatMap { $0.hasPrefix("/") ? "https://\(host)\($0)" : nil }
            return Hit(id: "pt:\(uuid)", title: name, image: thumb, sub: nil, wide: true) {
                await peertubeMedia(host: host, uuid: uuid, name: name, thumb: thumb, page: "https://\(host)/w/\(uuid)")
            }
        }
    }

    // MARK: Internet Archive

    private static let archiveScope = "mediatype:movies AND collection:(feature_films OR short_films OR prelinger OR silent_films OR " +
        "classic_cartoons OR animationandcartoons) AND (licenseurl:*publicdomain* OR licenseurl:*creativecommons* OR " +
        "collection:(prelinger OR silent_films OR classic_cartoons))"

    static func archive(_ query: String) async -> [Hit] {
        let clean = query.replacingOccurrences(of: "[():\"]", with: " ", options: .regularExpression)
        return await archiveSearch("title:(\(clean)) AND \(archiveScope)", rows: 30)
    }

    private static func archiveCollection(_ c: String) async -> [Hit] {
        await archiveSearch("collection:\(c) AND mediatype:movies AND (licenseurl:*publicdomain* OR licenseurl:*creativecommons*)", rows: 24)
    }

    private static func archiveSearch(_ q: String, rows: Int) async -> [Hit] {
        let url = "https://archive.org/advancedsearch.php?q=\(enc(q))&fl[]=identifier&fl[]=title&fl[]=year&sort[]=downloads+desc&rows=\(rows)&output=json"
        let docs = ((try? await json(url))?["response"] as? [String: Any])?["docs"] as? [[String: Any]] ?? []
        return docs.compactMap { d in
            guard let id = d["identifier"] as? String, !id.isEmpty else { return nil }
            let title = ((d["title"] as? [String])?.first ?? d["title"] as? String ?? "").trimmingCharacters(in: .whitespaces)
            guard !title.isEmpty, !isUnsafe(title) else { return nil }
            let yearRaw = d["year"].map { "\($0)" }.map { String($0.prefix(4)) }
            let year = yearRaw.flatMap { $0.allSatisfy(\.isNumber) ? $0 : nil }
            let full = title + (year.map { " (\($0))" } ?? "")
            return Hit(id: "ia:\(id)", title: title, image: "https://archive.org/services/img/\(id)", sub: year, wide: false) {
                await archiveMedia(id: id, title: full)
            }
        }
    }

    /// La vidéo MP4 la plus légère qui reste correcte (h.264, sinon 512 kb/s).
    private static func archiveMedia(id: String, title: String) async -> MediaItem? {
        guard let files = (try? await json("https://archive.org/metadata/\(id)"))?["files"] as? [[String: Any]] else { return nil }
        let mp4 = files.filter { ($0["name"] as? String ?? "").lowercased().hasSuffix(".mp4") }
        func rank(_ f: [String: Any]) -> Int {
            let fmt = (f["format"] as? String ?? "").lowercased()
            return fmt.contains("h.264") && !fmt.contains("hd") ? 0 : fmt.contains("512kb") ? 1 : 2
        }
        guard let best = mp4.min(by: { rank($0) < rank($1) }), let name = best["name"] as? String else { return nil }
        let path = name.split(separator: "/").map { $0.addingPercentEncoding(withAllowedCharacters: .urlPathAllowed) ?? String($0) }.joined(separator: "/")
        return MediaItem(url: "https://archive.org/download/\(id)/\(path)", title: title, image: "https://archive.org/services/img/\(id)",
                         pageUrl: "https://archive.org/details/\(id)")
    }

    // MARK: Catalogue (tuiles de l'accueil et de Rechercher)

    nonisolated(unsafe) private static var cache: [String: (Date, [Hit])] = [:]
    private static let lock = NSLock()
    private static func cached(_ key: String) -> [Hit]? {
        lock.withLock { cache[key].flatMap { Date().timeIntervalSince($0.0) < 6 * 3600 ? $0.1 : nil } }
    }
    private static func keep(_ key: String, _ hits: [Hit]) { lock.withLock { cache[key] = (Date(), hits) } }

    /// Une collection gardée 6 h (injoignable : rien, et on redemandera).
    private static func load(_ key: String, _ fetch: () async -> [Hit]) async -> [Hit] {
        if let c = cached(key) { return c }
        let hits = await fetch()
        if !hits.isEmpty { keep(key, hits) }
        return hits
    }

    /// Les films de Blender (chaîne « Blender Open Movies » de video.blender.org), sans les making-of ni les
    /// bandes-annonces : ils vont dans « Animation ».
    static func blenderMovies() async -> [Hit] {
        await load("pt-blender-movies") {
            await peertubeChannel(host: "video.blender.org", path: "/api/v1/video-channels/blender_open_movies/videos?sort=-publishedAt&count=40")
                .filter { h in
                    let n = h.title.lowercased()
                    return !n.contains("making of") && !n.contains("teaser") && !n.contains("trailer") && !n.contains("showcase")
                }
                .map { var h = $0; h.genres = ["Animation"]; return h }
        }
    }

    /// Les collections d'Internet Archive : dessins animés (« Animation »), longs métrages, muets et films Prelinger
    /// (genre inconnu : rangée « Domaine public »).
    static func archiveCatalog() async -> [Hit] {
        async let cartoons = load("ia-cartoons") { await archiveCollection("classic_cartoons").map { var h = $0; h.genres = ["Animation"]; return h } }
        async let feature = load("ia-feature") { await archiveCollection("feature_films") }
        async let silent = load("ia-silent") { await archiveCollection("silent_films") }
        async let prelinger = load("ia-prelinger") { await archiveCollection("prelinger") }
        var seen = Set<String>()
        return (await cartoons + feature + silent + prelinger).filter { seen.insert($0.id).inserted }
    }
}

/// Repère de la source en haut à droite d'une affiche (Arte, Plex, Libre, PeerTube…) ; rien sur mes vidéos.
struct SourceMark: View {
    let text: String
    var body: some View {
        Text(text).font(AppFont.labelSmall).foregroundStyle(.white).lineLimit(1)
            .padding(.horizontal, 6).padding(.vertical, 3)
            .background(.black.opacity(0.7), in: RoundedRectangle(cornerRadius: 6))
            .padding(5)
            .accessibilityHidden(true)
    }
}

/// Carte d'une vidéo d'une source ouverte (vignette 16:9 ou affiche 2:3) : un toucher cherche l'adresse et lance.
struct HitCard: View {
    @EnvironmentObject var cast: CastController
    let hit: OpenSources.Hit
    /// Repère de la source (en haut à droite de l'image) ; nil : aucun.
    var mark: String?
    /// Dans une grille (Rechercher) : l'affiche prend la largeur de la colonne.
    var fill = false
    @State private var busy = false
    @State private var failed = false
    @State private var choose = false
    /// Le service qui ne montre plus ce film gratuitement (message).
    @State private var gone: String?

    /// Service gratuit : son site s'ouvre dans le navigateur de l'appli, d'où la vidéo part sur la télé.
    @MainActor private func visit(_ p: OpenSources.Place) {
        busy = true
        Task {
            if let u = await p.url() { Nav.shared.browse(u) } else { gone = p.service.name }
            busy = false
        }
    }

    var body: some View {
        let w: CGFloat = hit.wide ? 200 : 112
        Button {
            guard !busy else { return }
            if hit.places.count > 1 { choose = true; return }
            if let p = hit.places.first { visit(p); return }
            busy = true
            Task {
                if let m = await hit.open() { cast.playNow(m) } else { failed = true }
                busy = false
            }
        } label: {
            VStack(alignment: .leading, spacing: 4) {
                ZStack {
                    RemoteImage(url: hit.image)
                    if busy { Color.black.opacity(0.55); ProgressView().tint(.white) }
                }
                .frame(width: fill ? nil : w, height: fill ? nil : (hit.wide ? w * 9 / 16 : w * 3 / 2))
                .frame(maxWidth: fill ? .infinity : nil)
                .aspectRatio(fill ? (hit.wide ? 16.0 / 9.0 : 2.0 / 3.0) : nil, contentMode: .fit)
                .clipShape(RoundedRectangle(cornerRadius: Radius.tile))
                .overlay(alignment: .topTrailing) { if let mark { SourceMark(text: mark) } }
                if hit.wide || hit.caption {
                    Text(hit.title).font(AppFont.labelMedium).foregroundStyle(Palette.onSurface).lineLimit(2)
                        .multilineTextAlignment(.leading)
                }
            }
            .frame(width: fill ? nil : w, alignment: .leading)
            .frame(maxWidth: fill ? .infinity : nil, alignment: .leading)
        }
        .buttonStyle(PressStyle())
        .accessibilityLabel(hit.title)
        .alert(tr("search_unavailable"), isPresented: $failed) { Button(tr("action_close")) {} }
        .alert(tr("no_longer_free", gone ?? ""), isPresented: Binding(get: { gone != nil }, set: { if !$0 { gone = nil } })) {
            Button(tr("action_close")) {}
        }
        .confirmationDialog(tr("where_to_watch"), isPresented: $choose, titleVisibility: .visible) {
            ForEach(hit.places) { p in Button(p.service.name) { visit(p) } }
        }
    }
}
