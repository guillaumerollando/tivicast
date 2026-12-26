import SwiftUI
import UniformTypeIdentifiers

// L'écran plein « Chaînes » : import d'une liste (lien ou fichier), « Essayer une liste gratuite », mosaïque,
// recherche, catégories, « En ce moment », « Regardées récemment », chaînes masquées, mes listes.
// Port de `ui/IptvScreen.kt` et `ui/ChannelBrowser.kt`. Présenté en plein écran par l'appli :
// `.fullScreenCover(isPresented: $iptv.showScreen) { IptvScreen() }` (voir le rapport de branchement).

struct IptvScreen: View {
    @EnvironmentObject var library: Library
    @EnvironmentObject var nav: Nav
    @ObservedObject private var store = IptvStore.shared
    @Environment(\.dismiss) private var dismiss

    @State private var busy = false
    @State private var error: String?
    @State private var adding = false
    @State private var showLists = false
    @State private var showHidden = false
    @State private var pickFile = false
    @State private var sourceAdded = false

    /// Des films ou des séries en plus des chaînes (abonnement, Films libres) : c'est l'écran des « Sources ».
    private var vodHere: Bool { library.freeFilms || store.lists.contains { Xtream.accountOf($0.source) != nil } }
    private var myLists: String { tr(vodHere ? "iptv_my_sources" : "iptv_my_lists") }
    private var hiddenChannels: [Iptv.Channel] { (store.all ?? []).filter { store.hidden.contains($0.url) } }

    var body: some View {
        NavigationStack {
            ZStack {
                AmbientBackdrop(image: nil)
                VStack(spacing: 0) {
                    if busy {
                        HStack(spacing: 10) {
                            ProgressView().tint(Palette.amber)
                            Text(tr("iptv_loading")).font(AppFont.bodyMedium).foregroundStyle(Palette.muted)
                        }
                        .padding(.vertical, 8)
                    }
                    if let error {
                        Text(error).font(AppFont.bodyMedium).foregroundStyle(Palette.error)
                            .frame(maxWidth: .infinity, alignment: .leading)
                            .padding(.horizontal, Metrics.edge).padding(.vertical, 6)
                    }
                    if store.lists.isEmpty && !library.freeFilms {
                        ScrollView {
                            AddListPanel(busy: busy, onImport: { importList($0) }, onPickFile: { pickFile = true })
                                .padding(Metrics.edge)
                        }
                    } else {
                        ChannelBrowser(onClose: close)
                    }
                }
            }
            .navigationTitle(tr(vodHere ? "sources_title" : "home_channels"))
            .navigationBarTitleDisplayMode(.inline)
            .toolbarBackground(.hidden, for: .navigationBar)
            .toolbar { toolbar }
        }
        .tint(Palette.amber)
        .sheet(isPresented: $adding) {
            AppSheet(title: tr("iptv_add")) {
                AddListPanel(busy: busy, compact: true, onImport: { importList($0) }, onPickFile: {
                    adding = false
                    DispatchQueue.main.asyncAfter(deadline: .now() + 0.5) { pickFile = true }
                })
            }
        }
        .sheet(isPresented: $showLists) {
            PlaylistsSheet(onUpdate: { importList($0) }, onAdd: {
                showLists = false
                DispatchQueue.main.asyncAfter(deadline: .now() + 0.5) { adding = true }
            })
        }
        .sheet(isPresented: $showHidden) { HiddenChannelsSheet(channels: hiddenChannels) }
        .fileImporter(isPresented: $pickFile, allowedContentTypes: [.item]) { result in
            if case .success(let url) = result { importList(url.absoluteString) }
        }
        .alert(tr("sources_added_title"), isPresented: $sourceAdded) {
            Button(tr("sources_added_ok")) {}
        } message: { Text(tr("sources_added_body")) }
        .onChange(of: hiddenChannels.isEmpty) { _, empty in if empty { showHidden = false } }
        // Les listes en ligne se remettent à jour toutes seules une fois par jour.
        .task { await store.refreshStale() }
    }

    @ToolbarContentBuilder
    private var toolbar: some ToolbarContent {
        ToolbarItem(placement: .topBarLeading) {
            Button(action: close) { Image(systemName: "chevron.left") }.accessibilityLabel(tr("cd_back"))
        }
        ToolbarItemGroup(placement: .topBarTrailing) {
            if !store.lists.isEmpty || library.freeFilms {
                Button { adding = true } label: { Image(systemName: "plus") }.accessibilityLabel(tr("iptv_add"))
                Menu {
                    Button(myLists) { showLists = true }
                    // Les sources ouvertes (Films libres, PeerTube, Internet Archive) se règlent ici aussi.
                    Button(tr("sources_free_manage")) {
                        close()
                        DispatchQueue.main.asyncAfter(deadline: .now() + 0.6) { nav.showSources = true }
                    }
                    if !hiddenChannels.isEmpty {
                        Button(tr("iptv_hidden_title") + " (\(hiddenChannels.count))") { showHidden = true }
                    }
                } label: {
                    Image(systemName: "ellipsis.circle")
                }
                .accessibilityLabel(myLists)
            }
        }
    }

    private func close() {
        store.showScreen = false
        dismiss()
    }

    private func importList(_ source: String) {
        if busy { return }
        busy = true
        error = nil
        Task {
            do {
                try await store.importList(source)
                adding = false
                // Un abonnement (films, séries) : la première fois, on dit où tout retrouver.
                if Xtream.accountOf(source) != nil && library.firstSourceAdded() { sourceAdded = true }
            } catch IptvStore.ImportError.notAList {
                self.error = tr("iptv_err_not_list")
            } catch {
                self.error = tr("iptv_err_load")
            }
            busy = false
        }
    }
}

// MARK: - Ajouter une liste

/// Coller l'adresse d'une liste, ouvrir un fichier, ou essayer la liste gratuite du pays.
struct AddListPanel: View {
    @ObservedObject private var store = IptvStore.shared
    let busy: Bool
    var compact = false
    let onImport: (String) -> Void
    let onPickFile: () -> Void
    @State private var url = ""

    private var valid: Bool { url.trimmingCharacters(in: .whitespaces).hasPrefix("http") }

    var body: some View {
        VStack(alignment: .leading, spacing: 12) {
            if !compact { Text(tr("iptv_intro")).font(AppFont.bodyLarge).foregroundStyle(Palette.onSurface) }
            VStack(alignment: .leading, spacing: 4) {
                Text(tr("iptv_url_hint")).font(AppFont.labelMedium).foregroundStyle(Palette.muted)
                TextField("https://…", text: $url)
                    .keyboardType(.URL).textInputAutocapitalization(.never).autocorrectionDisabled()
                    .submitLabel(.go)
                    .onSubmit { if valid { onImport(url.trimmingCharacters(in: .whitespaces)) } }
                    .font(AppFont.bodyLarge)
                    .padding(.horizontal, 14).frame(height: 48)
                    .background(Palette.surfaceHigh, in: RoundedRectangle(cornerRadius: Radius.row))
            }
            BigButton(text: tr("iptv_import"), kind: .tonal, enabled: valid && !busy) {
                onImport(url.trimmingCharacters(in: .whitespaces))
            }
            BigButton(text: tr("iptv_file"), icon: "folder", kind: .outlined, enabled: !busy, action: onPickFile)
            // La liste gratuite du pays : proposée tant qu'elle n'est pas importée.
            if !hasFreeList(store.lists.map(\.source)) {
                Button { if !busy { onImport(FREE_TV_LIST) } } label: {
                    HStack(spacing: 16) {
                        Image(systemName: "globe").font(.system(size: 22)).foregroundStyle(Palette.amber)
                        VStack(alignment: .leading, spacing: 2) {
                            Text(tr("iptv_try_free")).font(AppFont.titleMedium).foregroundStyle(Palette.onSurface)
                            Text(tr("iptv_try_free_sub")).font(AppFont.bodyMedium).foregroundStyle(Palette.muted)
                        }
                        .multilineTextAlignment(.leading)
                        Spacer(minLength: 0)
                    }
                    .padding(16)
                    .background(Palette.surfaceHigh, in: RoundedRectangle(cornerRadius: Radius.card))
                }
                .buttonStyle(PressStyle())
                .padding(.top, 8)
            }
            if !compact {
                Text(tr("iptv_note")).font(AppFont.bodySmall).foregroundStyle(Palette.muted)
            }
        }
    }
}

// MARK: - Mes listes, chaînes masquées

/// Mes listes : d'où viennent les chaînes ; mettre à jour, guide des programmes, supprimer.
struct PlaylistsSheet: View {
    @EnvironmentObject var library: Library
    @ObservedObject private var store = IptvStore.shared
    let onUpdate: (String) -> Void
    let onAdd: () -> Void
    @State private var guideFor: IptvStore.Playlist?
    @State private var guideUrl = ""

    private var vodHere: Bool { library.freeFilms || store.lists.contains { Xtream.accountOf($0.source) != nil } }

    var body: some View {
        AppSheet(title: tr(vodHere ? "iptv_my_sources" : "iptv_my_lists")) {
            if library.freeFilms {
                row(title: tr("free_title"), sub: tr("free_sub")) {
                    Button(tr("iptv_remove")) { library.freeFilms = false }.font(AppFont.labelLarge)
                }
            }
            ForEach(store.lists) { p in
                row(title: p.name, sub: trp("iptv_count", p.count)) {
                    Menu {
                        if p.isRemote { Button(tr("iptv_update")) { onUpdate(p.source) } }
                        Button(tr("iptv_guide")) { guideUrl = p.guide ?? ""; guideFor = p }
                        Button(tr("iptv_remove"), role: .destructive) { store.remove(p.id) }
                    } label: {
                        Image(systemName: "ellipsis").font(.system(size: 18, weight: .semibold)).foregroundStyle(Palette.muted)
                            .frame(width: 44, height: 44)
                    }
                    .accessibilityLabel(p.name)
                }
            }
            BigButton(text: tr("iptv_add"), icon: "plus", kind: .tonal, action: onAdd).padding(.top, 8)
        }
        // Adresse du guide des programmes d'une liste (facultative), pour les fournisseurs qui la donnent à part.
        .alert(tr("iptv_guide"), isPresented: Binding(get: { guideFor != nil }, set: { if !$0 { guideFor = nil } })) {
            TextField(tr("iptv_guide_hint"), text: $guideUrl)
                .keyboardType(.URL).textInputAutocapitalization(.never).autocorrectionDisabled()
            Button(tr("action_save")) { if let p = guideFor { store.setGuide(p.id, url: guideUrl) }; guideFor = nil }
            Button(tr("action_cancel"), role: .cancel) { guideFor = nil }
        } message: {
            Text(tr("iptv_guide_help"))
        }
    }

    private func row<T: View>(title: String, sub: String, @ViewBuilder trailing: () -> T) -> some View {
        HStack(spacing: 12) {
            VStack(alignment: .leading, spacing: 2) {
                Text(title).font(AppFont.titleSmall).foregroundStyle(Palette.onSurface).lineLimit(1)
                Text(sub).font(AppFont.bodySmall).foregroundStyle(Palette.muted).lineLimit(2)
            }
            .frame(maxWidth: .infinity, alignment: .leading)
            trailing()
        }
        .padding(.vertical, 4)
    }
}

/// Chaînes masquées : les réafficher une par une, ou toutes.
struct HiddenChannelsSheet: View {
    @ObservedObject private var store = IptvStore.shared
    @Environment(\.dismiss) private var dismiss
    let channels: [Iptv.Channel]

    var body: some View {
        AppSheet(title: tr("iptv_hidden_title")) {
            ForEach(channels.filter { store.hidden.contains($0.url) }) { ch in
                HStack(spacing: 12) {
                    ChannelLogo(name: ch.name, logo: ch.logo, width: 64, height: 40)
                    Text(ch.name).font(AppFont.bodyLarge).lineLimit(1).frame(maxWidth: .infinity, alignment: .leading)
                    Button(tr("iptv_unhide")) { store.unhide(ch.url) }.font(AppFont.labelLarge)
                }
                .padding(.vertical, 3)
            }
            BigButton(text: tr("iptv_unhide_all"), icon: "eye", kind: .tonal) {
                store.unhideAll(channels.map(\.url)); dismiss()
            }
            .padding(.top, 8)
        }
    }
}

// MARK: - La mosaïque

/// La mosaïque des chaînes (et les films et séries d'un abonnement) : recherche, filtres en pilules, « En ce moment ».
struct ChannelBrowser: View {
    @EnvironmentObject var cast: CastController
    @EnvironmentObject var library: Library
    @ObservedObject private var store = IptvStore.shared
    let onClose: () -> Void

    @State private var query = ""
    @State private var group: String?
    /// Deux vues des mêmes chaînes : la mosaïque, ou « En ce moment » (ce qui passe sur chacune).
    @State private var onNow = false
    /// nil : chaînes ; sinon films ou séries des abonnements.
    @State private var section: Xtream.Kind?
    @State private var vodCats: [String] = []
    @State private var vodCat: String?
    @State private var lastHidden: String?
    /// Noms repliés (sans accents ni majuscules) de toutes les chaînes, et les catégories : calculés une fois par liste.
    @State private var folded: [String] = []
    @State private var groups: [String] = []

    private var accounts: [Xtream.Account] { Xtream.accounts(store.lists) }
    private var all: [Iptv.Channel] { store.all ?? [] }

    var body: some View {
        VStack(spacing: 0) {
            searchField
            chips
            content
        }
        .overlay(alignment: .bottom) { undoBar }
        .onAppear { if store.lists.isEmpty && section == nil { section = .movies } }
        .task(id: "\(all.count)|\(all.first?.url ?? "")") { await prepare() }
        .task(id: lastHidden) {
            guard lastHidden != nil else { return }
            try? await Task.sleep(nanoseconds: 5_000_000_000)
            if !Task.isCancelled { lastHidden = nil }
        }
        .onChange(of: section) { _, _ in vodCat = nil; vodCats = [] }
    }

    // MARK: Recherche et pilules

    private var searchField: some View {
        HStack(spacing: 10) {
            Image(systemName: "magnifyingglass").foregroundStyle(Palette.muted)
            TextField(tr(section != nil ? "xtream_search" : "iptv_search"), text: $query)
                .submitLabel(.search).autocorrectionDisabled()
            if !query.isEmpty {
                Button { query = "" } label: { Image(systemName: "xmark.circle.fill").foregroundStyle(Palette.muted) }
                    .accessibilityLabel(tr("cd_clear"))
            }
        }
        .font(AppFont.bodyLarge)
        .padding(.horizontal, 16).frame(height: 48)
        .background(Palette.surfaceHigh.opacity(0.9), in: Capsule())
        .padding(.horizontal, Metrics.edge).padding(.top, 4)
    }

    private var chips: some View {
        ScrollView(.horizontal, showsIndicators: false) {
            HStack(spacing: Metrics.chipGap) {
                // Abonnement Xtream (ou Films libres) : chaînes, films ou séries, d'abord.
                if !accounts.isEmpty || library.freeFilms {
                    if !store.lists.isEmpty {
                        Chip(label: tr("home_channels"), icon: "tv", selected: section == nil) { section = nil }
                    }
                    Chip(label: tr("fav_icon_movie"), icon: "film", selected: section == .movies) { section = .movies }
                    if !accounts.isEmpty {
                        Chip(label: tr("fav_icon_series"), icon: "rectangle.stack", selected: section == .series) { section = .series }
                    }
                    PillDivider()
                }
                if section != nil {
                    // Catégories du fournisseur pour les films ou les séries.
                    Chip(label: tr("xtream_all"), selected: vodCat == nil) { vodCat = nil }
                    ForEach(vodCats, id: \.self) { g in
                        Chip(label: g, selected: vodCat == g) { vodCat = vodCat == g ? nil : g }
                    }
                } else {
                    // « En ce moment » d'abord, séparée des catégories (elle se combine avec elles et la recherche).
                    Chip(label: tr("epg_now"), icon: "clock", selected: onNow) { onNow.toggle() }
                    if groups.count > 1 {
                        PillDivider()
                        Chip(label: tr("iptv_all"), selected: group == nil) { group = nil }
                        ForEach(groups, id: \.self) { g in
                            Chip(label: ChannelGroups.label(g), selected: group == g) { group = group == g ? nil : g }
                        }
                    }
                }
            }
            .padding(.horizontal, Metrics.edge).padding(.vertical, 10)
        }
    }

    // MARK: Contenu

    @ViewBuilder
    private var content: some View {
        if let kind = section {
            ScrollView {
                XtreamCatalog(kind: kind, accounts: accounts, includeFree: library.freeFilms, query: query, category: vodCat,
                              onCategories: { vodCats = $0 }, onClose: onClose)
                    .padding(.bottom, 24)
            }
            .scrollDismissesKeyboard(.immediately)
        } else if store.all == nil {
            ProgressView().tint(Palette.amber).frame(maxWidth: .infinity, maxHeight: .infinity)
        } else {
            let shown = shownChannels
            let recent = recentChannels
            if onNow && !shown.isEmpty {
                ScrollView {
                    // Les chaînes qu'on regarde d'abord, comme dans la mosaïque.
                    NowOnList(channels: query.isEmpty && group == nil ? unique(recent + shown) : shown,
                              onPlay: play, onHide: hide)
                        .padding(.bottom, 24)
                }
                .scrollDismissesKeyboard(.immediately)
            } else if shown.isEmpty {
                Text(tr("iptv_none_found")).font(AppFont.bodyMedium).foregroundStyle(Palette.muted)
                    .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .top).padding(Metrics.edge)
            } else {
                ScrollView {
                    grid(shown: shown, recent: recent)
                        .padding(.horizontal, ChannelTiles.edge).padding(.bottom, 24)
                }
                .scrollDismissesKeyboard(.immediately)
            }
        }
    }

    private func grid(shown: [Iptv.Channel], recent: [Iptv.Channel]) -> some View {
        let columns = [GridItem(.adaptive(minimum: ChannelTiles.width), spacing: ChannelTiles.gap)]
        return LazyVGrid(columns: columns, alignment: .leading, spacing: ChannelTiles.gap) {
            // Les chaînes qu'on regarde, en premier (sans recherche ni filtre en cours).
            if !recent.isEmpty && query.isEmpty && group == nil {
                Section {
                    ForEach(recent.map { Keyed(prefix: "r", channel: $0) }) { k in
                        ChannelTile(channel: k.channel, width: nil, onPlay: { play(k.channel) }, onHide: { hide(k.channel) },
                                    onForget: { store.forgetRecent(k.channel.url) })
                    }
                } header: {
                    gridTitle(tr("iptv_recent"))
                }
                Section {
                    ForEach(shown) { ch in ChannelTile(channel: ch, width: nil, onPlay: { play(ch) }, onHide: { hide(ch) }) }
                } header: {
                    gridTitle(tr("iptv_all_channels")).padding(.top, 8)
                }
            } else {
                ForEach(shown) { ch in ChannelTile(channel: ch, width: nil, onPlay: { play(ch) }, onHide: { hide(ch) }) }
            }
        }
    }

    private func gridTitle(_ s: String) -> some View {
        Text(s).font(AppFont.section).displayTracking(20).lineLimit(1)
            .frame(maxWidth: .infinity, minHeight: 36, alignment: .leading)
            .accessibilityAddTraits(.isHeader)
    }

    /// « Chaîne masquée · Annuler », quelques secondes.
    @ViewBuilder
    private var undoBar: some View {
        if let url = lastHidden {
            HStack(spacing: 12) {
                Image(systemName: "eye.slash").foregroundStyle(Palette.muted)
                Text(tr("iptv_hidden_done")).font(AppFont.bodyMedium).foregroundStyle(Palette.onSurface)
                    .frame(maxWidth: .infinity, alignment: .leading)
                Button(tr("action_undo")) { store.unhide(url); lastHidden = nil }.font(AppFont.labelLarge)
            }
            .padding(.horizontal, 16).padding(.vertical, 12)
            .background(Palette.surfaceHighest, in: RoundedRectangle(cornerRadius: Radius.row))
            .padding(Metrics.edge)
            .transition(.move(edge: .bottom).combined(with: .opacity))
        }
    }

    // MARK: Données

    /// Les chaînes regardées, d'après les chaînes connues (même flux, sinon même nom), sans les masquées.
    private var recentChannels: [Iptv.Channel] {
        var byUrl: [String: Iptv.Channel] = [:]
        for c in all where byUrl[c.url] == nil { byUrl[c.url] = c }
        let picked = store.recents.map { r in byUrl[r.url] ?? r }.filter { !store.hidden.contains($0.url) }
        return Array(unique(picked).prefix(12))
    }

    private var shownChannels: [Iptv.Channel] {
        let q = Iptv.fold(query.trimmingCharacters(in: .whitespaces))
        let ready = folded.count == all.count
        var out: [Iptv.Channel] = []
        for (i, c) in all.enumerated() {
            if store.hidden.contains(c.url) { continue }
            if let group, c.group != group { continue }
            if !q.isEmpty && !(ready ? folded[i] : Iptv.fold(c.name)).contains(q) { continue }
            out.append(c)
        }
        // Sans recherche ni catégorie : les chaînes du pays du téléphone d'abord (l'ordre reste celui des listes).
        let here = GuideFormat.here
        if q.isEmpty && group == nil && here.count == 2 {
            return out.filter { $0.country == here } + out.filter { $0.country != here }
        }
        return out
    }

    private func unique(_ l: [Iptv.Channel]) -> [Iptv.Channel] {
        var seen = Set<String>()
        return l.filter { seen.insert($0.url).inserted }
    }

    /// Noms repliés et catégories, hors du fil principal (des milliers de noms).
    private func prepare() async {
        let list = all
        let here = [Locale(identifier: "en").localizedString(forRegionCode: Locale.current.region?.identifier ?? ""),
                    Locale.current.localizedString(forRegionCode: Locale.current.region?.identifier ?? "")]
            .compactMap { $0 }.map(Iptv.fold)
        let (f, g) = await Task.detached(priority: .userInitiated) { () -> ([String], [String]) in
            let f = list.map { Iptv.fold($0.name) }
            var counts: [String: Int] = [:]
            var order: [String] = []
            for c in list {
                guard let g = c.group else { continue }
                if counts[g] == nil { order.append(g) }
                counts[g, default: 0] += 1
            }
            // Le pays du téléphone en premier (les listes classées par pays les nomment en anglais), puis les plus fournis.
            let sorted = order.enumerated().sorted { a, b in
                let ha = here.contains(Iptv.fold(a.element)), hb = here.contains(Iptv.fold(b.element))
                if ha != hb { return ha }
                let ca = counts[a.element] ?? 0, cb = counts[b.element] ?? 0
                return ca != cb ? ca > cb : a.offset < b.offset
            }.map { $0.element }
            return (f, Array(sorted.prefix(60)))
        }.value
        if Task.isCancelled { return }
        folded = f
        groups = g
    }

    private func play(_ ch: Iptv.Channel) {
        store.play(ch, cast: cast)
        onClose()
    }

    private func hide(_ ch: Iptv.Channel) {
        store.hide(ch.url)
        withAnimation { lastHidden = ch.url }
    }
}

/// Une chaîne sous une clé à part (la même chaîne dans « Regardées récemment » et dans la mosaïque).
private struct Keyed: Identifiable {
    let prefix: String
    let channel: Iptv.Channel
    var id: String { prefix + channel.url }
}

/// Séparateur vertical entre deux groupes de pilules.
struct PillDivider: View {
    var body: some View {
        Rectangle().fill(Palette.outlineVariant).frame(width: 1, height: 22).padding(.horizontal, 2)
    }
}
