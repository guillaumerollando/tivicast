import Foundation

/// Un serveur multimédia du réseau (NAS, box, Plex, Jellyfin, Kodi, Windows…).
public struct MediaServer: Sendable, Hashable, Identifiable, Codable {
    public var name: String
    public var udn: String
    public var controlUrl: String
    public var controlType: String
    public var model: String?
    public var location: String
    public var id: String { udn }
}

/// Un dossier ou un fichier d'un serveur.
public struct LanEntry: Sendable, Hashable, Identifiable {
    public enum Kind: String, Sendable { case folder, video, audio, photo }
    public let name: String
    public let kind: Kind
    /// Identifiant du dossier (à parcourir), ou adresse du fichier.
    public let ref: String
    public let mime: String?
    public let duration: Double?
    public let thumb: String?
    /// Date du fichier (`dc:date`), pour « ajoutés récemment » et l'ordre des genres.
    public var date: Date? = nil
    public var id: String { kind.rawValue + ref }
}

/// Serveurs multimédias DLNA / UPnP : recherche, parcours des dossiers. Même logique que `lan/MediaServers.kt`.
/// La télé lit ensuite leurs vidéos directement chez eux.
public enum MediaServers {
    static let targets = ["urn:schemas-upnp-org:device:MediaServer:1", "urn:schemas-upnp-org:service:ContentDirectory:1"]
    public static let ports = [8200, 9000, 50001, 32469, 8096, 1400, 49152, 49153, 2869, 5001, 8080]
    static let paths = ["/rootDesc.xml", "/description.xml", "/DeviceDescription.xml", "/dms/device.xml",
                        "/dlna/description.xml", "/desc.xml", "/upnp/desc.xml", "/MediaServer/desc.xml"]

    public static func parseDescription(_ xml: String, finalUrl: String) -> MediaServer? {
        let base = Upnp.tag(xml, "URLBase").flatMap { $0.isEmpty ? nil : $0 } ?? finalUrl
        for s in Upnp.tags(xml, "service") {
            guard let type = Upnp.tag(s, "serviceType"), type.contains(":ContentDirectory:"),
                  let ctrl = Upnp.tag(s, "controlURL") else { continue }
            let host = Http.host(finalUrl)
            let name = Upnp.unescape(Upnp.tag(xml, "friendlyName") ?? "")
            let model = [Upnp.tag(xml, "manufacturer"), Upnp.tag(xml, "modelName")].compactMap { $0.map(Upnp.unescape) }
            return MediaServer(name: name.isEmpty ? host : name, udn: Upnp.tag(xml, "UDN") ?? finalUrl,
                               controlUrl: Http.resolve(base, ctrl), controlType: type,
                               model: model.isEmpty ? nil : Array(NSOrderedSet(array: model)).map { "\($0)" }.joined(separator: " "),
                               location: finalUrl)
        }
        return nil
    }

    public static func describe(_ location: String) async throws -> MediaServer? {
        let f = try await Http.fetch(location, timeout: 3)
        return parseDescription(f.text, finalUrl: f.finalUrl)
    }

    /// Cherche les serveurs pendant [timeout] secondes (recherche SSDP, puis ports habituels des adresses données).
    public static func discover(timeout: TimeInterval = 4, multicast: Bool = true, hosts: [String]? = nil,
                                onFound: @escaping @Sendable (MediaServer) -> Void) async {
        let state = DiscoveryState()
        let myIp = LocalNet.localIPv4()
        let sweep = hosts ?? myIp.map { ip -> [String] in
            let prefix = ip.split(separator: ".").dropLast().joined(separator: ".")
            return (1...254).map { "\(prefix).\($0)" }.filter { $0 != ip }
        } ?? []
        @Sendable func tryLocation(_ loc: String) async {
            guard await state.firstLocation(loc), let s = try? await describe(loc) else { return }
            if await state.firstUdn(s.udn) { onFound(s) }
        }
        await withTaskGroup(of: Void.self) { group in
            group.addTask {
                let replies = await Task.detached { () -> [(String, String)] in
                    Discovery.ssdpSearch(hosts: sweep, multicast: multicast, timeout: min(timeout, 4), targets: targets)
                }.value
                await withTaskGroup(of: Void.self) { g in
                    for (text, _) in replies {
                        if let loc = Upnp.location(text) { g.addTask { await tryLocation(loc) } }
                    }
                }
            }
            // Sondage direct seulement pour une liste d'adresses donnée (ajout à la main, essais) : tout le réseau
            // sur onze ports serait trop long.
            if hosts != nil {
                for h in sweep {
                    group.addTask {
                        if let s = await probe(h) { if await state.firstUdn(s.udn) { onFound(s) } }
                    }
                }
            }
        }
    }

    /// Cherche un serveur à une adresse (ajout à la main).
    public static func probe(_ host: String, port: Int? = nil) async -> MediaServer? {
        for p in port.map({ [$0] }) ?? ports where LocalNet.portOpen(host, p, timeoutMs: 600) {
            for path in paths {
                if let s = try? await describe("http://\(host):\(p)\(path)") { return s }
            }
        }
        return nil
    }

    /// Contenu d'un dossier (« 0 » : la racine) : dossiers d'abord, puis fichiers, par ordre naturel des noms.
    public static func browse(_ s: MediaServer, objectId: String = "0") async throws -> [LanEntry] {
        var out: [LanEntry] = []
        var start = 0
        while out.count < 5000 {
            let resp = try await Dlna.soap(s.controlUrl, s.controlType, "Browse", [
                ("ObjectID", objectId), ("BrowseFlag", "BrowseDirectChildren"), ("Filter", "*"),
                ("StartingIndex", String(start)), ("RequestedCount", "500"), ("SortCriteria", ""),
            ], timeout: 15)
            guard let result = Upnp.tag(resp, "Result") else { break }
            let page = parseDidl(Upnp.unescape(result))
            out += page
            let returned = Int(Upnp.tag(resp, "NumberReturned") ?? "") ?? page.count
            let total = Int(Upnp.tag(resp, "TotalMatches") ?? "") ?? 0
            start += returned
            if returned == 0 || start >= total { break }
        }
        return out.sorted { a, b in
            if (a.kind == .folder) != (b.kind == .folder) { return a.kind == .folder }
            return a.name.localizedStandardCompare(b.name) == .orderedAscending
        }
    }

    /// « 2024-05-17 » ou « 2024-05-17T10:00:00 » : le jour seulement, comme Android.
    static func isoDate(_ s: String) -> Date? {
        let f = DateFormatter()
        f.locale = Locale(identifier: "en_US_POSIX"); f.timeZone = .current; f.dateFormat = "yyyy-MM-dd"
        return f.date(from: String(s.prefix(10)))
    }

    public static func parseDidl(_ didl: String) -> [LanEntry] {
        var out: [LanEntry] = []
        for c in Upnp.elements(didl, "container") {
            guard let title = Upnp.tag(c.inner, "title").map(Upnp.unescape), let id = c.attrs["id"] else { continue }
            out.append(LanEntry(name: title, kind: .folder, ref: id, mime: nil, duration: nil,
                                thumb: Upnp.tag(c.inner, "albumArtURI").map(Upnp.unescape)))
        }
        for it in Upnp.elements(didl, "item") {
            guard let title = Upnp.tag(it.inner, "title").map(Upnp.unescape) else { continue }
            var best: (attrs: [String: String], inner: String)?
            var mime: String?
            var thumb = Upnp.tag(it.inner, "albumArtURI").map(Upnp.unescape)
            for r in Upnp.elements(it.inner, "res") {
                let url = Upnp.unescape(r.inner)
                guard url.hasPrefix("http") else { continue }
                let parts = (r.attrs["protocolInfo"] ?? "").split(separator: ":", omittingEmptySubsequences: false)
                guard parts.count > 2 else { continue }
                let m = parts[2].lowercased()
                // La version d'origine d'abord (la première) ; une miniature d'image ne remplace pas une vidéo.
                if best == nil || (mime?.hasPrefix("image/") == true && !m.hasPrefix("image/")) {
                    if let old = best, thumb == nil, mime?.hasPrefix("image/") == true { thumb = Upnp.unescape(old.inner) }
                    best = r; mime = m
                }
                else if thumb == nil && m.hasPrefix("image/") { thumb = url }
            }
            guard let b = best else { continue }
            let cls = Upnp.tag(it.inner, "class") ?? ""
            let kind: LanEntry.Kind?
            if mime?.hasPrefix("video/") == true || cls.contains("videoItem") { kind = .video }
            else if mime?.hasPrefix("audio/") == true || cls.contains("audioItem") { kind = .audio }
            else if mime?.hasPrefix("image/") == true || cls.contains("imageItem") { kind = .photo }
            else { kind = nil }
            guard let kind else { continue }
            out.append(LanEntry(name: title, kind: kind, ref: Upnp.unescape(b.inner), mime: mime,
                                duration: b.attrs["duration"].map(Dlna.parseHms).flatMap { $0 > 0 ? $0 : nil }, thumb: thumb,
                                date: Upnp.tag(it.inner, "date").flatMap(isoDate)))
        }
        return out
    }
}
