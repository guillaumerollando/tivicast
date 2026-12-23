import SwiftUI
import TVCastKit

/// L'accueil d'Android : « nouveau venu » tant que rien n'est utilisé (présentation, grandes tuiles, à découvrir),
/// puis « habitué » (Reprendre, Mes sites, le contenu des sources, Caster autre chose, à découvrir).
struct HomeScreen: View {
    @EnvironmentObject var library: Library
    @ObservedObject private var history = History.shared
    // Surveillés : le premier dossier, la première liste ajoutés font passer l'accueil à « habitué » tout de suite.
    @ObservedObject private var iptv = IptvStore.shared
    @ObservedObject private var lan = LanStore.shared
    @ObservedObject private var videotheque = Videotheque.shared
    @ObservedObject private var amb = AmbianceEngine.shared

    var body: some View {
        let regular = !history.resumable.isEmpty || !library.bookmarks.isEmpty || library.anySource || !amb.presets.isEmpty
            || !iptv.recents.isEmpty || !iptv.favs.isEmpty
            || !lan.folders.isEmpty || !videotheque.roots.isEmpty
        ScrollView {
            if regular { RegularHome() } else { NewcomerHome() }
        }
        .scrollIndicators(.hidden)
        .contentMargins(.bottom, Metrics.tabBarSpace, for: .scrollContent)
    }
}

// MARK: - Nouveau venu

struct NewcomerHome: View {
    @EnvironmentObject var nav: Nav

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

            // Les quatre façons de caster, en grandes tuiles.
            VStack(spacing: Metrics.tileGap) {
                HStack(spacing: Metrics.tileGap) {
                    BigActionTile(icon: "globe", title: tr("home_browse_tile"), sub: tr("home_browse_short"), color: ActionColors.web) { nav.browse(nil) }
                    BigActionTile(icon: "photo.on.rectangle.angled", title: tr("home_photos"), sub: tr("home_photos_short"), color: ActionColors.album) { nav.pickPhotos = true }
                }
                HStack(spacing: Metrics.tileGap) {
                    BigActionTile(icon: "externaldrive.connected.to.line.below", title: tr("home_network"), sub: tr("home_network_short"), color: ActionColors.network) { nav.showNetwork = true }
                    BigActionTile(icon: "link", title: tr("home_link"), sub: tr("home_link_short"), color: ActionColors.link) { nav.showLink = true }
                }
            }
            .padding(.horizontal, Metrics.edge)

            // Les autres sources, en tuiles.
            ScrollView(.horizontal, showsIndicators: false) {
                HStack(spacing: Metrics.tileGap) {
                    ActionTile(icon: "tv", label: tr("home_lists_tile"), color: ActionColors.lists) { IptvStore.shared.open() }
                    ActionTile(icon: "folder", label: tr("home_files_tile"), color: ActionColors.files) { nav.pickFile = true }
                    ActionTile(icon: "sparkles", label: tr("amb_title"), color: ActionColors.ambiance) { nav.showAmbiance = true }
                }
                .padding(.horizontal, Metrics.edge)
            }

            StarterSection(showSites: true)
        }
        .padding(.bottom, 16)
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
    @EnvironmentObject var cast: CastController
    @EnvironmentObject var library: Library
    @ObservedObject private var history = History.shared
    @ObservedObject private var lan = LanStore.shared

    var body: some View {
        VStack(alignment: .leading, spacing: Metrics.section) {
            if !history.resumable.isEmpty {
                VStack(alignment: .leading, spacing: 0) {
                    SectionTitle(tr("home_resume"))
                    ScrollView(.horizontal, showsIndicators: false) {
                        LazyHStack(alignment: .top, spacing: Metrics.tileGap) {
                            ForEach(history.resumable) { it in ResumeCard(item: it) }
                        }
                        .padding(.horizontal, Metrics.edge)
                    }
                    // Aucune carte sans image, même règle que le PC (`RecentArt`).
                    .task(id: history.resumable.map(\.url)) { await RecentArt.fill(history.resumable) }
                }
            }
            if !library.bookmarks.isEmpty || !iptv.favs.isEmpty || !LanStore.shared.folders.isEmpty || !amb.presets.isEmpty {
                VStack(alignment: .leading, spacing: 0) {
                    SectionTitle(tr(library.bookmarks.allSatisfy(\.isSite) && iptv.favs.isEmpty && amb.presets.isEmpty ? "home_sites" : "home_favorites"))
                    ScrollView(.horizontal, showsIndicators: false) {
                        LazyHStack(spacing: Metrics.tileGap) {
                            // Dans l'ordre choisi sur un PC relié, sinon dossiers, chaînes, ambiances, sites.
                            ForEach(FavOrder.ordered()) { f in
                                switch f {
                                case .folder(let x): FolderFavTile(folder: x)
                                case .channel(let x): IptvFavTile(channel: x)
                                case .preset(let x): PresetTile(preset: x)
                                case .site(let x): SiteTile(bookmark: x)
                                }
                            }
                        }
                        .padding(.horizontal, Metrics.edge)
                    }
                }
            }
            // Mes vidéos (NAS, ordinateur) en tête ; puis toutes les sources mêlées, par Films, Séries et genres.
            CatalogRows(mineOnly: true)
            WatchlistRow()
            HomeChannelsRow()
            CatalogRows()
            if library.anySource {
                Button { nav.showSources = true } label: {
                    Label(tr("sources_change"), systemImage: "slider.horizontal.3").font(AppFont.labelLarge)
                }
                .padding(.horizontal, Metrics.edge)
                .padding(.vertical, 4)
            }
            VStack(alignment: .leading, spacing: 0) {
                SectionTitle(tr("home_cast_more"))
                ScrollView(.horizontal, showsIndicators: false) {
                    HStack(spacing: Metrics.tileGap) {
                        ActionTile(icon: "photo.on.rectangle.angled", label: tr("home_photos"), color: ActionColors.album) { nav.pickPhotos = true }
                        ActionTile(icon: "sparkles", label: tr("amb_title"), color: ActionColors.ambiance) { nav.showAmbiance = true }
                        ActionTile(icon: "externaldrive.connected.to.line.below", label: tr("home_network"), color: ActionColors.network) { nav.showNetwork = true }
                        ActionTile(icon: "link", label: tr("home_link_tile"), color: ActionColors.link) { nav.showLink = true }
                        if iptv.recents.isEmpty {
                            ActionTile(icon: "tv", label: tr("home_lists_tile"), color: ActionColors.lists) { iptv.open() }
                        }
                        ActionTile(icon: "folder", label: tr("home_files_tile"), color: ActionColors.files) { nav.pickFile = true }
                    }
                    .padding(.horizontal, Metrics.edge)
                }
            }
            StarterSection(showSites: library.sites.count < 6)
        }
        .padding(.top, 2)
        .padding(.bottom, 16)
    }
}

/// Carte « Reprendre » : grande image 16:9, avancement, titre et site. Un toucher reprend où l'on s'était arrêté.
struct ResumeCard: View {
    @EnvironmentObject var cast: CastController
    let item: HistoryItem

    var body: some View {
        Button {
            cast.playNow(MediaItem(url: item.url, title: item.title, headers: item.headers, image: item.image, startAt: item.position))
        } label: {
            VStack(alignment: .leading, spacing: 0) {
                ZStack(alignment: .bottomLeading) {
                    if let img = item.image { RemoteImage(url: img) }
                    else {
                        ZStack { Palette.surfaceHighest; SiteIcon(host: Bookmark.host(item.url), size: 44) }
                    }
                    GeometryReader { g in
                        ZStack(alignment: .leading) {
                            Capsule().fill(.white.opacity(0.3))
                            Capsule().fill(Palette.amber).frame(width: g.size.width * item.progress)
                        }
                    }
                    .frame(height: 4)
                    .padding(.horizontal, 10).padding(.bottom, 8)
                }
                .frame(width: 220, height: 220 * 9 / 16)
                .clipShape(RoundedRectangle(cornerRadius: Radius.row))
                Text(item.title).font(AppFont.titleSmall).foregroundStyle(Palette.onSurface).lineLimit(1)
                    .padding(.top, 6).padding(.horizontal, 2)
                Text(tr("bookmark_resume")).font(AppFont.bodySmall).foregroundStyle(Palette.muted).lineLimit(1)
                    .padding(.horizontal, 2)
            }
            .frame(width: 220, alignment: .leading)
        }
        .buttonStyle(PressStyle())
        .contextMenu {
            Button(role: .destructive) { History.shared.remove(item.url) } label: { Label(tr("resume_remove"), systemImage: "trash") }
        }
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

/// Tuile d'un site en favori : à sa couleur, son logo et son nom. Appui long : déplacer, retirer.
struct SiteTile: View {
    @EnvironmentObject var nav: Nav
    @EnvironmentObject var library: Library
    let bookmark: Bookmark

    var body: some View {
        let label = bookmark.isSite ? bookmark.host : bookmark.title
        Button { nav.browse(bookmark.url) } label: {
            FavTileFrame(label: label, background: tileGradient(Vivid.forName(bookmark.host))) {
                SiteIcon(host: bookmark.host, size: 26).padding(.bottom, 14)
            }
        }
        .buttonStyle(PressStyle())
        .accessibilityLabel(label)
        .contextMenu {
            if library.bookmarks.first != bookmark {
                Button { library.move(bookmark, by: -1) } label: { Label(tr("fav_move_left"), systemImage: "arrow.left") }
            }
            if library.bookmarks.last != bookmark {
                Button { library.move(bookmark, by: 1) } label: { Label(tr("fav_move_right"), systemImage: "arrow.right") }
            }
            Button(role: .destructive) { library.remove(bookmark) } label: { Label(tr("cd_bookmark_remove"), systemImage: "star.slash") }
        }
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
