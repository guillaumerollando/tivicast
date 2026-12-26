import SwiftUI
import PhotosUI
import UniformTypeIdentifiers
import TVCastKit

@main
struct TVCastApp: App {
    /// Orientation permise écran par écran (debout, sauf l'onglet Lecture) : voir PlayerLayout.swift.
    @UIApplicationDelegateAdaptor(OrientationDelegate.self) private var orientation
    @StateObject private var cast = CastController()
    @StateObject private var nav = Nav.shared
    @StateObject private var library = Library.shared
    @StateObject private var browser = BrowserModel()
    /// Style (pack soutien) : toute l'appli se redessine quand la couleur ou le fond change.
    @StateObject private var look = Look.shared
    @State private var drawn = 0
    @StateObject private var pack = Supporter.shared

    var body: some Scene {
        WindowGroup {
            RootView()
                .id(drawn)
                .modifier(RedrawLater(nav: nav, drawn: $drawn))
                .environmentObject(cast)
                .environmentObject(nav)
                .environmentObject(library)
                .environmentObject(browser)
                .preferredColorScheme(.dark)
                .tint(Palette.amber)
                .task { await Demo.run(cast) }
        }
    }
}

/// Le cadre de l'appli, comme sur Android : l'en-tête (nom, télé, aide, réglages), les écrans, la barre d'onglets
/// flottante, et les fenêtres ouvertes d'un écran à l'autre.
struct RootView: View {
    @EnvironmentObject var cast: CastController
    @EnvironmentObject var nav: Nav
    @EnvironmentObject var library: Library
    @EnvironmentObject var browser: BrowserModel
    @ObservedObject private var iptv = IptvStore.shared
    @State private var photoItems: [PhotosPickerItem] = []
    // Surveillés : les onglets dépendent du profil (enfant), des appareils retenus et des dossiers.
    @ObservedObject private var profiles = Profiles.shared
    @ObservedObject private var lan = LanStore.shared
    @ObservedObject private var videotheque = Videotheque.shared
    @State private var importing = false

    /// Onglet « Rechercher » : seulement avec une source active (comme sur Android).
    private var showSearch: Bool { nav.tabs.contains(.search) }
    @Environment(\.scenePhase) private var phase
    @Environment(\.verticalSizeClass) private var vClass

    /// Vidéo lue sur le téléphone, téléphone couché sur l'onglet Lecture : plein écran, sans en-tête ni onglets.
    private var phoneFull: Bool {
        nav.tab == .player && vClass == .compact && cast.onPhone && cast.media != nil && !cast.ambianceOn && cast.slides == nil
    }

    var body: some View {
        ZStack(alignment: .bottom) {
            AmbientBackdrop(image: nav.tab == .player && cast.slides == nil ? cast.media?.image : nil)

            VStack(spacing: 0) {
                // Navigateur : pas d'en-tête d'appli, toute la place pour le site.
                if nav.tab != .browser && !phoneFull { AppHeader() }
                ZStack {
                    // L'accueil et le navigateur restent chargés : y revenir ne refait pas tout l'écran.
                    HomeScreen().shown(nav.tab == .home)
                    BrowserView().shown(nav.tab == .browser)
                    if nav.tab == .search { SearchScreen() }
                    if nav.tab == .player { PlayerScreen() }
                }
                .frame(maxWidth: .infinity, maxHeight: .infinity)
            }

            if cast.onPhone && nav.tab != .player { MiniPlayer().padding(.bottom, 92) }
            if importing { ProgressView().controlSize(.large).padding(24).background(.ultraThinMaterial, in: RoundedRectangle(cornerRadius: Radius.card)) }

            if !phoneFull { PillTabBar(tabs: nav.tabs, solid: nav.tab == .browser) }
            PcJoinBanner()
            PcNotice()
        }
        .onChange(of: showSearch) { _, on in if !on && nav.tab == .search { nav.tab = .home } }
        // Seul l'onglet Lecture se couche ; ailleurs, l'appli se remet debout.
        .onChange(of: nav.tab, initial: true) { _, t in OrientationDelegate.allowLandscape(t == .player) }
        .sheet(isPresented: $nav.showTvs) { TvPicker() }
        .sheet(isPresented: $nav.showSettings) { SettingsSheet() }
        .sheet(isPresented: $nav.showHelp) { HelpSheet() }
        .sheet(isPresented: $nav.showSources) { SourcesSheet() }
        .sheet(isPresented: $nav.showAmbiance) { AmbianceSheet() }
        .sheet(isPresented: $nav.showStyle) { StyleSheet() }
        .sheet(item: $nav.openTitle) { DetailSheet(d: $0) }
        // Capture de l'achat pour la vérification d'Apple (build « verifier ») : « -demoScreen pack ».
        .onAppear { if Demo.screen == "pack" { nav.showStyle = true } }
        .fullScreenCover(isPresented: $nav.showNetwork) { NetworkScreen() }
        .fullScreenCover(isPresented: $iptv.showScreen) { IptvScreen() }
        .task { await IptvStore.shared.refreshStale() }
        .onOpenURL { url in
            // « tivicast://pair?… » : QR code du programme Tivicast de l'ordinateur, lu par l'appareil photo.
            if url.scheme == "tivicast" { LanNav.shared.open(url) } else { AppGroup.handle(url, cast: cast, nav: nav) }
        }
        .onChange(of: phase) { _, p in
            if p == .active {
                Task.detached(priority: .userInitiated) { RelayServer.shared.revive() }
                NowPlaying.shared.wake()
            }
            if p == .active { Videotheque.shared.refresh(); PhoneLink.shared.rediscover(); AppGroup.takeShare(cast: cast, nav: nav) }
            // Ordinateurs reliés suivis en direct seulement quand l'appli est à l'écran.
            PcLink.shared.live(p == .active)
            if p == .background { LanStore.shared.flush() }
        }
        .onAppear { Videotheque.shared.refresh(); PcLink.shared.live(true) }
        .alert(tr("sources_added_title"), isPresented: $nav.sourceAdded) {
            Button(tr("sources_added_ok")) {}
        } message: { Text(tr("sources_added_body")) }
        .modifier(LinkDialog())
        .modifier(AppWatch())
        .photosPicker(isPresented: $nav.pickPhotos, selection: $photoItems, maxSelectionCount: 100, matching: .any(of: [.images, .videos]))
        .onChange(of: photoItems) { _, picked in
            guard !picked.isEmpty else { return }
            importing = true
            Task {
                defer { importing = false; photoItems = [] }
                await AlbumImport.open(picked, cast: cast)
            }
        }
        .fileImporter(isPresented: $nav.pickFile, allowedContentTypes: [.movie, .video, .audio]) { result in
            guard case .success(let url) = result else { return }
            // L'accès au fichier reste ouvert : le relais le lit pendant que la télé le joue.
            _ = url.startAccessingSecurityScopedResource()
            let mime = UTType(filenameExtension: url.pathExtension)?.preferredMIMEType ?? "video/mp4"
            cast.playNow(MediaItem(url: url.absoluteString, title: url.deletingPathExtension().lastPathComponent,
                                   filePath: url.path, mime: mime))
        }
        .onChange(of: nav.openUrl) { _, u in
            if let u { browser.open(u); nav.openUrl = nil }
        }
    }
}

extension View {
    /// Gardé chargé mais ni affiché ni touchable quand [on] est faux.
    func shown(_ on: Bool) -> some View {
        opacity(on ? 1 : 0).allowsHitTesting(on).accessibilityHidden(!on)
    }
}

/// L'en-tête d'Android : logo, nom (« Tivi » clair, « cast » ambre) ; à droite la pastille de
/// la télé, l'aide « ? » et les réglages.
struct AppHeader: View {
    @EnvironmentObject var cast: CastController
    @EnvironmentObject var nav: Nav

    var body: some View {
        HStack(spacing: 0) {
            AppLogo(size: 30)
            HStack(spacing: 0) {
                Text("Tivi").font(AppFont.display(25)).displayTracking(25).foregroundStyle(Palette.onSurface)
                Text("cast").font(AppFont.display(25)).displayTracking(25).foregroundStyle(Palette.amber)
            }
            .fixedSize()
            .padding(.leading, 8)
            .accessibilityElement(children: .ignore)
            .accessibilityLabel(tr("app_name"))
            .accessibilityAddTraits(.isHeader)
            Spacer(minLength: 8)
            TvChip()
            Button { nav.showHelp = true } label: {
                Image(systemName: "questionmark.circle").font(.system(size: 22)).frame(width: 40, height: 44)
            }
            .foregroundStyle(Palette.onSurface)
            .accessibilityLabel(tr("cd_help"))
            Button { nav.showSettings = true } label: {
                Image(systemName: "gearshape.fill").font(.system(size: 21)).frame(width: 40, height: 44)
            }
            .foregroundStyle(Palette.onSurface)
            .accessibilityLabel(tr("cd_settings"))
        }
        .padding(.leading, Metrics.edge)
        .padding(.trailing, 4)
        .frame(height: Metrics.headerHeight)
    }
}

/// Pastille de la télé : son nom (ou « Choisir une télé »), verte seulement quand une vidéo passe vraiment dessus.
struct TvChip: View {
    @EnvironmentObject var cast: CastController
    @EnvironmentObject var nav: Nav

    var body: some View {
        let name = cast.tvName
        let casting = name != nil && cast.active
        Button { nav.showTvs = true } label: {
            HStack(spacing: 6) {
                if cast.searching && name == nil { ProgressView().controlSize(.mini).tint(Palette.onSurface) }
                else { Image(systemName: "tv").font(.system(size: 15, weight: .semibold)) }
                Text(name ?? tr("tv_choose")).font(AppFont.labelLarge).lineLimit(1)
                Image(systemName: "chevron.down").font(.system(size: 12, weight: .semibold))
            }
            .padding(.horizontal, 10)
            .frame(height: 40)
            .foregroundStyle(casting ? Palette.onSecondaryContainer : Palette.onSurface)
            .background(casting ? Palette.secondaryContainer : Palette.surfaceHigh, in: Capsule())
        }
        .buttonStyle(PressStyle())
        .accessibilityLabel("\(tr("cd_choose_tv")) : \(name ?? tr("tv_choose"))")
    }
}

/// Barre d'onglets flottante en « verre fumé » : emplacements égaux, icône et nom toujours visibles, indicateur ambré
/// qui glisse d'un onglet à l'autre. [solid] : fond plein (sur le navigateur, la page passe dessous).
struct PillTabBar: View {
    @EnvironmentObject var nav: Nav
    @EnvironmentObject var cast: CastController
    var tabs: [Tab]
    var solid: Bool

    private struct Item { let tab: Tab; let icon: String; let label: String; var dot = false }

    private func item(_ t: Tab, casting: Bool) -> Item {
        switch t {
        case .home: return Item(tab: t, icon: "house.fill", label: tr("tab_home"))
        case .search: return Item(tab: t, icon: "magnifyingglass", label: tr("tab_search"))
        case .browser: return Item(tab: t, icon: "globe", label: tr("tab_browser"))
        case .player: return Item(tab: t, icon: casting ? "tv.inset.filled" : "tv", label: tr("tab_player"), dot: casting)
        }
    }

    var body: some View {
        let casting = cast.active
        let items = tabs.map { item($0, casting: casting) }
        let index = items.firstIndex { $0.tab == nav.tab } ?? 0
        let four = items.count >= 4

        GeometryReader { g in
            let slot = g.size.width / CGFloat(items.count)
            ZStack(alignment: .leading) {
                Capsule().fill(Palette.amber)
                    .frame(width: slot)
                    .offset(x: slot * CGFloat(index))
                    .animation(.easeOut(duration: 0.22), value: index)
                HStack(spacing: 0) {
                    ForEach(items, id: \.tab) { it in
                        let selected = it.tab == nav.tab
                        Button { nav.tab = it.tab } label: {
                            VStack(spacing: 2) {
                                Group {
                                    if it.tab == .player { CastGlyph(connected: casting) }
                                    else { Image(systemName: it.icon).font(.system(size: 19, weight: .semibold)) }
                                }
                                .frame(height: 24)
                                    .overlay(alignment: .topTrailing) {
                                        if it.dot && !selected { Circle().fill(Palette.amber).frame(width: 7, height: 7).offset(x: 6, y: -1) }
                                    }
                                Text(it.label).font(four ? AppFont.semibold(11) : AppFont.labelMedium).lineLimit(1)
                                    .minimumScaleFactor(0.8)
                                    .padding(.horizontal, four ? 2 : 6)
                            }
                            .foregroundStyle(selected ? Palette.onPrimary : Palette.muted)
                            .frame(width: slot, height: g.size.height)
                            .contentShape(Capsule())
                            .animation(.easeOut(duration: 0.22), value: selected)
                        }
                        .buttonStyle(.plain)
                        .accessibilityLabel(it.label)
                        .accessibilityAddTraits(selected ? [.isSelected, .isButton] : .isButton)
                    }
                }
            }
        }
        .frame(height: 58)
        .padding(5)
        .background {
            if solid { Palette.tabGlass.opacity(0.96) }
            else { ZStack { Rectangle().fill(.ultraThinMaterial); Palette.tabGlass.opacity(0.72) } }
        }
        .overlay(LinearGradient(colors: [.white.opacity(0.07), .clear], startPoint: .top, endPoint: .bottom).allowsHitTesting(false))
        .clipShape(Capsule())
        .overlay(Capsule().strokeBorder(.white.opacity(0.12), lineWidth: 1))
        .frame(maxWidth: 420)
        .padding(.horizontal, 20)
        .padding(.bottom, 2)
    }
}
