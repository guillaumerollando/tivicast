import SwiftUI
import AVKit
import TVCastKit

/// L'onglet Lecture d'Android : ce qui passe (sur la télé ou le téléphone), son état, la télécommande.
struct PlayerScreen: View {
    @EnvironmentObject var cast: CastController
    @EnvironmentObject var browser: BrowserModel
    @EnvironmentObject var nav: Nav
    @Environment(\.verticalSizeClass) private var vClass

    private func isChannel(_ m: MediaItem) -> Bool { IptvStore.shared.isChannel(m) }
    /// Un film sur la télé : son titre est déjà sur l'image (comme sur Android), pas de doublon dessous.
    private func isFilm(_ m: MediaItem) -> Bool { !isChannel(m) && m.image != nil && !cast.onPhone }

    /// Le titre, les commandes et les réglages. Couché (`wide`), la hauteur manque : la barre et les boutons de
    /// lecture viennent juste sous le titre, un peu plus petits, et le reste suit.
    @ViewBuilder private func details(_ media: MediaItem, wide: Bool) -> some View {
        let channel = isChannel(media)
        let film = isFilm(media)
        if channel {
            if cast.onPhone { ChannelRow(media: media) } else { NowNext(media: media) }
        } else if !film {
            VStack(alignment: .leading, spacing: 2) {
                Text(media.title).font(wide ? AppFont.titleMedium : AppFont.titleLarge).displayTracking(22).lineLimit(wide ? 1 : 2)
                if let h = media.host { Text(h).font(AppFont.bodyMedium).foregroundStyle(Palette.muted) }
            }
        }
        if cast.onPhone { CastStatusLine() }
        if wide { transport(media, channel: channel, compact: true) }
        if let e = cast.error {
            InfoCard(title: nil, text: e, icon: "exclamationmark.circle", tone: .problem, onDismiss: { cast.error = nil }) {
                Button(tr("action_help")) { nav.showHelp = true }.font(AppFont.labelLarge).padding(.top, 6)
            }
        }
        Group {
            MainButton()
            if !wide { transport(media, channel: channel, compact: false) }
            WatchElsewhereButton()
            // Épisode suivant d'une série du réseau (NAS, ordinateur).
            if let next = LanStore.shared.nextMedia(after: media.url) {
                BigButton(text: tr("next_episode"), icon: "forward.end.fill", kind: .outlined) { cast.playNow(next.item) }
            } else if !channel, !cast.isLive, browser.hasNextEpisode(after: media) {
                // Série d'un site : le navigateur ouvre la page de l'épisode suivant et y retrouve la vidéo.
                BigButton(text: tr(browser.loadingNext ? "next_episode_loading" : "next_episode"), icon: "forward.end.fill",
                          kind: .outlined, enabled: !browser.loadingNext) { browser.playNextEpisode(after: media) }
            }
            // Direct : de quoi zapper ; sinon la langue et les sous-titres, comme sur Android.
            if channel { ZapSection(media: media).padding(.top, 8) }
            else if !cast.isLive { AudioCard(); SubtitlesCard(media: media) }
        }
    }

    /// « Passer l'intro », la barre d'avancement (ou du direct) et les boutons de lecture.
    @ViewBuilder private func transport(_ media: MediaItem, channel: Bool, compact: Bool) -> some View {
        if !channel && !cast.isLive && !cast.skips.isEmpty { SkipSegmentButton() }
        if channel || cast.isLive { 
            LiveBar(behind: cast.liveBehind, maxBack: cast.maxLiveBack, paused: cast.phase == .paused,
                    active: cast.active || cast.onPhone, onSeek: { cast.seekLive($0) }, onGoLive: { cast.goLive() })
        } else { ProgressBar() }
        Controls(compact: compact)
    }

    var body: some View {
        if cast.ambianceOn {
            AmbiancePlayer()
        } else if cast.slides != nil {
            SlideshowScreen()
        } else if let media = cast.media {
            if cast.onPhone && vClass == .compact {
                // Lecture sur le téléphone, couché : la vidéo en plein écran (l'en-tête et les onglets s'effacent, voir RootView).
                PhoneVideoView(player: cast.phone, caption: cast.caption)
                    .background(Color.black)
                    .ignoresSafeArea()
            } else if cast.onPhone {
                VStack(spacing: 0) {
                    // Sur le téléphone, la vidéo reste en haut pendant qu'on fait défiler le reste.
                    PhoneVideoView(player: cast.phone, caption: cast.caption)
                        .aspectRatio(16 / 9, contentMode: .fit)
                        .clipShape(RoundedRectangle(cornerRadius: Radius.card))
                        .padding(.horizontal, Metrics.edge).padding(.top, 8)
                    ScrollView {
                        VStack(alignment: .leading, spacing: 12) { details(media, wide: false) }
                            .padding(.horizontal, Metrics.edge)
                            .padding(.vertical, 8)
                    }
                    .contentMargins(.bottom, Metrics.tabBarSpace, for: .scrollContent)
                }
            } else {
                // Sur la télé : l'image de ce qui passe, au-dessus des commandes (debout) ou à leur gauche (couché).
                let wide = vClass == .compact
                PlayerLayout(spacing: wide ? 8 : 12) {
                    if isChannel(media) { ChannelHeader(media: media) }
                    else if isFilm(media) { FilmHeader(media: media) } else { TvFrame() }
                } controls: {
                    details(media, wide: wide)
                }
            }
        } else {
            EmptyState(icon: "tv", title: tr("player_empty_title"), text: tr("player_empty_body"))
                .padding(32)
                .padding(.bottom, Metrics.tabBarSpace)
                .frame(maxHeight: .infinity)
        }
    }
}

/// Libellé de l'étape en cours (« En lecture », « Envoi à la télé… »).
@MainActor
func phaseLabel(_ c: CastController) -> String {
    switch c.phase {
    case .loading: tr("phase_loading")
    case .sending: tr("phase_sending")
    case .buffering: tr("phase_buffering")
    case .playing: tr("phase_playing")
    case .paused: tr("phase_paused")
    case .stopped: c.idleShown ? tr("phase_tv_waiting") : tr("phase_stopped")
    case .idle: tr("phase_ready")
    }
}

/// Ligne d'état : barres d'égaliseur, puis « En lecture · Salon ».
struct CastStatusLine: View {
    @EnvironmentObject var cast: CastController
    var color: Color = Palette.muted

    var body: some View {
        HStack(spacing: 8) {
            if cast.active || cast.onPhone { EqualizerBars(active: cast.phase == .playing) }
            else { Circle().fill(Palette.muted).frame(width: 8, height: 8) }
            Text(phaseLabel(cast) + (cast.active && !cast.onPhone ? cast.playingOn.map { " · " + $0 } ?? "" : ""))
                .font(AppFont.labelLarge).foregroundStyle(color).lineLimit(1)
        }
        .accessibilityElement(children: .combine)
    }
}

private extension CastController {
    var busy: Bool { phase == .loading || phase == .sending || phase == .buffering }
}

/// En-tête « film » : grande image, titre, état de la lecture en surimpression.
struct FilmHeader: View {
    @EnvironmentObject var cast: CastController
    let media: MediaItem

    var body: some View {
        // Le cadre fait 16:9 quelle que soit l'image : une affiche verticale est recadrée sur son centre (Android).
        // L'image va en fond d'un cadre vide : dans le ZStack, son « remplir » agrandissait tout le cadre.
        Color.clear
        .aspectRatio(16 / 9, contentMode: .fit)
        .frame(maxWidth: .infinity)
        .background { RemoteImage(url: media.image) }
        .overlay(alignment: .bottomLeading) { ZStack(alignment: .bottomLeading) {
            LinearGradient(stops: [.init(color: .clear, location: 0), .init(color: .black.opacity(0.15), location: 0.45),
                                   .init(color: .black.opacity(0.85), location: 1)], startPoint: .top, endPoint: .bottom)
            VStack(alignment: .leading, spacing: 8) {
                // Le logo du film à la place de son titre, quand on l'a (Android) ; l'épisode reste écrit dessous.
                VStack(alignment: .leading, spacing: 6) {
                    AsyncImage(url: media.logo.flatMap(URL.init(string:))) { phase in
                        if let img = phase.image { img.resizable().scaledToFit().frame(maxWidth: 230, maxHeight: 64, alignment: .leading) }
                        else { Text(media.title).font(AppFont.headlineSmall).displayTracking(24).foregroundStyle(.white).lineLimit(2) }
                    }
                    if media.logo != nil, let s = media.season, let e = media.episode {
                        Text(tr("episode_label", s, e)).font(AppFont.titleMedium).foregroundStyle(.white)
                    }
                }
                .accessibilityElement(children: .ignore)
                .accessibilityLabel(media.title)
                CastStatusLine(color: .white.opacity(0.92))
            }
            .padding(18)
            if cast.busy { ProgressView(value: nil as Double?).progressViewStyle(.linear).tint(Palette.amber).frame(maxHeight: .infinity, alignment: .bottom) }
        } }
        .clipShape(RoundedRectangle(cornerRadius: Radius.hero))
    }
}

/// Cadre par défaut : la télé dans un disque, avec un halo qui respire pendant la lecture.
struct TvFrame: View {
    @EnvironmentObject var cast: CastController

    var body: some View {
        ZStack {
            LinearGradient(colors: [Palette.primaryContainer, Palette.surfaceHighest, Palette.secondaryContainer],
                           startPoint: .topLeading, endPoint: .bottomTrailing)
            VStack(spacing: 12) {
                ZStack {
                    if cast.phase == .playing { CastHalo(size: 300) }
                    Image(systemName: cast.active ? "tv" : "film").font(.system(size: 40))
                        .foregroundStyle(Palette.onPrimaryContainer)
                        .frame(width: 88, height: 88)
                        .background(Palette.onPrimaryContainer.opacity(0.12), in: Circle())
                }
                .frame(width: 88, height: 88)
                CastStatusLine(color: Palette.onPrimaryContainer)
            }
            if cast.busy {
                ProgressView(value: nil as Double?).progressViewStyle(.linear).tint(Palette.amber)
                    .frame(maxHeight: .infinity, alignment: .bottom)
            }
        }
        .aspectRatio(16 / 9, contentMode: .fit)
        .frame(maxWidth: .infinity)
        .clipShape(RoundedRectangle(cornerRadius: Radius.hero))
    }
}

/// Bouton principal tant que rien ne passe : « Lire sur X », « Choisir une télé », ou « Regarder sur le téléphone ».
struct MainButton: View {
    @EnvironmentObject var cast: CastController
    @EnvironmentObject var nav: Nav

    var body: some View {
        if !cast.active && !cast.onPhone {
            if cast.tvs.isEmpty && cast.tvName == nil {
                BigButton(text: tr("phone_watch"), icon: "iphone", enabled: cast.phase != .loading) { cast.toPhone() }
            } else {
                BigButton(text: cast.tvName.map { tr("action_cast_to", $0) } ?? tr("action_cast_pick"), icon: "tv",
                          enabled: cast.phase != .loading) {
                    if cast.tvName == nil { cast.castWhenTvChosen(); nav.showTvs = true } else { cast.cast() }
                }
            }
        }
    }
}

/// Barre d'avancement : curseur, temps écoulé et durée.
struct ProgressBar: View {
    @EnvironmentObject var cast: CastController
    @State private var scrub: Double?

    var body: some View {
        let has = cast.duration > 0
        VStack(spacing: 2) {
            SeekBar(value: Binding(get: { scrub ?? min(cast.position, cast.duration) }, set: { scrub = $0 }), total: cast.duration,
                    enabled: has && (cast.active || cast.onPhone)) {
                if let s = scrub { cast.seek(to: s); scrub = nil }
            }
            HStack {
                Text(clock(scrub ?? cast.position))
                Spacer()
                Text(has ? clock(cast.duration) : (cast.active ? tr("player_live") : ""))
            }
            .font(AppFont.labelMedium.monospacedDigit()).foregroundStyle(Palette.muted)
        }
    }
}

/// Commandes : −10 s, lecture / pause, +10 s, arrêt. Pendant la préparation ou l'envoi : un seul bouton, « Annuler ».
struct Controls: View {
    @EnvironmentObject var cast: CastController
    /// Téléphone couché : le bouton principal un peu plus petit, pour que tout tienne sans défiler.
    var compact = false

    var body: some View {
        if cast.phase == .loading || cast.phase == .sending {
            BigButton(text: tr("action_cancel"), icon: "xmark", kind: .outlined) { cast.cancel() }
                .frame(height: compact ? 64 : 80)
        } else {
            let enabled = cast.selected != nil || cast.onPhone || cast.remotePc != nil
            let live = cast.active || cast.onPhone
            let playing = cast.phase == .playing || cast.phase == .buffering
            // Réparties à parts égales sur toute la largeur (« SpaceEvenly » d'Android).
            HStack(spacing: 0) {
                Spacer(minLength: 0)
                SkipButton(forward: false, enabled: enabled && live) { cast.skip(-10) }
                Spacer()
                Button { cast.togglePause() } label: {
                    Image(systemName: playing ? "pause.fill" : "play.fill").font(.system(size: compact ? 30 : 38, weight: .bold))
                        .foregroundStyle(Palette.onPrimary)
                        .frame(width: compact ? 64 : 80, height: compact ? 64 : 80)
                        .background(Palette.amber, in: Circle())
                }
                .buttonStyle(PressStyle())
                .disabled(!enabled)
                .opacity(enabled ? 1 : 0.38)
                .accessibilityLabel(tr(playing ? "action_pause" : "action_play"))
                Spacer()
                SkipButton(forward: true, enabled: enabled && live) { cast.skip(10) }
                Spacer()
                RoundControl(icon: "stop.fill", label: tr("action_stop"), enabled: enabled && live) { cast.stop() }
                Spacer(minLength: 0)
            }
        }
    }
}

/// Bouton rond secondaire (56).
struct RoundControl: View {
    let icon: String
    let label: String
    var enabled = true
    let action: () -> Void

    var body: some View {
        Button(action: action) {
            Image(systemName: icon).font(.system(size: 24, weight: .semibold))
                .foregroundStyle(Palette.onSecondaryContainer)
                .frame(width: 56, height: 56)
                .background(Palette.secondaryContainer, in: Circle())
        }
        .buttonStyle(PressStyle())
        .disabled(!enabled)
        .opacity(enabled ? 1 : 0.38)
        .accessibilityLabel(label)
    }
}

/// ±10 s, avec le « +10 » qui s'envole et s'additionne quand on appuie plusieurs fois (comme YouTube).
struct SkipButton: View {
    let forward: Bool
    var enabled = true
    let action: () -> Void
    @State private var total = 0
    @State private var shownAt = Date.distantPast

    var body: some View {
        RoundControl(icon: forward ? "goforward.10" : "gobackward.10", label: tr(forward ? "cd_forward10" : "cd_rewind"), enabled: enabled) {
            total = Date().timeIntervalSince(shownAt) < 1 ? total + 10 : 10
            shownAt = Date()
            action()
            let mark = shownAt
            DispatchQueue.main.asyncAfter(deadline: .now() + 1) { if shownAt == mark { withAnimation { total = 0 } } }
        }
        .overlay(alignment: .top) {
            if total > 0 {
                Text(forward ? "+\(total)" : "−\(total)").font(AppFont.labelLarge).foregroundStyle(Palette.amber)
                    .offset(y: -22).transition(.opacity.combined(with: .move(edge: .bottom)))
            }
        }
        .animation(.easeOut(duration: 0.2), value: total)
    }
}

/// « Regarder sur le téléphone » / « Regarder sur la télé » : la vidéo change d'écran au même moment.
struct WatchElsewhereButton: View {
    @EnvironmentObject var cast: CastController
    @EnvironmentObject var nav: Nav

    var body: some View {
        let tvAvailable = cast.selected != nil || !cast.tvs.isEmpty
        if tvAvailable || cast.active {
            BigButton(text: tr(cast.onPhone ? "phone_watch_tv" : "phone_watch"), icon: cast.onPhone ? "tv" : "iphone",
                      kind: .outlined, enabled: cast.phase != .loading && cast.canHandOff) {
                if cast.onPhone {
                    if cast.selected == nil { cast.toTv(); nav.showTvs = true } else { cast.toTv() }
                } else { cast.toPhone() }
            }
        }
    }
}

/// Le lecteur d'Apple, intégré à l'écran (plein écran et image dans l'image compris).
struct PhoneVideoView: UIViewControllerRepresentable {
    let player: AVPlayer
    /// Sous-titre du moment (fichier choisi dans l'appli) : posé sur l'image, en plein écran aussi.
    var caption: String?

    func makeUIViewController(context: Context) -> AVPlayerViewController {
        let vc = AVPlayerViewController()
        vc.player = player
        vc.allowsPictureInPicturePlayback = true
        vc.canStartPictureInPictureAutomaticallyFromInline = true
        vc.videoGravity = .resizeAspect
        if let v = vc.contentOverlayView {
            let l = UILabel()
            l.tag = 77
            l.numberOfLines = 0
            l.textAlignment = .center
            l.textColor = .white
            l.font = .systemFont(ofSize: 17, weight: .semibold)
            l.shadowColor = .black
            l.shadowOffset = CGSize(width: 1, height: 1)
            l.translatesAutoresizingMaskIntoConstraints = false
            v.addSubview(l)
            NSLayoutConstraint.activate([
                l.leadingAnchor.constraint(equalTo: v.leadingAnchor, constant: 16),
                l.trailingAnchor.constraint(equalTo: v.trailingAnchor, constant: -16),
                l.bottomAnchor.constraint(equalTo: v.bottomAnchor, constant: -14),
            ])
        }
        return vc
    }

    func updateUIViewController(_ vc: AVPlayerViewController, context: Context) {
        if vc.player !== player { vc.player = player }
        (vc.contentOverlayView?.viewWithTag(77) as? UILabel)?.text = caption
    }
}

/// Vignette de la vidéo du téléphone quand on quitte l'onglet Lecture : elle continue, un toucher y revient.
struct MiniPlayer: View {
    @EnvironmentObject var cast: CastController
    @EnvironmentObject var nav: Nav

    var body: some View {
        HStack(spacing: 12) {
            VideoPlayer(player: cast.phone).frame(width: 112, height: 63).clipShape(RoundedRectangle(cornerRadius: Radius.tile))
                .allowsHitTesting(false)
            Text(cast.media?.title ?? "").font(AppFont.titleSmall).lineLimit(2)
            Spacer(minLength: 0)
            Button { cast.togglePause() } label: {
                Image(systemName: cast.phase == .playing ? "pause.fill" : "play.fill").font(.system(size: 20))
            }
            .accessibilityLabel(tr(cast.phase == .playing ? "action_pause" : "action_play"))
            Button { cast.stop() } label: { Image(systemName: "xmark").font(.system(size: 18, weight: .semibold)) }
                .accessibilityLabel(tr("action_stop"))
        }
        .foregroundStyle(Palette.onSurface)
        .padding(8)
        .padding(.trailing, 8)
        .background(Palette.surfaceHigh, in: RoundedRectangle(cornerRadius: Radius.card))
        .shadow(color: .black.opacity(0.4), radius: 12, y: 4)
        .padding(.horizontal, Metrics.edge)
        .onTapGesture { nav.tab = .player }
    }
}

/// Diaporama : la photo montrée, le compteur, précédente / suivante, pause, et les vignettes.
struct SlideshowScreen: View {
    @EnvironmentObject var cast: CastController
    @EnvironmentObject var nav: Nav

    var body: some View {
        let paths = cast.slides ?? []
        // La photo à gauche quand le téléphone est couché (PlayerLayout), comme sur Android.
        PlayerLayout {
                ZStack {
                    Palette.surfaceHighest
                    if paths.indices.contains(cast.slideIndex), let img = UIImage(contentsOfFile: paths[cast.slideIndex]) {
                        Image(uiImage: img).resizable().scaledToFit()
                    }
                }
                .aspectRatio(16 / 9, contentMode: .fit)
                .clipShape(RoundedRectangle(cornerRadius: Radius.hero))
        } controls: {
                Text(tr("photos_counter", cast.slideIndex + 1, paths.count)).font(AppFont.titleLarge)
                if cast.selected == nil {
                    BigButton(text: tr("action_cast_pick"), icon: "tv") { nav.showTvs = true }
                } else {
                    Text(cast.slidesPaused ? tr("slideshow_off") : tr("slideshow_on")).font(AppFont.bodyMedium).foregroundStyle(Palette.muted)
                    if let tv = cast.selected { Text(tr("player_on_tv", tv.name)).font(AppFont.labelLarge).foregroundStyle(Palette.teal) }
                }
                HStack {
                    RoundControl(icon: "backward.fill", label: tr("cd_prev_photo")) { cast.showSlide(cast.slideIndex - 1) }
                    Spacer()
                    Button { cast.togglePause() } label: {
                        Image(systemName: cast.slidesPaused ? "play.fill" : "pause.fill").font(.system(size: 34))
                            .foregroundStyle(Palette.onPrimary).frame(width: 80, height: 80).background(Palette.amber, in: Circle())
                    }
                    .buttonStyle(PressStyle())
                    .accessibilityLabel(tr(cast.slidesPaused ? "cd_slideshow_start" : "cd_slideshow_stop"))
                    Spacer()
                    RoundControl(icon: "forward.fill", label: tr("cd_next_photo")) { cast.showSlide(cast.slideIndex + 1) }
                    Spacer()
                    RoundControl(icon: "stop.fill", label: tr("action_stop")) { cast.stop() }
                }
                .padding(.horizontal, 8)
                ScrollView(.horizontal, showsIndicators: false) {
                    LazyHStack(spacing: Metrics.tileGap) {
                        ForEach(Array(paths.enumerated()), id: \.offset) { i, p in
                            Button { cast.showSlide(i) } label: {
                                Thumb(path: p).frame(width: 72, height: 72)
                                    .clipShape(RoundedRectangle(cornerRadius: Radius.tile))
                                    .overlay(RoundedRectangle(cornerRadius: Radius.tile).strokeBorder(Palette.amber, lineWidth: i == cast.slideIndex ? 3 : 0))
                            }
                        }
                    }
                }
        }
    }
}

/// Vignette d'une photo du diaporama (réduite une fois).
private struct Thumb: View {
    let path: String
    @State private var img: UIImage?
    var body: some View {
        ZStack { Palette.surfaceHighest; if let img { Image(uiImage: img).resizable().scaledToFill() } }
            .task(id: path) { img = UIImage(contentsOfFile: path)?.preparingThumbnail(of: CGSize(width: 144, height: 144)) }
    }
}
