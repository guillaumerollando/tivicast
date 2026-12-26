import Foundation
import AVFoundation
import MediaPlayer
import UIKit

/// Pendant une diffusion sur la télé, l'iPhone sert souvent la vidéo lui-même (relais : en-têtes du site, HLS recollé,
/// NAS, Ambiance). iOS endort une appli quelques secondes après le verrouillage ou le passage à une autre appli : la
/// télé s'arrêterait. Comme les autres applis de cast, l'appli garde une session audio active (mode « audio » en
/// arrière-plan) tant que la télé lit, et affiche la télécommande « En cours de lecture » sur l'écran verrouillé et dans
/// le Centre de contrôle : l'équivalent de la notification média d'Android (pause, ±10 s, avancer, arrêter).
@MainActor
final class NowPlaying {
    static let shared = NowPlaying()
    private var player: AVAudioPlayer?
    private var volumeWatch: NSKeyValueObservation?
    private var commandsReady = false
    private var interruption: NSObjectProtocol?
    private weak var cast: CastController?

    /// Une diffusion commence (ou continue) : session audio active, télécommande à jour.
    func update(cast: CastController) {
        self.cast = cast
        let casting = cast.active || cast.ambianceOn
        if casting { keepAwake() } else if !cast.onPhone { release() }
        guard casting else {
            if !cast.onPhone { MPNowPlayingInfoCenter.default().nowPlayingInfo = nil }
            return
        }
        setupCommands()
        var info: [String: Any] = [
            MPMediaItemPropertyTitle: cast.ambianceOn ? tr("amb_title") : (cast.media?.title ?? tr("app_name")),
            MPNowPlayingInfoPropertyPlaybackRate: cast.phase == .playing ? 1.0 : 0.0,
        ]
        if let tv = cast.playingOn { info[MPMediaItemPropertyArtist] = tr("player_on_tv", tv) }
        if cast.duration > 0 {
            info[MPMediaItemPropertyPlaybackDuration] = cast.duration
            info[MPNowPlayingInfoPropertyElapsedPlaybackTime] = cast.position
        } else {
            info[MPNowPlayingInfoPropertyIsLiveStream] = true
        }
        if let img = artwork {
            info[MPMediaItemPropertyArtwork] = MPMediaItemArtwork(boundsSize: img.size) { _ in img }
        }
        MPNowPlayingInfoCenter.default().nowPlayingInfo = info
        loadArtwork(cast.media?.image)
    }

    // MARK: Session audio (son muet en boucle tant que la télé lit)

    private func keepAwake() {
        guard player == nil else { return }
        let s = AVAudioSession.sharedInstance()
        try? s.setCategory(.playback, mode: .default, options: [])
        try? s.setActive(true)
        guard let p = try? AVAudioPlayer(data: Self.silence) else { return }
        p.numberOfLoops = -1
        p.volume = 0
        p.play()
        player = p
        watchInterruptions()
        // Les boutons de volume règlent la télé, comme sur Android : on suit le volume du téléphone, sans y toucher.
        volumeWatch = s.observe(\.outputVolume, options: [.old, .new]) { [weak self] _, c in
            guard let a = c.oldValue, let b = c.newValue, a != b else { return }
            let steps = max(1, Int((abs(b - a) * 16).rounded())) * (b > a ? 1 : -1)
            Task { @MainActor in self?.cast?.phoneVolumeMoved(steps: steps) }
        }
        UIApplication.shared.beginReceivingRemoteControlEvents()
    }

    /// Après un appel ou une alarme : iOS a coupé le son muet qui garde l'appli active, la télé perdrait le téléphone.
    func wake() {
        guard let p = player, !p.isPlaying else { return }
        try? AVAudioSession.sharedInstance().setActive(true)
        p.play()
    }

    private func watchInterruptions() {
        guard interruption == nil else { return }
        interruption = NotificationCenter.default.addObserver(forName: AVAudioSession.interruptionNotification, object: nil, queue: .main) { n in
            let raw = n.userInfo?[AVAudioSessionInterruptionTypeKey] as? UInt
            guard raw == AVAudioSession.InterruptionType.ended.rawValue else { return }
            Task { @MainActor in NowPlaying.shared.wake() }
        }
    }

    private func release() {
        guard let p = player else { return }
        volumeWatch?.invalidate()
        volumeWatch = nil
        p.stop()
        player = nil
        try? AVAudioSession.sharedInstance().setActive(false, options: [.notifyOthersOnDeactivation])
    }

    /// Une seconde de silence (WAV 8 kHz mono), fabriquée une fois.
    private static let silence: Data = {
        let rate: UInt32 = 8000, samples = Int(rate)
        var d = Data()
        func u32(_ v: UInt32) { withUnsafeBytes(of: v.littleEndian) { d.append(contentsOf: $0) } }
        func u16(_ v: UInt16) { withUnsafeBytes(of: v.littleEndian) { d.append(contentsOf: $0) } }
        d.append(contentsOf: Array("RIFF".utf8)); u32(UInt32(36 + samples * 2)); d.append(contentsOf: Array("WAVE".utf8))
        d.append(contentsOf: Array("fmt ".utf8)); u32(16); u16(1); u16(1); u32(rate); u32(rate * 2); u16(2); u16(16)
        d.append(contentsOf: Array("data".utf8)); u32(UInt32(samples * 2)); d.append(Data(count: samples * 2))
        return d
    }()

    // MARK: Télécommande de l'écran verrouillé

    private func setupCommands() {
        guard !commandsReady else { return }
        commandsReady = true
        let c = MPRemoteCommandCenter.shared()
        c.togglePlayPauseCommand.addTarget { [weak self] _ in self?.cast?.togglePause(); return .success }
        c.playCommand.addTarget { [weak self] _ in if self?.cast?.phase != .playing { self?.cast?.togglePause() }; return .success }
        c.pauseCommand.addTarget { [weak self] _ in if self?.cast?.phase == .playing { self?.cast?.togglePause() }; return .success }
        c.stopCommand.addTarget { [weak self] _ in
            guard let cast = self?.cast else { return .commandFailed }
            if cast.ambianceOn { AmbianceEngine.shared.stop(cast: cast) } else { cast.stop() }
            return .success
        }
        c.skipForwardCommand.preferredIntervals = [10]
        c.skipBackwardCommand.preferredIntervals = [10]
        c.skipForwardCommand.addTarget { [weak self] _ in self?.cast?.skip(10); return .success }
        c.skipBackwardCommand.addTarget { [weak self] _ in self?.cast?.skip(-10); return .success }
        c.changePlaybackPositionCommand.addTarget { [weak self] e in
            guard let e = e as? MPChangePlaybackPositionCommandEvent else { return .commandFailed }
            self?.cast?.seek(to: e.positionTime)
            return .success
        }
        c.nextTrackCommand.isEnabled = false
        c.previousTrackCommand.isEnabled = false
    }

    // MARK: Image (affiche ou vignette de la vidéo)

    private var artwork: UIImage?
    private var artworkUrl: String?

    private func loadArtwork(_ url: String?) {
        guard url != artworkUrl else { return }
        artworkUrl = url
        artwork = nil
        guard let url, let u = URL(string: url) else { return }
        Task {
            guard let (data, _) = try? await URLSession.shared.data(from: u), let img = UIImage(data: data), artworkUrl == url else { return }
            artwork = img
            if let cast { update(cast: cast) }
        }
    }
}
