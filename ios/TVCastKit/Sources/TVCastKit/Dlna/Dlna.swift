import Foundation

/// Une télé (ou tout lecteur DLNA / UPnP « MediaRenderer ») trouvée sur le réseau.
public struct Renderer: Sendable, Hashable, Identifiable, Codable {
    public var name: String
    public var udn: String
    public var avUrl: String
    public var avType: String
    public var rcUrl: String?
    public var rcType: String?
    public var cmUrl: String?
    public var cmType: String?
    public var manufacturer: String?
    public var model: String?
    public var location: String
    /// La télé a répondu à la recherche (elle est allumée, pas seulement en veille réseau).
    public var awake: Bool = true

    public var id: String { udn }
    public var host: String { Http.host(location.isEmpty ? avUrl : location) }

    public init(name: String, udn: String, avUrl: String, avType: String, rcUrl: String? = nil, rcType: String? = nil,
                cmUrl: String? = nil, cmType: String? = nil, manufacturer: String? = nil, model: String? = nil,
                location: String = "", awake: Bool = true) {
        self.name = name; self.udn = udn; self.avUrl = avUrl; self.avType = avType
        self.rcUrl = rcUrl; self.rcType = rcType; self.cmUrl = cmUrl; self.cmType = cmType
        self.manufacturer = manufacturer; self.model = model; self.location = location; self.awake = awake
    }
}

public enum TvError: Error, Sendable, CustomStringConvertible {
    /// La télé a répondu par une erreur UPnP (« 701 · Transition not available »).
    case upnp(String)
    /// La télé ne répond pas (occupée, en train de redémarrer ou éteinte).
    case busy
    case noVolumeControl

    public var description: String {
        switch self {
        case .upnp(let d): return d
        case .busy: return "busy"
        case .noVolumeControl: return "no volume control"
        }
    }
}

/// Pilotage d'une télé DLNA (AVTransport, RenderingControl, ConnectionManager). Même logique que `dlna/Dlna.kt`.
public enum Dlna {
    /// Ports et chemins habituels des récepteurs DLNA, pour les télés qui ne répondent pas à la recherche SSDP.
    public static let probePorts = [49152, 49153, 49154, 49155, 9197, 2869, 8080, 1400, 7676, 55000]
    static let descPaths = [
        "/description.xml", "/dmr.xml", "/DeviceDescription.xml", "/rootDesc.xml", "/dmr/description.xml",
        "/MediaRenderer/desc.xml", "/upnp/desc/aios_device/aios_device.xml", "/dd.xml", "/xml/device_description.xml",
    ]

    /// Message SSDP (annonce ou réponse) qui parle de lecture vidéo.
    static func isRendererMessage(_ text: String) -> Bool {
        for h in ["NT", "ST", "USN"] {
            if let v = Upnp.header(text, h), v.range(of: "MediaRenderer", options: .caseInsensitive) != nil ||
                v.range(of: "AVTransport", options: .caseInsensitive) != nil ||
                v.range(of: "RenderingControl", options: .caseInsensitive) != nil { return true }
        }
        return false
    }

    /// Lit la description d'un appareil ; nil si ce n'est pas un lecteur (pas d'AVTransport).
    public static func describe(_ location: String) async throws -> Renderer? {
        let f = try await Http.fetch(location, timeout: 3)
        return parseDescription(f.text, finalUrl: f.finalUrl)
    }

    public static func parseDescription(_ xml: String, finalUrl: String) -> Renderer? {
        guard xml.range(of: "<root", options: .caseInsensitive) != nil || xml.contains("AVTransport") else { return nil }
        let base = Upnp.tag(xml, "URLBase").flatMap { $0.isEmpty ? nil : $0 } ?? finalUrl
        var av: (String, String)?, rc: (String, String)?, cm: (String, String)?
        for s in Upnp.tags(xml, "service") {
            guard let type = Upnp.tag(s, "serviceType"), let ctrl = Upnp.tag(s, "controlURL") else { continue }
            let abs = Http.resolve(base, ctrl)
            if type.contains(":AVTransport:") && av == nil { av = (abs, type) }
            if type.contains(":RenderingControl:") && rc == nil { rc = (abs, type) }
            if type.contains(":ConnectionManager:") && cm == nil { cm = (abs, type) }
        }
        guard let avp = av else { return nil }
        let host = Http.host(finalUrl)
        // « 55OLED760/12(192.168.1.20) » → « 55OLED760/12 »
        var name = Upnp.unescape(Upnp.tag(xml, "friendlyName") ?? "")
        let suffix = "(\(host))"
        if name.hasSuffix(suffix) { name = String(name.dropLast(suffix.count)).trimmingCharacters(in: .whitespaces) }
        if name.isEmpty { name = host }
        return Renderer(
            name: name, udn: Upnp.tag(xml, "UDN") ?? finalUrl, avUrl: avp.0, avType: avp.1,
            rcUrl: rc?.0, rcType: rc?.1, cmUrl: cm?.0, cmType: cm?.1,
            manufacturer: Upnp.tag(xml, "manufacturer").map(Upnp.unescape), model: Upnp.tag(xml, "modelName").map(Upnp.unescape),
            location: finalUrl
        )
    }

    /// Cherche une télé à une adresse IP précise (ajout manuel).
    public static func probe(_ host: String) async -> Renderer? {
        for port in probePorts where LocalNet.portOpen(host, port, timeoutMs: 800) {
            for path in descPaths {
                if let r = try? await describe("http://\(host):\(port)\(path)") { return r }
            }
        }
        return nil
    }

    /// Service Google Cast ouvert sur cette adresse (port 8008) : la télé est allumée (les Philips Titan OS, qui
    /// ignorent la recherche SSDP, n'ouvrent ce service qu'allumées). Même test que `Dlna.castServiceUp` d'Android.
    public static func castServiceUp(_ host: String) async -> Bool {
        guard let r = try? await Http.request("http://\(host):8008/setup/eureka_info", timeout: 1.5) else { return false }
        return r.code == 200
    }

    /// La télé est-elle vraiment allumée ? En train de lire, ou service Google Cast ouvert (`probeAwake` d'Android).
    public static func probeAwake(_ r: Renderer) async -> Bool {
        if let st = try? await transportState(r), st == "PLAYING" || st == "PAUSED_PLAYBACK" { return true }
        return await castServiceUp(r.host)
    }

    // MARK: - Commandes

    /// Une seule commande à la fois : le serveur UPnP des télés (libupnp) sature vite.
    private static let gate = SoapGate()

    static func soap(_ url: String, _ type: String, _ action: String, _ args: [(String, String)], timeout: TimeInterval = 8) async throws -> String {
        try await gate.run {
            let r: HttpResult
            do {
                r = try await Http.request(url, method: "POST", headers: [
                    "Content-Type": "text/xml; charset=\"utf-8\"",
                    "SOAPACTION": "\"\(type)#\(action)\"",
                ], body: Upnp.soapBody(type: type, action: action, args: args), timeout: timeout)
            } catch {
                throw TvError.busy
            }
            if r.code >= 400 {
                let parts = [Upnp.tag(r.text, "errorCode") ?? String(r.code), Upnp.tag(r.text, "errorDescription")].compactMap { $0 }
                throw TvError.upnp(parts.joined(separator: " · "))
            }
            return r.text
        }
    }

    private static func av(_ r: Renderer, _ action: String, _ args: [(String, String)] = [], quick: Bool = false) async throws -> String {
        // La télé interroge la vidéo (HEAD) avant de répondre à ces commandes.
        let slow = !quick && ["SetAVTransportURI", "Play", "Seek"].contains(action)
        return try await soap(r.avUrl, r.avType, action, [("InstanceID", "0")] + args, timeout: slow ? 25 : 7)
    }

    private static func rc(_ r: Renderer, _ action: String, _ args: [(String, String)] = []) async throws -> String {
        guard let url = r.rcUrl, let type = r.rcType else { throw TvError.noVolumeControl }
        return try await soap(url, type, action, [("InstanceID", "0")] + args)
    }

    public static func setUri(_ r: Renderer, url: String, meta: String, quick: Bool = false) async throws {
        _ = try await av(r, "SetAVTransportURI", [("CurrentURI", url), ("CurrentURIMetaData", meta)], quick: quick)
    }

    public static func play(_ r: Renderer, quick: Bool = false) async throws { _ = try await av(r, "Play", [("Speed", "1")], quick: quick) }
    public static func pause(_ r: Renderer) async throws { _ = try await av(r, "Pause") }
    public static func stop(_ r: Renderer) async throws { _ = try await av(r, "Stop") }
    public static func seek(_ r: Renderer, seconds: Double) async throws {
        _ = try await av(r, "Seek", [("Unit", "REL_TIME"), ("Target", hms(seconds))])
    }

    /// Position et durée en secondes (0 si la télé ne sait pas).
    public static func position(_ r: Renderer) async throws -> (Double, Double) {
        let x = try await av(r, "GetPositionInfo")
        return (parseHms(Upnp.tag(x, "RelTime")), parseHms(Upnp.tag(x, "TrackDuration")))
    }

    public static func transportState(_ r: Renderer) async throws -> String? {
        Upnp.tag(try await av(r, "GetTransportInfo"), "CurrentTransportState")
    }

    public static func volume(_ r: Renderer) async throws -> Int {
        Int(Upnp.tag(try await rc(r, "GetVolume", [("Channel", "Master")]), "CurrentVolume") ?? "") ?? 0
    }

    public static func setVolume(_ r: Renderer, _ v: Int) async throws {
        _ = try await rc(r, "SetVolume", [("Channel", "Master"), ("DesiredVolume", String(max(0, min(100, v))))])
    }

    /// Types MIME que la télé déclare savoir lire (ConnectionManager / GetProtocolInfo).
    public static func sinkMimes(_ r: Renderer) async throws -> [String] {
        guard let url = r.cmUrl, let type = r.cmType else { return [] }
        let x = try await soap(url, type, "GetProtocolInfo", [])
        guard let sink = Upnp.tag(x, "Sink") else { return [] }
        return parseSinks(Upnp.unescape(sink))
    }

    static func parseSinks(_ sink: String) -> [String] {
        var out: [String] = []
        for item in sink.split(separator: ",") {
            let parts = item.split(separator: ":", omittingEmptySubsequences: false)
            guard parts.count > 2 else { continue }
            let m = parts[2].trimmingCharacters(in: .whitespaces)
            if !m.isEmpty && m != "*" && !out.contains(m) { out.append(m) }
        }
        return out
    }

    static let aliases: [[String]] = [
        ["video/mp2t", "video/mpeg", "video/MP2T", "video/x-mpegts", "video/vnd.dlna.mpeg-tts"],
        ["video/x-matroska", "video/x-mkv", "video/mkv"],
        ["video/x-msvideo", "video/avi", "video/x-avi"],
        ["audio/mp4", "audio/x-m4a", "audio/m4a"],
        ["audio/wav", "audio/x-wav", "audio/wave"],
        ["application/vnd.apple.mpegurl", "application/x-mpegURL", "application/x-mpegurl", "audio/mpegurl", "audio/x-mpegurl"],
    ]

    /// Choisit, parmi les noms équivalents d'un format, celui que la télé déclare accepter.
    public static func adaptMime(_ mime: String, sinks: [String]) -> String {
        func eq(_ a: String, _ b: String) -> Bool { a.caseInsensitiveCompare(b) == .orderedSame }
        if sinks.isEmpty || sinks.contains(where: { eq($0, mime) }) { return mime }
        guard let group = aliases.first(where: { $0.contains { eq($0, mime) } }) else { return mime }
        return group.first { a in sinks.contains { eq($0, a) } } ?? mime
    }

    public static func hms(_ sec: Double) -> String {
        let s = max(0, Int(sec))
        return String(format: "%d:%02d:%02d", s / 3600, (s / 60) % 60, s % 60)
    }

    public static func parseHms(_ t: String?) -> Double {
        guard let t, !t.isEmpty else { return 0 }
        let p = t.trimmingCharacters(in: .whitespaces).split(separator: ":")
        guard p.count == 3, let h = Double(p[0]), let m = Double(p[1]), let s = Double(p[2]) else { return 0 }
        return h * 3600 + m * 60 + s
    }

    /// Métadonnées DIDL-Lite (titre, type, sous-titres au format reconnu par la plupart des télés).
    public static func didl(title: String, url: String, mime: String, subtitleUrl: String? = nil, seekable: Bool = true,
                            artUrl: String? = nil, durationSec: Double = 0) -> String {
        let esc = Upnp.esc
        let op = seekable ? "01" : "00"
        let info = mime.hasPrefix("image/")
            ? "http-get:*:image/jpeg:DLNA.ORG_PN=JPEG_LRG;DLNA.ORG_OP=00;DLNA.ORG_FLAGS=00900000000000000000000000000000"
            : "http-get:*:\(mime):DLNA.ORG_OP=\(op);DLNA.ORG_CI=0;DLNA.ORG_FLAGS=01700000000000000000000000000000"
        let cls = mime.hasPrefix("audio/") ? "object.item.audioItem.musicTrack"
            : mime.hasPrefix("image/") ? "object.item.imageItem.photo" : "object.item.videoItem"
        var s = "<DIDL-Lite xmlns=\"urn:schemas-upnp-org:metadata-1-0/DIDL-Lite/\" "
        s += "xmlns:dc=\"http://purl.org/dc/elements/1.1/\" "
        s += "xmlns:upnp=\"urn:schemas-upnp-org:metadata-1-0/upnp/\" "
        s += "xmlns:dlna=\"urn:schemas-dlna-org:metadata-1-0/\" "
        s += "xmlns:sec=\"http://www.sec.co.kr/\">"
        s += "<item id=\"tvcast\" parentID=\"0\" restricted=\"1\">"
        s += "<dc:title>\(esc(title))</dc:title>"
        s += "<upnp:class>\(cls)</upnp:class>"
        s += "<dc:creator>Tivicast</dc:creator>"
        if let artUrl { s += "<upnp:albumArtURI dlna:profileID=\"JPEG_SM\">\(esc(artUrl))</upnp:albumArtURI>" }
        s += "<res protocolInfo=\"\(esc(info))\""
        if durationSec > 0 { s += " duration=\"\(hms(durationSec)).000\"" }
        s += ">\(esc(url))</res>"
        if let subtitleUrl {
            let e = esc(subtitleUrl)
            s += "<res protocolInfo=\"http-get:*:text/srt:*\">\(e)</res>"
            s += "<sec:CaptionInfoEx sec:type=\"srt\">\(e)</sec:CaptionInfoEx>"
            s += "<sec:CaptionInfo sec:type=\"srt\">\(e)</sec:CaptionInfo>"
        }
        s += "</item></DIDL-Lite>"
        return s
    }
}

/// File d'attente : une commande SOAP à la fois.
actor SoapGate {
    private var busy = false
    private var waiters: [CheckedContinuation<Void, Never>] = []

    func run<T>(_ body: () async throws -> T) async throws -> T {
        while busy { await withCheckedContinuation { waiters.append($0) } }
        busy = true
        defer {
            busy = false
            if !waiters.isEmpty { waiters.removeFirst().resume() }
        }
        return try await body()
    }
}
