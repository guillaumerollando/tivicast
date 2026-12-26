import SwiftUI

// Le direct depuis l'écran Lecture : l'en-tête de la chaîne, la barre « En direct » (retard, « Revenir au direct »),
// et de quoi zapper. Port de `ui/Zap.kt`, `ui/PlayerLive.kt` et `cast/LiveClock.kt` d'Android.

/// Sous l'écran de lecture d'un direct : zapper sans repasser par la liste. Les chaînes proches (même catégorie,
/// dans la même liste), une chaîne au hasard, et toutes les chaînes.
struct ZapSection: View {
    @EnvironmentObject var cast: CastController
    @ObservedObject private var store = IptvStore.shared
    @ObservedObject private var profiles = Profiles.shared
    let media: MediaItem

    var body: some View {
        // Profil enfant : pas d'autres chaînes.
        if !profiles.kid { section }
    }

    @ViewBuilder private var section: some View {
        let pool = store.all ?? []
        let suggestions = suggestionsFor(pool)
        VStack(alignment: .leading, spacing: 10) {
            HStack {
                Text(tr("zap_title")).font(AppFont.titleMedium).accessibilityAddTraits(.isHeader)
                Spacer()
                Button { store.open() } label: {
                    HStack(spacing: 4) {
                        Text(tr(store.lists.isEmpty ? "iptv_title" : "iptv_all_channels"))
                        Image(systemName: "arrow.right").font(.system(size: 13, weight: .semibold))
                    }
                    .font(AppFont.labelLarge)
                }
            }
            if !suggestions.isEmpty {
                // Bord à bord : la rangée déborde de la marge de l'écran, les chaînes défilent jusqu'au bord.
                ScrollView(.horizontal, showsIndicators: false) {
                    LazyHStack(spacing: ChannelTiles.gap) {
                        ForEach(suggestions) { ch in ChannelTile(channel: ch) }
                    }
                    .padding(.horizontal, Metrics.edge)
                }
                .padding(.horizontal, -Metrics.edge)
                BigButton(text: tr("zap_random"), icon: "shuffle", kind: .outlined) {
                    if let ch = pool.filter({ !store.hidden.contains($0.url) && $0.url != media.url }).randomElement() {
                        store.play(ch, cast: cast)
                    }
                }
            }
        }
    }

    private func suggestionsFor(_ pool: [Iptv.Channel]) -> [Iptv.Channel] {
        let ok = pool.filter { !store.hidden.contains($0.url) && $0.url != media.url }
        if ok.isEmpty { return [] }
        var index: [String: Int] = [:]
        for (i, c) in pool.enumerated() where index[c.url] == nil { index[c.url] = i }
        // La chaîne en cours retrouvée par son flux ou son nom.
        let currentKey = Iptv.key(media.title)
        let current = pool.first { $0.url == media.url } ?? pool.first { Iptv.key($0.name) == currentKey }
        // Même catégorie, à partir de la chaîne en cours (comme « chaîne suivante »), sinon les voisines dans la liste.
        let same = current?.group.map { g in ok.filter { $0.group == g } } ?? []
        let base = same.isEmpty ? ok : same
        let start = current.flatMap { index[$0.url] } ?? 0
        let after = base.filter { (index[$0.url] ?? 0) > start } + base.filter { (index[$0.url] ?? 0) <= start }
        // Les chaînes regardées récemment passent devant.
        let recent = Set(store.recents.map(\.url))
        return Array((after.filter { recent.contains($0.url) } + after.filter { !recent.contains($0.url) }).prefix(12))
    }
}

/// En-tête d'une chaîne en direct (écran Lecture, vidéo sur la télé) : à sa couleur, son logo ou son nom en grand,
/// l'état de la lecture. En lecture : un halo respire derrière le logo (sur un fond sombre).
struct ChannelHeader: View {
    @EnvironmentObject var cast: CastController
    @ObservedObject private var store = IptvStore.shared
    let media: MediaItem

    var body: some View {
        let ch = store.channel(for: media)
        let playing = cast.phase == .playing && !cast.onPhone
        let busy = cast.phase == .loading || cast.phase == .sending || cast.phase == .buffering
        ZStack(alignment: .bottomLeading) {
            ChannelArt(name: ch?.name ?? media.title, logo: ch?.logo ?? media.image, streamUrl: media.url, pad: 56,
                       font: AppFont.display(36, relativeTo: .largeTitle), halo: playing)
            // Voile sombre en bas : l'état de la lecture reste lisible sur n'importe quel fond.
            LinearGradient(colors: [.clear, .black.opacity(0.55)], startPoint: .top, endPoint: .bottom)
                .frame(height: 64).frame(maxHeight: .infinity, alignment: .bottom)
                .allowsHitTesting(false)
            CastStatusLine(color: .white.opacity(0.92)).padding(18)
            if busy {
                ProgressView().progressViewStyle(.linear).tint(Palette.amber)
                    .frame(maxHeight: .infinity, alignment: .bottom)
            }
        }
        .frame(maxWidth: .infinity)
        .aspectRatio(16 / 9, contentMode: .fit)
        .clipShape(RoundedRectangle(cornerRadius: Radius.hero))
        .accessibilityElement(children: .combine)
        .accessibilityLabel((ch?.name ?? media.title) + ", " + tr("player_live"))
    }
}

/// Sur le téléphone : la chaîne par son petit logo, et ce qui passe à côté (version réduite de l'en-tête).
struct ChannelRow: View {
    @ObservedObject private var store = IptvStore.shared
    let media: MediaItem

    var body: some View {
        let ch = store.channel(for: media)
        HStack(spacing: 14) {
            ChannelArt(name: ch?.name ?? media.title, logo: ch?.logo ?? media.image, streamUrl: media.url)
                .frame(width: ChannelTiles.width, height: ChannelTiles.width * 10 / 16)
                .clipShape(RoundedRectangle(cornerRadius: ChannelTiles.corner))
                .accessibilityLabel(ch?.name ?? media.title)
            NowNext(media: media)
        }
    }
}

/// Direct : la même barre que pour une vidéo, en rouge. Au direct, elle est pleine ; en pause ou en remontant,
/// le curseur recule dans ce qui a été gardé, et l'on voit le retard (« −1:24 ») et « Revenir au direct ».
/// Sans rien à parcourir ([maxBack] < 5 s), pas de curseur : seulement l'état du direct.
struct LiveBar: View {
    /// Retard sur le direct, en secondes.
    var behind: Double = 0
    /// Ce qu'on peut remonter, en secondes.
    var maxBack: Double = 0
    var paused = false
    /// La vidéo passe (sur la télé ou le téléphone).
    var active = true
    /// Aller à [secondes] de retard.
    var onSeek: ((Double) -> Void)?
    var onGoLive: (() -> Void)?

    @State private var dragging = false
    @State private var dragValue: Double = 0

    var body: some View {
        let seekable = active && maxBack > 5 && onSeek != nil
        let behindD = dragging ? maxBack - dragValue : behind
        let secs = max(0, Int(behindD))
        // Précis à la seconde : dès 1 s de retard (ou en pause), on l'affiche et on propose de revenir au direct.
        let atLive = secs < 1 && !paused
        let delayText = String(format: "−%d:%02d", secs / 60, secs % 60)
        VStack(spacing: 0) {
            if seekable {
                Slider(value: Binding(get: { min(maxBack, max(0, maxBack - behindD)) },
                                      set: { dragging = true; dragValue = $0 }),
                       in: 0...max(maxBack, 1),
                       onEditingChanged: { editing in
                           if !editing { dragging = false; onSeek?(maxBack - dragValue) }
                       })
                    .tint(Palette.live)
                    .accessibilityValue(atLive ? tr("player_live") : delayText)
            }
            HStack {
                HStack(spacing: 6) {
                    Circle().fill(atLive ? Color.white : Palette.muted).frame(width: 7, height: 7)
                    Text(atLive ? tr("player_live").uppercased() : delayText)
                        .font(AppFont.labelMedium).foregroundStyle(atLive ? Color.white : Palette.onSurface)
                        .monospacedDigit()
                }
                .padding(.horizontal, 10).padding(.vertical, 4)
                .background(atLive ? Palette.live : Palette.surfaceHighest, in: Capsule())
                Spacer()
                // Disponible en lecture comme en pause, dès qu'on a du retard.
                if !atLive && active, let onGoLive {
                    Button(action: onGoLive) {
                        HStack(spacing: 4) {
                            Text(tr("live_back"))
                            Image(systemName: "forward.end.fill").font(.system(size: 12))
                        }
                        .font(AppFont.labelLarge)
                    }
                }
            }
            .padding(.top, seekable ? 0 : 4)
        }
    }
}

/// Petit point « à l'antenne » : rouge du direct, qui pulse pendant la lecture ; éteint (gris) sinon.
struct LiveDot: View {
    var active: Bool

    var body: some View {
        let moving = active && !Library.shared.powerSaver
        TimelineView(.animation(paused: !moving)) { tl in
            let t = tl.date.timeIntervalSinceReferenceDate
            // De 1 à 0,35 et retour, en 0,9 s.
            let a = moving ? 0.35 + 0.65 * (0.5 + 0.5 * cos(t * .pi / 0.9)) : 1
            Circle().fill(active ? Palette.live.opacity(a) : Palette.muted).frame(width: 9, height: 9)
        }
        .accessibilityHidden(true)
    }
}

/// Retard sur le direct, compté à l'horloge : celui demandé au départ, plus tout le temps passé sans lecture
/// (pause, chargement). Stable, et juste à la seconde ; le téléphone n'a pas à deviner ce que la télé a en réserve.
/// À tenir par le CastController (voir le rapport de branchement).
final class LiveClock {
    private let lock = NSLock()
    private var base = 0.0
    private var since: Date?
    private var played = 0.0
    private var tick = Date()
    /// La lecture a vraiment démarré (avant : on affiche le retard demandé, sans le faire grandir).
    private var started = false

    func start(behind: Double) {
        lock.lock(); defer { lock.unlock() }
        let n = Date()
        base = behind; since = n; played = 0; tick = n; started = false
    }

    func update(playing: Bool) -> Double {
        lock.lock(); defer { lock.unlock() }
        let n = Date()
        guard since != nil else { return 0 }
        // Le direct se mesure depuis le vrai départ de la lecture : le temps de chargement ne compte pas.
        if !started {
            if playing { started = true; since = n; played = 0 }
            tick = n
            return base
        }
        if playing { played += n.timeIntervalSince(tick) }
        tick = n
        return max(0, base + n.timeIntervalSince(since ?? n) - played)
    }
}
