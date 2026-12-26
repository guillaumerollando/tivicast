import SwiftUI
import AVFoundation
import TVCastKit

/// Écouter une radio sur le téléphone avant de la choisir (comme `RadioPreview` d'Android) : une seule à la fois,
/// arrêtée en fermant la fenêtre.
@MainActor
final class RadioPreview: ObservableObject {
    static let shared = RadioPreview()

    /// Ce qu'on écoute (adresse d'une radio, ou « style:… »), et ce qui se connecte.
    @Published private(set) var playing: String?
    @Published private(set) var loading: String?
    /// La dernière radio demandée ne se laisse pas écouter.
    @Published var failed = false

    private var player: AVPlayer?
    private var task: Task<Void, Never>?

    static func key(_ m: AmbMood) -> String { "style:" + m.rawValue }

    /// Écoute [url], ou l'arrête si c'est déjà elle.
    func toggle(_ url: String) { toggle(key: url, urls: [url]) }

    /// Écoute un style : la première de ses radios qui envoie vraiment du son.
    func toggle(_ m: AmbMood) { toggle(key: Self.key(m), urls: m.picks.map(\.url)) }

    private func toggle(key: String, urls: [String]) {
        if playing == key || loading == key { stop(); return }
        stop()
        failed = false
        loading = key
        task = Task { [weak self] in
            for u in urls {
                guard let self, !Task.isCancelled else { return }
                let ok = await self.listen(u)
                if Task.isCancelled { return }
                if ok { self.playing = key; self.loading = nil; return }
                self.release()
            }
            guard let self, !Task.isCancelled else { return }
            self.stop()
            self.failed = true
        }
    }

    /// Lance la lecture ; vrai dès qu'elle joue, faux après 15 s sans son.
    private func listen(_ url: String) async -> Bool {
        guard let u = URL(string: url) else { return false }
        let s = AVAudioSession.sharedInstance()
        try? s.setCategory(.playback, mode: .default, options: [])
        try? s.setActive(true)
        let p = AVPlayer(url: u)
        player = p
        p.play()
        for _ in 0..<75 {
            try? await Task.sleep(nanoseconds: 200_000_000)
            if Task.isCancelled { return false }
            if p.currentItem?.status == .failed { return false }
            if p.timeControlStatus == .playing { return true }
        }
        return false
    }

    private func release() {
        player?.pause()
        player = nil
    }

    func stop() {
        task?.cancel()
        task = nil
        let used = player != nil
        release()
        playing = nil
        loading = nil
        // La session audio sert aussi à la diffusion et à la lecture sur le téléphone : on ne la rend que si rien ne passe.
        let cast = CastController.shared
        let busy = cast.map { $0.active || $0.ambianceOn || $0.onPhone } ?? false
        if used && !busy { try? AVAudioSession.sharedInstance().setActive(false, options: [.notifyOthersOnDeactivation]) }
    }
}

/// ▶ / ■ d'une radio (un cercle qui tourne pendant la connexion).
struct PreviewButton: View {
    let url: String
    @ObservedObject private var preview = RadioPreview.shared

    init(url: String) { self.url = url }

    var body: some View {
        let on = preview.playing == url
        Button { preview.toggle(url) } label: {
            Group {
                if preview.loading == url { ProgressView() }
                else { Image(systemName: on ? "stop.fill" : "play.fill").foregroundStyle(on ? Palette.amber : Palette.onSurface) }
            }
            .frame(width: 40, height: 40)
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .accessibilityLabel(tr(on ? "amb_preview_stop" : "amb_preview"))
    }
}

/// Écouter le style choisi (une de ses radios) sur le téléphone : ▶ / ■, avec son nom.
struct StylePreviewButton: View {
    let mood: AmbMood
    @ObservedObject private var preview = RadioPreview.shared

    init(mood: AmbMood) { self.mood = mood }

    var body: some View {
        let key = RadioPreview.key(mood)
        let on = preview.playing == key
        Button { preview.toggle(mood) } label: {
            HStack(spacing: 6) {
                if preview.loading == key { ProgressView().controlSize(.small) }
                else { Image(systemName: on ? "stop.fill" : "play.fill").font(.system(size: 13, weight: .semibold)) }
                Text(on ? tr("amb_preview_stop") : tr("amb_preview_style", mood.label)).font(AppFont.labelLarge).lineLimit(1)
            }
            .foregroundStyle(Palette.amber)
            .frame(minHeight: 40)
        }
        .buttonStyle(.plain)
    }
}

/// « Cette radio ne répond pas… », sous les boutons d'écoute.
struct PreviewFailedNote: View {
    @ObservedObject private var preview = RadioPreview.shared
    var body: some View {
        if preview.failed { Text(tr("amb_preview_failed")).font(AppFont.bodySmall).foregroundStyle(Palette.error) }
    }
}
