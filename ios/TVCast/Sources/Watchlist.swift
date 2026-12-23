import Foundation
import SwiftUI

/// « À voir » (`data/Watchlist.kt` d'Android, `internal/watchlist` du PC) : les films et séries mis de côté pour plus
/// tard, pas encore commencés. Le même pour toutes les sources : un titre est retenu par son identifiant TMDB quand on le
/// connaît (« movie:27205 », « show:1399 »), sinon par l'identifiant de sa tuile (« k:… »). Ce qu'il faut pour le
/// montrer (titre, année, affiche) est gardé avec lui : un titre qu'aucune source ne donne plus reste, « plus disponible ».
///
/// Une liste par profil (« watchlist », « watchlist:<profil> » dans les réglages : la sauvegarde les emporte), mise en
/// commun avec un PC relié (`/v1/watchlist`). Chaque changement est daté (`at`) et un retrait est gardé (`gone`) : en
/// réunissant deux listes, le changement le plus récent gagne, et un titre retiré d'un côté ne revient pas de l'autre.
/// Pas de télé ici : l'iPhone ne recopie pas ses réglages sur la télé reliée.
@MainActor
final class Watchlist: ObservableObject {
    static let shared = Watchlist()

    /// Un titre mis de côté, au format d'Android et du PC. `added` : date de l'ajout (l'ordre de la rangée) ; `at` :
    /// dernier changement (ms) ; `gone` : retiré.
    struct Entry: Codable, Hashable, Identifiable {
        var id: String
        var title: String
        var year: Int?
        var poster: String?
        var series = false
        var type: String?
        var tmdb: Int?
        var key: String?
        var added: Int64 = 0
        var at: Int64 = 0
        var gone: Bool?

        var isGone: Bool { gone == true }

        init(id: String, title: String, year: Int? = nil, poster: String? = nil, series: Bool = false, type: String? = nil,
             tmdb: Int? = nil, key: String? = nil, added: Int64 = 0, at: Int64 = 0, gone: Bool? = nil) {
            (self.id, self.title, self.year, self.poster, self.series, self.type, self.tmdb, self.key, self.added, self.at, self.gone) =
                (id, title, year, poster, series, type, tmdb, key, added, at, gone)
        }

        init(from decoder: Decoder) throws {
            let c = try decoder.container(keyedBy: CodingKeys.self)
            id = try c.decode(String.self, forKey: .id)
            title = try c.decodeIfPresent(String.self, forKey: .title) ?? ""
            year = try c.decodeIfPresent(Int.self, forKey: .year).flatMap { $0 > 0 ? $0 : nil }
            poster = try c.decodeIfPresent(String.self, forKey: .poster).flatMap { $0.isEmpty ? nil : $0 }
            series = try c.decodeIfPresent(Bool.self, forKey: .series) ?? false
            type = try c.decodeIfPresent(String.self, forKey: .type).flatMap { $0 == "movie" || $0 == "show" ? $0 : nil }
            tmdb = try c.decodeIfPresent(Int.self, forKey: .tmdb).flatMap { $0 > 0 ? $0 : nil }
            key = try c.decodeIfPresent(String.self, forKey: .key).flatMap { $0.isEmpty ? nil : $0 }
            added = try c.decodeIfPresent(Int64.self, forKey: .added) ?? 0
            at = try c.decodeIfPresent(Int64.self, forKey: .at) ?? 0
            gone = try c.decodeIfPresent(Bool.self, forKey: .gone).flatMap { $0 ? true : nil }
        }
    }

    static let base = "watchlist"
    /// Un retrait plus vieux qu'un an est oublié.
    nonisolated static let forgetMs: Int64 = 365 * 86_400_000

    static func idOf(type: String?, tmdb: Int?, key: String) -> String {
        if let type, type == "movie" || type == "show", let tmdb, tmdb > 0 { return "\(type):\(tmdb)" }
        return "k:" + key
    }

    /// Deux listes en une : pour chaque titre, le changement le plus récent gagne (à égalité, celui de [b]) ; les
    /// retraits de plus d'un an sont oubliés ; les derniers ajoutés d'abord.
    nonisolated static func merge(_ a: [Entry], _ b: [Entry], now: Int64) -> [Entry] {
        var by: [String: Entry] = [:]
        var order: [String] = []
        for e in a + b {
            if let o = by[e.id] { if e.at >= o.at { by[e.id] = e } } else { by[e.id] = e; order.append(e.id) }
        }
        let kept = order.compactMap { by[$0] }.filter { !$0.isGone || now - $0.at < forgetMs }
        // Tri stable : à date d'ajout égale, l'ordre d'arrivée.
        return kept.enumerated().sorted { $0.element.added != $1.element.added ? $0.element.added > $1.element.added : $0.offset < $1.offset }.map(\.element)
    }

    /// La liste du profil choisi, sans les retraits, les derniers ajoutés d'abord.
    @Published private(set) var items: [Entry] = []
    /// Change à chaque changement des listes de cet iPhone (le PC relié relit).
    @Published private(set) var rev = 0

    private let d = UserDefaults.standard

    init() {
        load()
        Profiles.shared.onSwitch { [weak self] in self?.load() }
    }

    private func load() { items = raw(Profiles.shared.key(Self.base)).filter { !$0.isGone } }

    private func raw(_ key: String) -> [Entry] {
        d.data(forKey: key).flatMap { try? JSONDecoder().decode([Entry].self, from: $0) } ?? []
    }

    private func write(_ list: [Entry], _ key: String) {
        if let data = try? JSONEncoder().encode(list) { d.set(data, forKey: key) }
    }

    private func save(_ list: [Entry]) {
        write(list, Profiles.shared.key(Self.base))
        items = list.filter { !$0.isGone }
        rev += 1
    }

    // MARK: Tuiles

    /// L'identifiant TMDB d'une tuile, sans réseau : celui de la vidéothèque, ou celui d'un service gratuit (« fs:m… »).
    static func tmdbOf(_ t: CatalogTile) -> (type: String, id: Int)? {
        let type = t.series ? "show" : "movie"
        switch t.origin {
        case .lib(let x):
            if let id = x.movie?.tmdb ?? x.episodes?.lazy.compactMap(\.tmdb).first, id > 0 { return (type, id) }
        case .hit(let h):
            if h.id.hasPrefix("fs:"), let id = Int(h.id.dropFirst(4)), id > 0 { return (type, id) }
        case .free:
            break
        }
        return nil
    }

    static func entryOf(_ t: CatalogTile) -> Entry {
        let known = tmdbOf(t)
        var year: Int?, poster: String?
        switch t.origin {
        case .lib(let x): year = x.movie?.year ?? x.first?.year; poster = x.poster
        case .free(let m): year = m.year; poster = m.poster
        case .hit(let h): poster = h.image
        }
        return Entry(id: idOf(type: known?.type, tmdb: known?.id, key: t.id), title: t.title, year: year, poster: poster,
                     series: t.series, type: known?.type, tmdb: known?.id, key: t.id)
    }

    /// L'entrée de la liste qui correspond à la tuile (même clé, ou même titre TMDB) ; nil : pas dans la liste.
    func find(_ t: CatalogTile) -> Entry? {
        let id = Self.entryOf(t).id
        return items.first { $0.key == t.id || $0.id == id }
    }

    func has(_ t: CatalogTile) -> Bool { find(t) != nil }

    /// Met la tuile de côté, ou l'en retire si elle y est déjà.
    func toggle(_ t: CatalogTile) {
        if let e = find(t) { remove(e.id); return }
        let now = Profiles.now()
        var e = Self.entryOf(t)
        let list = raw(Profiles.shared.key(Self.base))
        let before = list.first { $0.id == e.id }?.at ?? 0
        e.added = now; e.at = max(now, before + 1); e.gone = nil
        save(Self.merge(list, [e], now: now))
    }

    func remove(_ id: String) {
        let now = Profiles.now()
        let list = raw(Profiles.shared.key(Self.base))
        guard var e = list.first(where: { $0.id == id }) else { return }
        e.gone = true; e.at = max(now, e.at + 1)
        save(Self.merge(list, [e], now: now))
    }

    /// Chaque titre et la tuile qui le donne aujourd'hui parmi [pool] (nil : plus disponible) : par sa clé, puis par son
    /// identifiant TMDB (une autre source peut le donner).
    struct Shown: Identifiable {
        let entry: Entry
        let tile: CatalogTile?
        var id: String { entry.id }
    }

    static func resolve(_ entries: [Entry], _ pool: [CatalogTile]) -> [Shown] {
        guard !entries.isEmpty else { return [] }
        var byKey: [String: CatalogTile] = [:]
        var byId: [String: CatalogTile] = [:]
        for t in pool {
            if byKey[t.id] == nil { byKey[t.id] = t }
            if let k = tmdbOf(t) { let id = idOf(type: k.type, tmdb: k.id, key: ""); if byId[id] == nil { byId[id] = t } }
        }
        return entries.map { e in Shown(entry: e, tile: e.key.flatMap { byKey[$0] } ?? byId[e.id]) }
    }

    // MARK: PC relié

    /// Toutes les listes (une par profil, retraits compris) : profil (« » : celui de départ) → liste en JSON.
    func allForPc() -> [String: Any] {
        var out: [String: Any] = [:]
        for k in d.dictionaryRepresentation().keys {
            guard let p = profileOf(k), let data = d.data(forKey: k),
                  let a = try? JSONSerialization.jsonObject(with: data) as? [Any] else { continue }
            out[p] = a
        }
        return out
    }

    /// Les listes rendues par le PC, réunies avec celles d'ici.
    func mergeFromPc(_ lists: [String: Any]) {
        let now = Profiles.now()
        var changed = false
        for (p, v) in lists {
            guard p.range(of: "^[A-Za-z0-9_-]{0,40}$", options: .regularExpression) != nil,
                  let data = try? JSONSerialization.data(withJSONObject: v),
                  let theirs = try? JSONDecoder().decode([Entry].self, from: data) else { continue }
            let key = p.isEmpty ? Self.base : "\(Self.base):\(p)"
            let mine = raw(key)
            let m = Self.merge(mine, theirs, now: now)
            if m != mine { write(m, key); changed = true }
        }
        guard changed else { return }
        load()
        rev += 1
    }

    private func profileOf(_ key: String) -> String? {
        if key == Self.base { return "" }
        guard key.hasPrefix(Self.base + ":") else { return nil }
        return String(key.dropFirst(Self.base.count + 1))
    }
}

// MARK: - Écrans

/// « + À voir » / « ✓ À voir » sur une fiche : met le titre de côté pour plus tard, ou l'en retire.
struct WatchChip: View {
    let tile: CatalogTile
    @ObservedObject private var list = Watchlist.shared

    var body: some View {
        let on = list.has(tile)
        Button { list.toggle(tile) } label: {
            HStack(spacing: 6) {
                Image(systemName: on ? "checkmark" : "plus").font(.system(size: 13, weight: .semibold))
                Text(tr("watchlist_title")).font(AppFont.labelLarge).lineLimit(1)
            }
            .foregroundStyle(on ? Palette.onPrimary : Palette.onSurface)
            .padding(.horizontal, 14).frame(minHeight: 36)
            .background(on ? Palette.amber : Color.clear, in: Capsule())
            .overlay(Capsule().strokeBorder(on ? Color.clear : Palette.outline, lineWidth: 1))
            .contentShape(Capsule())
        }
        .buttonStyle(PressStyle())
        .accessibilityAddTraits(on ? .isSelected : [])
    }
}

/// Le même choix dans le menu d'un appui long sur une tuile (toutes les sources).
struct WatchMenuItem: View {
    let tile: CatalogTile
    @ObservedObject private var list = Watchlist.shared

    var body: some View {
        let on = list.has(tile)
        Button { list.toggle(tile) } label: {
            Label(tr("watchlist_title"), systemImage: on ? "checkmark" : "plus")
        }
    }
}

/// La rangée « À voir » de l'accueil : les titres mis de côté, les derniers d'abord. Celui qu'aucune source ne donne
/// plus reste, grisé et marqué « plus disponible » : le toucher propose de le chercher ou de le retirer.
struct WatchlistRow: View {
    @ObservedObject private var list = Watchlist.shared
    @ObservedObject private var catalog = HomeCatalog.shared
    @ObservedObject private var lib = Videotheque.shared
    @State private var gone: Watchlist.Entry?

    var body: some View {
        if !list.items.isEmpty {
            let pool = catalog.everything(lib.homeTiles().map(CatalogTile.of))
            let rows = Watchlist.resolve(list.items, pool)
            VStack(alignment: .leading, spacing: 0) {
                SectionTitle(tr("watchlist_title"))
                ScrollView(.horizontal, showsIndicators: false) {
                    LazyHStack(alignment: .top, spacing: Metrics.tileGap) {
                        ForEach(rows) { r in
                            let e = r.entry
                            if let t = r.tile {
                                CatalogCard(tile: t)
                            } else {
                                MediaCard(title: e.title, image: e.poster, badge: tr("watchlist_gone"),
                                          icon: e.series ? "rectangle.stack" : "film") { gone = e }
                                    .frame(width: LanTiles.card)
                                    .opacity(0.55)
                            }
                        }
                    }
                    .padding(.horizontal, Metrics.edge)
                }
            }
            .confirmationDialog(gone?.title ?? "", isPresented: Binding(get: { gone != nil }, set: { if !$0 { gone = nil } }),
                                titleVisibility: .visible, presenting: gone) { e in
                Button(tr("watchlist_search")) {
                    Nav.shared.searchQuery = e.title
                    Nav.shared.tab = .search
                }
                Button(tr("watchlist_remove"), role: .destructive) { list.remove(e.id) }
            } message: { _ in
                Text(tr("watchlist_gone_body"))
            }
        }
    }
}
