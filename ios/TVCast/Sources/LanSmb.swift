import Foundation
import AMSMB2
import TVCastKit
#if canImport(Darwin)
import Darwin
#endif

/// Dossiers partagés du réseau (SMB) : un ordinateur Windows ou Mac, un NAS, une box avec un disque (`lan/Smb.kt`).
/// La bibliothèque AMSMB2 (libsmb2) parle SMB 2 et 3. La télé ne sait pas lire ces dossiers : le téléphone lit le
/// fichier par morceaux et le relaie (voir [LanPlayback]).
enum LanSmb {
    enum Failure: Error {
        /// Le partage demande un identifiant (ou refuse celui-ci).
        case needLogin
        /// Compte accepté, mais sans droit sur ce dossier.
        case denied
        /// L'appareil ne répond pas du tout (éteint, mauvaise adresse).
        case unreachable
        case badPath
    }

    // MARK: Connexions

    private static let lock = NSLock()
    /// Une connexion par appareil, identifiant, partage et usage (parcourir, lire) : AMSMB2 n'ouvre qu'un partage à la
    /// fois par connexion, et une lecture ne doit pas attendre un parcours.
    private static var managers: [String: SMB2Manager] = [:]

    private static func manager(host: String, port: Int, user: String?, password: String?, domain: String?, slot: String) -> SMB2Manager? {
        let key = "\(host):\(port)|\(user ?? "")|\(domain ?? "")|\(password?.hashValue ?? 0)|\(slot)"
        lock.lock(); defer { lock.unlock() }
        if let m = managers[key] { return m }
        var c = URLComponents()
        c.scheme = "smb"
        c.host = host
        if port > 0 && port != 445 { c.port = port }
        guard let url = c.url else { return nil }
        let cred = (user?.isEmpty == false) ? URLCredential(user: user!, password: password ?? "", persistence: .forSession) : nil
        guard let m = SMB2Manager(url: url, domain: domain ?? "", credential: cred) else { return nil }
        m.timeout = 20
        managers[key] = m
        return m
    }

    /// Connexion avec l'identifiant retenu pour cet appareil (sinon invité).
    private static func managerFor(host: String, port: Int, slot: String) -> SMB2Manager? {
        let c = LanStore.credentials(host: host, port: port)
        return manager(host: host, port: port, user: c?.user, password: c?.password, domain: c?.domain, slot: slot)
    }

    /// Ferme les connexions ouvertes (appareil oublié, autre identifiant) : rien ne reste en mémoire.
    static func closeAll() {
        lock.lock()
        let all = Array(managers.values)
        managers.removeAll()
        lock.unlock()
        for m in all { Task { try? await m.disconnectShare() } }
    }

    /// Refus d'accès (identifiant demandé ou refusé), par opposition à un appareil qui ne répond pas.
    private static func classify(_ e: Error, host: String, port: Int, named: Bool? = nil) -> Error {
        if let f = e as? Failure { return f }
        if !Lan.portOpen(host, port > 0 ? port : 445, timeoutMs: 1500) { return Failure.unreachable }
        if let p = e as? POSIXError {
            switch p.code {
            // libsmb2 : « nom ou mot de passe refusé » arrive en ECONNREFUSED ; accès refusé en EACCES / EPERM.
            case .EACCES, .EPERM:
                // En invité, un accès refusé veut dire qu'il faut un identifiant ; avec un compte, qu'il n'a pas le droit.
                return (named ?? hasAccount(host, port)) ? Failure.denied : Failure.needLogin
            case .ECONNREFUSED, .EAUTH, .ENEEDAUTH: return Failure.needLogin
            default: return e
            }
        }
        return Failure.needLogin
    }

    // MARK: Partages et dossiers

    /// Vérifie l'accès et retient l'appareil. [user] vide : accès invité. Lève [Failure.needLogin] si refusé.
    static func login(_ d: LanDevice, user: String?, password: String?, domain: String?, remember: Bool) async throws -> [LanFile] {
        let u = user?.trimmingCharacters(in: .whitespaces)
        guard let m = manager(host: d.host, port: d.port, user: u, password: password, domain: domain, slot: "login") else { throw Failure.badPath }
        let shares: [LanFile]
        do { shares = try await listShares(m, d) } catch { throw classify(error, host: d.host, port: d.port, named: u?.isEmpty == false) }
        let named = u?.isEmpty == false ? u : nil
        await MainActor.run {
            let store = LanStore.shared
            if remember {
                store.save(LanStore.Saved(kind: .share, name: d.name, host: d.host, port: d.port, user: named, domain: domain, share: d.share),
                           password: named != nil ? password : nil)
            } else if store.find(.share, d.host, d.port) == nil {
                store.save(LanStore.Saved(kind: .share, name: d.name, host: d.host, port: d.port, share: d.share))
            }
        }
        if !remember, let named {
            // Pas retenu : l'identifiant sert le temps de la session (connexion gardée en mémoire).
            sessionCredentials[d.host + ":\(d.port)"] = (named, password, domain)
        }
        closeAll()
        return shares
    }

    /// Identifiants donnés sans « Retenir » : valables jusqu'à la fermeture de l'appli.
    private static var sessionCredentials: [String: (String?, String?, String?)] = [:]

    /// Un identifiant (pas l'accès invité) sert déjà pour cet appareil.
    private static func hasAccount(_ host: String, _ port: Int) -> Bool {
        let u: String? = sessionCredentials[host + ":\(port)"]?.0 ?? LanStore.credentials(host: host, port: port)?.user
        return u?.isEmpty == false
    }

    private static func connection(_ host: String, _ port: Int, slot: String) -> SMB2Manager? {
        if let c = sessionCredentials[host + ":\(port)"] {
            return manager(host: host, port: port, user: c.0, password: c.1, domain: c.2, slot: slot)
        }
        return managerFor(host: host, port: port, slot: slot)
    }

    /// Partages de l'appareil, avec l'identifiant retenu.
    static func shares(_ d: LanDevice) async throws -> [LanFile] {
        guard let m = connection(d.host, d.port, slot: "ipc") else { throw Failure.badPath }
        do { return try await listShares(m, d) } catch { throw classify(error, host: d.host, port: d.port) }
    }

    private static func listShares(_ m: SMB2Manager, _ d: LanDevice) async throws -> [LanFile] {
        // Partage donné à la main : on vérifie seulement qu'il s'ouvre.
        if let s = d.share {
            try await m.connectShare(name: s)
            _ = try await m.contentsOfDirectory(atPath: "/")
            return [LanFile(name: s, folder: true, ref: s, device: d)]
        }
        let list = try await m.listShares()
        return list.map { $0.name }
            // C$, ADMIN$, IPC$ : partages cachés du système.
            .filter { !$0.hasSuffix("$") && $0.lowercased() != "print" }
            .map { LanFile(name: $0, folder: true, ref: $0, device: d) }
            .sorted(by: Lan.ordered)
    }

    /// Contenu d'un dossier ([ref] : « partage/dossier/sous-dossier ») : dossiers et médias, et les fiches « .nfo »
    /// quand [sidecars] (la vidéothèque s'en sert, le navigateur ne les montre pas).
    static func list(_ d: LanDevice, _ ref: String, sidecars: Bool = false) async throws -> [LanFile] {
        let parts = ref.split(separator: "/").map(String.init)
        guard let share = parts.first else { throw Failure.badPath }
        let path = parts.dropFirst().joined(separator: "/")
        guard let m = connection(d.host, d.port, slot: "l:" + share) else { throw Failure.badPath }
        let items: [[URLResourceKey: Any]]
        do {
            try await m.connectShare(name: share)
            items = try await m.contentsOfDirectory(atPath: path.isEmpty ? "/" : path)
        } catch {
            throw classify(error, host: d.host, port: d.port)
        }
        var out: [LanFile] = []
        for it in items {
            guard let name = it[.nameKey] as? String, !name.hasPrefix(".") else { continue }
            let isDir = it[.isDirectoryKey] as? Bool ?? false
            let date = it[.contentModificationDateKey] as? Date
            let r = ref + "/" + name
            if isDir {
                out.append(LanFile(name: name, folder: true, ref: r, device: d, date: date))
                continue
            }
            let kind = Lan.kindOf(nil, name)
            if kind == .other && !(sidecars && name.lowercased().hasSuffix(".nfo")) { continue }
            let size = (it[.fileSizeKey] as? Int64) ?? (it[.fileSizeKey] as? Int).map { Int64($0) }
            out.append(LanFile(name: name, folder: false, ref: r, kind: kind, mime: Lan.mimeOf(name), size: size, device: d, date: date))
        }
        return out.sorted(by: Lan.ordered)
    }

    // MARK: Adresse d'un fichier partagé

    /// « smb://192.168.1.40/Films/Dune.mkv » : l'adresse qui désigne le fichier partout (historique, « vu »).
    static func url(_ d: LanDevice, ref: String) -> String {
        var c = URLComponents()
        c.scheme = "smb"
        c.host = d.host
        if d.port > 0 && d.port != 445 { c.port = d.port }
        c.path = "/" + ref.split(separator: "/").joined(separator: "/")
        return c.string ?? "smb://\(d.host)/\(ref)"
    }

    /// (appareil, partage, chemin dans le partage) d'une adresse « smb:// ».
    static func parse(_ url: String) -> (host: String, port: Int, share: String, path: String)? {
        guard url.hasPrefix("smb://"), let c = URLComponents(string: url), let host = c.host else { return nil }
        let parts = c.path.split(separator: "/").map(String.init)
        guard parts.count >= 2 else { return nil }
        return (host, c.port ?? -1, parts[0], parts.dropFirst().joined(separator: "/"))
    }

    /// Taille d'un fichier partagé.
    static func size(_ url: String) async throws -> Int64 {
        guard let p = parse(url), let m = connection(p.host, p.port, slot: "p:" + p.share) else { throw Failure.badPath }
        do {
            try await m.connectShare(name: p.share)
            let a = try await m.attributesOfItem(atPath: p.path)
            if let n = a[.fileSizeKey] as? Int64 { return n }
            if let n = a[.fileSizeKey] as? Int { return Int64(n) }
            if let n = a[.fileSizeKey] as? UInt64 { return Int64(n) }
            throw Failure.badPath
        } catch {
            throw classify(error, host: p.host, port: p.port)
        }
    }

    /// Lit [length] octets à partir de [offset] (moins à la fin du fichier).
    static func read(_ url: String, offset: Int64, length: Int, slot: String = "p") async throws -> Data {
        guard let p = parse(url), let m = connection(p.host, p.port, slot: slot + ":" + p.share) else { throw Failure.badPath }
        let range = UInt64(offset)..<UInt64(offset + Int64(length))
        do {
            return try await m.contents(atPath: p.path, range: range)
        } catch {
            // Connexion tombée (veille du NAS, délai) : on se reconnecte une fois.
            try await m.connectShare(name: p.share)
            return try await m.contents(atPath: p.path, range: range)
        }
    }

    /// Un petit fichier entier (fiche « .nfo », affiche), [max] octets au plus.
    static func readSmall(_ url: String, max: Int = 512 * 1024) async throws -> Data {
        guard let p = parse(url), let m = connection(p.host, p.port, slot: "s:" + p.share) else { throw Failure.badPath }
        try await m.connectShare(name: p.share)
        return try await m.contents(atPath: p.path, range: UInt64(0)..<UInt64(max))
    }

    /// Le fichier lu par morceaux, pour le relais (la télé peut y avancer).
    static func provider(_ url: String) async throws -> ByteProvider {
        guard let p = parse(url), let m = connection(p.host, p.port, slot: "p:" + p.share) else { throw Failure.badPath }
        try await m.connectShare(name: p.share)
        let total = try await size(url)
        return ByteProvider(size: Int(total)) { off, len in
            try await LanSmb.read(url, offset: Int64(off), length: len)
        }
    }

    // MARK: Recherche sur le réseau

    /// Les appareils qui partagent des dossiers (port 445 ouvert) sur le réseau du téléphone, avec leur nom
    /// (NetBIOS pour Windows et les NAS, sinon le nom donné par la box).
    static func discover(onFound: @escaping @Sendable (LanDevice) -> Void) async {
        guard let me = LocalNet.localIPv4() else { return }
        let prefix = me.split(separator: ".").dropLast().joined(separator: ".")
        await withCheckedContinuation { (done: CheckedContinuation<Void, Never>) in
            let q = OperationQueue()
            q.maxConcurrentOperationCount = 48
            for i in 1...254 {
                let ip = "\(prefix).\(i)"
                if ip == me { continue }
                q.addOperation {
                    guard LocalNet.portOpen(ip, 445, timeoutMs: 400) else { return }
                    let name = netbiosName(ip) ?? reverseName(ip) ?? ip
                    onFound(LanDevice(kind: .share, name: name, host: ip))
                }
            }
            DispatchQueue.global(qos: .utility).async {
                q.waitUntilAllOperationsAreFinished()
                done.resume()
            }
        }
    }

    private static func reverseName(_ ip: String) -> String? {
        var addr = sockaddr_in()
        addr.sin_family = sa_family_t(AF_INET)
        addr.sin_len = UInt8(MemoryLayout<sockaddr_in>.size)
        guard inet_pton(AF_INET, ip, &addr.sin_addr) == 1 else { return nil }
        var buf = [CChar](repeating: 0, count: Int(NI_MAXHOST))
        let rc = withUnsafePointer(to: &addr) {
            $0.withMemoryRebound(to: sockaddr.self, capacity: 1) {
                getnameinfo($0, socklen_t(MemoryLayout<sockaddr_in>.size), &buf, socklen_t(buf.count), nil, 0, NI_NAMEREQD)
            }
        }
        guard rc == 0 else { return nil }
        let name = String(cString: buf)
        guard name != ip, let first = name.split(separator: ".").first else { return nil }
        return String(first)
    }

    /// Demande son nom à l'appareil (« état du nœud » NetBIOS, port 137).
    static func netbiosName(_ ip: String) -> String? {
        let fd = socket(AF_INET, SOCK_DGRAM, 0)
        guard fd >= 0 else { return nil }
        defer { close(fd) }
        var tv = timeval(tv_sec: 0, tv_usec: 700_000)
        setsockopt(fd, SOL_SOCKET, SO_RCVTIMEO, &tv, socklen_t(MemoryLayout<timeval>.size))
        var q = [UInt8](repeating: 0, count: 50)
        q[0] = 0x13; q[1] = 0x37 // identifiant de la requête
        q[5] = 1 // une question
        q[12] = 0x20
        // Nom « * » complété de zéros, codé en demi-octets (« CK » puis « AA »…).
        var raw = [UInt8](repeating: 0, count: 16)
        raw[0] = UInt8(ascii: "*")
        for i in 0..<16 {
            q[13 + 2 * i] = 65 + ((raw[i] >> 4) & 0xF)
            q[14 + 2 * i] = 65 + (raw[i] & 0xF)
        }
        q[47] = 0x21; q[49] = 1
        var addr = sockaddr_in()
        addr.sin_family = sa_family_t(AF_INET)
        addr.sin_len = UInt8(MemoryLayout<sockaddr_in>.size)
        addr.sin_port = in_port_t(UInt16(137).bigEndian)
        guard inet_pton(AF_INET, ip, &addr.sin_addr) == 1 else { return nil }
        let sent = withUnsafePointer(to: &addr) { ptr in
            ptr.withMemoryRebound(to: sockaddr.self, capacity: 1) { sa in
                q.withUnsafeBytes { sendto(fd, $0.baseAddress, q.count, 0, sa, socklen_t(MemoryLayout<sockaddr_in>.size)) }
            }
        }
        guard sent == q.count else { return nil }
        var buf = [UInt8](repeating: 0, count: 1024)
        let n = buf.withUnsafeMutableBytes { recv(fd, $0.baseAddress, 1024, 0) }
        guard n > 0 else { return nil }
        return parseNodeStatus(Array(buf.prefix(n)))
    }

    static func parseNodeStatus(_ b: [UInt8]) -> String? {
        guard b.count >= 57 else { return nil }
        let count = Int(b[56])
        for i in 0..<count {
            let o = 57 + i * 18
            if o + 18 > b.count { break }
            let suffix = b[o + 15]
            let group = (b[o + 16] & 0x80) != 0
            if !group && (suffix == 0x00 || suffix == 0x20) {
                let name = String(decoding: b[o..<(o + 15)], as: UTF8.self).trimmingCharacters(in: .whitespacesAndNewlines.union(.controlCharacters))
                return name.isEmpty ? nil : name
            }
        }
        return nil
    }
}
