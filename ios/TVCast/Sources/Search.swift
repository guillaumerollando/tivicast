import SwiftUI

/// L'onglet Rechercher (présent seulement avec une source active) : tout le catalogue (mes vidéos, films libres,
/// abonnements, Arte, Plex, PeerTube…) en mur d'affiches, rangé par source ou trié, filtré par source, films ou séries, et
/// genre — les filtres que « Tout voir » coche depuis l'accueil. Un mot tapé cherche aussi dans le réseau, les chaînes et
/// chez les services en ligne. Profil enfant : seulement sa vidéothèque.
struct SearchScreen: View {
    @EnvironmentObject var library: Library
    @EnvironmentObject var nav: Nav
    @ObservedObject private var catalog = HomeCatalog.shared
    @ObservedObject private var lib = Videotheque.shared
    @ObservedObject private var iptv = IptvStore.shared
    @ObservedObject private var profiles = Profiles.shared
    @ObservedObject private var presence = Presence.shared
    @State private var query = ""
    @State private var filter = CatalogFilter()
    @State private var order = BrowseSort.load()
    /// Ce qui est montré : le catalogue rangé, ou les titres qui contiennent le mot tapé.
    @State private var result = SearchResult()
    /// Ce que les sources en ligne ont trouvé pour le mot tapé (une section par source), hors catalogue déjà montré.
    @State private var online: [SearchResult.Section] = []
    @State private var channels: [TvHit] = []
    @State private var searching = false
    /// Titre tiré au hasard : sa fiche s'ouvre.
    @State private var opened: CatalogTile?
    @State private var busy = false
    @FocusState private var focused: Bool

    private var typed: String { query.trimmingCharacters(in: .whitespaces) }
    private var searchingWords: Bool { typed.count >= 2 }
    private var accounts: [Xtream.Account] { profiles.kid ? [] : Xtream.accounts(iptv.lists) }

    /// Les sources qu'on peut cocher : celles qui sont ajoutées.
    private var sources: [CatalogSource] {
        var out: [CatalogSource] = []
        if LanSearch.hasLan { out.append(.mine) }
        if profiles.kid { return out }
        if library.freeFilms { out.append(.free) }
        if !accounts.isEmpty { out.append(.services) }
        if !iptv.lists.isEmpty { out.append(.tv) }
        out += library.serviceList.map { CatalogSource($0) }
        if library.peertube { out.append(.peertube) }
        if library.archive { out.append(.archive) }
        return out
    }

    /// Ce dont dépend [result] : refait quand l'un d'eux change.
    private struct Wanted: Equatable {
        var filter: CatalogFilter
        var order: BrowseSort
        var typed: String
        var version: Int
    }

    var body: some View {
        VStack(spacing: 0) {
            searchBar
            if !searchingWords { chips } else { Spacer().frame(height: 10) }
            ScrollView {
                if searchingWords { words } else { browse }
            }
            .scrollDismissesKeyboard(.immediately)
            .contentMargins(.bottom, Metrics.tabBarSpace, for: .scrollContent)
        }
        .overlay { if busy { ProgressView().controlSize(.large) } }
        .modifier(TileOpener(tile: $opened, busy: $busy))
        .modifier(SearchRequests(filter: $filter, query: $query))
        .onChange(of: order) { _, o in o.save() }
        .task(id: Wanted(filter: filter, order: order, typed: typed, version: catalog.version)) { await compute() }
        // Le catalogue des sources en ligne et des abonnements, pour parcourir sans rien taper.
        .task(id: HomeCatalog.key(library) + "|" + HomeCatalog.vodId(accounts)) {
            catalog.watch()
            guard !profiles.kid else { return }
            async let vod: Void = catalog.refreshVod()
            await catalog.refresh()
            await vod
        }
        .task(id: typed + (profiles.kid ? "|kid" : "")) { await searchOnline() }
        .task(id: typed + (profiles.kid ? "|kid" : "")) { await searchTv() }
    }

    // MARK: En-tête

    private var searchBar: some View {
        HStack(spacing: 6) {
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
            if !searchingWords || sources.count > 1 { menu }
        }
        .padding(.horizontal, Metrics.edge).padding(.top, 4)
    }

    /// Un seul bouton « Trier et filtrer » : le tri et « Masquer les vus » quand on parcourt, puis les sources où chercher.
    /// Il reste allumé tant qu'un réglage est changé.
    private var menu: some View {
        let active = !filter.sources.isEmpty || (!searchingWords && order.changed)
        return Menu {
            if !searchingWords { sortItems }
            if sources.count > 1 { sourceItems }
        } label: {
            Image(systemName: "slider.horizontal.3").font(.system(size: 18, weight: .semibold))
                .foregroundStyle(active ? Palette.amber : Palette.onSurface)
                .frame(width: 44, height: 48)
        }
        // Le menu reste ouvert : chaque choix s'applique tout de suite à la page derrière.
        .menuActionDismissBehavior(.disabled)
        .accessibilityLabel(tr("search_filter"))
    }

    private var sortItems: some View {
        Section(tr("lan_sort")) {
            ForEach(BrowseSort.keys, id: \.self) { k in
                Button { order.pick(k) } label: { sortLabel(k) }
            }
            Toggle(tr("lan_hide_watched"), isOn: $order.hideWatched)
        }
    }

    @ViewBuilder private func sortLabel(_ k: String) -> some View {
        let name = BrowseSort.label(k)
        if order.sort != k {
            Text(name)
        } else if k == "source" {
            Label(name, systemImage: "checkmark")
        } else {
            Label(name + " · " + tr(order.desc ? "lan_sort_desc" : "lan_sort_asc"), systemImage: order.desc ? "arrow.up" : "arrow.down")
        }
    }

    private var sourceItems: some View {
        Section(tr("search_filter")) {
            Toggle(tr("search_all"), isOn: Binding(get: { filter.sources.isEmpty }, set: { _ in filter.sources = [] }))
            ForEach(sources) { s in
                Toggle(s == .mine ? tr("search_src_videos") : s.label,
                       isOn: Binding(get: { filter.sources.contains(s) }, set: { _ in toggle(s) }))
            }
        }
    }

    private func toggle(_ s: CatalogSource) {
        var picked = filter.sources
        if picked.contains(s) { picked.remove(s) } else { picked.insert(s) }
        // Toutes cochées : c'est « partout ».
        filter.sources = picked.count >= sources.count ? [] : picked
    }

    /// Au hasard, films ou séries, genres.
    private var chips: some View {
        ScrollView(.horizontal, showsIndicators: false) {
            HStack(spacing: Metrics.chipGap) {
                if result.count >= 2 {
                    Chip(label: tr("lan_random"), icon: "shuffle", selected: false) { opened = result.random(catalog.pool.finished) }
                }
                Chip(label: tr("xtream_all"), selected: filter.kind == nil) { filter.kind = nil }
                Chip(label: tr("fav_icon_movie"), icon: "film", selected: filter.kind == .movies) { filter.kind = .movies }
                if result.hasSeries {
                    Chip(label: tr("fav_icon_series"), icon: "rectangle.stack", selected: filter.kind == .series) { filter.kind = .series }
                }
                if !result.genres.isEmpty { PillDivider() }
                ForEach(result.genres, id: \.self) { g in
                    Chip(label: g, selected: isGenre(g)) { filter.genre = isGenre(g) ? nil : g }
                }
            }
            .padding(.horizontal, Metrics.edge).padding(.vertical, 10)
        }
    }

    private func isGenre(_ g: String) -> Bool { filter.genre.map { HomeFeed.fold($0) == HomeFeed.fold(g) } ?? false }

    // MARK: Contenu

    @ViewBuilder private var browse: some View {
        if catalog.version > 0 && catalog.pool.all.isEmpty && !catalog.loading {
            // Rien à découvrir sans catalogue : on dit où l'on cherche, et comment ajouter une source.
            EmptyState(icon: "magnifyingglass", title: tr("tab_search"), text: tr("search_empty"))
                .padding(.horizontal, 32).padding(.top, 24)
        } else {
            let ready = result.ready && result.query.isEmpty
            if ready { ForEach(result.sections) { s in section(s) } }
            if ready && result.count == 0 && !catalog.loading { none }
            if !ready || (catalog.loading && result.count == 0) { ProgressView().padding(.top, 40) }
        }
    }

    /// Un mot tapé : mes vidéos, films libres, abonnements, chaînes, puis les sources en ligne.
    @ViewBuilder private var words: some View {
        let mine = filter.on(.mine)
        let shownOnline = online.filter { s in s.sources.contains { filter.on($0) } }
        let tv = filter.on(.tv) ? channels : []
        let ready = !result.query.isEmpty
        if mine { LanSearchSection(query: query) }
        if ready { ForEach(result.sections) { s in section(s) } }
        if !tv.isEmpty { tvSection(tv) }
        ForEach(shownOnline) { s in section(s) }
        if searching { ProgressView().padding() }
        if ready && result.count == 0 && shownOnline.isEmpty && tv.isEmpty && !searching && !(mine && hasMine) { none }
    }

    private var hasMine: Bool { !presence.here(lib.search(typed)).isEmpty }

    private var none: some View {
        Text(tr("search_none")).font(AppFont.bodyLarge).foregroundStyle(Palette.muted).padding(.top, 40)
    }

    private func section(_ s: SearchResult.Section) -> some View {
        VStack(alignment: .leading, spacing: 0) {
            if !s.title.isEmpty { SectionTitle(s.title) }
            LazyVGrid(columns: LanTiles.grid, spacing: Metrics.tileGap) {
                ForEach(s.tiles) { t in
                    CatalogCard(tile: t, seen: HomeFeed.seen(t, catalog.pool.finished), grid: true,
                                badge: searchingWords ? nil : order.badge(t))
                }
            }
            .padding(.horizontal, Metrics.edge)
            .padding(.bottom, Metrics.section)
        }
    }

    private func tvSection(_ list: [TvHit]) -> some View {
        VStack(alignment: .leading, spacing: 0) {
            SectionTitle(tr("search_tv"))
            LazyVGrid(columns: LanTiles.grid, spacing: Metrics.tileGap) {
                ForEach(list) { h in
                    VStack(alignment: .leading, spacing: 4) {
                        ChannelTile(channel: h.channel, width: nil)
                        // Ce qui passe en ce moment sur cette chaîne.
                        if let now = h.now {
                            Text(now).font(AppFont.labelMedium).foregroundStyle(Palette.muted).lineLimit(1).padding(.horizontal, 2)
                        }
                    }
                }
            }
            .padding(.horizontal, Metrics.edge)
            .padding(.bottom, Metrics.section)
        }
    }

    // MARK: Recherche

    /// Trié et filtré hors du fil principal : un abonnement compte des dizaines de milliers de titres.
    private func compute() async {
        guard catalog.version > 0 else { return }
        let input = catalog.pool, f = filter, o = order, q = searchingWords ? typed : ""
        // Pas une recherche par lettre tapée.
        if !q.isEmpty { try? await Task.sleep(nanoseconds: 200_000_000) }
        if Task.isCancelled { return }
        let r = await Task.detached(priority: .userInitiated) {
            q.isEmpty ? SearchResult.browse(input, f, o) : SearchResult.find(input, q, f)
        }.value
        if !Task.isCancelled { result = r }
    }

    /// Les services en ligne cherchent le mot tapé (au-delà de leur catalogue gardé). Toutes les sources sont cherchées
    /// une fois ; le filtre ne fait que montrer ou cacher.
    private func searchOnline() async {
        let q = typed
        online = []
        let services = library.serviceList
        let peertube = library.peertube, archive = library.archive
        guard q.count >= 2, !profiles.kid, peertube || archive || !services.isEmpty else { searching = false; return }
        searching = true
        try? await Task.sleep(nanoseconds: 450_000_000)
        if Task.isCancelled { return }
        // Services gratuits (Arte, Plex…) : une seule carte par film, avec tous les endroits où le voir.
        if !services.isEmpty {
            let found = await FreeServices.search(q, on: services)
            if Task.isCancelled { return }
            let tiles = found.map { hit in CatalogTile.of(hit, hit.places.map { CatalogSource($0.service) }) }
            add("fs", services.map(\.name).joined(separator: " · "), services.map { CatalogSource($0) }, tiles)
        }
        if peertube {
            let found = await OpenSources.peertube(q)
            if Task.isCancelled { return }
            add("pt", "PeerTube", [.peertube], found.map { CatalogTile.of($0, [.peertube]) })
        }
        if archive {
            let found = await OpenSources.archive(q)
            if Task.isCancelled { return }
            add("ia", "Internet Archive", [.archive], found.map { CatalogTile.of($0, [.archive]) })
        }
        searching = false
    }

    private func add(_ id: String, _ title: String, _ sources: [CatalogSource], _ tiles: [CatalogTile]) {
        if !tiles.isEmpty { online.append(SearchResult.Section(id: id, title: title, tiles: tiles, sources: sources)) }
    }

    /// « À la télé » : les chaînes des listes importées dont le nom, ou le programme en cours, contient le mot tapé.
    private func searchTv() async {
        let q = HomeFeed.fold(typed)
        channels = []
        guard q.count >= 2, !profiles.kid, let all = iptv.all, !all.isEmpty else { return }
        try? await Task.sleep(nanoseconds: 450_000_000)
        if Task.isCancelled { return }
        let hidden = iptv.hidden
        let here = GuideFormat.here
        // Les 400 premières chaînes, pays du téléphone d'abord.
        let (pool, named) = await Task.detached(priority: .userInitiated) { () -> ([Iptv.Channel], [Iptv.Channel]) in
            var names = Set<String>()
            let once = all.filter { !hidden.contains($0.url) && names.insert(HomeFeed.fold($0.name)).inserted }
            let ordered = once.filter { $0.country == here } + once.filter { $0.country != here }
            let first = Array(ordered.prefix(400))
            return (first, Array(first.filter { HomeFeed.fold($0.name).contains(q) }.prefix(24)))
        }.value
        if Task.isCancelled { return }
        channels = named.map { TvHit(channel: $0, now: nil) }
        // Puis par le programme en cours : le guide a 8 secondes au plus.
        let until = Date().addingTimeInterval(8)
        let urls = Set(named.map(\.url))
        var titles: [String: String] = [:]
        var more: [TvHit] = []
        for c in pool {
            if Task.isCancelled { return }
            if Date() > until || more.count >= 24 { break }
            guard let now = await Epg.shared.nowNext(c.name, country: c.country, tvgId: c.tvgId)?.0.title else { continue }
            titles[c.url] = now
            if !urls.contains(c.url) && HomeFeed.fold(now).contains(q) { more.append(TvHit(channel: c, now: now)) }
        }
        if Task.isCancelled { return }
        channels = named.map { TvHit(channel: $0, now: titles[$0.url]) } + more
    }
}

/// Une chaîne trouvée par la recherche : par son nom, ou par ce qu'elle diffuse en ce moment ([now]).
struct TvHit: Identifiable {
    let channel: Iptv.Channel
    let now: String?
    var id: String { channel.url }
}

/// Ce que montre Rechercher, calculé hors du fil principal.
struct SearchResult {
    struct Section: Identifiable {
        let id: String
        let title: String
        let tiles: [CatalogTile]
        var sources: [CatalogSource] = []
    }
    var sections: [Section] = []
    var genres: [String] = []
    var hasSeries = false
    var ready = false
    /// Le mot cherché (vide : le catalogue), pour ne pas montrer l'un à la place de l'autre pendant le calcul.
    var query = ""

    var count: Int { sections.reduce(0) { $0 + $1.tiles.count } }

    /// Un titre pas encore vu parmi ceux affichés (tous vus : n'importe lequel).
    func random(_ finished: Set<String>) -> CatalogTile? {
        let all = sections.flatMap(\.tiles)
        return all.filter { !HomeFeed.seen($0, finished) }.randomElement() ?? all.randomElement()
    }

    /// Le catalogue : les sources cochées, le genre, sans le déjà vu si demandé, rangé par source ou trié.
    static func browse(_ input: HomeFeed.Input, _ f: CatalogFilter, _ o: BrowseSort) -> SearchResult {
        var out = SearchResult()
        out.ready = true
        var bySource = f
        bySource.kind = nil
        let everything = input.all.filter { bySource.base($0) }
        out.hasSeries = everything.contains(where: \.series)
        let all = everything.filter { f.base($0) }
        out.genres = genreList(all)
        var tiles = all
        if let g = f.genre.map({ HomeFeed.fold($0) }) { tiles = tiles.filter { HomeFeed.has($0, g) } }
        if o.hideWatched { tiles = tiles.filter { !HomeFeed.seen($0, input.finished) } }
        guard o.bySource else {
            if !tiles.isEmpty { out.sections = [Section(id: "all", title: "", tiles: o.sorted(tiles))] }
            return out
        }
        let mine = tiles.filter(\.mine).sorted { HomeFeed.fold($0.title) < HomeFeed.fold($1.title) }
        let free = tiles.filter { $0.source == .free }
        let services = tiles.filter { $0.source == .services }
        let open = tiles.filter { !$0.mine && $0.source != .free && $0.source != .services }
        let parts = [Section(id: "mine", title: tr("sources_videos"), tiles: mine),
                     Section(id: "free", title: tr("free_title"), tiles: free),
                     Section(id: "services", title: tr("search_src_services"), tiles: services),
                     Section(id: "open", title: tr("search_src_open"), tiles: open)]
        out.sections = parts.filter { !$0.tiles.isEmpty }
        return out
    }

    /// Les titres des films libres et des abonnements qui contiennent [q] (mes vidéos sont cherchées à part, nom de
    /// fichier compris, par `LanSearchSection` ; les sources en ligne cherchent elles-mêmes).
    static func find(_ input: HomeFeed.Input, _ q: String, _ f: CatalogFilter) -> SearchResult {
        var out = SearchResult()
        out.ready = true
        out.query = q
        let k = HomeFeed.fold(q)
        let free = f.on(.free) ? input.free.filter { HomeFeed.fold($0.title).contains(k) } : []
        var vod = f.on(.services) ? input.vod.filter { HomeFeed.fold($0.title).contains(k) } : []
        // Ceux qui commencent par le mot d'abord.
        vod = vod.filter { HomeFeed.fold($0.title).hasPrefix(k) } + vod.filter { !HomeFeed.fold($0.title).hasPrefix(k) }
        let parts = [Section(id: "free", title: tr("free_title"), tiles: free),
                     Section(id: "services", title: tr("search_src_services"), tiles: Array(vod.prefix(80)))]
        out.sections = parts.filter { !$0.tiles.isEmpty }
        return out
    }

    /// Les genres présents (deux titres au moins), les plus fournis d'abord ; « Comédie » de deux sources n'en fait qu'un.
    private static func genreList(_ tiles: [CatalogTile]) -> [String] {
        var counts: [String: Int] = [:]
        var names: [String: String] = [:]
        for t in tiles {
            for n in Set(t.genreNames) {
                let k = HomeFeed.fold(n)
                counts[k, default: 0] += 1
                if names[k] == nil { names[k] = n }
            }
        }
        let kept = counts.filter { $0.value >= 2 }
        let keys = kept.sorted { a, b in a.value != b.value ? a.value > b.value : a.key < b.key }.map(\.key)
        return keys.prefix(80).compactMap { names[$0] }
    }
}

/// Ce que d'autres écrans demandent à Rechercher : un filtre coché, ou des mots.
private struct SearchRequests: ViewModifier {
    @EnvironmentObject var nav: Nav
    @Binding var filter: CatalogFilter
    @Binding var query: String

    func body(content: Content) -> some View {
        content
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
