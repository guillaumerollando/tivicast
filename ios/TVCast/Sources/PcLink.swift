import CommonCrypto
import CryptoKit
import Foundation
import Network
import SwiftUI
import UIKit

// Le programme Tivicast de l'ordinateur (`pc/Pc.kt`, PcProtocol.kt, PcCatalog.kt d'Android). Le contrat est
// « openapi.yaml » du dépôt tivicast-desktop : annonce Bonjour « _tivicast-pc._tcp », liaison par le QR code (lien
// « tivicast://pair?… », lu par l'appareil photo) ou par le code tapé, commandes en HTTPS dont le certificat est
// reconnu à son empreinte, vidéos en HTTP par un lien temporaire. Rien ne passe par Internet.
//
// Un PC relié est un appareil du réseau comme un autre (`LanDevice.Kind.pc`, `host` : son identifiant), retenu par
// `LanStore` ; sa clé va dans le trousseau, comme le mot de passe d'un partage.

/// Erreur du PC à code stable (« disque_absent »…), ou `pc_injoignable` : éteint, en veille, ou bloqué par son pare-feu.
struct PcError: Error, Equatable {
    static let unreachable = "pc_injoignable"
    static let notLinked = "appareil_inconnu"
    static let removed = "appareil_retire"

    let code: String
    init(_ code: String) { self.code = code }

    /// Ce téléphone n'est plus (ou pas) relié à ce PC : il faut le relier.
    var needsLink: Bool { code == Self.notLinked || code == Self.removed }

    /// La phrase à montrer.
    var text: String {
        switch code {
        case Self.unreachable: return tr("pc_err_off")
        case "partage_en_pause": return tr("pc_err_paused")
        case Self.notLinked, Self.removed: return tr("pc_err_removed")
        case "disque_absent": return tr("pc_err_disk")
        case "introuvable", "fichier_introuvable": return tr("pc_err_gone")
        case "dossier_introuvable", "acces_refuse": return tr("pc_err_folder")
        case "code_incorrect": return tr("pc_err_code")
        case "appairage_ferme", "appairage_expire", "trop_d_essais": return tr("pc_err_expired")
        case "version_trop_ancienne": return tr("pc_err_update")
        default: return tr("pc_err_other", code)
        }
    }
}

/// Où joindre un PC : ses adresses, le port des commandes, l'empreinte de son certificat (nil : pas encore relié).
/// Même écriture qu'Android (« p=…&f=…&a=… »), gardée dans `LanStore.Saved.location`.
struct PcAddress: Equatable {
    var hosts: [String]
    var port: Int
    var print: String?

    func encode() -> String { "p=\(port)&f=\(print ?? "")&a=\(hosts.joined(separator: ","))" }

    static func decode(_ s: String?) -> PcAddress? {
        guard let s else { return nil }
        let q = PcCrypto.query(s)
        guard let port = q["p"].flatMap({ Int($0) }) else { return nil }
        let print = q["f"].flatMap { $0.isEmpty ? nil : $0 }
        return PcAddress(hosts: (q["a"] ?? "").split(separator: ",").map(String.init), port: port, print: print)
    }
}

/// Le contenu du QR code affiché par le PC.
struct PcInvite: Equatable, Identifiable {
    var id: String
    var name: String
    var address: PcAddress
    var secret: String

    /// L'identifiant d'un PC sert de nom de fichier : rien d'autre que ces signes.
    static func validId(_ id: String) -> Bool {
        (1...64).contains(id.count) && id.unicodeScalars.allSatisfy { CharacterSet.alphanumerics.contains($0) && $0.isASCII || $0 == "_" || $0 == "-" }
    }

    /// « tivicast://pair?v=1&id=…&n=…&a=…&p=…&f=…&s=… » ; nil si ce n'en est pas un, ou s'il est incomplet.
    static func parse(_ link: String) -> PcInvite? {
        guard link.hasPrefix("tivicast://pair?"), let qs = link.split(separator: "?", maxSplits: 1).last else { return nil }
        let q = PcCrypto.query(String(qs))
        guard let f = q["f"], PcCrypto.unb64(f)?.count == 32 else { return nil }
        // Seulement des adresses du réseau local : un lien trouvé sur une page ne mène pas ailleurs.
        let hosts = (q["a"] ?? "").split(separator: ",").map(String.init).filter(PcCrypto.isLocal)
        guard let port = q["p"].flatMap({ Int($0) }), (1...65535).contains(port), let id = q["id"], validId(id),
              let secret = q["s"], !secret.isEmpty, !hosts.isEmpty else { return nil }
        let n = String((q["n"] ?? "").trimmingCharacters(in: .whitespaces).prefix(60))
        return PcInvite(id: id, name: n.isEmpty ? "PC" : n, address: PcAddress(hosts: hosts, port: port, print: f), secret: secret)
    }
}

/// Le code tapé à la main : prouver qu'on le connaît, sans jamais l'envoyer.
enum PcCrypto {
    static let codeLength = 8

    static func b64(_ d: Data) -> String {
        d.base64EncodedString().replacingOccurrences(of: "+", with: "-").replacingOccurrences(of: "/", with: "_")
            .replacingOccurrences(of: "=", with: "")
    }

    static func unb64(_ s: String) -> Data? {
        var t = s.replacingOccurrences(of: "-", with: "+").replacingOccurrences(of: "_", with: "/")
        while t.count % 4 != 0 { t += "=" }
        return Data(base64Encoded: t)
    }

    static func random(_ bytes: Int = 18) -> String {
        var b = [UInt8](repeating: 0, count: bytes)
        _ = SecRandomCopyBytes(kSecRandomDefault, bytes, &b)
        return b64(Data(b))
    }

    /// « k7qm-4xpd » → « K7QM4XPD ».
    static func cleanCode(_ s: String) -> String {
        String(s.uppercased().unicodeScalars.filter { ("A"..."Z").contains($0) || ("0"..."9").contains($0) }.map(Character.init))
    }

    /// La clé tirée du code et du certificat du PC : un imposteur entre les deux aurait un autre certificat, donc une autre clé.
    static func codeKey(_ code: String, print: Data) -> Data {
        let pw = Array(cleanCode(code).utf8).map { Int8(bitPattern: $0) }
        let salt = Array("tivicast-pair-v1".utf8) + [UInt8](print)
        var out = [UInt8](repeating: 0, count: 32)
        _ = CCKeyDerivationPBKDF(CCPBKDFAlgorithm(kCCPBKDF2), pw, pw.count, salt, salt.count,
                                 CCPseudoRandomAlgorithm(kCCPRFHmacAlgSHA256), 100_000, &out, out.count)
        return Data(out)
    }

    static func proof(_ key: Data, side: String, nonce: String) -> String {
        b64(Data(HMAC<SHA256>.authenticationCode(for: Data("\(side)|\(nonce)".utf8), using: SymmetricKey(data: key))))
    }

    /// Adresse IPv4 privée (10.x, 172.16-31.x, 192.168.x, 169.254.x), ou l'appareil lui-même (essais).
    static func isLocal(_ host: String) -> Bool {
        let p = host.split(separator: ".", omittingEmptySubsequences: false).map { Int($0) }
        guard p.count == 4, p.allSatisfy({ $0 != nil && (0...255).contains($0!) }) else { return false }
        let a = p[0]!, b = p[1]!
        return a == 10 || a == 127 || (a == 172 && (16...31).contains(b)) || (a == 192 && b == 168) || (a == 169 && b == 254)
    }

    static func query(_ s: String) -> [String: String] {
        var out: [String: String] = [:]
        for part in s.split(separator: "&") {
            let kv = part.split(separator: "=", maxSplits: 1)
            guard kv.count == 2 else { continue }
            out[String(kv[0])] = String(kv[1]).replacingOccurrences(of: "+", with: " ").removingPercentEncoding ?? ""
        }
        return out
    }
}

/// Le certificat du PC est fait par lui-même : seul celui dont l'empreinte (SHA-256 du DER) est connue est accepté.
/// `expected` nil (premier contact, avant le code) : l'empreinte reçue est notée, et c'est la preuve du code qui dira
/// si c'est le bon PC ; aucune clé n'est envoyée avant.
final class PcTrust: NSObject, URLSessionDelegate, @unchecked Sendable {
    let expected: Data?
    private let lock = NSLock()
    private var _seen: Data?
    var seen: Data? { lock.lock(); defer { lock.unlock() }; return _seen }

    init(_ expected: Data?) { self.expected = expected }

    func urlSession(_ session: URLSession, didReceive challenge: URLAuthenticationChallenge,
                    completionHandler: @escaping (URLSession.AuthChallengeDisposition, URLCredential?) -> Void) {
        guard challenge.protectionSpace.authenticationMethod == NSURLAuthenticationMethodServerTrust,
              let trust = challenge.protectionSpace.serverTrust,
              let leaf = (SecTrustCopyCertificateChain(trust) as? [SecCertificate])?.first else {
            completionHandler(.cancelAuthenticationChallenge, nil)
            return
        }
        let print = Data(SHA256.hash(data: SecCertificateCopyData(leaf) as Data))
        if let expected, print != expected {
            completionHandler(.cancelAuthenticationChallenge, nil)
            return
        }
        lock.lock(); _seen = print; lock.unlock()
        completionHandler(.useCredential, URLCredential(trust: trust))
    }
}

/// Une connexion au PC, à une adresse donnée. `auth` : « appareil.clé », une fois relié.
final class PcClient: @unchecked Sendable {
    let host: String
    let port: Int
    let print: String?
    private let auth: String?
    private let trust: PcTrust
    let session: URLSession

    init(host: String, port: Int, print: String?, auth: String? = nil) {
        self.host = host
        self.port = port
        self.print = print
        self.auth = auth
        trust = PcTrust(print.flatMap { PcCrypto.unb64($0) })
        let conf = URLSessionConfiguration.ephemeral
        conf.timeoutIntervalForRequest = 15
        conf.waitsForConnectivity = false
        conf.httpCookieStorage = nil
        conf.urlCache = nil
        session = URLSession(configuration: conf, delegate: trust, delegateQueue: nil)
    }

    deinit { session.finishTasksAndInvalidate() }

    var seenPrint: Data? { trust.seen }

    private func request(_ url: URL, timeout: TimeInterval) -> URLRequest {
        var r = URLRequest(url: url, cachePolicy: .reloadIgnoringLocalCacheData, timeoutInterval: timeout)
        r.setValue("1", forHTTPHeaderField: "Tivicast-Api")
        if let auth { r.setValue("Bearer \(auth)", forHTTPHeaderField: "Authorization") }
        return r
    }

    /// Une demande, et sa réponse. Lève `PcError` : la vraie raison donnée par le PC, ou `pc_injoignable`.
    func call(_ method: String, _ path: String, _ body: [String: Any]? = nil, timeout: TimeInterval = 15) async throws -> [String: Any] {
        guard let url = URL(string: "https://\(host):\(port)\(path)") else { throw PcError("erreur_interne") }
        var r = request(url, timeout: timeout)
        r.httpMethod = method
        if let body {
            r.httpBody = try? JSONSerialization.data(withJSONObject: body)
            r.setValue("application/json", forHTTPHeaderField: "Content-Type")
        }
        let data: Data, resp: URLResponse
        do { (data, resp) = try await session.data(for: r) } catch {
            if error is CancellationError || (error as? URLError)?.code == .cancelled, Task.isCancelled { throw CancellationError() }
            throw PcError(PcError.unreachable)
        }
        let code = (resp as? HTTPURLResponse)?.statusCode ?? 0
        if code == 204 { return [:] }
        let o = (try? JSONSerialization.jsonObject(with: data)) as? [String: Any]
        if code >= 400 || code == 0 {
            throw PcError(((o?["error"] as? [String: Any])?["code"] as? String).flatMap { $0.isEmpty ? nil : $0 } ?? "erreur_interne")
        }
        guard let o else { throw PcError("erreur_interne") }
        return o
    }

    /// Les événements en direct (WebSocket, même certificat reconnu).
    func socket(_ path: String) -> URLSessionWebSocketTask? {
        guard let url = URL(string: "wss://\(host):\(port)\(path)") else { return nil }
        var r = request(url, timeout: 30)
        r.timeoutInterval = 30
        return session.webSocketTask(with: r)
    }
}

/// La liste des vidéos d'un PC, gardée sur le téléphone : les dossiers s'ouvrent tout de suite, et le PC n'envoie
/// ensuite que ce qui a changé (`merge`).
struct PcCatalog: Codable, Equatable {
    struct Folder: Codable, Hashable {
        var id: String
        var name: String
        var available: Bool?
        var scanning: Bool?
        var code: String?
        var isAvailable: Bool { available ?? true }
    }

    struct Sub: Codable, Hashable {
        var path: String
        var lang: String?
    }

    struct Item: Codable, Hashable {
        var id: String
        var folder: String
        var path: String
        var kind: String?
        var mime: String?
        var size: Int64?
        var modified: Int64?
        var subtitles: [Sub]?
        var name: String { path.split(separator: "/").last.map(String.init) ?? path }
    }

    /// La réponse de /v1/catalog.
    struct Page: Decodable {
        var epoch: String
        var seq: Int64
        var full: Bool?
        var folders: [Folder]?
        var items: [Item]?
        var removed: [String]?
    }

    var epoch = ""
    var seq: Int64 = 0
    var folders: [Folder] = []
    var items: [String: Item] = [:]

    /// La réponse du PC appliquée à cette liste.
    func merge(_ p: Page) -> PcCatalog {
        let folders = p.folders ?? []
        let keep = Set(folders.map(\.id))
        var next = p.full == true ? [:] : items
        for r in p.removed ?? [] { next[r] = nil }
        for i in p.items ?? [] where (i.kind ?? "video") == "video" { next[i.id] = i }
        // Un dossier qui n'est plus partagé emporte ses vidéos.
        next = next.filter { keep.contains($0.value.folder) }
        return PcCatalog(epoch: p.epoch, seq: p.seq, folders: folders, items: next)
    }

    /// Le contenu d'un dossier (`ref` vide : les dossiers partagés). Disque débranché : `PcError` avec la raison, sauf `all`.
    /// Une vidéo a pour référence « <identifiant>/<nom> » ; un dossier « <dossier partagé>/<sous-dossiers> ».
    func list(_ device: LanDevice, _ ref: String, all: Bool = false) throws -> [LanFile] {
        if ref.isEmpty {
            return folders.map { LanFile(name: $0.name, folder: true, ref: $0.id, device: device) }.sorted(by: Lan.ordered)
        }
        let root = String(ref.split(separator: "/", maxSplits: 1).first ?? "")
        guard let f = folders.first(where: { $0.id == root }) else { throw PcError("dossier_introuvable") }
        if !f.isAvailable && !all { throw PcError(f.code ?? "dossier_introuvable") }
        var dirs: [String: Date] = [:]
        var files: [LanFile] = []
        let prefix = String(ref.dropFirst(root.count))  // « » ou « /Séries/Dark »
        for i in items.values where i.folder == root {
            let full = "/" + i.path
            guard full.hasPrefix(prefix + "/") else { continue }
            let rest = full.dropFirst(prefix.count + 1)
            let date = i.modified.map { Date(timeIntervalSince1970: Double($0) / 1000) }
            if let slash = rest.firstIndex(of: "/") {
                // Un sous-dossier a la date de sa vidéo la plus récente (« ajoutés récemment »).
                let d = String(rest[..<slash])
                if let date { dirs[d] = max(dirs[d] ?? date, date) } else if dirs[d] == nil { dirs[d] = .distantPast }
            } else {
                files.append(LanFile(name: i.name, folder: false, ref: "\(i.id)/\(i.name)", kind: .video,
                                     mime: i.mime.flatMap { $0.isEmpty ? nil : $0 }, size: i.size, device: device, date: date))
            }
        }
        let sub = dirs.map { LanFile(name: $0.key, folder: true, ref: "\(ref)/\($0.key)", device: device, date: $0.value == .distantPast ? nil : $0.value) }
        return (sub + files).sorted(by: Lan.ordered)
    }
}

/// Les ordinateurs qui ont le programme Tivicast : les trouver, s'y relier, garder la liste de leurs vidéos à jour en
/// direct (tant que l'appli est à l'écran), et obtenir de quoi les lire.
@MainActor
final class PcLink: ObservableObject {
    static let shared = PcLink()
    nonisolated static let service = "_tivicast-pc._tcp"
    nonisolated static let defaultPort = 47632

    /// Un PC vu sur le réseau.
    struct Found: Equatable, Identifiable {
        var id: String
        var name: String
        var host: String
        var port: Int
    }

    enum Status { case connecting, online, paused, offline, removed }

    @Published private(set) var found: [Found] = []
    /// Où en est chaque PC relié, tant que l'appli est à l'écran.
    @Published private(set) var status: [String: Status] = [:]
    /// Monte à chaque changement dans la liste d'un PC : un dossier ouvert se remet à jour.
    @Published private(set) var changes = 0

    private var clients: [String: PcClient] = [:]
    private var catalogs: [String: PcCatalog] = [:]
    private var followers: [String: Task<Void, Never>] = [:]
    private var sockets: [String: URLSessionWebSocketTask] = [:]
    private var browser: NWBrowser?
    private var resolving: Set<String> = []
    private var isLive = false
    private var browsing = false
    /// Ce qui se met en commun avec chaque PC (`PcShare.swift`) : un signal par partie, et les PC qui connaissent les profils.
    var tickers: [String: PcTicker] = [:]
    var withProfiles: Set<String> = []
    /// Une phrase à montrer quelques secondes (`PcNotice`).
    @Published private(set) var notice: String?

    func say(_ text: String) {
        withAnimation { notice = text }
        Task { @MainActor in
            try? await Task.sleep(for: .seconds(4))
            withAnimation { if self.notice == text { self.notice = nil } }
        }
    }

    // MARK: PC reliés

    func saved(_ id: String) -> LanStore.Saved? { LanStore.shared.find(.pc, id, -1) }
    private func linked() -> [LanStore.Saved] { LanStore.shared.saved.filter { $0.kind == .pc } }
    var hasLinked: Bool { !linked().isEmpty }

    /// Joint le PC : la connexion déjà ouverte, sinon la première de ses adresses connues qui répond.
    private func client(_ id: String) async throws -> PcClient {
        if let c = clients[id] { return c }
        guard let s = saved(id), let device = s.user, let key = Keychain.get("pw:" + s.key),
              let at = PcAddress.decode(s.location), let print = at.print else { throw PcError(PcError.notLinked) }
        // L'annonce sur le réseau d'abord : elle suit un changement d'adresse.
        let seen = found.first { $0.id == id }
        let port = seen?.port ?? at.port
        var hosts: [String] = []
        for h in [seen?.host].compactMap({ $0 }) + at.hosts where !hosts.contains(h) { hosts.append(h) }
        let c = try await Self.firstAnswer(hosts, port: port, print: print, auth: "\(device).\(key)")
        if at.hosts.first != c.host || at.port != port, var s2 = saved(id) {
            var keep = [c.host]
            for h in hosts where !keep.contains(h) { keep.append(h) }
            s2.location = PcAddress(hosts: Array(keep.prefix(6)), port: port, print: print).encode()
            LanStore.shared.save(s2)
        }
        clients[id] = c
        return c
    }

    /// Essaie toutes les adresses en même temps, garde la première qui répond avec le bon certificat.
    private nonisolated static func firstAnswer(_ hosts: [String], port: Int, print: String, auth: String?) async throws -> PcClient {
        let winner: PcClient? = await withTaskGroup(of: PcClient?.self) { g in
            for h in hosts {
                g.addTask {
                    let c = PcClient(host: h, port: port, print: print, auth: auth)
                    return (try? await c.call("GET", "/v1/info", timeout: 5)) != nil ? c : nil
                }
            }
            for await r in g { if let r { g.cancelAll(); return r } }
            return nil
        }
        guard let winner else { throw PcError(PcError.unreachable) }
        return winner
    }

    /// Une demande au PC ; s'il a changé d'adresse ou redémarré, un second essai par une connexion neuve.
    func ask(_ id: String, _ method: String, _ path: String, _ body: [String: Any]? = nil, timeout: TimeInterval = 15) async throws -> [String: Any] {
        do {
            let fresh = clients[id] == nil
            let c = try await client(id)
            do { return try await c.call(method, path, body, timeout: timeout) } catch let e as PcError {
                guard e.code == PcError.unreachable, !fresh else { throw e }
                if clients[id] === c { clients[id] = nil }
                return try await client(id).call(method, path, body, timeout: timeout)
            }
        } catch let e as PcError {
            if e.code == PcError.unreachable { clients[id] = nil }
            if e.needsLink { status[id] = .removed }
            throw e
        }
    }

    // MARK: Relier

    /// Relie avec le QR code (lien déjà lu). Lève `PcError`.
    func link(_ i: PcInvite) async throws -> LanDevice {
        guard let print = i.address.print else { throw PcError("erreur_interne") }
        let c = try await Self.firstAnswer(i.address.hosts, port: i.address.port, print: print, auth: nil)
        var body = me()
        body["secret"] = i.secret
        let r = try await c.call("POST", "/v1/pair", body)
        var hosts = [c.host]
        for h in i.address.hosts where !hosts.contains(h) { hosts.append(h) }
        return try keep(Self.pairedId(r, i.id), r, PcAddress(hosts: hosts, port: i.address.port, print: print))
    }

    /// Relie avec le code tapé : chacun prouve à l'autre qu'il le connaît, sans l'envoyer. Lève `PcError`.
    func link(_ pc: Found, code: String) async throws -> LanDevice {
        let first = PcClient(host: pc.host, port: pc.port, print: nil)
        _ = try await first.call("GET", "/v1/info")
        guard let print = first.seenPrint else { throw PcError("erreur_interne") }
        let c = PcClient(host: pc.host, port: pc.port, print: PcCrypto.b64(print))
        let key = PcCrypto.codeKey(code, print: print)
        let nonce = PcCrypto.random()
        var body = me()
        body["nonce"] = nonce
        body["proof"] = PcCrypto.proof(key, side: "phone", nonce: nonce)
        let r = try await c.call("POST", "/v1/pair", body)
        // Le PC doit prouver à son tour qu'il connaît le code : sinon, ce n'est pas lui, et on n'enregistre rien.
        let want = Data(PcCrypto.proof(key, side: "pc", nonce: nonce).utf8)
        let got = Data(((r["proof"] as? String) ?? "").utf8)
        guard got.count == want.count, zip(got, want).reduce(0, { $0 | ($1.0 ^ $1.1) }) == 0 else { throw PcError("code_incorrect") }
        return try keep(Self.pairedId(r, pc.id), r, PcAddress(hosts: [pc.host], port: pc.port, print: PcCrypto.b64(print)))
    }

    /// L'identifiant rendu par le PC : celui du PC choisi, sinon on n'enregistre rien.
    private static func pairedId(_ r: [String: Any], _ expected: String) throws -> String {
        guard let id = r["pc"] as? String, id == expected, PcInvite.validId(id) else { throw PcError("erreur_interne") }
        return id
    }

    private func me() -> [String: Any] {
        let d = UserDefaults.standard
        let install = d.string(forKey: "pc_install_id") ?? {
            let x = PcCrypto.random()
            d.set(x, forKey: "pc_install_id")
            return x
        }()
        return ["name": String(UIDevice.current.name.prefix(60)), "platform": "ios", "installId": install]
    }

    private func keep(_ id: String, _ r: [String: Any], _ at: PcAddress) throws -> LanDevice {
        guard let device = r["device"] as? String, let key = r["key"] as? String else { throw PcError("erreur_interne") }
        clients[id] = nil
        let name = (r["name"] as? String).flatMap { $0.isEmpty ? nil : $0 } ?? "PC"
        LanStore.shared.save(LanStore.Saved(kind: .pc, name: name, host: id, port: -1, user: device, location: at.encode()), password: key)
        status[id] = nil
        let d = LanDevice(kind: .pc, name: name, host: id)
        // Ses films remplissent l'accueil tout de suite : c'est pour ça qu'on l'a relié (réglable dans Sources).
        let lib = Videotheque.shared
        if !lib.isRoot(d, nil) { lib.toggle(d, ref: nil, title: name) } else { lib.refresh(force: true) }
        if isLive { follow() }
        return d
    }

    /// « Oublier » : le PC est prévenu s'il répond, et tout ce qu'on savait de lui est effacé.
    func forget(_ id: String) {
        let c = clients.removeValue(forKey: id)
        unfollow(id)
        if let s = saved(id) {
            let key = Keychain.get("pw:" + s.key)
            let at = PcAddress.decode(s.location)
            LanStore.shared.forget(s.key)
            Task.detached {
                var target = c
                if target == nil, let at, let p = at.print, let key, let dev = s.user {
                    target = try? await Self.firstAnswer(at.hosts, port: at.port, print: p, auth: "\(dev).\(key)")
                }
                _ = try? await target?.call("DELETE", "/v1/pair")
            }
        }
        for r in Videotheque.shared.roots where r.kind == .pc && r.host == id { Videotheque.shared.remove(r.key) }
        for f in LanStore.shared.folders where f.kind == .pc && f.host == id { LanStore.shared.removeFolder(f.key) }
        catalogs[id] = nil
        try? FileManager.default.removeItem(at: Self.file(id))
        status[id] = nil
    }

    // MARK: Liste des vidéos

    private static func file(_ id: String) -> URL {
        let dir = FileManager.default.urls(for: .applicationSupportDirectory, in: .userDomainMask)[0].appendingPathComponent("pc", isDirectory: true)
        try? FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
        return dir.appendingPathComponent("\(id).json")
    }

    /// Ce qu'on sait déjà de ce PC, sans rien lui demander ; nil si on ne l'a jamais lu.
    func known(_ id: String) -> PcCatalog? {
        if let c = catalogs[id] { return c }
        guard PcInvite.validId(id), let data = try? Data(contentsOf: Self.file(id)),
              let c = try? JSONDecoder().decode(PcCatalog.self, from: data) else { return nil }
        catalogs[id] = c
        return c
    }

    private var syncing: [String: Task<Bool, Error>] = [:]

    /// Met la liste à jour (le PC n'envoie que ce qui a changé). Vrai si quelque chose a changé.
    @discardableResult
    private func sync(_ id: String) async throws -> Bool {
        if let t = syncing[id] { return try await t.value }
        let t = Task { () throws -> Bool in
            let old = known(id) ?? PcCatalog()
            var q = URLComponents()
            q.queryItems = [URLQueryItem(name: "epoch", value: old.epoch), URLQueryItem(name: "since", value: String(old.seq))]
            let o = try await ask(id, "GET", "/v1/catalog?" + (q.percentEncodedQuery ?? ""))
            guard let data = try? JSONSerialization.data(withJSONObject: o),
                  let page = try? JSONDecoder().decode(PcCatalog.Page.self, from: data) else { throw PcError("erreur_interne") }
            let next = old.merge(page)
            let same = next.folders == old.folders && next.items == old.items
            catalogs[id] = next
            if next == old { return false }
            if let out = try? JSONEncoder().encode(next) { try? out.write(to: Self.file(id), options: .atomic) }
            if same { return false }
            changes += 1
            return true
        }
        syncing[id] = t
        defer { syncing[id] = nil }
        return try await t.value
    }

    /// Quand ce PC a été interrogé par `list` pour la dernière fois, qu'il ait répondu ou non.
    private var asked: [String: Date] = [:]

    /// Le contenu d'un dossier. Ce qu'on sait déjà vient tout de suite quand le PC est suivi en direct ; sinon on lui
    /// demande, et s'il ne répond pas on montre ce qu'on savait. Lève `PcError` si on ne sait rien, ou plus relié.
    /// `all` : même les vidéos d'un disque débranché (la vidéothèque les garde).
    func list(_ d: LanDevice, _ ref: String, all: Bool = false) async throws -> [LanFile] {
        let id = d.host
        let justAsked = asked[id].map { Date().timeIntervalSince($0) < 30 } ?? false
        if known(id) == nil || (status[id] != .online && !justAsked) {
            do {
                let changed = try await sync(id)
                asked[id] = Date()
                if changed && !all { Videotheque.shared.refresh(force: true) }
            } catch let e as PcError {
                if e.needsLink || known(id) == nil { throw e }
                asked[id] = Date()
            }
        }
        guard let c = known(id) else { throw PcError(PcError.unreachable) }
        return try c.list(d, ref, all: all)
    }

    // MARK: Trouver les PC (Bonjour)

    /// La recherche sur le réseau : à l'écran Réseau, et tant qu'un PC est relié (l'appli à l'écran).
    func discover(_ on: Bool) {
        browsing = on
        updateBrowser()
    }

    private func updateBrowser() {
        let want = browsing || (isLive && hasLinked)
        if !want {
            browser?.cancel()
            browser = nil
            return
        }
        if browser != nil { return }
        let b = NWBrowser(for: .bonjourWithTXTRecord(type: Self.service, domain: nil), using: .tcp)
        b.browseResultsChangedHandler = { [weak self] results, _ in
            MainActor.assumeIsolated { self?.update(results) }
        }
        b.stateUpdateHandler = { [weak self, weak b] state in
            MainActor.assumeIsolated {
                guard let self else { return }
                if case .failed = state, let b, self.browser === b { self.browser = nil }
            }
        }
        browser = b
        b.start(queue: .main)
    }

    /// Relance la recherche (retour au premier plan, changement de Wi-Fi).
    func rediscover() {
        browser?.cancel()
        browser = nil
        updateBrowser()
    }

    private func update(_ results: Set<NWBrowser.Result>) {
        for r in results {
            guard case .bonjour(let txt) = r.metadata, let id = txt["id"], PcInvite.validId(id), !resolving.contains(id) else { continue }
            let name = txt["n"].flatMap { $0.isEmpty ? nil : $0 } ?? "PC"
            let port = txt["p"].flatMap { Int($0) }
            resolving.insert(id)
            let ep = r.endpoint
            Task {
                let at = await Self.resolve(ep)
                resolving.remove(id)
                guard let at else { return }
                add(Found(id: id, name: name, host: at.host, port: port ?? at.port))
            }
        }
    }

    private func add(_ pc: Found) {
        let before = found.first { $0.id == pc.id }
        guard before != pc else { return }
        found = found.filter { $0.id != pc.id } + [pc]
        // Il vient de s'allumer, ou de changer d'adresse : on n'attend pas le prochain essai.
        clients[pc.id] = nil
        asked[pc.id] = nil
        if status[pc.id] == .offline, isLive, saved(pc.id) != nil {
            unfollow(pc.id)
            follow()
        }
    }

    /// L'adresse IPv4 et le port d'un service annoncé, le temps d'une connexion.
    private nonisolated static func resolve(_ ep: NWEndpoint) async -> (host: String, port: Int)? {
        await withCheckedContinuation { (c: CheckedContinuation<(host: String, port: Int)?, Never>) in
            let p = NWParameters.tcp
            if let ip = p.defaultProtocolStack.internetProtocol as? NWProtocolIP.Options { ip.version = .v4 }
            let conn = NWConnection(to: ep, using: p)
            let lock = NSLock()
            var done = false
            func finish(_ v: (host: String, port: Int)?) {
                lock.lock()
                let first = !done
                done = true
                lock.unlock()
                guard first else { return }
                conn.cancel()
                c.resume(returning: v)
            }
            conn.stateUpdateHandler = { st in
                switch st {
                case .ready:
                    if case .hostPort(let h, let port)? = conn.currentPath?.remoteEndpoint {
                        var host: String
                        switch h {
                        case .ipv4(let a): host = "\(a)"
                        case .name(let n, _): host = n
                        default: host = "\(h)"
                        }
                        host = host.components(separatedBy: "%").first ?? host
                        finish((host, Int(port.rawValue)))
                    } else { finish(nil) }
                case .failed, .waiting, .cancelled: finish(nil)
                default: break
                }
            }
            conn.start(queue: .global())
            DispatchQueue.global().asyncAfter(deadline: .now() + 5) { finish(nil) }
        }
    }

    /// Un PC donné par son adresse (réseau qui bloque les annonces) ; nil si ce n'en est pas un.
    func probe(_ host: String, port: Int = PcLink.defaultPort) async -> Found? {
        guard let o = try? await PcClient(host: host, port: port, print: nil).call("GET", "/v1/info", timeout: 4),
              let id = o["id"] as? String, PcInvite.validId(id) else { return nil }
        let pc = Found(id: id, name: (o["name"] as? String).flatMap { $0.isEmpty ? nil : $0 } ?? host, host: host, port: port)
        add(pc)
        return pc
    }

    // MARK: En direct

    /// L'appli est à l'écran ou non : à l'écran, les PC reliés préviennent des changements ; sinon rien ne reste ouvert.
    func live(_ on: Bool) {
        isLive = on
        if on {
            status = status.filter { $0.value == .removed }
            follow()
        } else {
            unfollow(nil)
        }
        updateBrowser()
    }

    private func follow() {
        for s in linked() where followers[s.host] == nil {
            let id = s.host
            followers[id] = Task { [weak self] in await self?.follow(id) }
        }
    }

    /// Arrête le suivi de ce PC (nil : de tous).
    private func unfollow(_ id: String?) {
        let ids = id.map { [$0] } ?? Array(Set(followers.keys).union(sockets.keys))
        for k in ids {
            followers.removeValue(forKey: k)?.cancel()
            sockets.removeValue(forKey: k)?.cancel(with: .goingAway, reason: nil)
        }
    }

    private nonisolated static let waits: [UInt64] = [1, 2, 5, 15]

    private func follow(_ id: String) async {
        var tries = 0
        while !Task.isCancelled && isLive {
            if status[id] != .offline { status[id] = .connecting }
            do {
                let c = try await client(id)
                // La liaison d'abord, la liste ensuite : rien de ce qui change entre les deux n'est perdu.
                guard let ws = c.socket("/v1/events") else { throw PcError("erreur_interne") }
                sockets[id] = ws
                ws.resume()
                defer {
                    ws.cancel(with: .goingAway, reason: nil)
                    if sockets[id] === ws { sockets[id] = nil }
                }
                try await refresh(id)
                // Historique, profils, personnalisation, chaînes, sources et favoris en commun, tant que la liaison tient.
                let feed = Task { @MainActor [weak self] in await self?.give(id) }
                // Ce que le PC passe sur une télé, piloté d'ici ; ce que le téléphone y passe, annoncé au PC.
                let casting = Task { @MainActor in await PcCast.shared.run(id) }
                defer { feed.cancel(); casting.cancel() }
                while !Task.isCancelled {
                    let msg = try await ws.receive()
                    guard case .string(let text) = msg,
                          let e = (try? JSONSerialization.jsonObject(with: Data(text.utf8))) as? [String: Any] else { continue }
                    tries = 0
                    switch e["type"] as? String ?? "" {
                    case "hello": status[id] = (e["paused"] as? Bool) == true ? .paused : .online
                    case "sharing_paused": status[id] = .paused
                    case "sharing_resumed": status[id] = .online; try await refresh(id)
                    case "device_removed": throw PcError(PcError.removed)
                    case "resync", "catalog_changed", "folder_added", "folder_removed", "folder_unavailable", "folder_available":
                        try await refresh(id)
                    // history_changed, profiles_changed… ; pc_stopping, pc_sleeping : la liaison va se fermer.
                    case let t: event(id, t)
                    }
                }
            } catch {
                if Task.isCancelled { return }
                clients[id] = nil
                if (error as? PcError)?.needsLink == true {
                    status[id] = .removed
                    followers[id] = nil
                    return
                }
                status[id] = .offline
            }
            // De plus en plus espacé ; un PC qui se remontre sur le réseau relance le suivi tout de suite (`add`).
            try? await Task.sleep(nanoseconds: Self.waits[min(tries, Self.waits.count - 1)] * 1_000_000_000)
            tries += 1
        }
    }

    private func refresh(_ id: String) async throws {
        // En pause, le PC ne donne plus sa liste : on garde celle qu'on a.
        do {
            if try await sync(id) { Videotheque.shared.refresh(force: true) }
        } catch let e as PcError where e.code == "partage_en_pause" {
            status[id] = .paused
        }
    }

    // MARK: Lecture

    nonisolated static let scheme = "tivicast-pc://"

    /// Adresse stable d'une vidéo (« tivicast-pc://<PC>/<vidéo>/<nom> ») : l'historique, « vu » et la reprise la
    /// retiennent. Le lien rendu par le PC, lui, ne s'enregistre jamais.
    nonisolated static func url(_ pc: String, ref: String) -> String {
        let parts = ref.split(separator: "/", maxSplits: 1).map(String.init)
        let name = (parts.count > 1 ? parts[1] : "video").addingPercentEncoding(withAllowedCharacters: .urlPathAllowed.subtracting(CharacterSet(charactersIn: "/"))) ?? "video"
        return "\(scheme)\(pc)/\(parts.first ?? "")/\(name)"
    }

    nonisolated static func owns(_ url: String) -> Bool { url.hasPrefix(scheme) }

    /// (PC, vidéo, nom) d'une adresse « tivicast-pc:// ».
    nonisolated static func parse(_ url: String) -> (pc: String, video: String, name: String)? {
        guard owns(url) else { return nil }
        let p = url.dropFirst(scheme.count).split(separator: "/", maxSplits: 2).map(String.init)
        guard p.count >= 2 else { return nil }
        return (p[0], p[1], p.count > 2 ? (p[2].removingPercentEncoding ?? p[2]) : "video")
    }

    /// Un lien temporaire (HTTP, 12 h), et de quoi le lire. Ne jamais l'enregistrer.
    struct Link {
        var url: String
        var mime: String?
        var size: Int64?
        var subs: [(url: String, lang: String?)]
        var at = Date()
    }
    private var links: [String: Link] = [:]

    /// Un lien pour lire cette vidéo : pour la télé, qui la prend directement sur le PC, ou pour ce téléphone. Le même
    /// pendant quelques minutes (`fresh` : un neuf). Lève `PcError`, avec la vraie raison.
    func link(_ url: String, fresh: Bool = false) async throws -> Link {
        guard let p = Self.parse(url) else { throw PcError("introuvable") }
        if !fresh, let l = links[p.video], Date().timeIntervalSince(l.at) < 600 { return l }
        let o = try await ask(p.pc, "POST", "/v1/play", ["id": p.video])
        guard let u = o["url"] as? String else { throw PcError("erreur_interne") }
        // Par l'adresse qui marche d'ici, quoi que le PC pense de la sienne.
        let host = clients[p.pc]?.host
        func local(_ s: String) -> String {
            guard let host, var c = URLComponents(string: s) else { return s }
            c.host = host
            return c.string ?? s
        }
        let subs = (o["subtitles"] as? [[String: Any]] ?? []).compactMap { s in
            (s["url"] as? String).map { (url: local($0), lang: s["lang"] as? String) }
        }
        let l = Link(url: local(u), mime: o["mime"] as? String, size: (o["size"] as? NSNumber)?.int64Value, subs: subs)
        links[p.video] = l
        return l
    }

    /// Les sous-titres rangés à côté de cette vidéo sur le PC (lien temporaire, comme la vidéo), et leur langue (nil :
    /// inconnue, ou « forcés »). « fr.forced » se montre « Français (forced) » ; sans langue : le nom du fichier.
    func subs(_ url: String) async -> [(track: SubTrack, lang: String?)] {
        guard Self.owns(url), let l = try? await link(url) else { return [] }
        return l.subs.map { s in
            let parts = (s.lang ?? "").split(separator: ".").map(String.init)
            let file = URL(string: s.url)?.lastPathComponent.removingPercentEncoding ?? "…"
            let shown = parts.first.flatMap { Locale.current.localizedString(forLanguageCode: $0) }.map { $0.prefix(1).uppercased() + $0.dropFirst() }
            let name = shown.map { parts.count > 1 ? "\($0) (\(parts.dropFirst().joined(separator: " ")))" : $0 } ?? file
            return (SubTrack(uri: s.url, name: name), parts.count == 1 ? parts[0] : nil)
        }
    }
}

// MARK: - Écran Réseau : relier un PC

/// Un PC à relier : par son QR code, déjà lu (`invite`) — il ne reste qu'à dire oui — ou trouvé sur le réseau
/// (`found`) — le code se tape.
struct PcToLink: Identifiable {
    var name: String
    var invite: PcInvite?
    var found: PcLink.Found?
    var id: String { invite?.id ?? found?.id ?? name }
}

struct PcLinkSheet: View {
    let pc: PcToLink
    let onDone: (LanDevice) -> Void
    @Environment(\.dismiss) private var dismiss
    @State private var code = ""
    @State private var busy = false
    @State private var failed: String?
    @FocusState private var focused: Bool

    private var ready: Bool { !busy && (pc.invite != nil || PcCrypto.cleanCode(code).count == PcCrypto.codeLength) }

    var body: some View {
        NavigationStack {
            VStack(alignment: .leading, spacing: 14) {
                HStack(spacing: 14) {
                    IconBadge(icon: "desktopcomputer")
                    Text(tr(pc.invite != nil ? "pc_link_ask" : "pc_link_how")).font(AppFont.bodyMedium).foregroundStyle(Palette.onSurface)
                        .fixedSize(horizontal: false, vertical: true)
                }
                if pc.invite == nil {
                    TextField(tr("pc_link_code"), text: $code)
                        .font(.system(size: 26, weight: .semibold, design: .monospaced))
                        .textInputAutocapitalization(.characters).autocorrectionDisabled().keyboardType(.asciiCapable)
                        .textContentType(.oneTimeCode)
                        .focused($focused).submitLabel(.done).onSubmit { submit() }
                        .onChange(of: code) { _, v in
                            // Tiret et espaces du code affiché : ignorés.
                            let c = String(PcCrypto.cleanCode(v).prefix(PcCrypto.codeLength))
                            if c != v { code = c }
                            failed = nil
                        }
                        .padding(.horizontal, 14).frame(height: 56)
                        .background(Palette.surfaceHighest, in: RoundedRectangle(cornerRadius: Radius.row))
                }
                if let failed { Text(failed).font(AppFont.bodyMedium).foregroundStyle(Palette.error) }
                BigButton(text: tr("pc_link_do"), icon: "link", enabled: ready, loading: busy) { submit() }
                Spacer()
            }
            .padding(Metrics.sheetEdge)
            .background(Palette.surfaceLow.ignoresSafeArea())
            .navigationTitle(tr("pc_link_title", pc.name))
            .navigationBarTitleDisplayMode(.inline)
            .toolbar { ToolbarItem(placement: .cancellationAction) { Button(tr("action_cancel")) { dismiss() } } }
        }
        .presentationDetents([.medium, .large])
        .presentationBackground(Palette.surfaceLow)
        .onAppear { focused = pc.invite == nil }
    }

    private func submit() {
        guard ready else { return }
        busy = true
        failed = nil
        let typed = code
        Task {
            do {
                let d: LanDevice
                if let i = pc.invite { d = try await PcLink.shared.link(i) }
                else if let f = pc.found { d = try await PcLink.shared.link(f, code: typed) }
                else { throw PcError(PcError.unreachable) }
                busy = false
                onDone(d)
            } catch let e as PcError {
                busy = false
                failed = e.text
            } catch {
                busy = false
                failed = tr("pc_err_other", String(describing: type(of: error)))
            }
        }
    }
}

/// Le programme pour ordinateur, proposé là où l'on cherche les vidéos de son ordinateur : l'adresse, ou se l'envoyer
/// (`ComputerAppCard` d'Android). Seulement quand aucun PC n'est en vue.
struct ComputerAppCard: View {
    /// La page du programme (décidée le 2026-12-22) : courte, parce qu'on la tape au clavier de l'ordinateur ; elle
    /// passe toute seule dans la langue du navigateur.
    static let page = "rollandostudio.com/tivicast/pc"

    var body: some View {
        VStack(alignment: .leading, spacing: 10) {
            HStack(spacing: 14) {
                IconBadge(icon: "desktopcomputer")
                Text(tr("net_pc_title")).font(AppFont.titleMedium).foregroundStyle(Palette.onSurface)
                    .frame(maxWidth: .infinity, alignment: .leading)
            }
            Text(tr("net_pc_body")).font(AppFont.bodyMedium).foregroundStyle(Palette.onSurface)
                .fixedSize(horizontal: false, vertical: true)
            VStack(alignment: .leading, spacing: 2) {
                Text(tr("net_pc_open")).font(AppFont.bodySmall).foregroundStyle(Palette.muted)
                Text(Self.page).font(AppFont.titleLarge).foregroundStyle(Palette.amber).textSelection(.enabled)
                    .minimumScaleFactor(0.7).lineLimit(1)
            }
            if let u = URL(string: "https://" + Self.page) {
                ShareLink(item: u) {
                    HStack(spacing: 8) {
                        Image(systemName: "square.and.arrow.up").font(.system(size: 16, weight: .semibold))
                        Text(tr("net_pc_send")).font(AppFont.labelLarge)
                    }
                    .frame(maxWidth: .infinity, minHeight: Metrics.buttonHeight)
                    .foregroundStyle(Palette.onPrimary)
                    .background(Palette.amber, in: Capsule())
                }
                .buttonStyle(PressStyle())
            }
        }
        .padding(16)
        .background(Palette.amber.opacity(0.12), in: RoundedRectangle(cornerRadius: Radius.panel))
        .padding(.top, 8)
    }
}
