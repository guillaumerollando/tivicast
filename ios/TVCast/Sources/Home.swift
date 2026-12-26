import SwiftUI
import TVCastKit

/// L'accueil d'Android : « nouveau venu » tant que rien n'est utilisé (présentation, grandes tuiles, à découvrir),
/// puis « habitué » (Reprendre, favoris, chaînes, le contenu des sources, Caster autre chose, à découvrir).
/// Profil enfant : son « Reprendre » et la vidéothèque de son âge ; ni favoris, ni chaînes, ni services (`KidFilter`).
struct HomeScreen: View {
    @EnvironmentObject var library: Library
    @ObservedObject private var history = History.shared
    // Surveillés : le premier dossier, la première liste ajoutés font passer l'accueil à « habitué » tout de suite.
    @ObservedObject private var iptv = IptvStore.shared
    @ObservedObject private var lan = LanStore.shared
    @ObservedObject private var videotheque = Videotheque.shared
    @ObservedObject private var amb = AmbianceEngine.shared
    @ObservedObject private var profiles = Profiles.shared

    /// Quelque chose à montrer ou à retrouver : l'accueil « habitué ».
    private var regular: Bool {
        if !library.bookmarks.isEmpty || library.anySource || !amb.presets.isEmpty { return true }
        if !iptv.recents.isEmpty || !iptv.favs.isEmpty { return true }
        if !lan.folders.isEmpty || !videotheque.roots.isEmpty { return true }
        return !Xtream.accounts(iptv.lists).isEmpty || !history.cards.isEmpty
    }

    var body: some View {
        ScrollView {
            if regular { RegularHome() } else { NewcomerHome() }
        }
        // Autre profil : un autre accueil, vu depuis le haut.
        .id(profiles.current)
        .scrollIndicators(.hidden)
        .contentMargins(.bottom, Metrics.tabBarSpace, for: .scrollContent)
    }
}

// MARK: - Nouveau venu

struct NewcomerHome: View {
    @EnvironmentObject var nav: Nav
    @ObservedObject private var profiles = Profiles.shared

    var body: some View {
        VStack(alignment: .leading, spacing: Metrics.section) {
            // Carte de présentation.
            VStack(alignment: .leading, spacing: 0) {
                AppLogo(size: 36, color: Palette.onPrimaryContainer)
                Text(tr("home_title")).font(AppFont.headlineSmall).displayTracking(24)
                    .foregroundStyle(Palette.onPrimaryContainer).padding(.top, 10)
                    .accessibilityAddTraits(.isHeader)
                Text(tr("home_subtitle")).font(AppFont.bodyLarge)
                    .foregroundStyle(Palette.onPrimaryContainer.opacity(0.85)).padding(.top, 4)
            }
            .frame(maxWidth: .infinity, alignment: .leading)
            .padding(22)
            .background {
                ZStack {
                    LinearGradient(colors: [Palette.primaryContainer, Palette.secondaryContainer], startPoint: .topLeading, endPoint: .bottomTrailing)
                    CastArcs(color: Palette.onPrimaryContainer)
                }
            }
            .clipShape(RoundedRectangle(cornerRadius: Radius.hero))
            .padding(.horizontal, Metrics.edge)
            .padding(.top, 8)

            bigTiles
            smallTiles

            if KidFilter.starters(kid: profiles.kid) { StarterSection(showSites: true) }
            OtherAppTip()
        }
        .padding(.bottom, 16)
    }

    private var shown: Set<KidFilter.Action> { KidFilter.actions(kid: profiles.kid) }

    /// Les façons de caster, en grandes tuiles, deux par ligne (celles qui restent se rangent sans trou).
    private var bigTiles: some View {
        let columns = [GridItem(.flexible(), spacing: Metrics.tileGap), GridItem(.flexible(), spacing: Metrics.tileGap)]
        return LazyVGrid(columns: columns, spacing: Metrics.tileGap) {
            if shown.contains(.web) {
                BigActionTile(icon: "globe", title: tr("home_browse_tile"), sub: tr("home_browse_short"), color: ActionColors.web) { nav.browse(nil) }
            }
            BigActionTile(icon: "photo.on.rectangle.angled", title: tr("home_photos"), sub: tr("home_photos_short"),
                          color: ActionColors.album) { nav.pickPhotos = true }
            BigActionTile(icon: "externaldrive.connected.to.line.below", title: tr("home_network"), sub: tr("home_network_short"),
                          color: ActionColors.network) { nav.showNetwork = true }
            if shown.contains(.link) {
                BigActionTile(icon: "link", title: tr("home_link"), sub: tr("home_link_short"), color: ActionColors.link) { nav.showLink = true }
            }
        }
        .padding(.horizontal, Metrics.edge)
    }

    /// Les autres sources, en petites tuiles.
    private var smallTiles: some View {
        ScrollView(.horizontal, showsIndicators: false) {
            HStack(spacing: Metrics.tileGap) {
                if shown.contains(.lists) {
                    ActionTile(icon: "tv", label: tr("home_lists_tile"), color: ActionColors.lists) { IptvStore.shared.open() }
                }
                ActionTile(icon: "folder", label: tr("home_files_tile"), color: ActionColors.files) { nav.pickFile = true }
                ActionTile(icon: "sparkles", label: tr("amb_title"), color: ActionColors.ambiance) { nav.showAmbiance = true }
            }
            .padding(.horizontal, Metrics.edge)
        }
    }
}

/// Astuce « Depuis une autre appli » : partager ou « Ouvrir avec » une vidéo vers Tivicast. En bas de page, discrète.
struct OtherAppTip: View {
    var body: some View {
        InfoCard(title: tr("home_other_title"), text: tr("ios_other_body"), icon: "square.and.arrow.up")
            .padding(.horizontal, Metrics.edge)
    }
}

/// Grande tuile du nouveau venu : couleur de l'action, icône, nom et une ligne d'explication.
struct BigActionTile: View {
    let icon: String
    let title: String
    let sub: String
    let color: Color
    let action: () -> Void

    var body: some View {
        Button(action: action) {
            VStack(alignment: .leading, spacing: 0) {
                IconBadge(icon: icon, color: .white)
                Spacer(minLength: 0)
                Text(title).font(AppFont.titleMedium).foregroundStyle(.white).lineLimit(1)
                Text(sub).font(AppFont.bodySmall).foregroundStyle(.white.opacity(0.85)).lineLimit(1)
            }
            .padding(16)
            .frame(maxWidth: .infinity, minHeight: 118, maxHeight: 118, alignment: .leading)
            .background(tileGradient(color), in: RoundedRectangle(cornerRadius: Radius.panel))
        }
        .buttonStyle(PressStyle())
        .accessibilityLabel("\(title), \(sub)")
    }
}

/// Petite tuile d'action, au format des favoris (16:10, 80 de large) : fond à sa couleur, icône et nom en blanc.
struct ActionTile: View {
    let icon: String
    let label: String
    let color: Color
    var locked = false
    let action: () -> Void

    var body: some View {
        Button(action: action) {
            FavTileFrame(label: label, background: tileGradient(color)) {
                Image(systemName: icon).font(.system(size: 22, weight: .semibold)).foregroundStyle(.white)
                    .padding(.bottom, 14)
            }
            .overlay(alignment: .topTrailing) {
                if locked { Image(systemName: "lock.fill").font(.system(size: 11)).foregroundStyle(.white.opacity(0.85)).padding(6) }
            }
        }
        .buttonStyle(PressStyle())
        .accessibilityLabel(label)
    }
}

/// Cadre d'une tuile de favori (16:10) : le dessin au centre, le nom en bas.
struct FavTileFrame<Art: View>: View {
    let label: String
    var background: LinearGradient?
    var width: CGFloat = Metrics.favWidth
    @ViewBuilder var art: () -> Art

    var body: some View {
        ZStack {
            if let background { Rectangle().fill(background) } else { Palette.tileDark }
            art()
            VStack {
                Spacer()
                Text(label).font(AppFont.labelSmall).foregroundStyle(.white).lineLimit(1)
                    .padding(.horizontal, 6).padding(.bottom, 5)
            }
        }
        .frame(width: width, height: width * 10 / 16)
        .clipShape(RoundedRectangle(cornerRadius: Radius.tile))
    }
}

// MARK: - Habitué

struct RegularHome: View {
    @ObservedObject private var iptv = IptvStore.shared
    @ObservedObject private var amb = AmbianceEngine.shared
    @EnvironmentObject var nav: Nav
    @EnvironmentObject var library: Library
    @ObservedObject private var history = History.shared
    @ObservedObject private var lan = LanStore.shared
    @ObservedObject private var videotheque = Videotheque.shared
    @ObservedObject private var presence = Presence.shared
    @ObservedObject private var profiles = Profiles.shared
    /// Éléments d'une rangée avant la tuile « Tout voir ».
    private static let rowMax = 8
    private static let resumeWidth: CGFloat = 220
    /// « Tout voir » d'une rangée : sa grille prend la place de l'accueil, comme sur Android (une fenêtre par-dessus
    /// empêcherait un favori d'ouvrir la sienne).
    private enum Full { case resume, favs }
    @State private var full: Full?

    var body: some View {
        if full == .resume && !resume.isEmpty {
            grid(tr("home_resume"), minimum: 160) {
                ForEach(resume) { r in ResumeCard(item: r) }
            }
        } else if full == .favs && !profiles.kid && !FavOrder.ordered().isEmpty {
            grid(tr("home_favorites"), minimum: Metrics.favWidth) {
                ForEach(FavOrder.ordered()) { f in FavTile(item: f) }
            }
        } else {
            rows
        }
    }

    private func grid<Tiles: View>(_ title: String, minimum: CGFloat, @ViewBuilder _ tiles: @escaping () -> Tiles) -> some View {
        VStack(alignment: .leading, spacing: 8) {
            HStack(spacing: 4) {
                Button { full = nil } label: {
                    Image(systemName: "chevron.left").font(.system(size: 18, weight: .semibold)).frame(width: 44, height: 44)
                }
                .accessibilityLabel(tr("cd_back"))
                Text(title).font(AppFont.titleLarge).foregroundStyle(Palette.onSurface)
            }
            .padding(.horizontal, 4)
            LazyVGrid(columns: [GridItem(.adaptive(minimum: minimum), spacing: Metrics.tileGap, alignment: .top)],
                      spacing: Metrics.tileGap) { tiles() }
                .padding(.horizontal, Metrics.edge)
        }
        .padding(.bottom, 16)
    }

    private var rows: some View {
        let missing = presence.missing
        let kid = profiles.kid
        return VStack(alignment: .leading, spacing: Metrics.section) {
            // Un appareil absent (PC éteint…) : dit tout en haut, en une ligne, avant les rangées.
            if !missing.isEmpty { AwayNote(names: missing, kid: kid) }
            resumeRow
            if !kid {
                favsRow
                HomeChannelsRow()
            }
            content
            castMore
            if KidFilter.starters(kid: kid) { StarterSection(showSites: library.sites.count < 6) }
            OtherAppTip()
        }
        .padding(.top, 2)
        .padding(.bottom, 16)
    }

    // MARK: Reprendre

    /// Une vidéo d'un NAS ou d'un ordinateur absent ne pourrait pas reprendre : elle revient avec lui.
    private var resume: [ResumeItem] {
        history.cards.filter { r in
            guard let x = r.recent else { return true }
            return !presence.hides(url: x.url)
        }
    }

    @ViewBuilder private var resumeRow: some View {
        let cards = resume
        if !cards.isEmpty {
            let recents = cards.compactMap(\.recent)
            VStack(alignment: .leading, spacing: 0) {
                SectionTitle(tr("home_resume"))
                ScrollView(.horizontal, showsIndicators: false) {
                    LazyHStack(alignment: .top, spacing: Metrics.tileGap) {
                        ForEach(cards.prefix(Self.rowMax)) { r in ResumeCard(item: r, width: Self.resumeWidth) }
                        if cards.count > Self.rowMax {
                            SeeAllTile(width: Self.resumeWidth, height: Self.resumeWidth * 9 / 16) { full = .resume }
                        }
                    }
                    .padding(.horizontal, Metrics.edge)
                }
                // Aucune carte sans image, même règle que le PC (`RecentArt`).
                .task(id: recents.map(\.url)) { await RecentArt.fill(recents) }
            }
        }
    }

    // MARK: Favoris

    /// « Mes sites » tant qu'il n'y a que des sites.
    private var favsTitle: String {
        let onlySites = lan.folders.isEmpty && iptv.favs.isEmpty && amb.presets.isEmpty
        return tr(onlySites ? "home_sites" : "home_favorites")
    }

    @ViewBuilder private var favsRow: some View {
        // Dans l'ordre choisi sur un PC relié, sinon dossiers, chaînes, ambiances, sites.
        let favs = FavOrder.ordered()
        if !favs.isEmpty {
            VStack(alignment: .leading, spacing: 0) {
                SectionTitle(favsTitle)
                ScrollView(.horizontal, showsIndicators: false) {
                    LazyHStack(spacing: Metrics.tileGap) {
                        ForEach(favs.prefix(Self.rowMax)) { f in FavTile(item: f) }
                        if favs.count > Self.rowMax { SeeAllChannelsTile { full = .favs } }
                    }
                    .padding(.horizontal, Metrics.edge)
                }
            }
        }
    }

    // MARK: Contenu

    private var hasSources: Bool {
        library.anySource || videotheque.roots.contains(where: \.on) || !Xtream.accounts(iptv.lists).isEmpty
    }

    /// Le contenu, toutes sources mêlées ; mes vidéos (NAS, ordinateur) en tête.
    @ViewBuilder private var content: some View {
        WatchlistRow()
        CatalogRows(mineOnly: true)
        CatalogRows()
        if hasSources && KidFilter.sources(kid: profiles.kid) {
            Button { nav.showSources = true } label: {
                Label(tr("sources_change"), systemImage: "slider.horizontal.3").font(AppFont.labelLarge)
            }
            .padding(.horizontal, Metrics.edge)
            .padding(.vertical, 4)
        }
    }

    // MARK: Caster autre chose

    private var castMore: some View {
        let shown = KidFilter.actions(kid: profiles.kid, lists: iptv.recents.isEmpty)
        return VStack(alignment: .leading, spacing: 0) {
            SectionTitle(tr("home_cast_more"))
            ScrollView(.horizontal, showsIndicators: false) {
                HStack(spacing: Metrics.tileGap) {
                    ActionTile(icon: "photo.on.rectangle.angled", label: tr("home_photos"), color: ActionColors.album) { nav.pickPhotos = true }
                    ActionTile(icon: "sparkles", label: tr("amb_title"), color: ActionColors.ambiance) { nav.showAmbiance = true }
                    ActionTile(icon: "externaldrive.connected.to.line.below", label: tr("home_network"), color: ActionColors.network) { nav.showNetwork = true }
                    if shown.contains(.link) {
                        ActionTile(icon: "link", label: tr("home_link_tile"), color: ActionColors.link) { nav.showLink = true }
                    }
                    if shown.contains(.lists) {
                        ActionTile(icon: "tv", label: tr("home_lists_tile"), color: ActionColors.lists) { iptv.open() }
                    }
                    ActionTile(icon: "folder", label: tr("home_files_tile"), color: ActionColors.files) { nav.pickFile = true }
                }
                .padding(.horizontal, Metrics.edge)
            }
        }
    }
}

/// Un favori, quel qu'il soit : dossier du réseau, chaîne, ambiance ou site.
struct FavTile: View {
    let item: FavItem
    var body: some View {
        switch item {
        case .folder(let x): FolderFavTile(folder: x)
        case .channel(let x): IptvFavTile(channel: x)
        case .preset(let x): PresetTile(preset: x)
        case .site(let x): SiteTile(bookmark: x)
        }
    }
}

/// Carte « Reprendre » : grande image 16:9, numéro d'épisode, avancement, titre et site. Un toucher reprend où l'on
/// s'était arrêté ; une vidéo de site rouvre sa page (son lien a souvent expiré), avec une roue sur la carte pendant ce temps.
struct ResumeCard: View {
    @EnvironmentObject var cast: CastController
    @EnvironmentObject var browser: BrowserModel
    let item: ResumeItem
    /// nil : la largeur de la colonne (« Tout voir »).
    var width: CGFloat?

    private var loading: Bool { item.openUrl != nil && browser.resuming == item.openUrl }

    var body: some View {
        Button {
            guard browser.resuming == nil || item.openUrl == nil else { return }
            item.open(cast: cast)
        } label: {
            VStack(alignment: .leading, spacing: 0) {
                art
                Text(item.title).font(AppFont.titleSmall).foregroundStyle(Palette.onSurface).lineLimit(1)
                    .padding(.top, 6).padding(.horizontal, 2)
                Text(item.host.isEmpty ? tr("bookmark_resume") : item.host).font(AppFont.bodySmall).foregroundStyle(Palette.muted)
                    .lineLimit(1).padding(.horizontal, 2)
            }
            .frame(width: width, alignment: .leading)
        }
        .buttonStyle(PressStyle())
        .contextMenu {
            // Une série : « Série terminée » ; une vidéo : « Retirer ». Dans les deux cas la carte s'en va.
            Button(role: .destructive) { History.shared.remove(item) } label: {
                Label(tr(item.episode != nil ? "resume_series_done" : "resume_remove"), systemImage: "trash")
            }
        }
    }

    private var art: some View {
        Color.clear
            .aspectRatio(16 / 9, contentMode: .fit)
            .overlay { picture }
            .overlay(alignment: .topLeading) { if let b = item.badge { episode(b) } }
            .overlay(alignment: .bottom) { if let p = item.progress { bar(p) } }
            .overlay { if loading { ZStack { Color.black.opacity(0.55); ProgressView().tint(.white) } } }
            .clipShape(RoundedRectangle(cornerRadius: Radius.row))
    }

    @ViewBuilder private var picture: some View {
        if let img = item.image {
            RemoteImage(url: img)
        } else {
            ZStack { Palette.surfaceHighest; SiteIcon(host: item.host, size: 44) }
        }
    }

    private func episode(_ text: String) -> some View {
        Text(text).font(AppFont.labelMedium).foregroundStyle(.white)
            .padding(.horizontal, 8).padding(.vertical, 4)
            .background(.black.opacity(0.65), in: Capsule())
            .padding(8)
    }

    private func bar(_ value: Double) -> some View {
        GeometryReader { g in
            ZStack(alignment: .leading) {
                Capsule().fill(.white.opacity(0.3))
                Capsule().fill(Palette.amber).frame(width: g.size.width * value)
            }
        }
        .frame(height: 4)
        .padding(.horizontal, 10).padding(.bottom, 8)
    }
}

/// Une ambiance favorite (idée étoilée ou ambiance gardée) : à la couleur de l'Ambiance. Un toucher charge ses réglages
/// et ouvre la fenêtre de l'Ambiance, d'où elle part sur la télé. Appui long : retirer.
struct PresetTile: View {
    @EnvironmentObject var nav: Nav
    let preset: AmbPreset

    var body: some View {
        let color = AmbIdea.all.first { $0.id == preset.idea }?.color ?? ActionColors.ambiance
        Button {
            AmbianceEngine.shared.applyPreset(preset)
            nav.showAmbiance = true
        } label: {
            FavTileFrame(label: preset.name, background: tileGradient(color)) {
                Image(systemName: preset.theme.icon).font(.system(size: 22, weight: .semibold)).foregroundStyle(.white)
                    .padding(.bottom, 14)
            }
        }
        .buttonStyle(PressStyle())
        .accessibilityLabel(preset.name)
        .contextMenu {
            Button(role: .destructive) { AmbianceEngine.shared.deletePreset(preset) } label: {
                Label(tr("cd_bookmark_remove"), systemImage: "star.slash")
            }
        }
    }
}

extension Bookmark {
    /// Nom choisi, ou titre court de la page : « Otakubinge - Accueil » → « Otakubinge ».
    var shortTitle: String {
        let cut = title.range(of: "\\s+[-|·•–—:]\\s+", options: .regularExpression)
        let name = cut.map { String(title[..<$0.lowerBound]) } ?? title
        let t = name.trimmingCharacters(in: .whitespaces)
        return t.isEmpty ? host : t
    }
}

/// Tuile d'un site en favori : à sa couleur, son logo et son nom. Appui long : renommer, déplacer, retirer.
struct SiteTile: View {
    @EnvironmentObject var nav: Nav
    @EnvironmentObject var library: Library
    let bookmark: Bookmark
    @State private var renaming = false
    @State private var newName = ""

    var body: some View {
        let label = bookmark.shortTitle
        Button { nav.browse(bookmark.url) } label: {
            FavTileFrame(label: label, background: tileGradient(Vivid.forName(bookmark.host))) {
                SiteIcon(host: bookmark.host, size: 26).padding(.bottom, 14)
            }
        }
        .buttonStyle(PressStyle())
        .accessibilityLabel(label)
        .contextMenu {
            Button { newName = label; renaming = true } label: { Label(tr("fav_rename"), systemImage: "pencil") }
            if library.bookmarks.first != bookmark {
                Button { library.move(bookmark, by: -1) } label: { Label(tr("fav_move_left"), systemImage: "arrow.left") }
            }
            if library.bookmarks.last != bookmark {
                Button { library.move(bookmark, by: 1) } label: { Label(tr("fav_move_right"), systemImage: "arrow.right") }
            }
            Button(role: .destructive) { library.remove(bookmark) } label: { Label(tr("cd_bookmark_remove"), systemImage: "star.slash") }
        }
        .modifier(RenameAlert(title: tr("fav_rename"), label: tr("fav_rename"), shown: $renaming, name: $newName) {
            library.rename(bookmark, $0)
        })
    }
}

/// Logo d'un site (son icône d'écran d'accueil), ou sa première lettre sur une pastille.
struct SiteIcon: View {
    let host: String
    var size: CGFloat = 28
    var icon: String?

    var body: some View {
        let url = URL(string: icon ?? "https://\(host)/apple-touch-icon.png")
        AsyncImage(url: url) { phase in
            if let img = phase.image { img.resizable().scaledToFill() }
            else {
                Text(host.first.map { String($0).uppercased() } ?? "?").font(AppFont.labelLarge).foregroundStyle(Palette.amber)
                    .frame(maxWidth: .infinity, maxHeight: .infinity).background(Palette.surfaceHighest)
            }
        }
        .frame(width: size, height: size)
        .clipShape(RoundedRectangle(cornerRadius: size / 3.5))
    }
}
