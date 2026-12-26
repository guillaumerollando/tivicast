import AVFoundation
import Combine
import CryptoKit
import Foundation
import SwiftUI
import UIKit

// Ce que le téléphone met en commun avec un PC relié, tant qu'on le suit (`pc/Pc.kt`, `PcShare.kt`, `PcProfiles.kt`,
// `PcLook.kt`, `PcChannels.kt`, `PcSources.kt`, `PcHome.kt` d'Android ; contrat : `openapi.yaml` de tivicast-desktop) :
// - où l'on en est de chaque vidéo, retraits de « Reprendre » compris, et l'image de sa carte (`/v1/history`) ;
// - les profils de la famille (`/v1/profiles`), la personnalisation (`/v1/look`) et « À voir » (`/v1/watchlist`) ;
// - les chaînes (`/v1/channels`), les abonnements, disques réseau, listes, sources ouvertes et favoris de l'accueil
//   (`/v1/library`), et ce qui a été ajouté, changé ou retiré sur le PC (`/v1/sources`, `/v1/home`).
// Chaque partie s'arrête d'elle-même face à un programme du PC d'avant elle (réponse autre que « pc_injoignable »).
// Les demandes contiennent des mots de passe (abonnements, partages) : rien n'est écrit dans le journal.

/// Un signal « à refaire » : plusieurs coups d'affilée n'en font qu'un.
final class PcTicker: @unchecked Sendable {
    let stream: AsyncStream<Void>
    private let cont: AsyncStream<Void>.Continuation
    init() { (stream, cont) = AsyncStream.makeStream(of: Void.self, bufferingPolicy: .bufferingNewest(1)) }
    func poke() { cont.yield() }
    func finish() { cont.finish() }
}

extension PcLink {
    enum Part: String, CaseIterable { case history, profiles, look, channels, library, sources, home, watchlist }

    /// Signale à la partie [part] de l'échange avec ce PC qu'il y a du nouveau.
    func poke(_ id: String, _ part: Part) { tickers["\(id):\(part.rawValue)"]?.poke() }

    /// Tout ce qui se met en commun avec ce PC, jusqu'à ce que le suivi s'arrête (tâche annulée).
    func give(_ id: String) async {
        var mine: [Part: PcTicker] = [:]
        for p in Part.allCases {
            let t = PcTicker()
            tickers["\(id):\(p.rawValue)"]?.finish()
            tickers["\(id):\(p.rawValue)"] = t
            mine[p] = t
            t.poke()
        }
        let ticks = mine
        defer { for (p, t) in ticks { t.finish(); if tickers["\(id):\(p.rawValue)"] === t { tickers["\(id):\(p.rawValue)"] = nil } } }
        // Ce qui change ici relance l'envoi (regroupé : plusieurs changements d'affilée, un seul envoi).
        let watch = Task { @MainActor [weak self] in await self?.watchChanges(id) }
        defer { watch.cancel() }
        await withTaskGroup(of: Void.self) { g in
            for (p, t) in ticks { g.addTask { await self.loop(id, p, t) } }
        }
    }

    /// Refait la partie [part] à chaque signal. Un PC injoignable : on réessaiera au prochain ; une autre erreur
    /// (programme du PC d'avant cette partie, `introuvable`) : la partie s'arrête jusqu'à la prochaine liaison.
    private func loop(_ id: String, _ part: Part, _ t: PcTicker) async {
        for await _ in t.stream {
            if Task.isCancelled { return }
            do {
                switch part {
                case .history: try await exchangeHistory(id)
                case .profiles: try await shareProfiles(id)
                case .look: try await shareLook(id)
                case .channels: try await giveChannels(id)
                case .library: try await giveLibrary(id)
                case .sources: try await takeSources(id)
                case .home: try await takeHome(id)
                case .watchlist: try await shareWatchlist(id)
                }
            } catch let e as PcError {
                if e.code != PcError.unreachable { return }
            } catch {}
            try? await Task.sleep(for: .seconds(1))
        }
    }

    private func watchChanges(_ id: String) async {
        var bag = Set<AnyCancellable>()
        func on<P: Publisher>(_ p: P, _ wait: Double, _ parts: [Part]) where P.Failure == Never {
            p.map { _ in () }.debounce(for: .seconds(wait), scheduler: RunLoop.main)
                .sink { [weak self] in for x in parts { self?.poke(id, x) } }.store(in: &bag)
        }
        on(History.shared.$items.dropFirst(), 4, [.history])
        on(LanStore.shared.$watched.dropFirst(), 4, [.history])
        on(Profiles.shared.$all.dropFirst(), 0.8, [.profiles])
        on(Profiles.shared.$current.dropFirst(), 0.8, [.profiles, .history])
        on(Profiles.shared.$mainProfile.dropFirst(), 0.8, [.profiles])
        on(Look.shared.$lookAt.dropFirst(), 0.5, [.look])
        on(Watchlist.shared.$rev.dropFirst(), 0.8, [.watchlist])
        let iptv = IptvStore.shared
        let lib = Library.shared
        for p in [iptv.$lists.map { _ in () }.eraseToAnyPublisher(), iptv.$favs.map { _ in () }.eraseToAnyPublisher(),
                  iptv.$hidden.map { _ in () }.eraseToAnyPublisher(), iptv.$recents.map { _ in () }.eraseToAnyPublisher()] {
            on(p.dropFirst(), 1.5, [.channels, .library])
        }
        for p in [lib.$freeFilms.map { _ in () }.eraseToAnyPublisher(), lib.$peertube.map { _ in () }.eraseToAnyPublisher(),
                  lib.$archive.map { _ in () }.eraseToAnyPublisher(), lib.$services.map { _ in () }.eraseToAnyPublisher(),
                  lib.$bookmarks.map { _ in () }.eraseToAnyPublisher(), lib.$favOrder.map { _ in () }.eraseToAnyPublisher(),
                  Videotheque.shared.$roots.map { _ in () }.eraseToAnyPublisher(), Videotheque.shared.$items.map { _ in () }.eraseToAnyPublisher(),
                  LanStore.shared.$folders.map { _ in () }.eraseToAnyPublisher(), AmbianceEngine.shared.$presets.map { _ in () }.eraseToAnyPublisher(),
                  Supporter.shared.$unlocked.map { _ in () }.eraseToAnyPublisher()] {
            on(p.dropFirst(), 2.5, [.library])
        }
        // Pendant une lecture, au plus une fois par minute.
        while !Task.isCancelled {
            try? await Task.sleep(for: .seconds(60))
            if !Task.isCancelled { poke(id, .history) }
        }
        bag.removeAll()
    }

    /// Un événement du PC : la partie concernée se refait.
    func event(_ id: String, _ type: String) {
        switch type {
        case "history_changed": poke(id, .history)
        case "profiles_changed": poke(id, .profiles)
        case "look_changed": poke(id, .look)
        case "sources_changed": poke(id, .sources)
        case "home_changed": poke(id, .home)
        case "watchlist_changed": poke(id, .watchlist)
        case "cast_changed": PcCast.shared.changed(id)
        default: break
        }
    }

    // MARK: - Historique (« Reprendre »)

    /// La clé commune d'une adresse d'ici avec ce PC : « pc:<vidéo> » pour une de ses vidéos, « smb:<appareil>/<chemin> »
    /// pour un partage, sinon l'adresse web ; nil : rien que ce PC sache rouvrir.
    nonisolated static func shareKey(_ url: String, pc: String) -> String? {
        if url.hasPrefix("http://") || url.hasPrefix("https://") { return url }
        if let p = parse(url) { return p.pc == pc ? "pc:\(p.video)" : nil }
        guard url.hasPrefix("smb://"), let c = URLComponents(string: url), let host = c.host else { return nil }
        let path = c.path.split(separator: "/").map(String.init)
        guard path.count >= 2 else { return nil }
        let at = c.port.map { $0 != 445 ? "\(host):\($0)" : host } ?? host
        return "smb:\(at)/\(path.joined(separator: "/"))"
    }

    /// L'adresse d'ici d'une clé ; nil : pas (ou plus) une vidéo que ce téléphone connaît.
    func localUrl(_ key: String, pc: String) -> String? {
        if key.hasPrefix("pc:") {
            let v = String(key.dropFirst(3))
            guard let i = known(pc)?.items[v] else { return nil }
            return Self.url(pc, ref: "\(i.id)/\(i.name)")
        }
        if key.hasPrefix("smb:") {
            let rest = key.dropFirst(4)
            guard let slash = rest.firstIndex(of: "/") else { return nil }
            let at = String(rest[..<slash])
            var c = URLComponents()
            c.scheme = "smb"
            if let colon = at.lastIndex(of: ":"), let port = Int(at[at.index(after: colon)...]) {
                c.host = String(at[..<colon]); c.port = port
            } else { c.host = at }
            c.path = "/" + rest[rest.index(after: slash)...].split(separator: "/").joined(separator: "/")
            return c.string
        }
        return key.hasPrefix("http") ? key : nil
    }

    private static func image(_ s: Any?) -> String? {
        guard let s = s as? String, s.hasPrefix("http"), !s.hasSuffix("null") else { return nil }
        return s
    }

    /// L'historique d'un autre profil que celui de départ ne s'échange qu'avec un PC qui connaît les profils : un PC
    /// d'avant le mettrait dans son unique historique, mêlé à celui de tout le monde.
    private func canShareHistory(_ id: String) -> Bool { Profiles.shared.current == Profiles.main || withProfiles.contains(id) }

    /// Les cartes de « Reprendre » à partager, par clé (`History.shareKey`), la plus récente de chaque clé. Comme
    /// Android : ni l'accueil d'un site ni une vidéo courte ; ni vidéo de site pour un profil enfant.
    private func sharedCards() -> [String: HistoryItem] {
        let kid = Profiles.shared.kid
        var out: [String: HistoryItem] = [:]
        for c in History.shared.items.sorted(by: { $0.date > $1.date }) {
            if IptvStore.shared.recents.contains(where: { $0.url == c.url }) { continue }  // chaîne en direct
            if let page = c.page {
                let home = Bookmark(title: "", url: page).isSite
                if kid || home || (1...600).contains(c.duration) { continue }
            }
            guard let k = c.shareKey, out[k] == nil else { continue }
            out[k] = c
        }
        return out
    }

    private func entry(_ key: String, _ w: LanStore.Watch, title: String?, poster: String?, card: HistoryItem?) -> [String: Any] {
        var o: [String: Any] = ["key": key, "pos": w.pos, "dur": w.dur, "done": w.finished, "at": Int64(w.at * 1000)]
        if w.removed == true { o["removed"] = true }
        if let t = title?.trimmingCharacters(in: .whitespaces), !t.isEmpty { o["title"] = String(t.prefix(100)) }
        if let p = Self.image(poster) { o["poster"] = p }
        if let card, card.shareKey == key { if card.page != nil { o["web"] = true } else { o["link"] = true } }
        return o
    }

    /// Où l'on en est de chaque vidéo, en commun avec le PC : par vidéo, le plus récent gagne, retraits compris.
    func exchangeHistory(_ id: String) async throws {
        guard saved(id) != nil, canShareHistory(id) else { return }
        // Le profil de ces relevés : ce que le PC rend n'ira que dans celui-là (changé entre-temps : rien n'est repris).
        let profile = Profiles.shared.current
        let mine = LanStore.shared.watched
        let history = History.shared
        let cards = sharedCards()
        // L'adresse passagère d'une vidéo de site ne part pas : c'est sa page qui compte.
        let streams = Set(history.items.filter { $0.page != nil && $0.page != $0.url }.map(\.url))
        var out: [[String: Any]] = []
        for (url, w0) in mine {
            if streams.contains(url) && cards[url] == nil { continue }
            guard let k = Self.shareKey(url, pc: id) else { continue }
            let here = cards[url] ?? history.items.first { $0.url == url }
            // Relancée ici depuis son retrait : la carte compte, plus le retrait.
            var w = w0
            if let c = here, c.date.timeIntervalSince1970 > w.at {
                w = LanStore.Watch(pos: c.position, dur: c.duration, done: w0.done && c.position < 1, at: c.date.timeIntervalSince1970)
            }
            let lan = LanStore.shared.mediaFor(url)
            out.append(entry(k, w, title: here?.title ?? lan?.title, poster: here?.image ?? lan?.backdrop ?? lan?.poster, card: cards[url]))
        }
        for (k, c) in cards where mine[k] == nil {
            out.append(entry(k, LanStore.Watch(pos: c.position, dur: c.duration, done: false, at: c.date.timeIntervalSince1970),
                             title: c.title, poster: c.image, card: c))
        }
        let reply = try await ask(id, "POST", "/v1/history", ["entries": out, "profile": profile], timeout: 30)
        guard Profiles.shared.current == profile else { return }
        func card(_ url: String) -> HistoryItem? { history.items.first { $0.url == url } ?? history.items.first { $0.page == url } }
        // « posters » : l'image que le PC connaît d'une vidéo envoyée sans image, pour une carte qui n'en a pas.
        for (k, v) in reply["posters"] as? [String: Any] ?? [:] {
            if let img = Self.image(v), let u = localUrl(k, pc: id), let c = card(u) { history.setImage(c.url, img, onlyIfMissing: true) }
        }
        var incoming: [String: LanStore.Watch] = [:]
        var removed: [String: Double] = [:]
        let pc = saved(id)?.device
        for e in reply["entries"] as? [[String: Any]] ?? [] {
            guard let key = e["key"] as? String, let u = localUrl(key, pc: id) else { continue }
            let num = { (k: String) in (e[k] as? NSNumber)?.doubleValue ?? 0 }
            let gone = (e["removed"] as? Bool) == true
            let w = LanStore.Watch(pos: num("pos"), dur: num("dur"), done: (e["done"] as? Bool) == true, at: num("at") / 1000, removed: gone ? true : nil)
            incoming[u] = w
            // Retirée de « Reprendre » sur le PC : retirée ici aussi (plus bas), sans y revenir.
            if gone { removed[u] = w.at; continue }
            let poster = Self.image(e["poster"])
            let at = Date(timeIntervalSince1970: w.at)
            if let c = card(u) {
                if let poster { history.setImage(c.url, poster, onlyIfMissing: true) }
                history.merge(url: c.url, title: c.title, image: nil, page: c.page, position: w.pos, duration: w.dur, date: at)
                continue
            }
            // Commencée sur le PC : dans « Reprendre » ici aussi. Une vidéo d'un site lancée dans le navigateur du PC
            // (« web ») n'a pas de vidéo à lire ici : seulement si sa carte existe déjà.
            if (e["web"] as? Bool) == true || w.resumeAt <= 0 { continue }
            let p = Self.parse(u)
            let title = (p.flatMap { known(id)?.items[$0.video] }.map { FileName.parse($0.name).title }) ?? (e["title"] as? String ?? "")
            guard !title.isEmpty else { continue }
            if let p {
                let f = FileName.parse(p.name)
                LanStore.shared.remember(LanMedia(url: u, title: e["title"] as? String ?? title, fileName: p.name, poster: poster,
                                                  season: f.season, episode: f.episode), device: pc)
            }
            history.merge(url: u, title: e["title"] as? String ?? title, image: poster, page: nil, position: w.pos, duration: w.dur, date: at)
        }
        LanStore.shared.mergeWatched(incoming)
        // « art » : l'image de la carte du PC, qui remplace celle d'ici (les deux cartes ont la même image).
        for (k, v) in reply["art"] as? [String: Any] ?? [:] {
            if let img = Self.image(v), let u = localUrl(k, pc: id), let c = card(u) { history.setImage(c.url, img, onlyIfMissing: false) }
        }
        // Retirée sur le PC après sa dernière lecture ici : la carte part (le retrait est déjà dans les relevés).
        for (u, at) in removed {
            if let c = card(u), c.date.timeIntervalSince1970 <= at { history.remove(c.url, tell: false) }
        }
    }

    /// L'image qu'un PC relié tire lui-même d'une de ses vidéos (`POST /v1/poster` avec sa clé), gardée ici.
    func still(_ url: String) async -> String? {
        guard let p = Self.parse(url) else { return nil }
        let dir = FileManager.default.urls(for: .cachesDirectory, in: .userDomainMask)[0].appendingPathComponent("recent-art", isDirectory: true)
        let out = dir.appendingPathComponent("pc-\(p.pc.prefix(12))-\(p.video).jpg")
        if FileManager.default.fileExists(atPath: out.path) { return out.absoluteString }
        guard let r = try? await ask(p.pc, "POST", "/v1/poster", ["key": "pc:\(p.video)", "profile": Profiles.shared.current], timeout: 30),
              let b = r["image"] as? String, let data = Data(base64Encoded: b) else { return nil }
        try? FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
        guard (try? data.write(to: out)) != nil else { return nil }
        return out.absoluteString
    }

    // MARK: - Profils et personnalisation

    /// La liste des profils en commun avec le PC : la réunion des deux, et le profil choisi pour ce téléphone s'il l'a
    /// changé dans sa fenêtre. Aussi depuis un profil enfant : la liste est celle de la famille.
    func shareProfiles(_ id: String) async throws {
        let ps = Profiles.shared
        let r = try await ask(id, "POST", "/v1/profiles", ["profiles": ps.listJson(), "current": ps.current, "main": ps.mainJson()])
        if let l = r["profiles"] as? [[String: Any]] { ps.mergeFrom(l) }
        if let m = r["main"] as? [String: Any] { ps.mainFrom(m) }
        if let to = r["switch"] as? String, to != ps.current, to == Profiles.main || ps.all.contains(where: { $0.id == to }) {
            ps.switchTo(to)
            if ps.current == to {
                let name = saved(id)?.name ?? "PC"
                say(to == Profiles.main && ps.mainProfile.name.isEmpty ? tr("pc_profile_set_main", name) : tr("pc_profile_set", name, ps.nameOf(to)))
            }
        }
        // L'historique des autres profils peut partir.
        if withProfiles.insert(id).inserted { poke(id, .history) }
    }

    /// La couleur et le noir intégral en commun avec le PC : le choix le plus récent gagne (le téléphone à égalité).
    func shareLook(_ id: String) async throws {
        let l = Look.shared
        let r = try await ask(id, "POST", "/v1/look", ["accent": l.accent.rawValue, "oled": l.oled, "at": l.lookAt])
        guard let at = (r["at"] as? NSNumber)?.int64Value, at > l.lookAt else { return }
        l.fromPc(accent: (r["accent"] as? String).flatMap { Look.Accent(rawValue: $0.lowercased()) }, oled: (r["oled"] as? Bool) == true, at: at)
    }

    /// « À voir » en commun avec le PC : toutes les listes (une par profil) partent, les deux côtés gardent leur
    /// réunion (le changement le plus récent gagne pour chaque titre).
    func shareWatchlist(_ id: String) async throws {
        let w = Watchlist.shared
        let r = try await ask(id, "POST", "/v1/watchlist", ["lists": w.allForPc()], timeout: 30)
        if let l = r["lists"] as? [String: Any] { w.mergeFromPc(l) }
    }

    // MARK: - Chaînes

    private static func hash(_ o: Any, _ version: String) -> String {
        let data = (try? JSONSerialization.data(withJSONObject: o, options: [.sortedKeys])) ?? Data()
        return PcCrypto.b64(Data(SHA256.hash(data: Data(version.utf8) + data)))
    }

    /// Les chaînes de ce téléphone, données au PC pour qu'il les montre aussi : seulement si le PC ne les a pas déjà.
    /// Pas depuis un profil enfant.
    func giveChannels(_ id: String) async throws {
        let s = IptvStore.shared
        guard !Profiles.shared.kid else { return }
        var fromLists: [Iptv.Channel] = []
        for p in s.lists { fromLists += await s.channels(p.id) }
        var list: [Iptv.Channel] = []
        var seen = Set<String>()
        for c in s.favs + s.recents + fromLists where !s.hidden.contains(c.url) && seen.insert(c.url).inserted {
            list.append(c)
            if list.count >= 30_000 { break }
        }
        let fav = Set(s.favs.map(\.url))
        // Quand une chaîne regardée l'a été, d'après la liste des récentes (la plus récente d'abord).
        let recentRank = Dictionary(s.recents.enumerated().map { ($1.url, $0) }, uniquingKeysWith: { a, _ in a })
        let now = Int64(Date().timeIntervalSince1970 * 1000)
        var channels: [[String: Any]] = []
        for c in list {
            var o: [String: Any] = ["name": c.name, "url": c.url]
            if let l = c.logo ?? (fav.contains(c.url) || c.group == nil ? s.logoFor(name: c.name, url: c.url) : nil) { o["logo"] = l }
            if let g = c.group { o["group"] = g }
            if let p = c.page { o["page"] = p }
            if fav.contains(c.url) { o["fav"] = true }
            if let r = recentRank[c.url] { o["seen"] = now - Int64(r) * 60_000 }
            let h = c.headers.filter { ["User-Agent", "Referer"].contains($0.key) }
            if !h.isEmpty { o["headers"] = h }
            if let t = c.tvgId { o["tvg"] = t }
            if let k = c.country { o["country"] = k }
            channels.append(o)
        }
        // L'heure « vue » est approchée d'après l'ordre des récentes : elle ne doit pas changer l'empreinte à chaque fois.
        let stable = channels.map { c -> [String: Any] in var x = c; if x["seen"] != nil { x["seen"] = recentRank[c["url"] as? String ?? ""] }; return x }
        let hidden = (fromLists + s.recents).filter { s.hidden.contains($0.url) }.prefix(30_000).map { c -> [String: Any] in
            var o: [String: Any] = ["name": c.name, "url": c.url]
            if let l = c.logo { o["logo"] = l }
            return o
        }
        let guides = s.guideUrls().map { g -> [String: Any] in g.byCountry ? ["url": g.url, "byCountry": true] : ["url": g.url] }
        let hash = Self.hash(["c": stable, "h": hidden, "g": guides], "2")
        if (try await ask(id, "GET", "/v1/channels"))["hash"] as? String == hash { return }
        var body: [String: Any] = ["hash": hash, "channels": channels]
        if !hidden.isEmpty { body["hidden"] = hidden }
        if !guides.isEmpty { body["guides"] = guides }
        _ = try await ask(id, "PUT", "/v1/channels", body, timeout: 60)
    }

    // MARK: - Sources et favoris (/v1/library)

    private var prefs: UserDefaults { .standard }
    private func sourcesSeen(_ id: String) -> Int64 { (prefs.object(forKey: "pc_sources_seen:\(id)") as? NSNumber)?.int64Value ?? 0 }
    private func homeSeen(_ id: String) -> Int64 { (prefs.object(forKey: "pc_home_seen:\(id)") as? NSNumber)?.int64Value ?? 0 }
    /// Listes importées ici pour ce PC : identifiant d'ici → identifiant sur le PC.
    private func pcIds(_ id: String) -> [String: String] { prefs.dictionary(forKey: "pc_sources_ids:\(id)") as? [String: String] ?? [:] }

    /// Les sources ouvertes d'ici, en codes du PC.
    private func openSources() -> [String: Any] {
        let lib = Library.shared
        var on: [String] = FreeServices.Service.allCases.filter { lib.services.contains($0) }.map { $0.rawValue.uppercased() }
        if lib.peertube { on.append("PEERTUBE") }
        if lib.archive { on.append("ARCHIVE") }
        return ["on": on, "free": lib.freeFilms]
    }

    /// Les abonnements, disques réseau, listes, dossiers, favoris et sources ouvertes de ce téléphone, pour que le PC
    /// montre et lise aussi leurs films. Contient des mots de passe : la liaison est chiffrée, le PC efface tout quand on
    /// oublie ce téléphone. Pas depuis un profil enfant.
    func giveLibrary(_ id: String) async throws {
        guard !Profiles.shared.kid else { return }
        let lists = IptvStore.shared.lists
        let store = LanStore.shared
        let vt = Videotheque.shared
        var hosts: [[String: Any]] = []
        var rank: [String: Int] = [:]
        func host(_ kind: LanDevice.Kind, _ h: String, _ port: Int, _ name: String) -> Int {
            let k = "\(kind.rawValue):\(h):\(port)"
            if let r = rank[k] { return r }
            var o: [String: Any] = ["host": h, "name": name]
            if port > 0 { o["port"] = port }
            if let s = store.find(kind, h, port) {
                if let u = s.user { o["user"] = u }
                if let d = s.domain { o["domain"] = d }
                if s.user != nil, let p = Keychain.get("pw:" + s.key) { o["pass"] = p }
            }
            hosts.append(o)
            rank[k] = hosts.count - 1
            return hosts.count - 1
        }
        let roots = vt.roots
        let byKey = Dictionary(roots.map { ($0.key, $0) }, uniquingKeysWith: { a, _ in a })
        var shared: [[String: Any]] = []
        for r in roots where r.kind == .share && !r.ref.isEmpty {
            shared.append(["host": host(r.kind, r.host, r.port, r.deviceName), "ref": r.ref.trimmingCharacters(in: CharacterSet(charactersIn: "/")), "title": r.title])
        }
        // Les dossiers favoris de l'accueil s'ouvrent aussi sur le PC : il lui faut leur appareil et son compte.
        for f in store.folders where f.kind == .share { _ = host(f.kind, f.host, f.port, f.deviceName) }
        var files: [[String: Any]] = []
        for i in vt.visible() {
            if files.count >= 30_000 { break }
            guard let r = byKey[i.root], r.kind != .pc else { continue }
            let at = host(r.kind, r.host, r.port, r.deviceName)
            let share = r.kind == .share
            var o: [String: Any] = ["host": at, "key": share ? (Self.shareKey(i.url, pc: id) ?? i.url) : i.url,
                                    "path": share ? i.ref.trimmingCharacters(in: CharacterSet(charactersIn: "/")) : i.name]
            if !share { o["url"] = i.url }
            if let d = i.date { o["modified"] = Int64(d * 1000) }
            files.append(o)
        }
        let ids = pcIds(id)
        let shownLists = lists.map { p -> [String: Any] in
            var o: [String: Any] = ["id": p.id, "name": p.name, "count": p.count]
            if p.isRemote { o["url"] = p.source }
            if let g = p.guide { o["guide"] = g }
            if let x = ids[p.id] { o["pc"] = x }
            return o
        }
        var o: [String: Any] = [
            "accounts": Xtream.accounts(lists).map { ["base": $0.base, "user": $0.user, "pass": $0.pass] },
            "hosts": hosts, "files": files, "lists": shownLists, "roots": shared, "seen": sourcesSeen(id),
            "pack": Supporter.shared.unlocked, "open": openSources(),
        ]
        // Les favoris : seulement depuis le profil de départ, comme l'historique.
        if Profiles.shared.current == Profiles.main { o["home"] = homeReport(id) }
        let hash = Self.hash(o, "1")
        o["hash"] = hash
        if (try await ask(id, "GET", "/v1/library"))["hash"] as? String == hash { return }
        _ = try await ask(id, "PUT", "/v1/library", o, timeout: 60)
    }

    /// « Mes favoris » de l'accueil dans leur ordre, tels que le PC les reçoit (clés de `Library.favOrder`).
    private func homeReport(_ id: String) -> [String: Any] {
        var styles: [String: Any] = [:]
        func style(_ key: String, _ name: String?, _ icon: String?, _ color: UInt32?) {
            var s: [String: Any] = [:]
            if let n = name?.trimmingCharacters(in: .whitespaces), !n.isEmpty { s["name"] = n }
            if let i = icon { s["icon"] = i }
            if let c = color, c != 0 { s["color"] = String(format: "#%06X", c & 0xFFFFFF) }
            if !s.isEmpty { styles[key] = s }
        }
        let folders = LanStore.shared.folders.map { f -> [String: Any] in
            style("f:" + f.key, f.label, f.icon, f.color)
            return ["key": f.key, "kind": f.kind.rawValue, "host": f.host, "port": f.port, "device": f.deviceName, "ref": f.ref, "title": f.title]
        }
        let channels = IptvStore.shared.favs.map { c -> [String: Any] in
            style("c:" + c.url, c.name, nil, nil)
            return ["url": c.url, "name": c.name]
        }
        let sites = Library.shared.bookmarks.filter(\.isSite).map { b -> [String: Any] in
            style("s:" + b.favKey, b.title, nil, nil)
            return ["key": b.favKey, "url": b.url, "name": b.title]
        }
        let ambiances = AmbianceEngine.shared.presets.map { p -> String in
            style("a:" + p.id, p.name, nil, nil)
            return p.id
        }
        return ["order": FavOrder.keys(), "styles": styles, "folders": folders, "channels": channels, "sites": sites,
                "ambiances": ambiances, "seen": homeSeen(id)]
    }

    // MARK: - Ce qui a été ajouté, changé ou retiré sur le PC (/v1/sources)

    /// Les listes, abonnements, dossiers réseau et sources ouvertes ajoutés, renommés ou retirés sur le PC, refaits ici.
    /// Un PC jamais suivi (`seen` à 0) ne fait rien retirer : ses retraits d'avant la liaison ne concernent pas ce téléphone.
    func takeSources(_ id: String) async throws {
        guard !Profiles.shared.kid else { return }
        let r = try await ask(id, "GET", "/v1/sources")
        var seen = sourcesSeen(id)
        var ids = pcIds(id)
        let orders = (r["items"] as? [[String: Any]] ?? []).filter { (($0["at"] as? NSNumber)?.int64Value ?? 0) > seen }
            .sorted { (($0["at"] as? NSNumber)?.int64Value ?? 0) < (($1["at"] as? NSNumber)?.int64Value ?? 0) }
        guard !orders.isEmpty else { return }
        let iptv = IptvStore.shared
        let lib = Library.shared
        for o in orders {
            let oid = o["id"] as? String ?? ""
            let kind = o["kind"] as? String ?? ""
            let gone = (o["removed"] as? Bool) == true
            func s(_ k: String) -> String? { (o[k] as? String).flatMap { $0.isEmpty ? nil : $0 } }
            switch kind {
            case "open":
                guard let on = o["on"] as? Bool, let src = s("source"), on || seen > 0 else { break }
                switch src {
                case "FREE": if lib.freeFilms != on { lib.freeFilms = on }
                case "PEERTUBE": if lib.peertube != on { lib.peertube = on }
                case "ARCHIVE": if lib.archive != on { lib.archive = on }
                default:
                    if let svc = FreeServices.Service(rawValue: src.lowercased()), lib.services.contains(svc) != on {
                        if on { lib.services.insert(svc) } else { lib.services.remove(svc) }
                    }
                }
            case "list":
                let mineId = ids.first { $0.value == oid }?.key
                let p = iptv.lists.first { $0.id == mineId } ?? iptv.lists.first { $0.id == s("ref") }
                    ?? s("url").flatMap { u in iptv.lists.first { $0.source == u } }
                if gone {
                    if let p, seen > 0 { iptv.remove(p.id); ids[p.id] = nil }
                } else if let p {
                    if let n = s("name"), n != p.name { iptv.rename(p.id, n) }
                    if (s("guide") ?? "") != (p.guide ?? "") { iptv.setGuide(p.id, url: s("guide")) }
                } else {
                    // Liste illisible d'ici (adresse morte, pas une liste) : passée, le PC la garde pour lui.
                    var source = s("url")
                    let text: String? = (o["file"] as? Bool) == true ? (try? await ask(id, "GET", "/v1/sources/\(oid)/file", timeout: 60))?["text"] as? String : nil
                    if let t = text {
                        let f = FileManager.default.urls(for: .applicationSupportDirectory, in: .userDomainMask)[0]
                            .appendingPathComponent("pc-lists", isDirectory: true)
                        try? FileManager.default.createDirectory(at: f, withIntermediateDirectories: true)
                        let file = f.appendingPathComponent("\(oid.replacingOccurrences(of: "/", with: "_")).m3u")
                        if (try? Data(t.utf8).write(to: file)) != nil { source = file.absoluteString }
                    }
                    if let source, let p = try? await iptv.importList(source, name: s("name")) {
                        ids[p.id] = oid
                        if let g = s("guide") { iptv.setGuide(p.id, url: g) }
                    }
                }
            case "share":
                guard let h = s("host"), let ref0 = s("ref") else { break }
                let port0 = (o["port"] as? NSNumber)?.intValue ?? 0
                let port = port0 <= 0 || port0 == 445 ? -1 : port0
                let ref = ref0.trimmingCharacters(in: CharacterSet(charactersIn: "/"))
                let key = "\(LanDevice.Kind.share.rawValue):\(h):\(port):\(ref)"
                let present = Videotheque.shared.roots.contains { $0.key == key }
                if gone {
                    if present && seen > 0 { Videotheque.shared.remove(key) }
                    break
                }
                let name = s("device") ?? h
                if let u = s("user") {
                    LanStore.shared.save(LanStore.Saved(kind: .share, name: name, host: h, port: port, user: u, domain: s("domain")), password: s("pass"))
                } else if LanStore.shared.find(.share, h, port) == nil {
                    LanStore.shared.save(LanStore.Saved(kind: .share, name: name, host: h, port: port))
                }
                if !present {
                    Videotheque.shared.toggle(LanDevice(kind: .share, name: name, host: h, port: port), ref: ref,
                                              title: s("name") ?? ref.split(separator: "/").last.map(String.init) ?? ref)
                }
            default: break
            }
            seen = (o["at"] as? NSNumber)?.int64Value ?? seen
            prefs.set(NSNumber(value: seen), forKey: "pc_sources_seen:\(id)")
            prefs.set(ids, forKey: "pc_sources_ids:\(id)")
        }
        poke(id, .library)  // le téléphone redit au PC où il en est
    }

    // MARK: - Favoris de l'accueil changés sur le PC (/v1/home)

    /// Les favoris changés sur le PC (ordre, nom, icône, couleur, sites ajoutés, retraits, chaînes), refaits ici.
    /// Seulement depuis le profil de départ (pas un profil enfant).
    func takeHome(_ id: String) async throws {
        guard !Profiles.shared.kid, Profiles.shared.current == Profiles.main else { return }
        let r = try await ask(id, "GET", "/v1/home")
        let first = homeSeen(id) == 0
        var seen = homeSeen(id)
        let orders = (r["items"] as? [[String: Any]] ?? []).filter { (($0["at"] as? NSNumber)?.int64Value ?? 0) > seen }
            .sorted { (($0["at"] as? NSNumber)?.int64Value ?? 0) < (($1["at"] as? NSNumber)?.int64Value ?? 0) }
        guard !orders.isEmpty else { return }
        for o in orders {
            await applyHome(o, first: first)
            seen = (o["at"] as? NSNumber)?.int64Value ?? seen
            prefs.set(NSNumber(value: seen), forKey: "pc_home_seen:\(id)")
        }
        poke(id, .library)
    }

    /// Un ordre du PC. [first] : premier passage, ses retraits d'avant la liaison ne concernent pas ce téléphone.
    private func applyHome(_ o: [String: Any], first: Bool) async {
        func s(_ k: String, _ from: [String: Any]? = nil) -> String? { ((from ?? o)[k] as? String).flatMap { $0.isEmpty ? nil : $0 } }
        let key = s("key") ?? ""
        let lib = Library.shared
        let iptv = IptvStore.shared
        let store = LanStore.shared
        func site() -> Bookmark? { lib.bookmarks.first { "s:" + $0.favKey == key || $0.url == s("url") } }
        func sameFolder(_ f: LanStore.Folder) -> Bool {
            if key == "f:" + f.key { return true }
            guard f.kind == .share, key.hasPrefix("f:SHARE:") else { return false }
            let rest = key.dropFirst("f:SHARE:".count).split(separator: ":", maxSplits: 2, omittingEmptySubsequences: false).map(String.init)
            guard rest.count == 3, let p = Int(rest[1]) else { return false }
            let norm = { (x: Int) in x <= 0 || x == 445 ? -1 : x }
            return rest[0].caseInsensitiveCompare(f.host) == .orderedSame && norm(p) == norm(f.port)
                && rest[2].trimmingCharacters(in: CharacterSet(charactersIn: "/")) == f.ref.trimmingCharacters(in: CharacterSet(charactersIn: "/"))
        }
        switch o["kind"] as? String ?? "" {
        case "order":
            let pc = (o["keys"] as? [String] ?? [])
            var seenKeys = Set<String>()
            let merged = pc.filter { seenKeys.insert($0).inserted } + FavOrder.keys().filter { !seenKeys.contains($0) }
            lib.setFavOrder(merged)
        case "style":
            let st = o["style"] as? [String: Any]
            let name = st.flatMap { s("name", $0) }
            let icon = st.flatMap { s("icon", $0) }
            let color = st.flatMap { s("color", $0) }.flatMap { UInt32($0.replacingOccurrences(of: "#", with: ""), radix: 16) }
            switch key.prefix(2) {
            case "f:": if let f = store.folders.first(where: { "f:" + $0.key == key }) { store.customizeFolder(f.key, label: name, icon: icon, color: color) }
            case "a:": if let n = name, let p = AmbianceEngine.shared.presets.firstIndex(where: { "a:" + $0.id == key }) { AmbianceEngine.shared.presets[p].name = n }
            case "c:": if let n = name { iptv.renameFav(String(key.dropFirst(2)), n) }
            case "s:": if let b = site(), let n = name { lib.rename(b, n) }
            default: break
            }
        case "remove":
            guard !first else { return }
            switch key.prefix(2) {
            case "f:": if let f = store.folders.first(where: sameFolder) { store.removeFolder(f.key) }
            case "c:": if let c = iptv.favs.first(where: { "c:" + $0.url == key }) { iptv.toggleFav(c) }
            case "s:": if let b = site() { lib.remove(b) }
            case "a:": if let p = AmbianceEngine.shared.presets.first(where: { "a:" + $0.id == key }) { AmbianceEngine.shared.deletePreset(p) }
            default: break
            }
        case "site":
            guard let url = s("url") else { return }
            if let b = site() {
                if let n = s("name"), n != b.title { lib.rename(b, n) }
            } else {
                lib.toggleBookmark(url: url, title: s("name") ?? url, image: nil)
            }
        // Chaînes : ce qui a été choisi sur le PC (favori, masquée, réaffichée, retirée des récentes, renommée).
        case "channel":
            guard let url = s("url") ?? (key.hasPrefix("c:") ? String(key.dropFirst(2)) : nil), !iptv.isFav(url) else { return }
            let h = (o["headers"] as? [String: String] ?? [:]).filter { ["User-Agent", "Referer"].contains($0.key) && !$0.value.isEmpty }
            iptv.toggleFav(Iptv.Channel(name: s("name") ?? url, url: url, logo: s("logo").flatMap { $0.hasPrefix("http") ? $0 : nil },
                                        group: nil, headers: h, page: s("page").flatMap { $0.hasPrefix("http") ? $0 : nil }))
        case "hide": if let u = s("url") { iptv.hide(u) }
        case "unhide": if let u = s("url") { iptv.unhide(u) }
        case "forget": if let u = s("url") { iptv.forgetRecent(u) }
        case "rename": if let u = s("url") { iptv.renameRecent(u, s("name") ?? "") }
        case "folder":
            // Dossier d'un NAS mis en favori sur le PC : ouvert avec l'identifiant que ce téléphone a déjà pour ce NAS ;
            // un NAS inconnu est essayé sans identifiant (et alors retenu) ; s'il en demande un, l'ordre est laissé.
            guard let f = o["folder"] as? [String: Any], f["kind"] as? String == "SHARE",
                  let h = s("host", f)?.trimmingCharacters(in: .whitespaces) else { return }
            let p0 = (f["port"] as? NSNumber)?.intValue ?? -1
            let port = p0 <= 0 || p0 == 445 ? -1 : p0
            let ref = (f["ref"] as? String ?? "").trimmingCharacters(in: CharacterSet(charactersIn: "/"))
            if store.find(.share, h, port) == nil {
                guard (try? await LanBrowser.list(LanDevice(kind: .share, name: s("device", f) ?? h, host: h, port: port), nil)) != nil else { return }
            }
            guard let saved = store.find(.share, h, port) else { return }
            let d = saved.device
            if store.folders.contains(where: { $0.kind == .share && $0.host.caseInsensitiveCompare(h) == .orderedSame && $0.port == saved.port && $0.ref == ref }) { return }
            let title = s("title", f) ?? s("name") ?? ref.split(separator: "/").last.map(String.init) ?? (s("device", f) ?? saved.name)
            store.toggleFolder(d, ref: ref, title: title)
        default: break
        }
    }
}

// MARK: - Ordre des favoris de l'accueil (clés communes avec le PC)

/// « Mes favoris » de l'accueil en une seule rangée, dans l'ordre choisi (sur le PC) : « f: » dossier, « c: » chaîne,
/// « s: » site, « a: » ambiance. Sans ordre choisi : dossiers, chaînes, ambiances, sites, comme avant.
enum FavItem: Identifiable {
    case folder(LanStore.Folder), channel(Iptv.Channel), preset(AmbPreset), site(Bookmark)
    var id: String {
        switch self {
        case .folder(let f): "f:" + f.key
        case .channel(let c): "c:" + c.url
        case .preset(let p): "a:" + p.id
        case .site(let b): "s:" + b.favKey
        }
    }
}

@MainActor
enum FavOrder {
    /// Les favoris dans l'ordre d'origine de l'accueil (une série en favori est dans « Reprendre », pas ici).
    static func natural() -> [FavItem] {
        LanStore.shared.folders.reversed().map(FavItem.folder) + IptvStore.shared.favs.map(FavItem.channel)
            + AmbianceEngine.shared.presets.map(FavItem.preset) + Library.shared.bookmarks.filter(\.isSite).map(FavItem.site)
    }

    /// Dans l'ordre choisi : ceux qui n'y sont pas encore (ajoutés depuis) d'abord, puis les autres dans l'ordre.
    static func ordered() -> [FavItem] {
        let all = natural()
        let order = Library.shared.favOrder
        guard !order.isEmpty else { return all }
        let rank = Dictionary(order.enumerated().map { ($1, $0) }, uniquingKeysWith: { a, _ in a })
        return all.filter { rank[$0.id] == nil } + all.filter { rank[$0.id] != nil }.sorted { rank[$0.id]! < rank[$1.id]! }
    }

    static func keys() -> [String] { ordered().map(\.id) }
}

extension Bookmark {
    /// Clé commune avec le PC : l'adresse sans « https:// », sans « www. », sans « / » final, en minuscules.
    var favKey: String {
        var k = url.lowercased()
        for p in ["https://", "http://"] where k.hasPrefix(p) { k.removeFirst(p.count) }
        if k.hasPrefix("www.") { k.removeFirst(4) }
        while k.hasSuffix("/") { k.removeLast() }
        return k
    }
}

// MARK: - Images de « Reprendre » (`data/RecentArt.kt` d'Android, même règle que le PC)

/// Une image pour les cartes « Reprendre » qui n'en ont pas :
/// - une vidéo du PC relié : l'image que le PC tire du fichier ;
/// - un fichier (NAS, PC) : l'image de fond TMDB du titre reconnu dans son nom, sinon une image tirée du fichier là où
///   l'on s'était arrêté, sinon l'affiche TMDB ;
/// - une vidéo de site ou un lien : l'image annoncée par la page (og:image), une image tirée de la vidéo si c'est un lien
///   direct, enfin TMDB si le titre y est exactement.
/// Chaque vidéo n'est essayée qu'une fois par lancement de l'appli.
@MainActor
enum RecentArt {
    private static var tried = Set<String>()

    /// Le dossier des images tirées des vidéos.
    static var dir: URL {
        FileManager.default.urls(for: .cachesDirectory, in: .userDomainMask)[0].appendingPathComponent("recent-art", isDirectory: true)
    }

    /// L'adresse d'aujourd'hui d'une image gardée : le dossier de l'appli change à chaque mise à jour, et le système peut
    /// vider ses caches. nil : elle n'est plus là, [fill] la refera. Une image du web reste telle quelle.
    static func current(_ image: String?) -> String? {
        guard let image, let u = URL(string: image), u.isFileURL, image.contains("/recent-art/") else { return image }
        let here = dir.appendingPathComponent(u.lastPathComponent)
        return FileManager.default.fileExists(atPath: here.path) ? here.absoluteString : nil
    }

    static func fill(_ cards: [HistoryItem]) async {
        for c in cards.filter({ ($0.image == nil || $0.image!.hasSuffix("null")) }).prefix(8) {
            guard tried.insert(c.url).inserted else { continue }
            if IptvStore.shared.recents.contains(where: { $0.url == c.url }) { continue }  // chaîne en direct
            if PcLink.owns(c.url), let img = await PcLink.shared.still(c.url) {
                History.shared.setImage(c.url, img, onlyIfMissing: true); continue
            }
            let lan = LanStore.shared.mediaFor(c.url)
            let file = lan?.fileName != nil || LanStore.shared.isLan(c.url)
            var image: String?
            var meta: Tmdb.Meta?
            if file {
                let p = FileName.parse(lan?.fileName ?? c.title)
                if p.title.count >= 2 { meta = try? await Tmdb.find(p.title, p.year, series: p.isSeries || lan?.season != nil) }
                image = meta?.backdrop.flatMap(real)
            } else if let page = c.page {
                image = await pageImage(page, headers: c.headers)
            }
            if image == nil { image = await frame(c) }
            if image == nil { image = meta?.poster.flatMap(real) }
            if image == nil && !file { image = await exactTmdb(c) }
            if let image { History.shared.setImage(c.url, image, onlyIfMissing: true) }
        }
    }

    private static func real(_ u: String) -> String? { u.hasSuffix("null") ? nil : u }

    /// L'image que la page annonce (og:image, twitter:image), lue dans ses premiers 256 Ko.
    private static func pageImage(_ page: String, headers: [String: String]) async -> String? {
        guard let u = URL(string: page), page.hasPrefix("http") else { return nil }
        var r = URLRequest(url: u, timeoutInterval: 8)
        for (k, v) in headers where ["user-agent", "cookie"].contains(k.lowercased()) { r.setValue(v, forHTTPHeaderField: k) }
        r.setValue("bytes=0-262143", forHTTPHeaderField: "Range")
        guard let (data, _) = try? await URLSession.shared.data(for: r) else { return nil }
        let html = String(decoding: data.prefix(262_144), as: UTF8.self)
        guard let tag = html.range(of: #"<meta[^>]+(?:property|name)=["'](?:og:image(?::secure_url)?|twitter:image)["'][^>]*>"#,
                                   options: [.regularExpression, .caseInsensitive]).map({ String(html[$0]) }),
              let c = tag.range(of: #"content=["']([^"']+)["']"#, options: [.regularExpression, .caseInsensitive]) else { return nil }
        var v = String(tag[c]).replacingOccurrences(of: #"^content=["']"#, with: "", options: .regularExpression)
        v.removeLast()
        while v.contains("&amp;") { v = v.replacingOccurrences(of: "&amp;", with: "&") }
        guard let abs = URL(string: v, relativeTo: u)?.absoluteString, abs.hasPrefix("http") else { return nil }
        return abs
    }

    /// Une page : TMDB seulement si le titre y est exactement (et l'année, si elle est écrite).
    private static func exactTmdb(_ c: HistoryItem) async -> String? {
        let p = FileName.parse(c.title)
        guard p.title.count >= 2, let m = try? await Tmdb.find(p.title, p.year, series: p.isSeries) else { return nil }
        func fold(_ s: String) -> String {
            s.folding(options: [.diacriticInsensitive, .caseInsensitive], locale: nil).lowercased().filter { $0.isLetter || $0.isNumber }
        }
        guard fold(m.title) == fold(p.title), p.year == nil || m.year == p.year else { return nil }
        return (m.backdrop ?? m.poster).flatMap(real)
    }

    /// Une image de la vidéo, là où l'on s'était arrêté (fichier du NAS ou du PC par leur lien, adresse http directe ;
    /// pas les listes HLS).
    private static func frame(_ c: HistoryItem) async -> String? {
        let u0 = c.url
        let low = u0.lowercased().components(separatedBy: "?")[0]
        if low.hasSuffix(".m3u8") || low.hasSuffix(".mpd") { return nil }
        guard u0.hasPrefix("http") || LanPlayback.isSmb(u0) || PcLink.owns(u0) else { return nil }
        let dir = FileManager.default.urls(for: .cachesDirectory, in: .userDomainMask)[0].appendingPathComponent("recent-art", isDirectory: true)
        let out = dir.appendingPathComponent("\(String(UInt32(bitPattern: Iptv.javaHash(u0)), radix: 16)).jpg")
        if FileManager.default.fileExists(atPath: out.path) { return out.absoluteString }
        let playable: String
        if LanPlayback.isSmb(u0) || PcLink.owns(u0) {
            guard let r = try? await LanPlayback.resolved(u0, mime: nil, host: "127.0.0.1") else { return nil }
            playable = r
        } else { playable = u0 }
        guard let url = URL(string: playable) else { return nil }
        let asset = c.headers.isEmpty ? AVURLAsset(url: url) : AVURLAsset(url: url, options: ["AVURLAssetHTTPHeaderFieldsKey": c.headers])
        let g = AVAssetImageGenerator(asset: asset)
        g.appliesPreferredTrackTransform = true
        g.maximumSize = CGSize(width: 480, height: 480)
        let dur = (try? await asset.load(.duration)).map(CMTimeGetSeconds) ?? c.duration
        // Là où l'on s'était arrêté, sinon un peu après le début (le générique d'ouverture est souvent noir).
        let at = c.position > 10 ? c.position : (dur > 0 && dur.isFinite ? dur * 0.1 : 60)
        guard let img = try? await g.image(at: CMTime(seconds: at, preferredTimescale: 600)).image,
              let jpg = UIImage(cgImage: img).jpegData(compressionQuality: 0.8) else { return nil }
        try? FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
        guard (try? jpg.write(to: out)) != nil else { return nil }
        return out.absoluteString
    }
}

// MARK: - Message venu d'un PC relié

/// Une phrase en bas de l'écran (« Le PC a mis ce téléphone sur le profil … »), quelques secondes.
struct PcNotice: View {
    @ObservedObject private var pcs = PcLink.shared

    var body: some View {
        if let text = pcs.notice {
            Text(text).font(AppFont.bodyMedium).foregroundStyle(Palette.onSurface)
                .padding(.horizontal, 16).padding(.vertical, 12)
                .background(Palette.surfaceHighest, in: Capsule())
                .padding(.horizontal, 24)
                .padding(.bottom, 110)
                .transition(.opacity)
                .allowsHitTesting(false)
        }
    }
}
