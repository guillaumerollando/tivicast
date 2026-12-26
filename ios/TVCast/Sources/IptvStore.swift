import Foundation
import SwiftUI
import TVCastKit

/// Les listes de chaînes importées : leur nom et leur adresse dans les préférences, leur contenu dans un fichier
/// (Application Support/iptv ; une liste mondiale pèse plusieurs Mo). Une liste importée par adresse se met à jour
/// toute seule une fois par jour. Port de `data/IptvStore.kt` d'Android ; s'y ajoutent ce qu'Android range ailleurs :
/// les chaînes regardées (« Regardées récemment », rangée « Chaînes » de l'accueil), les chaînes en favori, et
/// l'ouverture de l'écran plein « Chaînes » (`Nav.iptv` d'Android).
@MainActor
final class IptvStore: ObservableObject {
    static let shared = IptvStore()

    struct Playlist: Codable, Identifiable, Hashable {
        var id: String
        var name: String
        var source: String
        var count: Int
        var updated: Date
        var guide: String?
        var isRemote: Bool { source.hasPrefix("http") }
    }

    /// Un guide des programmes, et s'il fait partie d'une collection découpée par pays (à ne lire que pour ce pays).
    struct Guide: Hashable, Sendable {
        let url: String
        let byCountry: Bool
    }

    enum ImportError: Error { case notAList, load }

    @Published private(set) var lists: [Playlist] = []
    /// Adresses des chaînes masquées par l'utilisateur, dans toutes les listes. Réversible.
    @Published private(set) var hidden: Set<String> = []
    /// Chaînes regardées, la dernière en tête (« Reprendre » des directs d'Android).
    @Published private(set) var recents: [Iptv.Channel] = []
    /// Chaînes mises en favori (« Mes favoris » de l'accueil).
    @Published private(set) var favs: [Iptv.Channel] = []
    /// Toutes les chaînes de toutes les listes, plus celles regardées par leur lien ; nil tant que les listes se lisent.
    @Published private(set) var all: [Iptv.Channel]?
    /// L'écran plein « Chaînes » est ouvert (équivalent de `Nav.iptv` d'Android).
    @Published var showScreen = false

    private let d = UserDefaults.standard
    private let dir: URL
    private var cache: [String: [Iptv.Channel]] = [:]
    private var guidesCache: [Guide]?
    private var logoIndex: (byUrl: [String: String], byName: [String: String])?
    private var merging: Task<Void, Never>?

    init() {
        let base = FileManager.default.urls(for: .applicationSupportDirectory, in: .userDomainMask)[0]
        dir = base.appendingPathComponent("iptv", isDirectory: true)
        try? FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
        if let data = d.data(forKey: "iptv_lists"), let v = try? JSONDecoder().decode([Playlist].self, from: data) { lists = v }
        hidden = Set(d.stringArray(forKey: "iptv_hidden") ?? [])
        if let data = d.data(forKey: "iptv_recents"), let v = try? JSONDecoder().decode([Iptv.Channel].self, from: data) { recents = v }
        if let data = d.data(forKey: "iptv_favs"), let v = try? JSONDecoder().decode([Iptv.Channel].self, from: data) { favs = v }
        refreshAll()
    }

    /// Ouvre l'écran plein « Chaînes ».
    /// Jamais pour un profil enfant.
    func open() { if !Profiles.shared.kid { showScreen = true } }

    private func save() {
        if let data = try? JSONEncoder().encode(lists) { d.set(data, forKey: "iptv_lists") }
    }

    private func file(_ id: String) -> URL { dir.appendingPathComponent("\(id).m3u") }

    // MARK: - Importer

    /// Lit le début d'une adresse pour savoir si c'est une liste de chaînes (sans tout télécharger).
    nonisolated static func looksLikeList(_ url: String) async -> Bool {
        guard let u = URL(string: url), u.scheme?.hasPrefix("http") == true else { return false }
        var r = URLRequest(url: u, cachePolicy: .reloadIgnoringLocalCacheData, timeoutInterval: 8)
        r.setValue(Http.userAgent, forHTTPHeaderField: "User-Agent")
        do {
            let (bytes, resp) = try await URLSession.shared.bytes(for: r)
            if let h = resp as? HTTPURLResponse, h.statusCode >= 400 { return false }
            var head = Data()
            head.reserveCapacity(64 * 1024)
            for try await b in bytes {
                head.append(b)
                if head.count >= 64 * 1024 { break }
            }
            return Iptv.isChannelList(String(decoding: head, as: UTF8.self))
        } catch {
            return false
        }
    }

    /// Même chose, pour le dialogue « Coller un lien » (appel sur l'instance).
    func looksLikeList(_ url: String) async -> Bool { await Self.looksLikeList(url) }

    /// Importe une liste depuis une adresse ou un fichier du téléphone (adresse « file:// ») ; la remplace si elle est
    /// déjà là.
    @discardableResult
    func importList(_ source: String, name: String? = nil) async throws -> Playlist {
        let text: String
        if source.hasPrefix("http") {
            guard let r = try? await Http.fetch(source, timeout: 60) else { throw ImportError.load }
            text = r.text
        } else if let u = URL(string: source), u.isFileURL {
            let scoped = u.startAccessingSecurityScopedResource()
            defer { if scoped { u.stopAccessingSecurityScopedResource() } }
            guard let data = try? Data(contentsOf: u) else { throw ImportError.load }
            text = String(decoding: data, as: UTF8.self)
        } else {
            throw ImportError.load
        }
        let parsed: [Iptv.Channel]? = await Task.detached(priority: .userInitiated) { () -> [Iptv.Channel]? in
            Iptv.isChannelList(text) ? Iptv.parse(text) : nil
        }.value
        guard let channels = parsed, !channels.isEmpty else { throw ImportError.notAList }
        let old = lists.first { $0.source == source }
        let id = old?.id ?? String(UUID().uuidString.lowercased().prefix(8))
        let target = file(id)
        _ = await Task.detached { () -> Bool in (try? text.write(to: target, atomically: true, encoding: .utf8)) != nil }.value
        cache[id] = liveOnly(source, channels)
        let p = Playlist(id: id, name: old?.name ?? name ?? Iptv.nameFor(source), source: source, count: channels.count,
                         updated: Date(), guide: old?.guide)
        lists = [p] + lists.filter { $0.id != id }
        save()
        logoIndex = nil; guidesCache = nil
        refreshAll()
        return p
    }

    /// Même chose sous le nom demandé par le dialogue « Coller un lien ».
    @discardableResult
    func `import`(_ source: String) async throws -> Playlist { try await importList(source) }

    /// « Coller un lien » : si l'adresse est une liste de chaînes (ou un abonnement), l'importe et ouvre l'écran
    /// « Chaînes » ; rend faux si ce n'est pas une liste (le lien se lit alors comme une vidéo). Lance une erreur si la
    /// liste ne se charge pas (message : tr("iptv_err_load")).
    func openFromLink(_ url: String) async throws -> Bool {
        guard await Self.looksLikeList(url) else { return false }
        try await importList(url)
        open()
        // Un abonnement (films, séries) : la première fois, on dit où tout retrouver.
        if Xtream.accountOf(url) != nil && Library.shared.firstSourceAdded() { Nav.shared.sourceAdded = true }
        return true
    }

    /// Les chaînes d'une liste (lues une fois, puis gardées en mémoire).
    func channels(_ id: String) async -> [Iptv.Channel] {
        if let c = cache[id] { return c }
        let target = file(id)
        let parsed: [Iptv.Channel] = await Task.detached(priority: .userInitiated) { () -> [Iptv.Channel] in
            guard let data = try? Data(contentsOf: target) else { return [] }
            return Iptv.parse(String(decoding: data, as: UTF8.self))
        }.value
        let list = liveOnly(lists.first { $0.id == id }?.source, parsed)
        cache[id] = list
        return list
    }

    /// Abonnement « Xtream » : ses films et séries ont leurs onglets à eux ; les chaînes ne gardent que le direct.
    private func liveOnly(_ source: String?, _ parsed: [Iptv.Channel]) -> [Iptv.Channel] {
        guard let source, Xtream.accountOf(source) != nil else { return parsed }
        return parsed.filter { !$0.url.contains("/movie/") && !$0.url.contains("/series/") }
    }

    /// Remet à jour les listes en ligne de plus d'un jour (sans rien dire si le réseau manque).
    func refreshStale() async {
        for p in lists where p.isRemote && Date().timeIntervalSince(p.updated) > 24 * 3600 {
            _ = try? await importList(p.source)
        }
    }

    // MARK: - Toutes les chaînes

    /// Recalcule [all] : toutes les chaînes de toutes les listes, en une seule (une chaîne présente dans plusieurs
    /// listes, même flux ou même nom, n'apparaît qu'une fois, de préférence avec son logo), précédées des chaînes
    /// regardées par leur lien (absentes des listes). Les chaînes masquées y restent : l'écran les écarte.
    func refreshAll() {
        merging?.cancel()
        merging = Task {
            var base: [[Iptv.Channel]] = []
            for p in lists { base.append(await channels(p.id)) }
            if Task.isCancelled { return }
            let live = recents
            let merged: [Iptv.Channel] = await Task.detached(priority: .userInitiated) {
                IptvStore.merge(base, live: live)
            }.value
            if Task.isCancelled { return }
            all = merged
            logoIndex = nil
        }
    }

    nonisolated static func merge(_ lists: [[Iptv.Channel]], live: [Iptv.Channel]) -> [Iptv.Channel] {
        var out: [Iptv.Channel] = []
        var at: [String: Int] = [:]
        var urls = Set<String>()
        for l in lists {
            for c in l {
                if !urls.insert(c.url).inserted { continue }
                let k = Iptv.key(c.name)
                if let i = at[k] {
                    if out[i].logo == nil && c.logo != nil { out[i] = c }
                } else {
                    at[k] = out.count
                    out.append(c)
                }
            }
        }
        let names = Set(out.map { Iptv.channelKey($0.name) })
        let extra = live.filter { !urls.contains($0.url) && !names.contains(Iptv.channelKey($0.name)) }
        var seen = Set<String>()
        return (extra + out).filter { seen.insert($0.url).inserted }
    }

    /// Toutes les fiches de cette chaîne, dans toutes les listes (même flux ou même nom).
    func entries(url: String, name: String?) async -> [Iptv.Channel] {
        let n = name.map(Iptv.key)
        var out: [Iptv.Channel] = []
        for p in lists {
            out += await channels(p.id).filter { $0.url == url || (n != nil && Iptv.key($0.name) == n) }
        }
        return out
    }

    /// La chaîne qui passe : retrouvée par son flux, sinon par son nom (nil : ce n'est pas une chaîne connue).
    func channel(for media: MediaItem) -> Iptv.Channel? {
        if let c = all?.first(where: { $0.url == media.url }) ?? recents.first(where: { $0.url == media.url })
            ?? favs.first(where: { $0.url == media.url }) { return c }
        let k = Iptv.key(media.title)
        guard !k.isEmpty else { return nil }
        return all?.first { Iptv.key($0.name) == k }
    }

    /// Ce qui passe est une chaîne (d'une liste, regardée ou en favori) : l'écran Lecture montre l'en-tête de chaîne
    /// et « Zapper ».
    func isChannel(_ media: MediaItem) -> Bool { channel(for: media) != nil }

    // MARK: - Logos

    /// Le logo d'une chaîne, s'il est dans une des listes importées : même adresse de flux, sinon même nom.
    func logoFor(name: String?, url: String?) -> String? {
        guard let all, !lists.isEmpty else { return nil }
        let idx: (byUrl: [String: String], byName: [String: String])
        if let known = logoIndex {
            idx = known
        } else {
            var byUrl: [String: String] = [:]
            var byName: [String: String] = [:]
            for c in all {
                guard let logo = c.logo else { continue }
                if byUrl[c.url] == nil { byUrl[c.url] = logo }
                let k = Iptv.key(c.name)
                if byName[k] == nil { byName[k] = logo }
            }
            idx = (byUrl: byUrl, byName: byName)
            logoIndex = idx
        }
        if let url, let l = idx.byUrl[url] { return l }
        if let name { let k = Iptv.key(name); if !k.isEmpty { return idx.byName[k] } }
        return nil
    }

    // MARK: - Chaînes masquées

    func hide(_ url: String) { hidden.insert(url); saveHidden() }
    func unhide(_ url: String) { hidden.remove(url); saveHidden() }
    func unhideAll(_ urls: [String]) { hidden.subtract(urls); saveHidden() }
    private func saveHidden() { d.set(Array(hidden), forKey: "iptv_hidden") }

    // MARK: - Chaînes regardées et favorites

    /// Une chaîne vient d'être lancée : elle passe en tête des « Regardées récemment ».
    /// Le nom que l'utilisateur lui a donné est gardé.
    func noteWatched(_ ch: Iptv.Channel) {
        var c = ch
        if let given = names[ch.url] { c.name = given }
        recents = [c] + recents.filter { $0.url != ch.url }
        if recents.count > 40 { recents = Array(recents.prefix(40)) }
        saveRecents()
    }

    /// Un direct lancé d'ailleurs (lien collé, site) : retenu comme chaîne regardée.
    func noteWatched(url: String, name: String, logo: String?, headers: [String: String] = [:], page: String? = nil) {
        noteWatched(Iptv.Channel(name: name, url: url, logo: logo, headers: headers, page: page))
    }

    func forgetRecent(_ url: String) {
        names[url] = nil
        recents.removeAll { $0.url == url }
        saveRecents()
    }

    private func saveRecents() {
        if let data = try? JSONEncoder().encode(recents) { d.set(data, forKey: "iptv_recents") }
        refreshAll()
    }

    /// Les noms donnés par l'utilisateur, par adresse de chaîne.
    private var names: [String: String] {
        get { d.dictionary(forKey: "iptv_names") as? [String: String] ?? [:] }
        set { d.set(newValue, forKey: "iptv_names") }
    }

    /// Une chaîne regardée renommée, ici ou sur le PC relié (vide : le nom d'origine, qu'on ne connaît plus ici : rien ne change).
    func renameRecent(_ url: String, _ name: String) {
        let n = name.trimmingCharacters(in: .whitespaces)
        guard !n.isEmpty, recents.contains(where: { $0.url == url && $0.name != n }) else { return }
        names[url] = n
        recents = recents.map { c in var x = c; if x.url == url { x.name = n }; return x }
        saveRecents()
    }

    /// Une chaîne favorite renommée (ici, ou sur le PC relié).
    func renameFav(_ url: String, _ name: String) {
        let n = name.trimmingCharacters(in: .whitespaces)
        guard !n.isEmpty, favs.contains(where: { $0.url == url && $0.name != n }) else { return }
        favs = favs.map { c in var x = c; if x.url == url { x.name = n }; return x }
        if let data = try? JSONEncoder().encode(favs) { d.set(data, forKey: "iptv_favs") }
    }

    func isFav(_ url: String) -> Bool { favs.contains { $0.url == url } }

    func toggleFav(_ ch: Iptv.Channel) {
        if isFav(ch.url) { favs.removeAll { $0.url == ch.url } } else { favs.insert(ch, at: 0) }
        if let data = try? JSONEncoder().encode(favs) { d.set(data, forKey: "iptv_favs") }
    }

    /// Lance une chaîne (télé ou téléphone, selon le choix en cours) et passe à l'écran de lecture.
    func play(_ ch: Iptv.Channel, cast: CastController) {
        noteWatched(ch)
        cast.playNow(ch.media)
    }

    // MARK: - Guides des programmes

    /// Tous les guides des programmes fournis par les listes importées.
    func guideUrls() -> [Guide] {
        if let g = guidesCache { return g }
        var out: [Guide] = []
        var seen = Set<String>()
        for p in lists {
            let declared = firstLine(file(p.id)).map(Iptv.guideUrls) ?? []
            // Guide indiqué par l'utilisateur, celui d'un serveur « Xtream », celui écrit en tête de la liste.
            // Une liste qui en déclare beaucoup (Free-TV : un par pays) : seulement celui du pays de la chaîne.
            let mine = [p.guide, Iptv.xtreamGuide(p.source)].compactMap { $0 }.map { Guide(url: $0, byCountry: false) }
            for g in mine + declared.map({ Guide(url: $0, byCountry: declared.count > 3) }) where seen.insert(g.url).inserted {
                out.append(g)
            }
        }
        guidesCache = out
        return out
    }

    /// Première ligne d'un fichier (sans tout lire).
    private func firstLine(_ url: URL) -> String? {
        guard let h = try? FileHandle(forReadingFrom: url) else { return nil }
        defer { try? h.close() }
        guard let data = try? h.read(upToCount: 16 * 1024) else { return nil }
        let s = String(decoding: data, as: UTF8.self)
        return s.split(whereSeparator: { $0.isNewline }).first.map(String.init)
    }

    /// Adresse du guide des programmes donnée par l'utilisateur pour cette liste (vide : aucune).
    func setGuide(_ id: String, url: String?) {
        let u = url?.trimmingCharacters(in: .whitespaces)
        lists = lists.map { p in
            var p = p
            if p.id == id { p.guide = (u?.hasPrefix("http") == true) ? u : nil }
            return p
        }
        save()
        guidesCache = nil
    }

    func rename(_ id: String, _ name: String) {
        let n = name.trimmingCharacters(in: .whitespaces)
        guard !n.isEmpty else { return }
        lists = lists.map { p in
            var p = p
            if p.id == id { p.name = n }
            return p
        }
        save()
    }

    func remove(_ id: String) {
        lists.removeAll { $0.id == id }
        cache[id] = nil
        try? FileManager.default.removeItem(at: file(id))
        save()
        logoIndex = nil; guidesCache = nil
        refreshAll()
    }
}
