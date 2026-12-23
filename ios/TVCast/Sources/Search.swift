import SwiftUI

/// L'onglet Rechercher (présent seulement avec une source active) : tout le catalogue (mes vidéos, films libres, Arte,
/// Plex, PeerTube…) en mur d'affiches, filtré par source, films ou séries, et genre — les filtres que « Tout voir »
/// coche depuis l'accueil. Un mot tapé cherche aussi dans le réseau et chez les services en ligne.
struct SearchScreen: View {
    @EnvironmentObject var library: Library
    @EnvironmentObject var nav: Nav
    @EnvironmentObject var cast: CastController
    @ObservedObject private var catalog = HomeCatalog.shared
    @ObservedObject private var lib = Videotheque.shared
    @ObservedObject private var store = LanStore.shared
    @ObservedObject private var profiles = Profiles.shared
    @State private var query = ""
    @State private var filter = CatalogFilter()
    /// Ce que les sources en ligne ont trouvé pour le mot tapé (une rangée par source), hors catalogue déjà montré.
    @State private var online: [HomeCatalog.Row] = []
    @State private var searching = false
    @State private var chosen: FreeMovie?
    @State private var detail: LibDetail?
    @FocusState private var focused: Bool

    private var typed: String { query.trimmingCharacters(in: .whitespaces) }
    private var searchingWords: Bool { typed.count >= 2 }
    private static func fold(_ s: String) -> String { s.folding(options: [.caseInsensitive, .diacriticInsensitive], locale: nil) }

    /// Le catalogue entier, avec le filtre de source et de type (pour compter les genres).
    private var base: [CatalogTile] {
        catalog.everything(lib.homeTiles().map(CatalogTile.of)).filter { t in
            var f = filter
            f.genre = nil
            return f.matches(t)
        }
    }

    /// Ce qui est montré : sans mot, le catalogue filtré (mes vidéos une tuile sur deux) ; avec un mot, les titres qui
    /// le contiennent (mes vidéos sont cherchées à part, nom de fichier compris, par LanSearchSection).
    private func shown(_ base: [CatalogTile]) -> [CatalogTile] {
        let all = base.filter(filter.matches)
        if searchingWords {
            let f = Self.fold(typed)
            return all.filter { !$0.mine && Self.fold($0.title).contains(f) }
        }
        let mine = all.filter(\.mine).sorted { $0.title.localizedStandardCompare($1.title) == .orderedAscending }
        return HomeCatalog.mix(mine, all.filter { !$0.mine })
    }

    /// Les sources qu'on peut cocher : celles qui sont ajoutées.
    private var sources: [CatalogSource] {
        var out: [CatalogSource] = []
        if !lib.roots.isEmpty { out.append(.mine) }
        if library.freeFilms { out.append(.free) }
        out += library.serviceList.map(CatalogSource.init)
        if library.peertube { out.append(.peertube) }
        if library.archive { out.append(.archive) }
        return out
    }

    /// Les genres du catalogue (les plus fournis d'abord), puis « Domaine public ».
    private func genres(_ base: [CatalogTile]) -> [String] {
        var counts: [String: Int] = [:]
        for t in base { for g in Set(t.genres) { counts[g, default: 0] += 1 } }
        var out = counts.sorted { $0.value != $1.value ? $0.value > $1.value : $0.key < $1.key }.map(\.key)
        if base.contains(where: { !$0.mine && $0.genres.isEmpty }) { out.append(CatalogGenre.publicDomain) }
        if let g = filter.genre, !out.contains(g) { out.insert(g, at: 0) }
        return out
    }

    private func open(_ t: CatalogTile) {
        switch t.origin {
        case .lib(let x): detail = LibDetail.of(x, cast: cast)
        case .free(let m): chosen = m
        case .hit: break
        }
    }

    var body: some View {
        let all = self.base
        let tiles = shown(all)
        let libHits = searchingWords && (filter.source == nil || filter.source == .mine)
            ? lib.search(typed).filter { filter.matches(CatalogTile.of($0)) } : []
        VStack(spacing: 0) {
            HStack(spacing: 10) {
                Image(systemName: "magnifyingglass").foregroundStyle(Palette.muted)
                TextField(tr("search_hint"), text: $query)
                    .focused($focused)
                    .submitLabel(.search)
                    .autocorrectionDisabled()
                if !query.isEmpty {
                    Button { query = "" } label: { Image(systemName: "xmark.circle.fill").foregroundStyle(Palette.muted) }
                        .accessibilityLabel(tr("cd_clear"))
                }
            }
            .font(AppFont.bodyLarge)
            .padding(.horizontal, 16).frame(height: 48)
            .background(Palette.surfaceHigh.opacity(0.9), in: Capsule())
            .padding(.horizontal, Metrics.edge).padding(.top, 4)

            // Les sources (une seule cochée à la fois).
            if sources.count > 1 {
                ScrollView(.horizontal, showsIndicators: false) {
                    HStack(spacing: Metrics.chipGap) {
                        Chip(label: tr("xtream_all"), selected: filter.source == nil) { filter.source = nil }
                        ForEach(sources) { s in
                            Chip(label: s.label, selected: filter.source == s) { filter.source = filter.source == s ? nil : s }
                        }
                    }
                    .padding(.horizontal, Metrics.edge).padding(.top, 10)
                }
            }
            // Au hasard, films ou séries, genres.
            ScrollView(.horizontal, showsIndicators: false) {
                HStack(spacing: Metrics.chipGap) {
                    Chip(label: tr("lan_random"), icon: "shuffle", selected: false) {
                        if let t = tiles.filter({ if case .hit = $0.origin { return false } else { return true } }).randomElement() { open(t) }
                    }
                    Chip(label: tr("fav_icon_movie"), selected: filter.kind == .movies) { filter.kind = filter.kind == .movies ? nil : .movies }
                    Chip(label: tr("fav_icon_series"), selected: filter.kind == .series) { filter.kind = filter.kind == .series ? nil : .series }
                    ForEach(genres(all), id: \.self) { g in
                        Chip(label: CatalogGenre.label(g), selected: filter.genre == g) { filter.genre = filter.genre == g ? nil : g }
                    }
                }
                .padding(.horizontal, Metrics.edge).padding(.vertical, 10)
            }

            ScrollView {
                if searchingWords && (filter.source == nil || filter.source == .mine) {
                    LanSearchSection(query: query) { filter.matches(CatalogTile.of($0)) }
                }
                if !tiles.isEmpty {
                    LazyVGrid(columns: LanTiles.grid, spacing: Metrics.tileGap) {
                        ForEach(tiles) { t in CatalogCard(tile: t, seen: seen(t), grid: true) }
                    }
                    .padding(.horizontal, Metrics.edge)
                    .padding(.bottom, Metrics.section)
                }
                ForEach(online) { row in
                    CatalogRowView(row: row, watched: store.watched).padding(.bottom, Metrics.section)
                }
                if searching { ProgressView().padding() }
                if tiles.isEmpty && online.isEmpty && libHits.isEmpty && !searching {
                    Text(tr("search_none")).font(AppFont.bodyLarge).foregroundStyle(Palette.muted).padding(.top, 40)
                }
            }
            .scrollDismissesKeyboard(.immediately)
            .contentMargins(.bottom, Metrics.tabBarSpace, for: .scrollContent)
        }
        .sheet(item: $chosen) { m in FreeMovieSheet(movie: m) }
        .sheet(item: $detail) { d in DetailSheet(d: d) }
        // « Tout voir » de l'accueil : son filtre est coché, la recherche repart de rien.
        .onChange(of: nav.searchFilter, initial: true) { _, f in
            guard let f else { return }
            filter = f
            query = ""
            nav.searchFilter = nil
        }
        // « Chercher » d'un titre « À voir » plus disponible : ses mots, sans filtre.
        .onChange(of: nav.searchQuery, initial: true) { _, q in
            guard let q else { return }
            filter = CatalogFilter()
            query = q
            nav.searchQuery = nil
        }
        // Le catalogue des sources en ligne, pour parcourir sans rien taper.
        .task(id: HomeCatalog.key(library)) { await catalog.refresh() }
        .task(id: "\(typed)|\(filter.source?.rawValue ?? "")|\(filter.kind?.rawValue ?? "")|\(filter.genre ?? "")") {
            await searchOnline(known: Set(tiles.map(\.id)))
        }
    }

    private func seen(_ t: CatalogTile) -> Bool {
        if case .lib(let x) = t.origin { return lib.seen(x, store.watched) }
        return false
    }

    /// Les services en ligne cherchent le mot tapé (au-delà de leur catalogue gardé), selon la source cochée.
    private func searchOnline(known: Set<String>) async {
        let q = typed
        let f = filter
        let services = library.serviceList.filter { f.source == nil || f.source == CatalogSource($0) }
        let peertube = library.peertube && (f.source == nil || f.source == .peertube)
        let archive = library.archive && (f.source == nil || f.source == .archive)
        guard q.count >= 2, !profiles.kid, peertube || archive || !services.isEmpty else { online = []; searching = false; return }
        try? await Task.sleep(nanoseconds: 450_000_000)
        if Task.isCancelled { return }
        searching = true
        var rows: [HomeCatalog.Row] = []
        func add(_ id: String, _ title: String, _ list: [CatalogTile]) {
            let l = list.filter { f.matches($0) && !known.contains($0.id) }
            if !l.isEmpty { rows.append(.init(id: id, title: title, tiles: l)) }
        }
        // Services gratuits (Arte, Plex…) : une seule carte par film, avec tous les endroits où le voir.
        if !services.isEmpty {
            let h = await FreeServices.search(q, on: services)
            add("fs", services.map(\.name).joined(separator: " · "),
                h.map { hit in CatalogTile.of(hit, hit.places.map { CatalogSource($0.service) }) })
        }
        if peertube { add("pt", "PeerTube", await OpenSources.peertube(q).map { CatalogTile.of($0, [.peertube]) }) }
        if archive { add("ia", "Internet Archive", await OpenSources.archive(q).map { CatalogTile.of($0, [.archive]) }) }
        if !Task.isCancelled { online = rows; searching = false }
    }
}

/// Pastille de filtre (genres, tri) : pleine quand elle est choisie.
struct Chip: View {
    let label: String
    var icon: String?
    var selected: Bool
    let action: () -> Void

    var body: some View {
        Button(action: action) {
            HStack(spacing: 6) {
                if let icon { Image(systemName: icon).font(.system(size: 13, weight: .semibold)) }
                Text(label).font(AppFont.labelLarge).lineLimit(1)
            }
            .padding(.horizontal, 14).frame(height: 34)
            .foregroundStyle(selected ? Palette.onSecondaryContainer : Palette.onSurface)
            .background(selected ? Palette.secondaryContainer : Palette.surfaceHigh.opacity(0.9), in: Capsule())
            .overlay(Capsule().strokeBorder(selected ? .clear : Palette.outlineVariant, lineWidth: 1))
        }
        .buttonStyle(PressStyle())
        .accessibilityAddTraits(selected ? .isSelected : [])
    }
}
