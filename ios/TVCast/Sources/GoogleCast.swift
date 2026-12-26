import Foundation
import GoogleCast

/// Google Cast (Chromecast, Google TV, télés avec Cast intégré) : découverte par Bonjour (sans autorisation spéciale
/// d'Apple), lecteur multimédia par défaut de Google. Équivalent de `core/src/play/…/cast/CastControl.kt`.
@MainActor
final class GoogleCastControl: NSObject, GCKDiscoveryManagerListener, GCKSessionManagerListener, GCKRemoteMediaClientListener {
    static let shared = GoogleCastControl()

    /// Appareils trouvés (identifiant, nom, modèle).
    var onDevices: (([GCKDevice]) -> Void)?
    /// État de la lecture : (état « PLAYING » / « PAUSED_PLAYBACK » / « STOPPED », position, durée).
    var onStatus: ((String?, Double, Double) -> Void)?
    var onError: ((String) -> Void)?
    /// La session est finie (pas une coupure brève : le téléphone se rebranche alors tout seul).
    var onEnded: (() -> Void)?
    /// Dernier envoi : la vidéo d'avant se dit alors « interrompue », ce n'est pas un arrêt.
    private var loadedAt = Date.distantPast

    private var pending: (() -> Void)?
    private var started = false

    func start() {
        guard !started else { return }
        started = true
        let criteria = GCKDiscoveryCriteria(applicationID: kGCKDefaultMediaReceiverApplicationID)
        let options = GCKCastOptions(discoveryCriteria: criteria)
        options.physicalVolumeButtonsWillControlDeviceVolume = true
        GCKCastContext.setSharedInstanceWith(options)
        GCKLogger.sharedInstance().delegate = nil
        let ctx = GCKCastContext.sharedInstance()
        ctx.discoveryManager.add(self)
        ctx.sessionManager.add(self)
        ctx.discoveryManager.startDiscovery()
    }

    var devices: [GCKDevice] {
        guard started else { return [] }
        let dm = GCKCastContext.sharedInstance().discoveryManager
        return (0..<dm.deviceCount).map { dm.device(at: $0) }
    }

    func device(id: String) -> GCKDevice? {
        guard started else { return nil }
        return GCKCastContext.sharedInstance().discoveryManager.device(withUniqueID: id)
    }

    private var client: GCKRemoteMediaClient? { GCKCastContext.sharedInstance().sessionManager.currentCastSession?.remoteMediaClient }

    /// Ouvre une session sur l'appareil (si besoin), puis lance la vidéo.
    func load(device: GCKDevice, url: String, mime: String, title: String, image: String?, subtitle: String? = nil, live: Bool, start: Double = 0) {
        let info: GCKMediaInformation = {
            let meta = GCKMediaMetadata(metadataType: .movie)
            meta.setString(title, forKey: kGCKMetadataKeyTitle)
            if let image, let u = URL(string: image) { meta.addImage(GCKImage(url: u, width: 480, height: 270)) }
            let b = GCKMediaInformationBuilder(contentURL: URL(string: url)!)
            b.contentType = mime
            b.streamType = live ? .live : .buffered
            b.metadata = meta
            if let subtitle, let track = GCKMediaTrack(identifier: 1, contentIdentifier: subtitle, contentType: "text/vtt", type: .text,
                                                       textSubtype: .subtitles, name: tr("subs_title"), languageCode: nil, customData: nil) {
                b.mediaTracks = [track]
            }
            return b.build()
        }()
        let go = { [weak self] in
            guard let c = self?.client else { return }
            c.add(self!)
            let opts = GCKMediaLoadOptions()
            opts.autoplay = true
            opts.playPosition = start
            if subtitle != nil { opts.activeTrackIDs = [1] }
            self?.loadedAt = Date()
            c.loadMedia(info, with: opts)
        }
        let sm = GCKCastContext.sharedInstance().sessionManager
        if let s = sm.currentCastSession, s.device.deviceID == device.deviceID {
            go()
        } else {
            pending = go
            if sm.hasConnectedCastSession() { sm.endSession() }
            sm.startSession(with: device)
        }
    }

    func play() { client?.play() }
    func pause() { client?.pause() }
    func stop() { client?.stop() }
    func seek(_ seconds: Double) {
        let o = GCKMediaSeekOptions()
        o.interval = seconds
        o.resumeState = .unchanged
        client?.seek(with: o)
    }

    func setVolume(_ v: Int) {
        GCKCastContext.sharedInstance().sessionManager.currentCastSession?.setDeviceVolume(Float(v) / 100)
    }

    var volume: Int {
        Int((GCKCastContext.sharedInstance().sessionManager.currentCastSession?.currentDeviceVolume ?? 0) * 100)
    }

    /// Position actuelle, estimée entre deux nouvelles de l'appareil.
    var position: Double { client?.approximateStreamPosition() ?? 0 }

    // MARK: GCKDiscoveryManagerListener

    nonisolated func didUpdateDeviceList() {
        Task { @MainActor in self.onDevices?(self.devices) }
    }

    // MARK: GCKSessionManagerListener

    nonisolated func sessionManager(_ sessionManager: GCKSessionManager, didStart session: GCKCastSession) {
        Task { @MainActor in
            let p = self.pending
            self.pending = nil
            p?()
        }
    }

    nonisolated func sessionManager(_ sessionManager: GCKSessionManager, didFailToStart session: GCKCastSession, withError error: Error) {
        Task { @MainActor in
            self.pending = nil
            self.onError?(error.localizedDescription)
        }
    }

    nonisolated func sessionManager(_ sessionManager: GCKSessionManager, didEnd session: GCKCastSession, withError error: Error?) {
        Task { @MainActor in
            // On change d'appareil : une autre session s'ouvre.
            if self.pending == nil { self.onEnded?() }
        }
    }

    // MARK: GCKRemoteMediaClientListener

    nonisolated func remoteMediaClient(_ client: GCKRemoteMediaClient, didUpdate mediaStatus: GCKMediaStatus?) {
        let state: String?
        switch mediaStatus?.playerState {
        case .playing?: state = "PLAYING"
        case .paused?: state = "PAUSED_PLAYBACK"
        case .buffering?, .loading?: state = "TRANSITIONING"
        case .idle?: state = mediaStatus?.idleReason == .error ? "ERROR" : "STOPPED"
        default: state = nil
        }
        let pos = mediaStatus?.streamPosition ?? 0
        let dur = mediaStatus?.mediaInformation?.streamDuration ?? 0
        let replaced = mediaStatus?.playerState == .idle && mediaStatus?.idleReason == .interrupted
        Task { @MainActor in
            if replaced, Date().timeIntervalSince(self.loadedAt) < 10 { return }
            self.onStatus?(state, pos, dur.isFinite ? dur : 0)
        }
    }
}
