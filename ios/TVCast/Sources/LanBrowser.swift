import Foundation
import TVCastKit

/// Serveurs multimédias (DLNA) vus par l'appli : le moteur les trouve et les parcourt ; ici, leurs dossiers deviennent
/// des [LanFile], et la recherche par titre (action « Search » de l'UPnP) est ajoutée (`lan/MediaServers.kt`).
enum LanDlna {
    /// Le serveur prêt à parcourir (adresse de commande connue) ; lève une erreur s'il ne répond pas.
    static func resolve(_ d: LanDevice) async throws -> MediaServer {
        if let s = d.server { return s }
        if let loc = d.location, let s = try? await MediaServers.describe(loc) { return s }
        if let s = await MediaServers.probe(d.host, port: d.port > 0 ? d.port : nil) { return s }
        throw LanSmb.Failure.unreachable
    }

    /// Retrouve un serveur déjà connu ; nil s'il ne répond pas.
    static func find(_ s: LanStore.Saved) async -> LanDevice? {
        guard let server = try? await resolve(s.device) else { return nil }
        return LanDevice.of(server)
    }

    static func browse(_ d: LanDevice, _ objectId: String) async throws -> [LanFile] {
        let s = try await resolve(d)
        let dev = d.server == nil ? LanDevice.of(s) : d
        return try await MediaServers.browse(s, objectId: objectId).map { file($0, dev) }
    }

    static func file(_ e: LanEntry, _ d: LanDevice) -> LanFile {
        let kind: LanFile.Kind
        switch e.kind {
        case .folder: kind = .other
        case .video: kind = .video
        case .audio: kind = .audio
        case .photo: kind = .photo
        }
        return LanFile(name: e.name, folder: e.kind == .folder, ref: e.ref, kind: kind, mime: e.mime, size: nil,
                       duration: e.duration, thumb: e.thumb, device: d, date: e.date)
    }

    /// Les vidéos dont le titre contient [query], cherchées par le serveur lui-même ; nil s'il ne sait pas chercher.
    static func search(_ d: LanDevice, _ query: String) async -> [LanFile]? {
        guard let s = try? await resolve(d) else { return nil }
        let q = query.replacingOccurrences(of: "\\", with: "").replacingOccurrences(of: "\"", with: "")
        func ask(_ cls: String) async -> [LanFile]? {
            let args: [(String, String)] = [
                ("ContainerID", "0"),
                ("SearchCriteria", "upnp:class derivedfrom \"\(cls)\" and dc:title contains \"\(q)\""),
                ("Filter", "*"), ("StartingIndex", "0"), ("RequestedCount", "60"), ("SortCriteria", ""),
            ]
            guard let r = try? await Http.request(s.controlUrl, method: "POST", headers: [
                "Content-Type": "text/xml; charset=\"utf-8\"",
                "SOAPACTION": "\"\(s.controlType)#Search\"",
            ], body: Upnp.soapBody(type: s.controlType, action: "Search", args: args), timeout: 15), r.code < 400,
                  let result = Upnp.tag(r.text, "Result") else { return nil }
            return MediaServers.parseDidl(Upnp.unescape(result)).map { file($0, LanDevice.of(s)) }
        }
        guard let videos = await ask("object.item.videoItem")?.filter({ $0.kind == .video }) else { return nil }
        // Affiches posées à côté (« Film.jpg ») : une seconde recherche, parmi les images, au même nom.
        let images = Dictionary((await ask("object.item.imageItem") ?? []).map { ($0.base, $0.ref) }, uniquingKeysWith: { a, _ in a })
        return videos.map { v in
            var x = v
            if x.thumb == nil { x.thumb = images[v.base] }
            return x
        }
    }
}

/// Parcourir un appareil du réseau et lancer ses vidéos (`lan/LanBrowser.kt`) : contenu d'un dossier, appareil retenu
/// une fois ouvert, liste de lecture d'un dossier (titres « Série S01E02 », reprise, épisode suivant).
enum LanBrowser {
    /// Adresse de lecture d'une vidéo (celle que l'historique et « vu » retiennent).
    static func playUrl(_ e: LanFile) -> String {
        guard let d = e.device else { return e.ref }
        if d.kind == .pc { return PcLink.url(d.host, ref: e.ref) }
        guard d.kind == .share else { return e.ref }
        return LanSmb.url(d, ref: e.ref)
    }

    /// Image d'un fichier voisin (affiche) : smb:// pour un partage, http pour un serveur multimédia.
    static func imageUrl(_ e: LanFile) -> String? {
        guard let d = e.device, d.kind != .pc else { return nil }
        if d.kind == .share { return LanSmb.url(d, ref: e.ref) }
        return e.thumb ?? (e.ref.hasPrefix("http") ? e.ref : nil)
    }

    /// Le contenu d'un dossier ([ref] nil : la racine, les partages d'un ordinateur). Les photos sont écartées, sauf à
    /// côté de vidéos (ce sont alors leurs affiches) — pour un serveur multimédia. Ouvert à la racine : l'appareil est
    /// retenu. Lève [LanSmb.Failure.needLogin] s'il faut un identifiant.
    static func list(_ d: LanDevice, _ ref: String?) async throws -> [LanFile] {
        let out: [LanFile]
        if d.kind == .mediaServer { out = keepPosters(try await LanDlna.browse(d, ref ?? "0")) }
        // Ordinateur avec Tivicast : déjà retenu à la liaison (`PcLink.link`).
        else if d.kind == .pc { return try await PcLink.shared.list(d, ref ?? "") }
        else if let ref { out = try await LanSmb.list(d, ref) }
        else { out = try await LanSmb.shares(d) }
        if ref == nil {
            await MainActor.run {
                let store = LanStore.shared
                if store.find(d.kind, d.host, d.port) == nil {
                    store.save(LanStore.Saved(kind: d.kind, name: d.name, host: d.host, port: d.port, location: d.location, share: d.share))
                }
            }
        }
        return out
    }

    /// Le contenu d'un sous-dossier tel quel (les saisons d'une série) ; vide s'il ne répond pas.
    static func children(_ folder: LanFile) async -> [LanFile] {
        guard let d = folder.device else { return [] }
        if d.kind == .mediaServer { return (try? await LanDlna.browse(d, folder.ref)) ?? [] }
        if d.kind == .pc { return (try? await PcLink.shared.list(d, folder.ref)) ?? [] }
        return (try? await LanSmb.list(d, folder.ref)) ?? []
    }

    /// Photos écartées, sauf à côté de vidéos : ce sont alors leurs affiches (« Film.jpg », « Film-poster.jpg », « poster.jpg »).
    static func keepPosters(_ all: [LanFile]) -> [LanFile] {
        let videos = Set(all.filter { $0.kind == .video }.map(\.base))
        return all.filter { e in
            if e.folder || e.kind != .photo { return true }
            let b = e.base
            return !videos.isEmpty && (videos.contains(b) || videos.contains { b.hasPrefix($0 + "-") } || ["poster", "folder", "cover"].contains(b))
        }
    }

    /// Le titre affiché : « Série – Titre de l'épisode », « Série S01E02 », ou le titre du film.
    static func titleOf(_ i: Catalog.Info) -> String {
        if i.isEpisode, let t = i.episodeTitle { return "\(i.title) – \(t)" }
        if i.isEpisode { return String(format: "%@ S%02dE%02d", i.title, i.season ?? 0, i.episode ?? 0) }
        return i.title
    }

    /// Les vidéos du dossier dans l'ordre, chacune reprise où on en était, avec l'adresse de la suivante d'un épisode à
    /// l'autre (pas entre deux films).
    @MainActor
    static func medias(_ entries: [LanFile], infos: [String: Catalog.Info]) -> [LanMedia] {
        let order = entries.filter { $0.kind == .video }
        return order.enumerated().map { n, v in
            media(v, next: n + 1 < order.count ? order[n + 1] : nil, info: infos[v.name] ?? Catalog.parse(v.name))
        }
    }

    @MainActor
    static func media(_ v: LanFile, next: LanFile?, info i: Catalog.Info) -> LanMedia {
        let u = playUrl(v)
        return LanMedia(url: u, title: titleOf(i), mime: v.mime ?? Lan.mimeOf(v.name), fileName: v.name,
                        poster: i.poster ?? v.thumb, backdrop: i.still ?? i.backdrop, logo: i.logo,
                        season: i.season, episode: i.episode, nextUrl: i.isEpisode ? next.map(playUrl) : nil,
                        startSec: LanStore.shared.resumeAt(u))
    }

    /// Lancer la vidéo [from] du dossier : toutes ses vidéos sont retenues pour « Épisode suivant » et « Reprendre ».
    @MainActor
    static func playlist(_ entries: [LanFile], device: LanDevice, infos: [String: Catalog.Info], from: LanFile) -> (list: [LanMedia], start: Int) {
        let list = medias(entries, infos: infos)
        list.forEach { LanStore.shared.remember($0, device: device) }
        if let at = list.firstIndex(where: { $0.url == playUrl(from) }) { return (list, at) }
        let one = media(from, next: nil, info: infos[from.name] ?? Catalog.parse(from.name))
        LanStore.shared.remember(one, device: device)
        return ([one], 0)
    }

    /// Les photos d'un dossier copiées sur le téléphone (dans le cache), pour le diaporama : à partir de [from],
    /// 60 au plus.
    static func photoFiles(_ photos: [LanFile], from: LanFile) async -> [String] {
        let i = photos.firstIndex(of: from) ?? 0
        let ordered = Array((Array(photos[i...]) + Array(photos[..<i])).prefix(60))
        let dir = FileManager.default.temporaryDirectory.appendingPathComponent("lan-photos", isDirectory: true)
        try? FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
        var out: [String] = []
        for (n, p) in ordered.enumerated() {
            let data: Data?
            if p.device?.kind == .share { data = try? await LanSmb.readSmall(LanBrowser.playUrl(p), max: 40 * 1024 * 1024) }
            else { data = try? await Http.fetch(p.ref, timeout: 15).body }
            guard let data, !data.isEmpty else { continue }
            let f = dir.appendingPathComponent("\(n)-\(abs(p.ref.hashValue)).\(Lan.ext(p.name).isEmpty ? "jpg" : Lan.ext(p.name))")
            if (try? data.write(to: f)) != nil { out.append(f.path) }
        }
        return out
    }
}

/// Lecture d'un fichier partagé (smb://) : le téléphone le lit par morceaux et le relaie en HTTP, avec les plages
/// d'octets (la télé peut avancer). Le contrôleur de lecture appelle [relayUrl] au moment d'envoyer la vidéo.
enum LanPlayback {
    static func isSmb(_ url: String) -> Bool { url.hasPrefix("smb://") }

    /// Vidéo d'un ordinateur avec Tivicast (« tivicast-pc:// ») : la télé et le téléphone la prennent directement sur le
    /// PC, par un lien temporaire demandé au moment de lire.
    static func isPc(_ url: String) -> Bool { PcLink.owns(url) }

    /// L'adresse à donner au lecteur ou à la télé : relais du téléphone pour un partage, lien du PC pour Tivicast sur
    /// l'ordinateur ; nil pour une adresse à lire telle quelle.
    static func resolved(_ url: String, mime: String? = nil, host: String? = nil) async throws -> String? {
        if isPc(url) { return try await PcLink.shared.link(url).url }
        if isSmb(url) { return try await relayUrl(url, mime: mime, host: host) }
        return nil
    }

    /// Inscrit le fichier sur le relais ; renvoie l'adresse complète (« http://192.168.1.23:38211/p/ab12cd34/Dune.mkv »).
    /// [host] : « 127.0.0.1 » pour une lecture sur le téléphone, nil pour la télé (adresse Wi-Fi du téléphone).
    /// À appeler après `RelayServer.shared.reset()`, qui oublierait l'inscription.
    static func relayUrl(_ url: String, mime: String? = nil, host: String? = nil) async throws -> String {
        let p = try await LanSmb.provider(url)
        let name = (URLComponents(string: url)?.path).map { ($0 as NSString).lastPathComponent } ?? "video"
        let relay = RelayServer.shared
        try? relay.start()
        let path = relay.registerProvider(p, name: name, mime: mime ?? Lan.mimeOf(name))
        return relay.baseUrl(host: host) + path
    }
}
