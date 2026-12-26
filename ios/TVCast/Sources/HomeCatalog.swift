import Combine
import SwiftUI

/// Un seul catalogue pour toutes les sources (cadrage du 22/12/2026) : mes vidéos (NAS, ordinateur), films libres,
/// abonnements, Arte, Plex, ARD, ZDF, PeerTube et Internet Archive sont des tuiles comme les autres, rangées ensemble par Films,
/// Séries et genres sur l'accueil, et parcourues dans Rechercher avec les mêmes filtres.
/// Mes vidéos passent d'abord (leur rangée en tête, une tuile sur deux dans les rangées mêlées) ; les autres tuiles
/// portent le repère de leur source en haut à droite de l'affiche.

/// D'où vient une tuile.
enum CatalogSource: String, CaseIterable, Identifiable {
    case mine, free, services, tv, arte, plex, ard, zdf, peertube, archive
    var id: String { rawValue }

    init(_ s: FreeServices.Service) { self = CatalogSource(rawValue: s.rawValue) ?? .arte }

    var service: FreeServices.Service? { FreeServices.Service(rawValue: rawValue) }

    var label: String {
        switch self {
        case .mine: tr("sources_videos")
        case .free: tr("free_title")
        case .services: tr("search_src_services")
        case .tv: tr("search_src_tv")
        case .arte, .plex, .ard, .zdf: service?.name ?? rawValue
        case .peertube: "PeerTube"
        case .archive: "Internet Archive"
        }
    }

    /// Le repère sur l'affiche ; nil : mes vidéos et mes abonnements (l'absence de repère dit « c'est à moi »).
    var mark: String? {
        switch self {
        case .mine, .services, .tv: nil
        case .free: tr("badge_free")
        case .arte: "Arte"
        case .plex: "Plex"
        case .ard: "ARD"
        case .zdf: "ZDF"
        case .peertube: "PeerTube"
        case .archive: "Archive"
        }
    }
}

/// Les genres, sous une seule clé quelle que soit la source (« Sci-Fi » de TMDB, « scifi » des films libres…).
enum CatalogGenre {
    private static let known: Set<String> = [
        "action", "adventure", "animation", "biography", "comedy", "crime", "documentary", "drama", "family", "fantasy",
        "history", "horror", "music", "musical", "mystery", "romance", "scifi", "sport", "thriller", "war", "western",
    ]
    private static let synonyms = ["sciencefiction": "scifi", "sf": "scifi", "sports": "sport", "biopic": "biography"]

    /// La clé d'un genre ; un genre inconnu (texte libre d'un serveur) garde son nom.
    static func key(_ raw: String) -> String {
        let k = raw.lowercased().replacingOccurrences(of: "[- _]", with: "", options: .regularExpression)
        let s = synonyms[k] ?? k
        return known.contains(s) ? s : raw
    }

    /// Les noms des genres connus dans la langue du téléphone, préparés une fois (des milliers de tuiles les demandent).
    private static let labels: [String: String] = Dictionary(uniqueKeysWithValues: known.map { ($0, LanText.genre($0)) })

    static func label(_ key: String) -> String { labels[key] ?? LanText.genre(key) }

    /// Genres des films libres (free-catalog.json) ; « classic » n'en a pas (domaine public).
    static func freeFilm(_ category: String) -> [String] {
        switch category {
        case "blender", "animation": ["animation"]
        case "noir": ["crime"]
        case "comedy", "horror", "scifi", "western", "adventure", "drama": [category]
        default: []
        }
    }
}

/// Une tuile du catalogue.
struct CatalogTile: Identifiable {
    enum Origin {
        case lib(Videotheque.Tile)
        case free(FreeMovie)
        case hit(OpenSources.Hit)
    }
    let id: String
    let origin: Origin
    /// Les sources où la voir (un film d'Arte aussi chez Plex : les deux) ; la première fait le repère.
    let sources: [CatalogSource]
    let title: String
    let series: Bool
    /// Clés des genres ; vide : genre inconnu.
    let genres: [String]
    /// Vraie date d'ajout (mes vidéos, films des abonnements), en secondes ; nil : inconnue.
    var date: Double?
    var known = true
    /// Film ou série d'un abonnement (l'origine est alors une carte de source en ligne, pour « À voir »).
    var vod: VodItem?
    var rating: Double?
    var year: Int?
    /// Catégorie de la source (« Nouveautés », « Classiques »), pour ce qui n'a pas de genre connu.
    var category: String?
    /// Les sources se relaient dans une rangée : un groupe par compte, par service.
    var group = ""

    var source: CatalogSource { sources.first ?? .mine }
    var mine: Bool { source == .mine }

    /// Genres dans la langue du téléphone ; à défaut, la catégorie de la source.
    var genreNames: [String] {
        if !genres.isEmpty { return genres.map { CatalogGenre.label($0) } }
        return category.map { [$0] } ?? []
    }

    static func of(_ t: Videotheque.Tile) -> CatalogTile {
        let g = (t.movie?.genres ?? t.episodes?.first?.genres ?? []).map { CatalogGenre.key($0) }
        var out = CatalogTile(id: "lib:" + t.key, origin: .lib(t), sources: [.mine], title: t.title, series: t.isSeries, genres: g)
        out.date = t.date > 0 ? t.date : nil
        out.known = t.first?.known == true
        out.rating = t.rating
        out.year = t.movie?.year ?? (t.episodes ?? []).first { $0.year != nil }?.year
        return out
    }

    static func of(_ m: FreeMovie) -> CatalogTile {
        // Pas de date : celle du fichier n'est que son rang, elle remplissait « Ajoutés récemment » de vieux films.
        let g = CatalogGenre.freeFilm(m.category)
        var out = CatalogTile(id: "free:" + m.id, origin: .free(m), sources: [.free], title: m.name, series: false, genres: g)
        out.year = m.year
        out.category = FreeCatalog.genres.first { $0.key == m.category }?.label
        out.group = "free"
        return out
    }

    static func of(_ h: OpenSources.Hit, _ sources: [CatalogSource]) -> CatalogTile {
        var hit = h
        // Dans une rangée d'affiches : au format affiche, le titre écrit dessous (les vignettes 16:9 sont recadrées).
        if hit.wide { hit.wide = false; hit.caption = true }
        let g = h.genres.map { CatalogGenre.key($0) }
        var out = CatalogTile(id: h.id, origin: .hit(hit), sources: sources, title: h.title, series: h.series, genres: g)
        out.year = h.year
        out.category = h.category
        out.group = sources.first?.rawValue ?? ""
        return out
    }

    /// Un film ou une série d'un abonnement ; [category] : le nom que le fournisseur donne à son genre.
    static func of(_ v: VodItem, category: String?) -> CatalogTile {
        let key = "xt:" + v.id
        let account = v.account
        let movie = v.movie
        let hit = OpenSources.Hit(id: key, title: v.name, image: v.image, sub: nil, wide: false, series: v.isSeries) {
            guard let account, let movie else { return nil }
            return Xtream.movieMedia(account, movie)
        }
        var out = CatalogTile(id: key, origin: .hit(hit), sources: [.services], title: v.name, series: v.isSeries, genres: [])
        out.vod = v
        out.rating = v.rating
        // L'année du service, sinon celle écrite dans le titre (« Big Buck Bunny (2008) »).
        out.year = v.series?.year.flatMap { Int($0) } ?? yearIn(v.name)
        if let added = movie?.added, added > 0 {
            // En secondes ; certains services donnent des millisecondes.
            out.date = added > 100_000_000_000 ? Double(added) / 1000 : Double(added)
        }
        out.category = category
        out.group = account?.key ?? ""
        return out
    }

    /// L'année entre parenthèses à la fin d'un titre.
    private static func yearIn(_ title: String) -> Int? {
        let t = title.trimmingCharacters(in: .whitespaces)
        guard t.hasSuffix(")"), t.count > 6 else { return nil }
        let digits = t.dropLast().suffix(4)
        guard digits.allSatisfy(\.isNumber), let n = Int(digits), n > 1880, n < 2100 else { return nil }
        return n
    }
}

/// Le filtre de Rechercher, que « Tout voir » coche : des sources (vide : toutes), un genre (son nom affiché), films ou
/// séries.
struct CatalogFilter: Equatable {
    enum Kind: String { case movies, series }
    var sources: Set<CatalogSource> = []
    var genre: String?
    var kind: Kind?

    var isEmpty: Bool { sources.isEmpty && genre == nil && kind == nil }

    /// Cette source est cochée (ou tout l'est).
    func on(_ s: CatalogSource) -> Bool { sources.isEmpty || sources.contains(s) }

    /// La source et le type (le genre est choisi à part).
    func base(_ t: CatalogTile) -> Bool {
        if !sources.isEmpty && !t.sources.contains(where: { sources.contains($0) }) { return false }
        if let kind, (kind == .series) != t.series { return false }
        return true
    }

    func matches(_ t: CatalogTile) -> Bool {
        guard base(t) else { return false }
        guard let genre else { return true }
        return HomeFeed.has(t, HomeFeed.fold(genre))
    }
}

/// La composition des rangées de l'accueil et le parcours de Rechercher (`data/HomeFeed.kt` et `data/Browse.kt`), sans
/// rien d'affiché : calculé hors du fil principal, un abonnement compte des dizaines de milliers de titres.
enum HomeFeed {
    typealias Row = HomeCatalog.Row

    struct Input {
        /// Mes vidéos (reconnues ou pas), films libres, sources en ligne, abonnements.
        var lib: [CatalogTile] = []
        var free: [CatalogTile] = []
        var web: [CatalogTile] = []
        var vod: [CatalogTile] = []
        /// Adresses des vidéos finies.
        var finished: Set<String> = []
        var all: [CatalogTile] { lib + free + vod + web }
    }

    static func fold(_ s: String) -> String { LanText.fold(s).trimmingCharacters(in: .whitespaces) }

    static func has(_ t: CatalogTile, _ folded: String) -> Bool { t.genreNames.contains { fold($0) == folded } }

    /// Une série de la vidéothèque est vue quand tous ses épisodes le sont.
    static func seen(_ t: CatalogTile, _ finished: Set<String>) -> Bool {
        guard case .lib(let x) = t.origin else { return false }
        if let m = x.movie { return finished.contains(m.url) }
        return (x.episodes ?? []).allSatisfy { finished.contains($0.url) }
    }

    private static func newer(_ a: CatalogTile, _ b: CatalogTile) -> Bool { (a.date ?? 0) > (b.date ?? 0) }

    /// Les mieux notés d'abord (puis les plus récents) : « Films » ne répète pas « Ajoutés récemment ».
    private static func better(_ a: CatalogTile, _ b: CatalogTile) -> Bool {
        let x = a.rating ?? 0, y = b.rating ?? 0
        return x != y ? x > y : newer(a, b)
    }

    /// Une rangée de plusieurs sources : mes vidéos une tuile sur deux tant qu'il en reste, les autres sources à tour de
    /// rôle, pour qu'aucune ne cache les autres au début de la rangée.
    static func mix(_ items: [CatalogTile]) -> [CatalogTile] {
        let mine = items.filter(\.mine).sorted(by: better)
        var groups: [[CatalogTile]] = []
        var index: [String: Int] = [:]
        for t in items where !t.mine {
            if let i = index[t.group] { groups[i].append(t) } else { index[t.group] = groups.count; groups.append([t]) }
        }
        groups = groups.map { $0.sorted(by: better) }
        var rest: [CatalogTile] = []
        let longest = groups.map(\.count).max() ?? 0
        for n in 0..<longest {
            for g in groups where n < g.count { rest.append(g[n]) }
        }
        var out: [CatalogTile] = []
        out.reserveCapacity(items.count)
        for i in 0..<max(mine.count, rest.count) {
            if i < mine.count { out.append(mine[i]) }
            if i < rest.count { out.append(rest[i]) }
        }
        return out
    }

    private static func distinct(_ l: [CatalogTile]) -> [CatalogTile] {
        var ids = Set<String>()
        return l.filter { ids.insert($0.id).inserted }
    }

    /// Les tuiles par clé de genre, dans l'ordre où les genres apparaissent.
    private static func byGenre(_ l: [CatalogTile]) -> [(key: String, tiles: [CatalogTile])] {
        var at: [String: Int] = [:]
        var out: [(key: String, tiles: [CatalogTile])] = []
        for t in l {
            for g in Set(t.genres) {
                if let i = at[g] { out[i].tiles.append(t) } else { at[g] = out.count; out.append((key: g, tiles: [t])) }
            }
        }
        return out
    }

    /// Les plus fournis d'abord ([min] titres au moins, [max] rangées au plus) ; à égalité, par nom.
    private static func biggest(_ l: [(key: String, tiles: [CatalogTile])], min: Int, max: Int) -> [(key: String, tiles: [CatalogTile])] {
        let ok = l.filter { $0.tiles.count >= min }
        let sorted = ok.sorted { a, b in a.tiles.count != b.tiles.count ? a.tiles.count > b.tiles.count : a.key < b.key }
        return Array(sorted.prefix(max))
    }

    /// Les rangées, dans l'ordre : mes vidéos, ajoutés récemment (des dates vraies, moins de 30 jours), films, séries, les
    /// genres (une rangée « Séries : … » toutes les deux), les autres catégories, au hasard, les vidéos non reconnues.
    static func rows(_ s: Input, now: Double = Date().timeIntervalSince1970) -> [Row] {
        var out: [Row] = []
        let lib = s.lib.filter(\.known)
        let since = now - 30 * 86_400
        let fresh = lib.filter { !seen($0, s.finished) } + s.vod.filter { !$0.series }
        let recent = Array(fresh.filter { ($0.date ?? 0) > since }.sorted(by: newer).prefix(30))
        if !lib.isEmpty {
            // Les plus récentes d'abord ; les mieux notées quand « Ajoutés récemment » les montre déjà.
            let mine = recent.isEmpty ? lib.sorted(by: newer) : lib.sorted(by: better)
            out.append(Row(id: "mine", title: tr("home_mine"), tiles: Array(mine.prefix(40)), filter: CatalogFilter(sources: [.mine])))
        }
        if !recent.isEmpty { out.append(Row(id: "recent", title: tr("home_lib_recent"), tiles: recent)) }
        let everything = lib + s.free + s.vod + s.web
        let movies = mix(everything.filter { !$0.series })
        if !movies.isEmpty {
            out.append(Row(id: "movies", title: tr("fav_icon_movie"), tiles: movies, filter: CatalogFilter(kind: .movies)))
        }
        let series = mix(everything.filter(\.series))
        if !series.isEmpty {
            out.append(Row(id: "series", title: tr("fav_icon_series"), tiles: series, filter: CatalogFilter(kind: .series)))
        }
        out += genreRows(lib: lib, s, everything)
        if lib.count >= 8 {
            let day = UInt64(now / 86_400)
            var rng = SeededRandom(seed: day)
            let picked = Array(lib.shuffled(using: &rng).prefix(30)) + Array((s.free + s.vod + s.web).shuffled(using: &rng).prefix(10))
            out.append(Row(id: "random", title: tr("lan_random"), tiles: picked.shuffled(using: &rng)))
        }
        let other = s.lib.filter { !$0.known }.sorted(by: newer)
        if !other.isEmpty { out.append(Row(id: "other", title: tr("home_lib_other"), tiles: other)) }
        return out
    }

    /// Les genres de toutes les sources : « Comédie » du NAS, des films libres, d'Arte et la catégorie « Comédie » d'un
    /// abonnement ne font qu'une rangée. Puis les autres catégories.
    private static func genreRows(lib: [CatalogTile], _ s: Input, _ everything: [CatalogTile]) -> [Row] {
        var out: [Row] = []
        var cats: [String: [CatalogTile]] = [:]
        for t in s.vod { if let c = t.category { cats[fold(c), default: []].append(t) } }
        let genres = byGenre(everything).map { g -> (key: String, tiles: [CatalogTile]) in
            let name = fold(CatalogGenre.label(g.key))
            var tiles = g.tiles + (cats[name] ?? [])
            if name != fold(g.key) { tiles += cats[fold(g.key)] ?? [] }
            return (key: g.key, tiles: tiles)
        }
        var seriesRows = biggest(byGenre(everything.filter(\.series)), min: 6, max: 4).map { g -> Row in
            let name = CatalogGenre.label(g.key)
            return Row(id: "series-" + g.key, title: tr("home_series_genre", name), tiles: mix(distinct(g.tiles)),
                       filter: CatalogFilter(genre: name, kind: .series))
        }
        for (n, g) in biggest(genres, min: 6, max: 10).enumerated() {
            let name = CatalogGenre.label(g.key)
            cats[fold(name)] = nil
            cats[fold(g.key)] = nil
            out.append(Row(id: "genre-" + g.key, title: name, tiles: mix(distinct(g.tiles)), filter: CatalogFilter(genre: name)))
            if n % 2 == 1 && !seriesRows.isEmpty { out.append(seriesRows.removeFirst()) }
        }
        out += seriesRows
        // Des abonnements (4 titres au moins) : toute la rangée en grille. Des films libres et des sources en ligne sans
        // genre connu : dans Rechercher, avec leur source cochée.
        let mine = cats.map { (key: $0.key, tiles: $0.value) }
        for c in biggest(mine, min: 4, max: 200) {
            out.append(Row(id: "cat-" + c.key, title: c.tiles.first?.category ?? c.key, tiles: c.tiles.sorted(by: newer)))
        }
        for source in CatalogSource.allCases where source != .mine && source != .services {
            var named: [String: [CatalogTile]] = [:]
            for t in s.free + s.web where t.genres.isEmpty && t.source == source {
                if let c = t.category { named[c, default: []].append(t) }
            }
            for c in biggest(named.map { (key: $0.key, tiles: $0.value) }, min: 4, max: 20) {
                out.append(Row(id: "cat-" + source.rawValue + c.key, title: c.key, tiles: c.tiles,
                               filter: CatalogFilter(sources: [source], genre: c.key)))
            }
        }
        return out
    }
}

/// Le tri de Rechercher et « Masquer les vus » (`data/Browse.kt`), retenus d'une fois sur l'autre.
struct BrowseSort: Equatable {
    static let keys = ["source", "recent", "name", "year", "rating"]
    var sort = "source"
    var desc = true
    var hideWatched = false

    var bySource: Bool { sort == "source" }
    /// Un réglage changé (le bouton reste allumé).
    var changed: Bool { sort != "source" || hideWatched }

    /// Toucher un tri : retoucher celui choisi inverse le sens ; un nouveau part dans son sens naturel (nom de A à Z ;
    /// ajout, année et note : les plus récents ou les mieux notés d'abord).
    mutating func pick(_ key: String) {
        if sort == key { desc.toggle() } else { sort = key; desc = key != "name" }
    }

    static func load() -> BrowseSort {
        let d = UserDefaults.standard
        let kept = d.string(forKey: "search_sort") ?? "source"
        return BrowseSort(sort: keys.contains(kept) ? kept : "source", desc: d.object(forKey: "search_desc") as? Bool ?? true,
                          hideWatched: d.bool(forKey: "search_hide_watched"))
    }

    func save() {
        let d = UserDefaults.standard
        d.set(sort, forKey: "search_sort")
        d.set(desc, forKey: "search_desc")
        d.set(hideWatched, forKey: "search_hide_watched")
    }

    static func label(_ key: String) -> String {
        switch key {
        case "recent": return tr("lan_sort_recent")
        case "name": return tr("lan_sort_name")
        case "year": return tr("lan_sort_year")
        case "rating": return tr("lan_sort_rating")
        default: return tr("search_sort_source")
        }
    }

    /// Sur l'affiche, ce qui sert au tri : l'année ou la note ; rien pour les autres tris.
    func badge(_ t: CatalogTile) -> String? {
        if sort == "year" { return t.year.map { String($0) } }
        if sort == "rating" { return LanText.ratingValue(t.rating).map { LanText.rating($0) } }
        return nil
    }

    /// Trié ; ce qui n'a pas la valeur (pas d'année, pas de note) va à la fin, dans les deux sens.
    func sorted(_ items: [CatalogTile]) -> [CatalogTile] {
        struct Keyed { let tile: CatalogTile; let title: String; let value: Double? }
        let list = items.map { t -> Keyed in
            let value: Double?
            switch sort {
            case "recent": value = t.date
            case "year": value = t.year.map { Double($0) }
            case "rating": value = LanText.ratingValue(t.rating)
            default: value = nil
            }
            return Keyed(tile: t, title: HomeFeed.fold(t.title), value: value)
        }
        let down = desc
        if sort == "name" {
            return list.sorted { down ? $0.title > $1.title : $0.title < $1.title }.map(\.tile)
        }
        return list.sorted { a, b in
            guard let x = a.value else { return b.value == nil && a.title < b.title }
            guard let y = b.value else { return true }
            if x == y { return a.title < b.title }
            return down ? x > y : x < y
        }.map(\.tile)
    }
}

/// Les tuiles des sources en ligne (chargées en arrière-plan, gardées 24 h pour les services, 6 h pour le reste),
/// et la composition des rangées de l'accueil.
@MainActor
final class HomeCatalog: ObservableObject {
    static let shared = HomeCatalog()

    /// Arte, Plex, ARD, ZDF, PeerTube, Internet Archive.
    @Published private(set) var remote: [CatalogTile] = []
    @Published private(set) var loading = false
    /// Films et séries des abonnements.
    @Published private(set) var vod: [CatalogTile] = []
    /// Les rangées de l'accueil, prêtes à montrer, et ce dont elles sont faites (parcouru par Rechercher).
    @Published private(set) var homeRows: [Row] = []
    @Published private(set) var pool = HomeFeed.Input()
    /// Change à chaque nouveau calcul (pour ce qui dépend de [pool]).
    @Published private(set) var version = 0
    private var loadedKey = ""
    private var vodKey: String?
    private var building: Task<Void, Never>?
    private var bag = Set<AnyCancellable>()
    private var gone = Set<String>()

    /// Ce que l'accueil doit charger : les sources ajoutées (la liste change : on recharge).
    static func key(_ l: Library) -> String {
        "\(l.peertube)-\(l.archive)-\(l.serviceList.map(\.rawValue).joined(separator: "+"))"
    }

    /// Un titre n'est plus gratuit : il sort tout de suite de l'accueil.
    func forget(_ id: String) {
        gone.insert(id)
        remote.removeAll { $0.id == id }
    }

    func refresh() async {
        let lib = Library.shared
        let key = Self.key(lib)
        guard key != loadedKey || remote.isEmpty else { return }
        loadedKey = key
        loading = true
        defer { loading = false }
        let services = lib.serviceList
        var out: [CatalogTile] = []
        var seen = Set<String>()
        func add(_ tiles: [CatalogTile]) {
            for t in tiles where !gone.contains(t.id) && seen.insert(t.id).inserted { out.append(t) }
            // L'accueil se remplit au fur et à mesure (une source lente ne fait pas attendre les autres).
            if Self.key(lib) == key { remote = out }
        }
        // Services gratuits : un film présent chez deux d'entre eux n'a qu'une tuile (les deux endroits au toucher).
        let catalogs: [Int: [FreeServices.Entry]] = await withTaskGroup(of: (Int, [FreeServices.Entry]).self) { g in
            for (i, s) in services.enumerated() { g.addTask { (i, await FreeServices.catalog(s, on: services)) } }
            var r: [Int: [FreeServices.Entry]] = [:]
            for await (i, e) in g { r[i] = e }
            return r
        }
        guard Self.key(lib) == key else { return }
        for i in services.indices {
            add((catalogs[i] ?? []).map { e -> CatalogTile in
                var h = FreeServices.hit(e)
                h.year = e.year
                return CatalogTile.of(h, e.services.compactMap(FreeServices.Service.init(rawValue:)).map { CatalogSource($0) })
            })
        }
        if lib.peertube { add(await OpenSources.blenderMovies().map { CatalogTile.of($0, [.peertube]) }) }
        if lib.archive { add(await OpenSources.archiveCatalog().map { CatalogTile.of($0, [.archive]) }) }
        if Self.key(lib) == key { remote = out }
    }

    /// Les abonnements dont les films et les séries sont à charger.
    static var accounts: [Xtream.Account] { Xtream.accounts(IptvStore.shared.lists) }
    static func vodId(_ l: [Xtream.Account]) -> String { l.map(\.key).joined(separator: ",") }

    /// Les films et séries des abonnements (gardés 12 h par `Xtream`) ; rien pour un profil enfant.
    func refreshVod() async {
        let accounts = Self.accounts
        let key = Self.vodId(accounts)
        guard key != vodKey, !Profiles.shared.kid else { return }
        vodKey = key
        if accounts.isEmpty { vod = []; return }
        let (tiles, ok) = await Self.loadVod(accounts)
        guard vodKey == key else { return }
        vod = tiles
        // Un service n'a pas répondu : on redemandera au prochain passage.
        if !ok { vodKey = nil }
    }

    private nonisolated static func loadVod(_ accounts: [Xtream.Account]) async -> ([CatalogTile], Bool) {
        var out: [CatalogTile] = []
        var ok = true
        for a in accounts {
            let mc = (try? await Xtream.categories(a, .movies)) ?? []
            let sc = (try? await Xtream.categories(a, .series)) ?? []
            let movieNames = Dictionary(mc.map { ($0.id, $0.name) }, uniquingKeysWith: { x, _ in x })
            let seriesNames = Dictionary(sc.map { ($0.id, $0.name) }, uniquingKeysWith: { x, _ in x })
            if let movies = try? await Xtream.movies(a) {
                for m in movies {
                    let v = VodItem(account: a, movie: m, series: nil, free: nil)
                    out.append(CatalogTile.of(v, category: m.category.flatMap { movieNames[$0] }))
                }
            } else { ok = false }
            if let series = try? await Xtream.series(a) {
                for x in series {
                    let v = VodItem(account: a, movie: nil, series: x, free: nil)
                    out.append(CatalogTile.of(v, category: x.category.flatMap { seriesNames[$0] }))
                }
            } else { ok = false }
        }
        var ids = Set<String>()
        return (out.filter { ids.insert($0.id).inserted }, ok)
    }

    /// Toutes les tuiles : mes vidéos, films libres, abonnements, sources en ligne. Profil enfant : seulement sa
    /// vidéothèque (déjà filtrée par âge).
    func everything(_ lib: [CatalogTile]) -> [CatalogTile] {
        if Profiles.shared.kid { return lib }
        return lib + (Library.shared.freeFilms ? Self.freeTiles : []) + vod + remote
    }

    private static let freeTiles: [CatalogTile] = FreeCatalog.movies.map { CatalogTile.of($0) }

    struct Row: Identifiable {
        let id: String
        let title: String
        let tiles: [CatalogTile]
        /// Ce que « Tout voir » coche dans Rechercher ; nil : toute la rangée s'ouvre en grille.
        var filter: CatalogFilter?
    }

    /// Suit tout ce dont dépendent les rangées, et les refait (une fois pour plusieurs changements d'affilée).
    func watch() {
        guard bag.isEmpty else { return }
        let seen = LanStore.shared.$watched.map { Self.finished($0) }.removeDuplicates()
        let signals: [AnyPublisher<Void, Never>] = [
            $remote.map { _ in () }.eraseToAnyPublisher(),
            $vod.map { _ in () }.eraseToAnyPublisher(),
            Videotheque.shared.$items.map { _ in () }.eraseToAnyPublisher(),
            Videotheque.shared.$roots.map { _ in () }.eraseToAnyPublisher(),
            seen.map { _ in () }.eraseToAnyPublisher(),
            Presence.shared.$away.map { _ in () }.eraseToAnyPublisher(),
            Library.shared.$freeFilms.map { _ in () }.eraseToAnyPublisher(),
            Profiles.shared.objectWillChange.map { _ in () }.eraseToAnyPublisher(),
        ]
        Publishers.MergeMany(signals)
            .debounce(for: .milliseconds(250), scheduler: DispatchQueue.main)
            .sink { _ in Task { @MainActor in HomeCatalog.shared.rebuild() } }
            .store(in: &bag)
        rebuild()
    }

    private nonisolated static func finished(_ watched: [String: LanStore.Watch]) -> Set<String> {
        Set(watched.filter { $0.value.finished }.map(\.key))
    }

    private func rebuild() {
        let kid = Profiles.shared.kid
        var input = HomeFeed.Input()
        let tiles = Presence.shared.here(Videotheque.shared.homeTiles())
        input.lib = tiles.map { CatalogTile.of($0) }
        input.finished = Self.finished(LanStore.shared.watched)
        if !kid {
            input.free = Library.shared.freeFilms ? Self.freeTiles : []
            input.vod = vod
            input.web = remote
        }
        let snapshot = input
        building?.cancel()
        building = Task {
            let rows = await Task.detached(priority: .userInitiated) { HomeFeed.rows(snapshot) }.value
            if Task.isCancelled { return }
            pool = snapshot
            homeRows = rows
            version += 1
        }
    }
}

extension Nav {
    /// « Tout voir » : Rechercher s'ouvre avec ce filtre coché.
    func search(_ f: CatalogFilter) {
        searchFilter = f
        tab = .search
    }
}

/// Une tuile du catalogue, avec le repère de sa source. Un toucher ouvre sa fiche (`TileOpener`).
struct CatalogCard: View {
    let tile: CatalogTile
    var seen = false
    /// Dans une grille : l'affiche prend la largeur de la colonne.
    var grid = false
    /// Ce qui sert au tri (année, note), à la place du repère de la source.
    var badge: String?
    @State private var opened: CatalogTile?
    @State private var busy = false

    var body: some View {
        let shown = badge ?? tile.source.mark
        MediaCard(title: tile.title, image: image, badge: shown, icon: tile.series ? "rectangle.stack" : "film", seen: seen,
                  below: caption) { if !busy { opened = tile } }
            .overlay { if busy { ProgressView().tint(.white) } }
            .frame(width: grid ? nil : LanTiles.card)
            .modifier(TileOpener(tile: $opened, busy: $busy))
            // Toutes les sources : un appui long met le titre de côté (ou l'en retire).
            .contextMenu { WatchMenuItem(tile: tile) }
    }

    private var image: String? {
        switch tile.origin {
        case .lib(let t): return t.poster
        case .free(let m): return m.poster
        case .hit(let h): return h.image
        }
    }

    /// Le titre sous l'image, quand elle n'est pas une affiche.
    private var caption: String? {
        if case .hit(let h) = tile.origin, h.caption, h.image != nil { return h.title }
        return nil
    }
}

/// Ouvre une tuile, d'où qu'elle vienne : fiche d'une vidéo à moi, d'un film libre, d'un film ou d'une série d'un
/// abonnement, ou d'un titre d'une source en ligne (« Lire » ouvre alors son site, en demandant lequel s'il y en a
/// plusieurs, ou lance la vidéo).
struct TileOpener: ViewModifier {
    @EnvironmentObject var cast: CastController
    @Binding var tile: CatalogTile?
    @Binding var busy: Bool
    @State private var sheet: Sheet?
    @State private var choose: OpenSources.Hit?
    @State private var failed = false
    /// Le service qui ne montre plus ce film gratuitement (message).
    @State private var gone: String?

    private enum Sheet: Identifiable {
        case detail(LibDetail)
        case free(FreeMovie)
        case series(VodItem)
        var id: String {
            switch self {
            case .detail(let d): return "d" + d.id.uuidString
            case .free(let m): return "f" + m.id
            case .series(let v): return "s" + v.id
            }
        }
    }

    func body(content: Content) -> some View {
        content
            .onChange(of: tile?.id) { _, id in
                guard id != nil, let t = tile else { return }
                tile = nil
                open(t)
            }
            .sheet(item: $sheet) { s in
                switch s {
                case .detail(let d): DetailSheet(d: d)
                case .free(let m): FreeMovieSheet(movie: m)
                case .series(let v): if let a = v.account, let x = v.series { SeriesSheet(account: a, series: x) { sheet = nil } }
                }
            }
            .alert(tr("search_unavailable"), isPresented: $failed) { Button(tr("action_close")) {} }
            .alert(tr("no_longer_free", gone ?? ""), isPresented: Binding(get: { gone != nil }, set: { if !$0 { gone = nil } })) {
                Button(tr("action_close")) {}
            }
            .confirmationDialog(tr("where_to_watch"), isPresented: Binding(get: { choose != nil }, set: { if !$0 { choose = nil } }),
                                titleVisibility: .visible, presenting: choose) { h in
                ForEach(h.places) { p in Button(p.service.name) { visit(p) } }
            }
    }

    private func open(_ t: CatalogTile) {
        switch t.origin {
        case .lib(let x): sheet = .detail(LibDetail.of(x, cast: cast))
        case .free(let m): sheet = .free(m)
        case .hit(let h):
            if let v = t.vod { open(v, t) } else { sheet = .detail(webDetail(h, t)) }
        }
    }

    /// Un abonnement : la fiche du film (reprise là où on en était), ou la série avec ses saisons et ses épisodes.
    private func open(_ v: VodItem, _ t: CatalogTile) {
        guard let a = v.account, let m = v.movie else { sheet = .series(v); return }
        var item = Xtream.movieMedia(a, m)
        item.startAt = History.shared.items.first { $0.url == item.url }?.resumeAt ?? 0
        let ready = item
        let parsed = Catalog.parse(m.name)
        var d = LibDetail(title: Catalog.displayTitle(m.name), onPlay: { cast.playNow(ready) })
        d.year = t.year
        d.image = m.poster
        d.rating = m.rating
        d.lookup = (title: parsed.title, year: t.year ?? parsed.year)
        d.tile = t
        sheet = .detail(d)
    }

    private func webDetail(_ h: OpenSources.Hit, _ t: CatalogTile) -> LibDetail {
        var d = LibDetail(title: h.title, onPlay: {
            // La fiche se ferme d'abord : le choix du service, ou un message, s'affiche ensuite.
            Task { @MainActor in
                try? await Task.sleep(nanoseconds: 450_000_000)
                launch(h)
            }
        })
        d.year = h.year
        d.image = h.image
        d.genres = h.genres
        // Un titre de l'annuaire (Arte, Plex…) y a son résumé ; une vidéo de PeerTube ou d'Internet Archive, non.
        if h.id.hasPrefix("fs:") { d.lookup = (title: h.title, year: h.year) }
        d.tile = t
        return d
    }

    @MainActor private func launch(_ h: OpenSources.Hit) {
        if h.places.count > 1 { choose = h; return }
        if let p = h.places.first { visit(p); return }
        busy = true
        Task {
            if let m = await h.open() { cast.playNow(m) } else { failed = true }
            busy = false
        }
    }

    /// Service gratuit : son site s'ouvre dans le navigateur de l'appli, d'où la vidéo part sur la télé.
    @MainActor private func visit(_ p: OpenSources.Place) {
        busy = true
        Task {
            if let u = await p.url() { Nav.shared.browse(u) } else { gone = p.service.name }
            busy = false
        }
    }
}

/// La vignette « Tout voir » en fin de rangée : Rechercher, avec le filtre de la rangée, ou toute la rangée en grille.
struct SeeAllTile: View {
    var width: CGFloat = LanTiles.card
    var height: CGFloat = LanTiles.card * 3 / 2
    let action: () -> Void
    var body: some View {
        Button(action: action) {
            VStack(spacing: 6) {
                Image(systemName: "square.grid.2x2").font(.system(size: 22))
                Text(tr("home_see_all")).font(AppFont.labelLarge).lineLimit(1).minimumScaleFactor(0.7)
            }
            .foregroundStyle(Palette.amber)
            .frame(width: width, height: height)
            .background(Palette.surfaceHigh, in: RoundedRectangle(cornerRadius: Radius.tile))
        }
        .buttonStyle(PressStyle())
    }
}

/// Toute une rangée en plein écran (« Tout voir »). « Lire » mène ailleurs : la grille se ferme.
struct FullGrid<Tiles: View>: View {
    @EnvironmentObject var nav: Nav
    @Environment(\.dismiss) private var dismiss
    let title: String
    @ViewBuilder var tiles: () -> Tiles

    var body: some View {
        NavigationStack {
            ScrollView {
                LazyVGrid(columns: LanTiles.grid, spacing: Metrics.tileGap) { tiles() }
                    .padding(.horizontal, Metrics.edge).padding(.vertical, 8)
            }
            .background(Palette.background.ignoresSafeArea())
            .navigationTitle(title)
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .topBarLeading) {
                    Button { dismiss() } label: { Image(systemName: "chevron.left") }.accessibilityLabel(tr("cd_back"))
                }
            }
        }
        .tint(Palette.amber)
        .onChange(of: nav.tab) { _, _ in dismiss() }
    }
}

/// Une rangée d'affiches : 20 tuiles au plus, puis la vignette « Tout voir » (jamais de lien à droite du titre).
struct CatalogRowView: View {
    let row: HomeCatalog.Row
    let finished: Set<String>
    static let rowMax = 20
    @State private var all = false

    var body: some View {
        VStack(alignment: .leading, spacing: 0) {
            SectionTitle(row.title)
            ScrollView(.horizontal, showsIndicators: false) {
                LazyHStack(alignment: .top, spacing: Metrics.tileGap) {
                    ForEach(row.tiles.prefix(Self.rowMax)) { t in CatalogCard(tile: t, seen: HomeFeed.seen(t, finished)) }
                    if row.tiles.count > Self.rowMax {
                        SeeAllTile { if let f = row.filter { Nav.shared.search(f) } else { all = true } }
                    }
                }
                .padding(.horizontal, Metrics.edge)
            }
        }
        .fullScreenCover(isPresented: $all) {
            FullGrid(title: row.title) {
                ForEach(row.tiles) { t in CatalogCard(tile: t, seen: HomeFeed.seen(t, finished), grid: true) }
            }
        }
    }
}

/// Le catalogue sur l'accueil. [mineOnly] : seulement « Mes vidéos » (en tête, sous Reprendre et Favoris) ; sinon
/// toutes les autres rangées.
struct CatalogRows: View {
    var mineOnly = false
    @EnvironmentObject var library: Library
    @ObservedObject private var catalog = HomeCatalog.shared
    @ObservedObject private var lib = Videotheque.shared
    @ObservedObject private var iptv = IptvStore.shared
    @ObservedObject private var profiles = Profiles.shared

    var body: some View {
        let rows = catalog.homeRows.filter { mineOnly ? $0.id == "mine" : $0.id != "mine" }
        VStack(alignment: .leading, spacing: Metrics.section) {
            if mineOnly && rows.isEmpty && lib.scanning && lib.roots.contains(where: \.on) {
                HStack(spacing: 10) {
                    ProgressView()
                    Text(tr("home_lib_scanning")).font(AppFont.bodyMedium).foregroundStyle(Palette.muted)
                }
                .padding(.horizontal, Metrics.edge)
            }
            ForEach(rows) { row in CatalogRowView(row: row, finished: catalog.pool.finished) }
        }
        .task(id: loadKey) {
            catalog.watch()
            if mineOnly { lib.refresh(); return }
            guard !profiles.kid else { return }
            async let vod: Void = catalog.refreshVod()
            await catalog.refresh()
            await vod
        }
    }

    private var loadKey: String {
        if mineOnly { return "lib" }
        return HomeCatalog.key(library) + "|" + HomeCatalog.vodId(Xtream.accounts(iptv.lists)) + (profiles.kid ? "|kid" : "")
    }
}
