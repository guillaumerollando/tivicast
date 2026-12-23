import SwiftUI

/// Un seul catalogue pour toutes les sources (cadrage du 22/12/2026) : mes vidéos (NAS, ordinateur), films libres,
/// Arte, Plex, ARD, ZDF, PeerTube et Internet Archive sont des tuiles comme les autres, rangées ensemble par Films,
/// Séries et genres sur l'accueil, et parcourues dans Rechercher avec les mêmes filtres.
/// Mes vidéos passent d'abord (leur rangée en tête, une tuile sur deux dans les rangées mêlées) ; les autres tuiles
/// portent le repère de leur source en haut à droite de l'affiche.

/// D'où vient une tuile.
enum CatalogSource: String, CaseIterable, Identifiable {
    case mine, free, arte, plex, ard, zdf, peertube, archive
    var id: String { rawValue }

    init(_ s: FreeServices.Service) { self = CatalogSource(rawValue: s.rawValue) ?? .arte }

    var service: FreeServices.Service? { FreeServices.Service(rawValue: rawValue) }

    var label: String {
        switch self {
        case .mine: tr("sources_videos")
        case .free: tr("free_title")
        case .arte, .plex, .ard, .zdf: service?.name ?? rawValue
        case .peertube: "PeerTube"
        case .archive: "Internet Archive"
        }
    }

    /// Le repère sur l'affiche ; nil : mes vidéos (l'absence de repère dit « c'est chez moi »).
    var mark: String? {
        switch self {
        case .mine: nil
        case .free: tr("source_mark_free")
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
    /// Clé de la rangée « Domaine public » : ce qui n'a pas de genre connu.
    static let publicDomain = "public"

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

    static func label(_ key: String) -> String { key == publicDomain ? tr("home_public_domain") : LanText.genre(key) }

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
    /// Vraie date d'ajout (mes vidéos seulement) ; nil : inconnue.
    var date: Double?
    var known = true

    var source: CatalogSource { sources.first ?? .mine }
    var mine: Bool { source == .mine }

    static func of(_ t: Videotheque.Tile) -> CatalogTile {
        let g = (t.movie?.genres ?? t.episodes?.first?.genres ?? []).map(CatalogGenre.key)
        return CatalogTile(id: "lib:" + t.key, origin: .lib(t), sources: [.mine], title: t.title, series: t.isSeries, genres: g,
                           date: t.date > 0 ? t.date : nil, known: t.first?.known == true)
    }

    static func of(_ m: FreeMovie) -> CatalogTile {
        // Pas de date : celle du fichier n'est que son rang, elle remplissait « Ajoutés récemment » de vieux films.
        CatalogTile(id: "free:" + m.id, origin: .free(m), sources: [.free], title: m.name, series: false,
                    genres: CatalogGenre.freeFilm(m.category))
    }

    static func of(_ h: OpenSources.Hit, _ sources: [CatalogSource]) -> CatalogTile {
        var hit = h
        // Dans une rangée d'affiches : au format affiche, le titre écrit dessous (les vignettes 16:9 sont recadrées).
        if hit.wide { hit.wide = false; hit.caption = true }
        return CatalogTile(id: h.id, origin: .hit(hit), sources: sources, title: h.title, series: h.series,
                           genres: h.genres.map(CatalogGenre.key))
    }
}

/// Le filtre de Rechercher, que « Tout voir » coche : une source, un genre, films ou séries.
struct CatalogFilter: Equatable {
    enum Kind: String { case movies, series }
    var source: CatalogSource?
    var genre: String?
    var kind: Kind?

    var isEmpty: Bool { source == nil && genre == nil && kind == nil }

    func matches(_ t: CatalogTile) -> Bool {
        if let source, !t.sources.contains(source) { return false }
        if let kind, (kind == .series) != t.series { return false }
        if let genre {
            if genre == CatalogGenre.publicDomain { return !t.mine && t.genres.isEmpty }
            return t.genres.contains(genre)
        }
        return true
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
    private var loadedKey = ""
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
            add((catalogs[i] ?? []).map { e in
                CatalogTile.of(FreeServices.hit(e), e.services.compactMap(FreeServices.Service.init(rawValue:)).map(CatalogSource.init))
            })
        }
        if lib.peertube { add(await OpenSources.blenderMovies().map { CatalogTile.of($0, [.peertube]) }) }
        if lib.archive { add(await OpenSources.archiveCatalog().map { CatalogTile.of($0, [.archive]) }) }
        if Self.key(lib) == key { remote = out }
    }

    /// Toutes les tuiles : mes vidéos, films libres, sources en ligne. Profil enfant : seulement sa vidéothèque (déjà
    /// filtrée par âge) et les dessins animés des sources libres.
    func everything(_ lib: [CatalogTile]) -> [CatalogTile] {
        var others = (Library.shared.freeFilms ? FreeCatalog.movies.map(CatalogTile.of) : []) + remote
        if Profiles.shared.kid {
            others = others.filter { $0.genres.contains("animation") && [.free, .peertube, .archive].contains($0.source) }
        }
        return lib + others
    }

    /// Mes vidéos d'abord, une tuile sur deux tant qu'il en reste ; les autres sources à tour de rôle.
    static func mix(_ mine: [CatalogTile], _ others: [CatalogTile]) -> [CatalogTile] {
        var bySource: [[CatalogTile]] = []
        var index: [CatalogSource: Int] = [:]
        for t in others {
            if let i = index[t.source] { bySource[i].append(t) } else { index[t.source] = bySource.count; bySource.append([t]) }
        }
        var rest: [CatalogTile] = []
        var n = 0
        while true {
            var any = false
            for list in bySource where n < list.count { rest.append(list[n]); any = true }
            if !any { break }
            n += 1
        }
        var out: [CatalogTile] = []
        var i = 0, j = 0
        while i < mine.count || j < rest.count {
            if i < mine.count { out.append(mine[i]); i += 1 }
            if j < rest.count { out.append(rest[j]); j += 1 }
        }
        return out
    }

    struct Row: Identifiable {
        let id: String
        let title: String
        let tiles: [CatalogTile]
        /// Ce que « Tout voir » coche dans Rechercher ; nil : rangée courte, pas de « Tout voir ».
        var filter: CatalogFilter?
    }

    /// Les rangées : Mes vidéos, Ajoutés récemment (vraies dates, rien depuis 30 jours : pas de rangée), Films, Séries,
    /// les genres les plus fournis (toutes sources), Au hasard (change chaque jour), Domaine public, Autres vidéos.
    func rows(watched: [String: LanStore.Watch]) -> [Row] {
        let v = Videotheque.shared
        let libTiles = v.homeTiles().map(CatalogTile.of)
        let mineKnown = libTiles.filter(\.known)
        let all = everything(mineKnown)
        let others = all.filter { !$0.mine }
        func byTitle(_ a: CatalogTile, _ b: CatalogTile) -> Bool { a.title.localizedStandardCompare(b.title) == .orderedAscending }
        func byDate(_ a: CatalogTile, _ b: CatalogTile) -> Bool { (a.date ?? 0) > (b.date ?? 0) }
        func unseen(_ t: CatalogTile) -> Bool {
            if case .lib(let x) = t.origin { return !v.seen(x, watched) }
            return true
        }
        var out: [Row] = []
        let mineSorted = mineKnown.sorted(by: byTitle)
        if !mineSorted.isEmpty {
            out.append(Row(id: "mine", title: tr("sources_videos"), tiles: mineSorted, filter: CatalogFilter(source: .mine)))
        }
        let since = Date().timeIntervalSince1970 - 30 * 86_400
        let recent = all.filter { ($0.date ?? 0) > since && unseen($0) }.sorted(by: byDate)
        if !recent.isEmpty { out.append(Row(id: "recent", title: tr("home_lib_recent"), tiles: Array(recent.prefix(20)))) }
        let movies = Self.mix(mineSorted.filter { !$0.series }, others.filter { !$0.series })
        if !movies.isEmpty { out.append(Row(id: "movies", title: tr("fav_icon_movie"), tiles: movies, filter: CatalogFilter(kind: .movies))) }
        let series = Self.mix(mineSorted.filter(\.series), others.filter(\.series))
        if !series.isEmpty { out.append(Row(id: "series", title: tr("fav_icon_series"), tiles: series, filter: CatalogFilter(kind: .series))) }
        var counts: [String: Int] = [:]
        for t in all { for g in Set(t.genres) { counts[g, default: 0] += 1 } }
        let genres = counts.filter { $0.value >= 6 }.sorted { $0.value != $1.value ? $0.value > $1.value : $0.key < $1.key }.prefix(8).map(\.key)
        for g in genres {
            let tiles = Self.mix(mineKnown.filter { $0.genres.contains(g) }.sorted(by: byDate), others.filter { $0.genres.contains(g) })
            out.append(Row(id: "genre-" + g, title: CatalogGenre.label(g), tiles: tiles, filter: CatalogFilter(genre: g)))
        }
        if all.count >= 8 {
            var rng = SeededRandom(seed: UInt64(Date().timeIntervalSince1970 / 86_400))
            out.append(Row(id: "random", title: tr("lan_random"), tiles: Array(all.shuffled(using: &rng).prefix(20))))
        }
        let unknown = others.filter { $0.genres.isEmpty }
        if !unknown.isEmpty {
            out.append(Row(id: "public", title: tr("home_public_domain"), tiles: Self.mix([], unknown),
                           filter: CatalogFilter(genre: CatalogGenre.publicDomain)))
        }
        let other = libTiles.filter { !$0.known }.sorted(by: byDate)
        if !other.isEmpty { out.append(Row(id: "other", title: tr("home_lib_other"), tiles: other, filter: CatalogFilter(source: .mine))) }
        return out
    }
}

extension Nav {
    /// « Tout voir » : Rechercher s'ouvre avec ce filtre coché.
    func search(_ f: CatalogFilter) {
        searchFilter = f
        tab = .search
    }
}

/// Une tuile du catalogue : mes vidéos (fiche au toucher, sans repère), un film libre (sa fiche), ou un titre d'une
/// source en ligne (son site s'ouvre, ou la vidéo se lance).
struct CatalogCard: View {
    @EnvironmentObject var cast: CastController
    let tile: CatalogTile
    var seen = false
    /// Dans une grille : l'affiche prend la largeur de la colonne.
    var grid = false
    @State private var detail: LibDetail?
    @State private var chosen: FreeMovie?

    var body: some View {
        Group {
            switch tile.origin {
            case .lib(let t):
                MediaCard(title: t.title, image: t.poster, icon: t.isSeries ? "rectangle.stack" : "film", seen: seen) {
                    detail = LibDetail.of(t, cast: cast)
                }
                .frame(width: grid ? nil : LanTiles.card)
            case .free(let m):
                MediaCard(title: m.name, image: m.poster, badge: tile.source.mark) { chosen = m }
                    .frame(width: grid ? nil : LanTiles.card)
            case .hit(let h):
                HitCard(hit: h, mark: tile.source.mark, fill: grid)
            }
        }
        .sheet(item: $detail) { d in DetailSheet(d: d) }
        .sheet(item: $chosen) { m in FreeMovieSheet(movie: m) }
        // Toutes les sources : un appui long met le titre de côté (ou l'en retire).
        .contextMenu { WatchMenuItem(tile: tile) }
    }
}

/// La vignette « Tout voir » en fin de rangée : Rechercher, avec le filtre de la rangée.
struct SeeAllTile: View {
    let action: () -> Void
    var body: some View {
        Button(action: action) {
            VStack(spacing: 6) {
                Image(systemName: "square.grid.2x2").font(.system(size: 22))
                Text(tr("home_see_all")).font(AppFont.labelLarge)
            }
            .foregroundStyle(Palette.amber)
            .frame(width: LanTiles.card, height: LanTiles.card * 3 / 2)
            .background(Palette.surfaceHigh, in: RoundedRectangle(cornerRadius: Radius.tile))
        }
        .buttonStyle(PressStyle())
    }
}

/// Une rangée d'affiches : 20 tuiles au plus, puis la vignette « Tout voir » (jamais de lien à droite du titre).
struct CatalogRowView: View {
    let row: HomeCatalog.Row
    let watched: [String: LanStore.Watch]
    static let rowMax = 20

    var body: some View {
        VStack(alignment: .leading, spacing: 0) {
            SectionTitle(row.title)
            ScrollView(.horizontal, showsIndicators: false) {
                LazyHStack(alignment: .top, spacing: Metrics.tileGap) {
                    ForEach(row.tiles.prefix(Self.rowMax)) { t in CatalogCard(tile: t, seen: seen(t)) }
                    if row.tiles.count > Self.rowMax, let f = row.filter {
                        SeeAllTile { Nav.shared.search(f) }
                    }
                }
                .padding(.horizontal, Metrics.edge)
            }
        }
    }

    private func seen(_ t: CatalogTile) -> Bool {
        if case .lib(let x) = t.origin { return Videotheque.shared.seen(x, watched) }
        return false
    }
}

/// Le catalogue sur l'accueil. [mineOnly] : seulement « Mes vidéos » (en tête, sous Reprendre et Favoris) ; sinon
/// toutes les autres rangées.
struct CatalogRows: View {
    var mineOnly = false
    @EnvironmentObject var library: Library
    @ObservedObject private var catalog = HomeCatalog.shared
    @ObservedObject private var lib = Videotheque.shared
    @ObservedObject private var store = LanStore.shared
    @ObservedObject private var profiles = Profiles.shared

    var body: some View {
        // Les rangées ne dépendent que de ce qui est vu ou pas (le « déjà vu » sort des récents) et du profil.
        let rows = catalog.rows(watched: store.watched).filter { mineOnly ? $0.id == "mine" : $0.id != "mine" }
        VStack(alignment: .leading, spacing: Metrics.section) {
            if mineOnly && rows.isEmpty && lib.scanning && lib.roots.contains(where: \.on) {
                HStack(spacing: 10) {
                    ProgressView()
                    Text(tr("home_lib_scanning")).font(AppFont.bodyMedium).foregroundStyle(Palette.muted)
                }
                .padding(.horizontal, Metrics.edge)
            }
            ForEach(rows) { row in CatalogRowView(row: row, watched: store.watched) }
        }
        .task(id: mineOnly ? "lib" : HomeCatalog.key(library)) {
            if mineOnly { lib.refresh() } else { await catalog.refresh() }
        }
    }
}
