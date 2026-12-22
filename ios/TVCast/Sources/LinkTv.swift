import Foundation
import Network
import UIKit
import TVCastKit

/// Une télé qui a l'appli Tivicast (Android TV / Google TV), vue sur le Wi-Fi par Bonjour.
struct LinkTvFound: Identifiable, Equatable {
    /// Identifiant de l'appli de la télé (attribut « id » de l'annonce, `TvLink.id` d'Android).
    let id: String
    let name: String
    let endpoint: NWEndpoint
}

/// Une télé reliée : sa clé commune est dans le trousseau (compte « tvlink:<id> »), jamais dans les réglages.
struct LinkedTv: Identifiable, Codable, Equatable {
    let id: String
    var name: String
}

/// « Relier une télé » côté iPhone (équivalent de `link/PhoneLink.kt` d'Android) : trouve les télés qui ont l'appli,
/// s'y relie par le code à 4 chiffres qu'elles affichent, garde les télés reliées et celle choisie, puis leur envoie
/// des vidéos et les pilote. La télé lit alors la vidéo elle-même : l'iPhone n'a pas à rester éveillé (sauf pour un
/// fichier du téléphone ou d'un partage SMB, qu'il sert par son relais). Rien ne passe par Internet.
///
/// Pas de recopie des réglages (`Snapshot.kt` d'Android) : les données de l'iPhone n'ont pas le même format.
@MainActor
final class PhoneLink: ObservableObject {
    static let shared = PhoneLink()

    enum PairResult { case ok, wrongCode, closed, unreachable }

    enum SendError: Error {
        /// Aucune télé reliée choisie.
        case noTv
        /// La télé n'est pas en vue sur le Wi-Fi (éteinte, autre réseau) et ne répond pas à sa dernière adresse.
        case unreachable
        /// La télé ne nous connaît plus : à relier de nouveau (elle est retirée des télés reliées).
        case forgotten
        /// Réponse « ok: false » de la télé.
        case refused
    }

    /// Télés avec l'appli en vue sur le Wi-Fi (reliées ou non).
    @Published private(set) var found: [LinkTvFound] = []
    @Published private(set) var linked: [LinkedTv] = []
    /// Télé reliée choisie comme destination des vidéos (nil : les télés habituelles, DLNA / Google Cast).
    @Published private(set) var selectedId: String?
    /// Recherche Bonjour en cours.
    @Published private(set) var discovering = false

    private let store = UserDefaults.standard
    private var keys: [String: Data] = [:]
    private var browser: NWBrowser?
    /// Dernière adresse où chaque télé a répondu (« hôte|port ») : essayée si Bonjour ne la voit pas.
    private var lastHosts: [String: String] { didSet { store.set(lastHosts, forKey: "link_hosts") } }

    /// Identifiant de ce téléphone auprès des télés (comme `PhoneLink.id`).
    let phoneId: String

    private init() {
        let d = UserDefaults.standard
        if let s = d.string(forKey: "link_id") { phoneId = s } else {
            let s = LinkWire.randomId()
            d.set(s, forKey: "link_id")
            phoneId = s
        }
        lastHosts = d.dictionary(forKey: "link_hosts") as? [String: String] ?? [:]
        let saved = d.data(forKey: "link_tvs").flatMap { try? JSONDecoder().decode([LinkedTv].self, from: $0) } ?? []
        // Une télé sans clé dans le trousseau (sauvegarde remise sur un autre iPhone) n'est plus reliée.
        for tv in saved {
            if let k = Keychain.get("tvlink:" + tv.id).flatMap({ LinkWire.unb64($0) }), k.count == 32 { keys[tv.id] = k }
        }
        linked = saved.filter { keys[$0.id] != nil }
        if let s = d.string(forKey: "link_selected"), linked.contains(where: { $0.id == s }) { selectedId = s }
        // Une télé reliée doit être retrouvée sur le Wi-Fi pour lui envoyer des vidéos : recherche dès le départ.
        if !linked.isEmpty { discover(true) }
    }

    // MARK: - Télés reliées

    var selected: LinkedTv? { linked.first { $0.id == selectedId } }

    /// En vue sur le Wi-Fi en ce moment.
    func isVisible(_ id: String) -> Bool { found.contains { $0.id == id } }

    /// Choisit la télé reliée où partiront les vidéos (nil : retour aux télés habituelles).
    func select(_ id: String?) {
        selectedId = id.flatMap { i in linked.contains { $0.id == i } ? i : nil }
        store.set(selectedId, forKey: "link_selected")
    }

    func forget(_ id: String) {
        Keychain.remove("tvlink:" + id)
        keys[id] = nil
        lastHosts[id] = nil
        save(linked.filter { $0.id != id })
        if selectedId == id { select(nil) }
    }

    private func save(_ l: [LinkedTv]) {
        linked = l
        if let d = try? JSONEncoder().encode(l) { store.set(d, forKey: "link_tvs") }
    }

    // MARK: - Recherche (Bonjour « _tvcastlink._tcp », attribut « id »)

    /// Recherche des télés avec l'appli : à l'écran de liaison, et tant qu'une télé est reliée.
    func discover(_ on: Bool) {
        if !on {
            // Une télé reliée doit rester en vue pour les envois : on ne coupe que s'il n'y en a aucune.
            guard linked.isEmpty else { return }
            browser?.cancel()
            browser = nil
            discovering = false
            return
        }
        if browser != nil { return }
        let b = NWBrowser(for: .bonjourWithTXTRecord(type: LinkWire.service, domain: nil), using: .tcp)
        b.browseResultsChangedHandler = { [weak self] results, _ in
            MainActor.assumeIsolated { self?.update(results) }
        }
        b.stateUpdateHandler = { [weak self, weak b] state in
            MainActor.assumeIsolated {
                guard let self else { return }
                switch state {
                case .ready: self.discovering = true
                case .failed, .cancelled:
                    self.discovering = false
                    if let b, self.browser === b { self.browser = nil }
                default: break
                }
            }
        }
        browser = b
        b.start(queue: .main)
    }

    /// Relance la recherche (retour au premier plan, changement de Wi-Fi).
    func rediscover() {
        browser?.cancel()
        browser = nil
        discover(true)
    }

    private func update(_ results: Set<NWBrowser.Result>) {
        var next: [LinkTvFound] = []
        for r in results {
            guard case .service(let name, _, _, _) = r.endpoint, case .bonjour(let txt) = r.metadata,
                  let id = txt["id"], !id.isEmpty, !next.contains(where: { $0.id == id }) else { continue }
            next.append(LinkTvFound(id: id, name: name, endpoint: r.endpoint))
        }
        found = next.sorted { $0.name.localizedCaseInsensitiveCompare($1.name) == .orderedAscending }
    }

    // MARK: - Liaison

    /// Relie la télé par le code qu'elle affiche (« Relier mon téléphone » ouvert sur la télé).
    func pair(_ tv: LinkTvFound, code: String) async -> PairResult {
        let ch: NWChannel
        do { ch = try await NWChannel.open(tv.endpoint, timeout: 5) } catch { return .unreachable }
        defer { ch.close() }
        do {
            switch try await LinkClient.pair(over: ch, phoneId: phoneId, phoneName: UIDevice.current.name, code: code) {
            case .ok(let key, let tvName):
                Keychain.set(LinkWire.b64(key), for: "tvlink:" + tv.id)
                keys[tv.id] = key
                if let h = ch.remoteHost { lastHosts[tv.id] = h }
                save(linked.filter { $0.id != tv.id } + [LinkedTv(id: tv.id, name: tvName.isEmpty ? tv.name : tvName)])
                return .ok
            case .wrongCode: return .wrongCode
            case .closed: return .closed
            }
        } catch {
            return .unreachable
        }
    }

    // MARK: - Envoi et télécommande (télé reliée choisie)

    /// Envoie la vidéo à la télé reliée choisie : elle la lit elle-même.
    /// Fichier du téléphone ou partage SMB : servi par le relais de l'iPhone (à appeler après `RelayServer.shared.reset()`).
    func send(_ media: MediaItem) async throws {
        guard let tv = selectedId else { throw SendError.noTv }
        let m = try await linkMedia(media)
        let r = try await request(tv, LinkClient.playMessage(m))
        if !LinkWire.bool(r["ok"]) { throw SendError.refused }
    }

    /// Pause / reprise (la télé inverse son état, comme Android).
    func togglePause() async throws { try await control("toggle") }

    /// Pause seulement si la télé lit (l'appli de la télé ne connaît que « toggle »).
    func pause() async throws {
        if let s = await status(), s.playing { try await control("toggle") }
    }

    /// Reprise seulement si la télé est en pause.
    func resume() async throws {
        if let s = await status(), s.active, !s.playing { try await control("toggle") }
    }

    /// Position, en secondes.
    func seek(to seconds: Double) async throws { try await control("seek", max(0, seconds)) }

    /// Arrêt : la télé quitte son lecteur.
    func stop() async throws { try await control("stop") }

    /// Où en est la télé (nil : elle ne répond pas).
    func status() async -> LinkClient.Status? {
        guard let tv = selectedId, let r = try? await request(tv, LinkClient.statusMessage()) else { return nil }
        return LinkClient.status(from: r)
    }

    private func control(_ action: String, _ value: Double = 0) async throws {
        guard let tv = selectedId else { throw SendError.noTv }
        _ = try await request(tv, LinkClient.controlMessage(action, value))
    }

    /// Suit la télé chaque seconde après un envoi (règles de `TvCast.followRemote` d'Android) : [onStatus] à chaque
    /// réponse ; [onEnd] quand elle ne lit plus rien (après avoir lu, ou rien au bout de 15 s) ou ne répond plus 3 fois.
    /// La tâche rendue est à annuler quand on quitte la télé reliée.
    func follow(onStatus: @escaping (LinkClient.Status) -> Void, onEnd: @escaping () -> Void) -> Task<Void, Never> {
        Task { @MainActor [weak self] in
            let since = Date()
            var misses = 0
            var seen = false
            while !Task.isCancelled {
                try? await Task.sleep(nanoseconds: 1_000_000_000)
                guard let self, !Task.isCancelled else { return }
                guard let st = await self.status() else {
                    misses += 1
                    if misses >= 3 { break }
                    continue
                }
                if Task.isCancelled { return }
                misses = 0
                if st.active { seen = true } else if seen || Date().timeIntervalSince(since) > 15 { break } else { continue }
                onStatus(st)
            }
            if !Task.isCancelled { onEnd() }
        }
    }

    /// La vidéo telle que la télé la lit (`MediaJson`).
    private func linkMedia(_ m: MediaItem) async throws -> LinkMedia {
        var url = m.url
        var mime = m.mime
        var fileName: String?
        let relay = RelayServer.shared
        if let p = m.filePath {
            // Fichier du téléphone : la télé ne le voit pas, l'iPhone le lui sert.
            try? relay.start()
            let mm = mime ?? Media.guessMime(p)
            url = relay.baseUrl() + relay.registerFile(path: p, mime: mm)
            mime = mm
            fileName = (p as NSString).lastPathComponent
        } else if LanPlayback.isSmb(m.url) {
            // Partage SMB : la télé n'en a pas les accès (pas de recopie des réglages depuis l'iPhone).
            fileName = (URLComponents(string: m.url)?.path).map { ($0 as NSString).lastPathComponent }
            url = try await LanPlayback.relayUrl(m.url, mime: m.mime)
        } else if let p = PcLink.parse(m.url) {
            // Tivicast sur l'ordinateur : la télé prend la vidéo sur le PC.
            fileName = p.name
            url = try await PcLink.shared.link(m.url).url
        }
        // Un fichier ajouté sur le téléphone : la télé ne le voit pas, l'iPhone le lui sert.
        let subs = m.subs.map { s in
            guard s.uri.hasPrefix("file:"), let d = URL(string: s.uri).flatMap({ try? Data(contentsOf: $0) }) else {
                return LinkMedia.Sub(uri: s.uri, name: s.name)
            }
            return LinkMedia.Sub(uri: relay.baseUrl() + relay.registerBytes(Subtitles.toSrt(d), mime: "text/srt", ext: "srt"), name: s.name)
        }
        return LinkMedia(url: url, title: m.title, mime: mime, headers: m.isFile ? [:] : m.headers, subs: subs,
                         defaultSub: m.sub == nil ? -1 : m.subIndex, pageUrl: m.pageUrl, startSec: m.startAt, fileName: fileName,
                         posterUrl: m.image)
    }

    /// Un message chiffré à une télé reliée et sa réponse : par Bonjour, sinon à sa dernière adresse connue.
    private func request(_ tvId: String, _ msg: [String: Any]) async throws -> [String: Any] {
        guard let key = keys[tvId] else { throw SendError.forgotten }
        var endpoints: [NWEndpoint] = []
        if let f = found.first(where: { $0.id == tvId }) { endpoints.append(f.endpoint) }
        if let h = lastHosts[tvId], let e = NWChannel.endpoint(h) { endpoints.append(e) }
        if endpoints.isEmpty { discover(true); throw SendError.unreachable }
        for e in endpoints {
            guard let ch = try? await NWChannel.open(e, timeout: 4) else { continue }
            defer { ch.close() }
            do {
                let r = try await LinkClient.request(over: ch, key: key, phoneId: phoneId, msg)
                if let h = ch.remoteHost { lastHosts[tvId] = h }
                return r
            } catch LinkClient.LinkError.unknownPhone {
                // La télé nous a oubliés : la clé ne sert plus.
                forget(tvId)
                throw SendError.forgotten
            }
        }
        throw SendError.unreachable
    }
}

/// Connexion TCP Network.framework vers la télé (service Bonjour ou adresse), le temps d'un échange.
final class NWChannel: LinkChannel {
    private let conn: NWConnection
    private let queue = DispatchQueue(label: "tvcast.link.nw")

    private init(_ endpoint: NWEndpoint) {
        conn = NWConnection(to: endpoint, using: .tcp)
    }

    /// Ouvre la connexion en [timeout] secondes au plus ; l'échange entier est coupé au bout de 20 s.
    static func open(_ endpoint: NWEndpoint, timeout: Double) async throws -> NWChannel {
        let ch = NWChannel(endpoint)
        try await ch.start(timeout: timeout)
        return ch
    }

    private func start(timeout: Double) async throws {
        let conn = self.conn, queue = self.queue
        try await withCheckedThrowingContinuation { (c: CheckedContinuation<Void, Error>) in
            var done = false
            func finish(_ e: Error?) {
                guard !done else { return }
                done = true
                if let e { conn.cancel(); c.resume(throwing: e) } else { c.resume() }
            }
            conn.stateUpdateHandler = { state in
                switch state {
                case .ready: finish(nil)
                // « En attente » : pas de chemin (autre réseau, accès au réseau local refusé) ; inutile d'attendre.
                case .waiting(let e), .failed(let e): finish(e)
                case .cancelled: finish(LinkWire.WireError.closed)
                default: break
                }
            }
            conn.start(queue: queue)
            queue.asyncAfter(deadline: .now() + timeout) { finish(LinkWire.WireError.timeout) }
        }
        queue.asyncAfter(deadline: .now() + 20) { [conn] in conn.cancel() }
    }

    func send(_ data: Data) async throws {
        try await withCheckedThrowingContinuation { (c: CheckedContinuation<Void, Error>) in
            conn.send(content: data, completion: .contentProcessed { e in
                if let e { c.resume(throwing: e) } else { c.resume() }
            })
        }
    }

    func receive(_ count: Int) async throws -> Data {
        var out = Data()
        while out.count < count {
            let need = count - out.count
            let chunk: Data = try await withCheckedThrowingContinuation { (c: CheckedContinuation<Data, Error>) in
                conn.receive(minimumIncompleteLength: 1, maximumLength: need) { data, _, complete, e in
                    if let e { c.resume(throwing: e) }
                    else if let data, !data.isEmpty { c.resume(returning: data) }
                    else if complete { c.resume(throwing: LinkWire.WireError.closed) }
                    else { c.resume(returning: Data()) }
                }
            }
            out.append(chunk)
        }
        return out
    }

    func close() { conn.cancel() }

    /// Adresse où la télé a répondu (« hôte|port »), gardée pour la prochaine fois.
    var remoteHost: String? {
        guard case .hostPort(let host, let port)? = conn.currentPath?.remoteEndpoint else { return nil }
        return "\(host)|\(port.rawValue)"
    }

    static func endpoint(_ s: String) -> NWEndpoint? {
        let p = s.split(separator: "|")
        guard p.count == 2, let n = UInt16(p[1]), let port = NWEndpoint.Port(rawValue: n) else { return nil }
        return .hostPort(host: NWEndpoint.Host(String(p[0])), port: port)
    }
}
