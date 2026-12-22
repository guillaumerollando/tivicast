import Foundation
import Security
import SwiftUI

/// Appareils du réseau déjà ouverts, « vu » et avancement des vidéos, vidéos lancées et dossiers favoris
/// (`lan/LanStore.kt` d'Android). Le mot de passe d'un appareil va dans le trousseau d'iOS, réservé à ce téléphone
/// (pas de copie dans les sauvegardes vers un autre appareil) : ailleurs, l'appli le redemande simplement.
@MainActor
final class LanStore: ObservableObject {
    static let shared = LanStore()
    private let d = UserDefaults.standard

    struct Saved: Codable, Hashable {
        var kind: LanDevice.Kind
        var name: String
        var host: String
        var port: Int
        var user: String?
        var domain: String?
        var location: String?
        var usedAt: Double = 0
        var share: String?
        var key: String { "\(kind.rawValue):\(host):\(port)" }
        var device: LanDevice { LanDevice(kind: kind, name: name, host: host, port: port, location: location, share: share) }
    }

    /// Assez pour un foyer : au-delà, les plus anciens sont oubliés.
    private static let maxDevices = 20
    private static let devicesKey = "lan_devices"

    @Published private(set) var saved: [Saved] = []

    /// Tri des dossiers (« name », « recent », « year », « rating »), sens, « masquer les vus », titres sous les affiches.
    @Published var sort: String { didSet { d.set(sort, forKey: "lan_sort") } }
    @Published var sortDesc: Bool { didSet { d.set(sortDesc, forKey: "lan_sort_desc") } }
    @Published var hideWatched: Bool { didSet { d.set(hideWatched, forKey: "lan_hide_watched") } }
    @Published var showDetails: Bool { didSet { d.set(showDetails, forKey: "lan_show_details") } }

    init() {
        sort = d.string(forKey: "lan_sort") ?? "name"
        sortDesc = d.bool(forKey: "lan_sort_desc")
        hideWatched = d.bool(forKey: "lan_hide_watched")
        showDetails = d.bool(forKey: "lan_show_details")
        saved = Self.readSaved()
        folders = (d.data(forKey: "lan_folders").flatMap { try? JSONDecoder().decode([Folder].self, from: $0) }) ?? []
        known = (d.data(forKey: "lan_media").flatMap { try? JSONDecoder().decode([String: Known].self, from: $0) }) ?? [:]
        watched = readWatched()
        // Autre profil : ses « vu » à lui.
        Profiles.shared.onSwitch { [weak self] in
            guard let self else { return }
            self.flush()
            self.watched = self.readWatched()
        }
    }

    // MARK: Appareils retenus

    nonisolated static func readSaved() -> [Saved] {
        let v = UserDefaults.standard.data(forKey: devicesKey).flatMap { try? JSONDecoder().decode([Saved].self, from: $0) } ?? []
        return v.sorted { $0.usedAt > $1.usedAt }
    }

    func all() -> [Saved] { saved }

    func find(_ kind: LanDevice.Kind, _ host: String, _ port: Int) -> Saved? { Self.find(saved, kind, host, port) }

    nonisolated static func find(_ list: [Saved], _ kind: LanDevice.Kind, _ host: String, _ port: Int) -> Saved? {
        list.first { $0.kind == kind && $0.host.caseInsensitiveCompare(host) == .orderedSame && ($0.port == port || ($0.port <= 0 && port <= 0)) }
    }

    /// Identifiant et mot de passe retenus pour un ordinateur (lisible hors du fil principal).
    nonisolated static func credentials(host: String, port: Int) -> (user: String?, password: String?, domain: String?)? {
        guard let s = find(readSaved(), .share, host, port) else { return nil }
        return (s.user, s.user == nil ? nil : Keychain.get("pw:" + s.key), s.domain)
    }

    /// Retient l'appareil (le plus récent d'abord) ; [password] : rangé dans le trousseau.
    func save(_ s0: Saved, password: String? = nil) {
        var s = s0
        s.usedAt = Date().timeIntervalSince1970
        let before = Self.readSaved()
        let list = Array(([s] + before.filter { $0.key != s.key }).prefix(Self.maxDevices))
        let kept = Set(list.map(\.key))
        for old in before where !kept.contains(old.key) { Keychain.remove("pw:" + old.key) }
        if let password { Keychain.set(password, for: "pw:" + s.key) } else if s.user == nil { Keychain.remove("pw:" + s.key) }
        write(list)
    }

    func forget(_ key: String) {
        write(Self.readSaved().filter { $0.key != key })
        Keychain.remove("pw:" + key)
    }

    private func write(_ list: [Saved]) {
        if let data = try? JSONEncoder().encode(list) { d.set(data, forKey: Self.devicesKey) }
        saved = list.sorted { $0.usedAt > $1.usedAt }
        NetworkModel.shared.reload()
    }

    // MARK: Vu, commencé

    struct Watch: Codable, Hashable {
        var pos: Double
        var dur: Double
        var done: Bool
        /// Quand (secondes depuis 1970), pour garder le plus récent.
        var at: Double = 0
        /// Retirée de « Reprendre » à cette date (le retrait part au PC relié, qui la retire aussi).
        var removed: Bool?
        var finished: Bool { ResumeRule.finished(pos, dur, done: done) }
        var progress: Double? { dur > 0 && pos >= ResumeRule.min && !finished ? pos / dur : nil }
        var resumeAt: Double { ResumeRule.at(pos, dur, finished: finished) }
    }

    private static let maxWatch = 800
    @Published private(set) var watched: [String: Watch] = [:]
    private var lastWrite = Date.distantPast
    private var dirty = false

    private func readWatched() -> [String: Watch] {
        d.data(forKey: Profiles.shared.key("lan_watched")).flatMap { try? JSONDecoder().decode([String: Watch].self, from: $0) } ?? [:]
    }

    /// Où reprendre cette vidéo, ou 0.
    func resumeAt(_ url: String) -> Double { watched[url]?.resumeAt ?? 0 }

    /// Avancement pendant la lecture (appelé par le contrôleur). Suivi : les vidéos du réseau, et ce qui a déjà été
    /// marqué ; pas chaque vidéo d'un site.
    func progress(url: String, pos: Double, dur: Double, done: Bool = false, force: Bool = false) {
        guard isLan(url) || force || watched[url] != nil else { return }
        let w = Watch(pos: pos, dur: dur, done: done || (watched[url]?.done == true && pos < 1), at: Date().timeIntervalSince1970)
        store(url, w, now: done || force)
    }

    func finished(_ url: String) {
        let w = watched[url]
        progress(url: url, pos: w?.pos ?? 0, dur: w?.dur ?? 0, done: true, force: true)
    }

    /// « Pas vu » (bouton « Vu » touché de nouveau) : on repart du début.
    func unmark(_ url: String) {
        guard let w = watched[url] else { return }
        store(url, Watch(pos: 0, dur: w.dur, done: false, at: Date().timeIntervalSince1970), now: true)
    }

    private func store(_ url: String, _ w: Watch, now: Bool) {
        var next = watched
        next[url] = w
        if next.count > Self.maxWatch {
            for (k, _) in next.sorted(by: { $0.value.at < $1.value.at }).prefix(next.count - Self.maxWatch) { next[k] = nil }
        }
        watched = next
        dirty = true
        // Pendant la lecture, sur le disque au plus 30 s après ; « vu » tout de suite.
        if now || Date().timeIntervalSince(lastWrite) > 30 { flush() }
    }

    /// Cartes de « Reprendre » retirées (ou historique effacé) : un relevé daté « removed » par clé (adresse, ou page
    /// d'une vidéo de site), qui part au PC relié ; « vu » et l'avancement sont gardés.
    func removed(_ urls: [String]) {
        guard !urls.isEmpty else { return }
        let now = Date().timeIntervalSince1970
        for u in Set(urls) {
            let w = watched[u]
            store(u, Watch(pos: w?.pos ?? 0, dur: w?.dur ?? 0, done: w?.done ?? false, at: now, removed: true), now: false)
        }
        flush()
    }

    /// Relevés venus du PC relié : par vidéo, le plus récent gagne.
    func mergeWatched(_ from: [String: Watch]) {
        var changed = false
        for (u, w) in from where (watched[u]?.at ?? -1) < w.at {
            store(u, w, now: false)
            changed = true
        }
        if changed { flush() }
    }

    /// Écrit tout de suite ce qui attend.
    func flush() {
        guard dirty else { return }
        if let data = try? JSONEncoder().encode(watched) { d.set(data, forKey: Profiles.shared.key("lan_watched")) }
        dirty = false
        lastWrite = Date()
    }

    // MARK: Vidéos lancées depuis le réseau (« Reprendre », épisode suivant)

    struct Known: Codable, Hashable {
        var title: String
        var device: String
        var host: String
        var port: Int
        var smb: Bool
        var mime: String?
        var file: String?
        var poster: String?
        var backdrop: String?
        var logo: String?
        var season: Int?
        var episode: Int?
        var next: String?
        var t: Double
    }

    private static let maxMedia = 300
    private var known: [String: Known] = [:]

    func remember(_ m: LanMedia, device: LanDevice?) {
        let prev = known[m.url]
        known[m.url] = Known(title: m.title, device: device?.name ?? prev?.device ?? "", host: device?.host ?? prev?.host ?? "",
                             port: device?.port ?? prev?.port ?? -1, smb: device?.kind == .share || m.url.hasPrefix("smb://"),
                             mime: m.mime, file: m.fileName, poster: m.poster, backdrop: m.backdrop, logo: m.logo,
                             season: m.season, episode: m.episode, next: m.nextUrl, t: Date().timeIntervalSince1970)
        if known.count > Self.maxMedia {
            for (k, _) in known.sorted(by: { $0.value.t < $1.value.t }).prefix(known.count - Self.maxMedia) { known[k] = nil }
        }
        if let data = try? JSONEncoder().encode(known) { d.set(data, forKey: "lan_media") }
    }

    func isLan(_ url: String) -> Bool { known[url] != nil || url.hasPrefix("smb://") || PcLink.owns(url) }

    /// De quoi relancer une vidéo du réseau sans repasser par son dossier (reprise comprise).
    func mediaFor(_ url: String) -> LanMedia? {
        guard let o = known[url] else { return nil }
        return LanMedia(url: url, title: o.title, mime: o.mime, fileName: o.file, poster: o.poster, backdrop: o.backdrop,
                        logo: o.logo, season: o.season, episode: o.episode, nextUrl: o.next, startSec: resumeAt(url))
    }

    /// L'épisode qui suit (« Épisode suivant »), s'il est connu.
    func nextMedia(after url: String) -> LanMedia? {
        known[url]?.next.flatMap { mediaFor($0) }
    }

    /// Nom de l'appareil d'où vient la vidéo (pour « … ne répond pas »).
    func deviceName(_ url: String) -> String {
        if let n = known[url]?.device, !n.isEmpty { return n }
        return URL(string: url)?.host ?? ""
    }

    // MARK: Dossiers favoris (★)

    /// Un dossier du réseau mis en favori : il ressort sur l'accueil, ouvert d'un appui.
    struct Folder: Codable, Hashable, Identifiable {
        var kind: LanDevice.Kind
        var host: String
        var port: Int
        var deviceName: String
        var ref: String
        var title: String
        var share: String?
        var location: String?
        /// Personnalisation : nom affiché, icône (« movie », « series »…), couleur (0xRRGGBB).
        var label: String?
        var icon: String?
        var color: UInt32?

        var key: String { "\(kind.rawValue):\(host):\(port):\(ref)" }
        var id: String { key }
        /// Nom sur l'accueil : celui choisi, sinon celui du dossier.
        var name: String { label.flatMap { $0.trimmingCharacters(in: .whitespaces).isEmpty ? nil : $0 } ?? title }
        func device() -> LanDevice { LanDevice(kind: kind, name: deviceName, host: host, port: port, location: location, share: share) }
    }

    private static let maxFolders = 30
    @Published private(set) var folders: [Folder] = []

    func isFolder(_ d: LanDevice, _ ref: String) -> Bool {
        folders.contains { $0.kind == d.kind && $0.host == d.host && $0.port == d.port && $0.ref == ref }
    }

    /// Ajoute le dossier aux favoris, ou l'en retire ; vrai s'il vient d'être ajouté.
    @discardableResult
    func toggleFolder(_ d: LanDevice, ref: String, title: String) -> Bool {
        let f = Folder(kind: d.kind, host: d.host, port: d.port, deviceName: d.name, ref: ref, title: title, share: d.share, location: d.location)
        if folders.contains(where: { $0.key == f.key }) {
            saveFolders(folders.filter { $0.key != f.key })
            return false
        }
        saveFolders(Array((folders + [f]).suffix(Self.maxFolders)))
        return true
    }

    func removeFolder(_ key: String) { saveFolders(folders.filter { $0.key != key }) }

    /// Nom, icône et couleur d'un favori (vides : ceux d'origine).
    func customizeFolder(_ key: String, label: String?, icon: String?, color: UInt32?) {
        saveFolders(folders.map { f in
            guard f.key == key else { return f }
            var x = f
            let l = label?.trimmingCharacters(in: .whitespaces)
            x.label = (l?.isEmpty == false && l != f.title) ? l : nil
            x.icon = icon
            x.color = color
            return x
        })
    }

    func folder(_ key: String) -> Folder? { folders.first { $0.key == key } }

    private func saveFolders(_ next: [Folder]) {
        folders = next
        if let data = try? JSONEncoder().encode(next) { d.set(data, forKey: "lan_folders") }
    }
}

/// Le trousseau d'iOS : mots de passe des ordinateurs, gardés sur ce téléphone seulement.
enum Keychain {
    private static let service = "com.rollandostudio.universaltvcast.lan"

    private static func query(_ account: String) -> [String: Any] {
        [kSecClass as String: kSecClassGenericPassword, kSecAttrService as String: service, kSecAttrAccount as String: account]
    }

    static func set(_ value: String, for account: String) {
        SecItemDelete(query(account) as CFDictionary)
        var q = query(account)
        q[kSecValueData as String] = Data(value.utf8)
        q[kSecAttrAccessible as String] = kSecAttrAccessibleWhenUnlockedThisDeviceOnly
        SecItemAdd(q as CFDictionary, nil)
    }

    static func get(_ account: String) -> String? {
        var q = query(account)
        q[kSecReturnData as String] = true
        q[kSecMatchLimit as String] = kSecMatchLimitOne
        var out: CFTypeRef?
        guard SecItemCopyMatching(q as CFDictionary, &out) == errSecSuccess, let data = out as? Data else { return nil }
        return String(data: data, encoding: .utf8)
    }

    static func remove(_ account: String) {
        SecItemDelete(query(account) as CFDictionary)
    }
}
