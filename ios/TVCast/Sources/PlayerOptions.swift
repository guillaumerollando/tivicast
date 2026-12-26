import SwiftUI
import AVFoundation
import UniformTypeIdentifiers
import TVCastKit

// Les options de l'écran de lecture, comme sur Android (`PlayerOptions.kt`) : langue et sous-titres, avec leur décalage.

/// « 4:30 », ou « 1:04:30 » au-delà d'une heure (comme `Text.clock` d'Android).
func clock(_ sec: Double) -> String {
    let t = sec.isFinite ? max(0, Int(sec)) : 0
    return t >= 3600 ? String(format: "%d:%02d:%02d", t / 3600, t / 60 % 60, t % 60) : String(format: "%d:%02d", t / 60, t % 60)
}

/// Barre d'avancement de Material 3 (celle d'Android) : piste épaisse, poignée verticale, point au bout.
struct SeekBar: View {
    @Binding var value: Double
    let total: Double
    var enabled = true
    let onEnd: () -> Void

    private let track: CGFloat = 16, handle: CGFloat = 4, gap: CGFloat = 6

    var body: some View {
        GeometryReader { g in
            let w = g.size.width
            let x = handle / 2 + (w - handle) * CGFloat(total > 0 ? min(max(value / total, 0), 1) : 0)
            let left = max(0, x - handle / 2 - gap), right = max(0, w - x - handle / 2 - gap)
            ZStack(alignment: .leading) {
                UnevenRoundedRectangle(topLeadingRadius: track / 2, bottomLeadingRadius: track / 2, bottomTrailingRadius: 2, topTrailingRadius: 2)
                    .fill(Palette.amber).frame(width: left, height: track)
                UnevenRoundedRectangle(topLeadingRadius: 2, bottomLeadingRadius: 2, bottomTrailingRadius: track / 2, topTrailingRadius: track / 2)
                    .fill(Palette.secondaryContainer).frame(width: right, height: track)
                    .overlay(alignment: .trailing) {
                        if right > track { Circle().fill(Palette.amber).frame(width: 4, height: 4).padding(.trailing, 6) }
                    }
                    .offset(x: w - right)
                Capsule().fill(Palette.amber).frame(width: handle, height: 44).offset(x: x - handle / 2)
            }
            // À gauche : centrées, les pièces décalées sortaient de l'écran à droite.
            .frame(width: w, height: 44, alignment: .leading)
            .contentShape(Rectangle())
            .gesture(DragGesture(minimumDistance: 0)
                .onChanged { d in value = Double(min(max(d.location.x / max(w, 1), 0), 1)) * total }
                .onEnded { _ in onEnd() })
        }
        .frame(height: 44)
        .allowsHitTesting(enabled)
        .opacity(enabled ? 1 : 0.38)
        .accessibilityElement()
        .accessibilityValue("\(clock(value)) / \(clock(total))")
        .accessibilityAdjustableAction { d in
            guard enabled else { return }
            value = min(max(value + (d == .increment ? 10 : -10), 0), total)
            onEnd()
        }
    }
}

/// Ligne commune des cartes « Langue » et « Sous-titres » : icône, titre, choix en cours.
struct OptionRow: View {
    let icon: String
    let title: String
    let value: String
    var active = false

    var body: some View {
        HStack(spacing: 0) {
            Group {
                if icon == "subtitles" { SubtitlesGlyph() } else { Image(systemName: icon).font(.system(size: 18)) }
            }
            .foregroundStyle(active ? Palette.amber : Palette.muted).frame(width: 22)
            Text(title).font(AppFont.titleSmall).foregroundStyle(Palette.onSurface).padding(.leading, 10)
            Text(value).font(AppFont.bodyMedium).foregroundStyle(Palette.muted).lineLimit(1).padding(.leading, 8)
            Spacer(minLength: 0)
        }
        .padding(.leading, 16).padding(.trailing, 16)
        .frame(minHeight: 52)
        .contentShape(Rectangle())
    }
}

/// Les pistes contenues dans la vidéo lue sur le téléphone (son et sous-titres), choisies dans le lecteur d'Apple.
@MainActor
private func phoneTracks(_ item: AVPlayerItem?, _ kind: AVMediaCharacteristic) async -> AVMediaSelectionGroup? {
    guard let item else { return nil }
    return try? await item.asset.loadMediaSelectionGroup(for: kind)
}

/// Langue (piste son) d'une vidéo lue sur le téléphone, quand elle en propose plusieurs.
struct AudioCard: View {
    @EnvironmentObject var cast: CastController
    @State private var group: AVMediaSelectionGroup?
    @State private var chosen: AVMediaSelectionOption?

    var body: some View {
        Group {
            if !cast.onPhone, cast.active, cast.audioTracks.count > 1 {
                // Sur la télé (Google Cast) : les voix de la liste HLS ; la vidéo reprend au même endroit.
                Menu {
                    ForEach(Array(cast.audioTracks.enumerated()), id: \.offset) { i, t in
                        Button { cast.selectAudio(i) } label: {
                            if i == cast.audioIndex { Label(Self.nice(t.name), systemImage: "checkmark") } else { Text(Self.nice(t.name)) }
                        }
                    }
                } label: {
                    OptionRow(icon: "character.bubble", title: tr("audio_language"),
                              value: cast.audioTracks.indices.contains(cast.audioIndex) ? Self.nice(cast.audioTracks[cast.audioIndex].name) : "",
                              active: true)
                }
                .background(Palette.surfaceLow, in: RoundedRectangle(cornerRadius: Radius.panel))
            } else if cast.onPhone, let group, group.options.count > 1 {
                Menu {
                    ForEach(group.options, id: \.self) { o in
                        Button {
                            cast.phone.currentItem?.select(o, in: group)
                            chosen = o
                        } label: {
                            if o == chosen { Label(o.displayName, systemImage: "checkmark") } else { Text(o.displayName) }
                        }
                    }
                } label: {
                    OptionRow(icon: "character.bubble", title: tr("audio_language"), value: chosen?.displayName ?? "", active: true)
                }
                .background(Palette.surfaceLow, in: RoundedRectangle(cornerRadius: Radius.panel))
            }
        }
        .task(id: "\(cast.onPhone) \(cast.media?.url ?? "") \(cast.duration > 0)") {
            group = cast.onPhone ? await phoneTracks(cast.phone.currentItem, .audible) : nil
            if let group { chosen = cast.phone.currentItem?.currentMediaSelection.selectedMediaOption(in: group) }
        }
    }
}

extension AudioCard {
    /// « vf » → « Vf » : la première lettre en capitale, comme Android.
    static func nice(_ s: String) -> String { s.prefix(1).uppercased() + s.dropFirst() }
}

/// « Passer l'intro », « Passer le récap », « Passer le générique » (ou « Épisode suivant » pendant le générique de fin,
/// quand on le connaît) : visible seulement pendant le passage, sur le téléphone comme pour la télé (`SkipSegment.kt`).
struct SkipSegmentButton: View {
    @EnvironmentObject var cast: CastController

    var body: some View {
        let url = cast.media?.url ?? ""
        let onDisk: Bool = LanStore.shared.nextMedia(after: url) != nil
        let onSite: Bool = BrowserModel.shared?.hasNextEpisode(after: cast.media) ?? false
        let hasNext: Bool = onDisk || onSite
        let seg = (cast.active || cast.onPhone)
            ? Skips.current(cast.skips, position: cast.position, duration: cast.duration, live: cast.isLive, hasNext: hasNext) : nil
        HStack {
            Spacer()
            if let seg {
                let toNext: Bool = seg.kind == .credits && hasNext
                let key: String = toNext ? "next_episode" : Self.key(seg.kind)
                let icon: String = toNext ? "forward.end.fill" : "forward.fill"
                Button { cast.skipSegment(seg) } label: {
                    Label(tr(key), systemImage: icon)
                        .font(AppFont.labelLarge).foregroundStyle(Palette.onPrimary)
                        .padding(.horizontal, 20).frame(minHeight: 44)
                        .background(Palette.amber, in: RoundedRectangle(cornerRadius: Radius.row))
                }
                .buttonStyle(PressStyle())
                .transition(.opacity.combined(with: .move(edge: .trailing)))
            }
        }
        .animation(.easeOut(duration: 0.2), value: seg)
    }

    static func key(_ k: Skips.Kind) -> String {
        switch k {
        case .intro: return "skip_intro"
        case .recap: return "skip_recap"
        case .credits: return "skip_credits"
        }
    }
}

/// Sous-titres : une ligne « Sous-titres · Français ». Un appui ouvre la liste (Aucun, les pistes, ajouter un fichier) ;
/// sous-titre choisi : le bouton « Décalage » déplie le réglage.
struct SubtitlesCard: View {
    @EnvironmentObject var cast: CastController
    let media: MediaItem
    @State private var expanded = false
    @State private var pick = false
    @State private var group: AVMediaSelectionGroup?
    @State private var inside: AVMediaSelectionOption?

    var body: some View {
        // Sur le téléphone, les sous-titres intégrés à la vidéo se choisissent ici.
        let embedded = cast.onPhone && media.subs.isEmpty ? group.flatMap { $0.options.isEmpty ? nil : $0 } : nil
        VStack(alignment: .leading, spacing: 0) {
            HStack(spacing: 0) {
                Menu {
                    if let embedded {
                        choice(tr("subs_none"), on: inside == nil) { cast.phone.currentItem?.select(nil, in: embedded); inside = nil }
                        ForEach(embedded.options, id: \.self) { o in
                            choice(o.displayName, on: o == inside) { cast.phone.currentItem?.select(o, in: embedded); inside = o }
                        }
                    } else {
                        choice(tr("subs_none"), on: media.sub == nil) { expanded = false; cast.selectSubtitle(-1) }
                        ForEach(Array(media.subs.enumerated()), id: \.offset) { i, s in
                            choice(s.name, on: i == media.subIndex) { cast.selectSubtitle(i) }
                        }
                    }
                    Divider()
                    Button { pick = true } label: { Label(tr("subs_add"), systemImage: "plus") }
                } label: {
                    OptionRow(icon: "subtitles", title: tr("subs_title"),
                              value: embedded != nil ? inside?.displayName ?? tr("subs_none") : media.sub?.name ?? tr("subs_none"),
                              active: media.sub != nil || (embedded != nil && inside != nil))
                }
                if media.sub != nil {
                    Button { withAnimation { expanded.toggle() } } label: {
                        Text(media.subDelay != 0 ? String(format: "%+.1f s", locale: .current, media.subDelay) : tr("subs_delay"))
                            .font(AppFont.labelLarge).foregroundStyle(Palette.amber).padding(.horizontal, 16).frame(minHeight: 44)
                    }
                }
            }
            if expanded && media.sub != nil { delay.padding(.horizontal, 16).padding(.bottom, 14) }
        }
        .background(Palette.surfaceLow, in: RoundedRectangle(cornerRadius: Radius.panel))
        .fileImporter(isPresented: $pick, allowedContentTypes: [.item]) { r in
            if case .success(let u) = r { cast.addSubtitle(u) }
        }
        .task(id: "\(cast.onPhone) \(media.url) \(cast.duration > 0)") {
            group = cast.onPhone ? await phoneTracks(cast.phone.currentItem, .legible) : nil
            if let group { inside = cast.phone.currentItem?.currentMediaSelection.selectedMediaOption(in: group) }
        }
    }

    @ViewBuilder private func choice(_ name: String, on: Bool, _ act: @escaping () -> Void) -> some View {
        Button(action: act) { if on { Label(name, systemImage: "checkmark") } else { Text(name) } }
    }

    /// Décalage : − les avance, + les retarde, par pas d'une demi-seconde.
    private var delay: some View {
        VStack(alignment: .leading, spacing: 6) {
            HStack(spacing: 0) {
                Text(tr("subs_delay")).font(AppFont.titleSmall).foregroundStyle(Palette.onSurface)
                Spacer()
                step("minus", tr("cd_subs_earlier")) { cast.shiftSubtitles(-0.5) }
                Text(String(format: "%+.1f s", locale: .current, media.subDelay)).font(AppFont.titleMedium.monospacedDigit())
                    .foregroundStyle(Palette.onSurface).frame(width: 76)
                step("plus", tr("cd_subs_later")) { cast.shiftSubtitles(0.5) }
            }
            Text(tr("ios_subs_delay_hint")).font(AppFont.bodyMedium).foregroundStyle(Palette.muted)
            if media.subDelay != 0 {
                Button(tr("subs_delay_reset")) { cast.shiftSubtitles(-media.subDelay) }.font(AppFont.labelLarge).foregroundStyle(Palette.amber)
            }
            Text(tr("subs_note")).font(AppFont.bodySmall).foregroundStyle(Palette.muted)
        }
    }

    private func step(_ icon: String, _ label: String, _ act: @escaping () -> Void) -> some View {
        Button(action: act) {
            Image(systemName: icon).font(.system(size: 18, weight: .semibold)).foregroundStyle(Palette.onSecondaryContainer)
                .frame(width: 44, height: 44).background(Palette.secondaryContainer, in: Circle())
        }
        .buttonStyle(PressStyle()).accessibilityLabel(label)
    }
}

/// L'icône « Sous-titres » d'Android : un écran plein, deux lignes de texte en creux.
struct SubtitlesGlyph: View {
    var body: some View {
        RoundedRectangle(cornerRadius: 2.5).frame(width: 20, height: 16)
            .overlay(alignment: .bottom) {
                VStack(spacing: 2) {
                    HStack(spacing: 2) { Capsule().frame(width: 4, height: 2); Capsule().frame(width: 8, height: 2) }
                    HStack(spacing: 2) { Capsule().frame(width: 8, height: 2); Capsule().frame(width: 4, height: 2) }
                }
                .foregroundStyle(Palette.surfaceLow).padding(.bottom, 3)
            }
            .accessibilityHidden(true)
    }
}

/// L'icône « Cast » d'Android (onglet Lecture) ; écran plein quand une vidéo passe sur la télé.
struct CastGlyph: View {
    var connected = false
    var size: CGFloat = 24

    var body: some View {
        Canvas { ctx, s in
            let k = s.width / 24
            ctx.scaleBy(x: k, y: k)
            let line = StrokeStyle(lineWidth: 2, lineCap: .round, lineJoin: .round)
            let shade = GraphicsContext.Shading.style(.foreground)
            var frame = Path()
            frame.move(to: CGPoint(x: 2, y: 7))
            frame.addLine(to: CGPoint(x: 2, y: 5))
            frame.addQuadCurve(to: CGPoint(x: 3, y: 4), control: CGPoint(x: 2, y: 4))
            frame.addLine(to: CGPoint(x: 21, y: 4))
            frame.addQuadCurve(to: CGPoint(x: 22, y: 5), control: CGPoint(x: 22, y: 4))
            frame.addLine(to: CGPoint(x: 22, y: 19))
            frame.addQuadCurve(to: CGPoint(x: 21, y: 20), control: CGPoint(x: 22, y: 20))
            frame.addLine(to: CGPoint(x: 15, y: 20))
            ctx.stroke(frame, with: shade, style: line)
            let o = CGPoint(x: 1, y: 21)
            for r in [6.0, 10.0] {
                var a = Path()
                a.addArc(center: o, radius: r, startAngle: .degrees(-84), endAngle: .degrees(-6), clockwise: false)
                ctx.stroke(a, with: shade, style: line)
            }
            var dot = Path()
            dot.move(to: o)
            dot.addArc(center: o, radius: 3, startAngle: .degrees(-90), endAngle: .degrees(0), clockwise: false)
            dot.closeSubpath()
            ctx.fill(dot, with: shade)
            if connected {
                var p = Path()
                p.move(to: CGPoint(x: 5, y: 7))
                p.addLine(to: CGPoint(x: 19, y: 7))
                p.addLine(to: CGPoint(x: 19, y: 17))
                p.addArc(center: o, radius: 13.2, startAngle: .degrees(-17.6), endAngle: .degrees(-72.4), clockwise: true)
                p.closeSubpath()
                ctx.fill(p, with: shade)
            }
        }
        .frame(width: size, height: size)
        .accessibilityHidden(true)
    }
}
