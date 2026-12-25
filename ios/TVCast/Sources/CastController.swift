import Foundation
import SwiftUI
import AVFoundation
import TVCastKit
import GoogleCast

/// Une télé du Wi-Fi : lecteur DLNA, ou appareil Google Cast.
struct TvTarget: Identifiable, Hashable, Codable {
    enum Kind: String, Codable { case dlna, cast }
    var id: String
    var name: String
    var kind: Kind
    var manufacturer: String?
    var model: String?
    var awake: Bool = true
    var renderer: Renderer?

    init(_ r: Renderer) {
        id = r.udn; name = r.name; kind = .dlna; manufacturer = r.manufacturer; model = r.model; awake = r.awake; renderer = r
    }

    init(cast d: GCKDevice) {
        id = d.deviceID; name = d.friendlyName ?? d.modelName ?? "Chromecast"; kind = .cast; model = d.modelName
    }

    var host: String? { renderer?.host }
}

/// Des sous-titres proposés pour la vidéo (piste de la page, ou fichier ajouté).
struct SubTrack: Equatable {
    var uri: String
    var name: String
}

/// Ce qu'on regarde : une vidéo d'un site, un lien, un fichier du téléphone (équivalent de `Media` d'Android).
struct MediaItem: Equatable {
    var url: String
    var title: String
    var headers: [String: String] = [:]
    var image: String?
    /// Logo du titre (remplace le titre sur l'image), saison et épisode.
    var logo: String?
    var season: Int?
    var episode: Int?
    /// Sous-titres proposés, celui choisi (−1 : aucun) et son décalage en secondes.
    var subs: [SubTrack] = []
    var subIndex = -1
    var subDelay: Double = 0
    /// Fichier du téléphone (photothèque, Fichiers) : servi par le relais.
    var filePath: String?
    var mime: String?
    /// Page d'où vient la vidéo (pour le nom du site).
    var pageUrl: String?
    var startAt: Double = 0

    var host: String? {
        if filePath != nil { return nil }
        let h = Bookmark.host(pageUrl ?? url)
        return h.isEmpty ? nil : h
    }
    var isFile: Bool { filePath != nil }
    var sub: SubTrack? { subs.indices.contains(subIndex) ? subs[subIndex] : nil }
}

/// État de la lecture, avec les mêmes étapes qu'Android (`Phase`).
enum Phase { case idle, loading, sending, buffering, playing, paused, stopped }

/// Une lecture du PC relié que ce téléphone peut rejoindre : [id] la distingue d'une autre (une fois écartée, plus proposée).
struct PcOffer: Equatable {
    let pc: String
    let id: String
    let tv: String
    let media: MediaItem
    let handOff: Bool
    static func == (a: PcOffer, b: PcOffer) -> Bool { a.id == b.id && a.media.title == b.media.title }
}

/// Le chef d'orchestre côté iPhone : télés trouvées, télé choisie, vidéo ouverte, lecture sur la télé ou le téléphone.
/// Équivalent de `cast/TvCast.kt` d'Android : mêmes règles pour choisir la télé et pour le premier envoi.
@MainActor
final class CastController: ObservableObject {
    /// Télés trouvées (allumées ou non) ; [tvs] ne garde que celles à montrer.
    @Published private var found: [TvTarget] = []
    @Published var searching = false
    @Published var selected: TvTarget?
    @Published var media: MediaItem? { didSet { nowPlaying() } }
    @Published var phase: Phase = .idle { didSet { if phase != oldValue { nowPlaying() } } }
    /// Une vidéo passe sur la télé.
    @Published var active = false { didSet { if active != oldValue { nowPlaying() } } }
    /// La vidéo se lit sur ce téléphone.
    @Published var onPhone = false
    @Published var position: Double = 0
    @Published var duration: Double = 0 { didSet { if duration != oldValue { nowPlaying() } } }
    @Published var volume: Int = 0
    /// Le volume de la télé a été lu (sinon on ne le règle pas à l'aveugle).
    private var volumeKnown = false
    /// Sous-titre à afficher sur la vidéo du téléphone.
    @Published var caption: String?
    private var cues: [Subtitles.Cue] = []
    private var captionObserver: Any?
    private var subCache: (uri: String, srt: Data)?
    private var subJob: Task<Void, Never>?
    @Published var error: String?
    /// Diaporama : photos (chemins JPEG), photo montrée, pause.
    @Published var slides: [String]?
    @Published var slideIndex = 0
    @Published var slidesPaused = false
    /// Direct (liste HLS sans fin) : retard sur le direct, en secondes (pause, chargement).
    @Published var liveBehind: Double = 0
    private(set) var isLive = false
    private let liveClock = LiveClock()
    /// L'ambiance passe sur la télé (écran Lecture de l'ambiance).
    @Published var ambianceOn = false { didSet { if ambianceOn != oldValue { nowPlaying() } } }

    /// Lecteur du téléphone (quand on regarde ici).
    let phone = AVPlayer()

    /// La télé a été choisie à la main dans cette session : les envois suivants partent directement dessus.
    private var tvChosen = false
    /// « Choisir une télé » touché depuis l'écran de lecture : la vidéo part dès qu'une télé est choisie.
    private var castWhenChosen = false
    /// Vidéo ouverte pendant la recherche, sans télé : elle partira sur le téléphone à la fin de la recherche.
    private var pendingAuto = false
    private var poll: Task<Void, Never>?
    private var watch: Task<Void, Never>?
    private var phoneObserver: Any?
    /// Flux HLS recollé en cours (DLNA) : la télé ne peut pas s'y déplacer, on relance le flux au bon endroit.
    private var hls: (url: String, title: String, mime: String)?
    private var offset: Double = 0
    private let store = UserDefaults.standard
    private let gcast = GoogleCastControl.shared
    /// Dernière télé utilisée (choisie d'office si elle est allumée).
    private var lastTvId: String? { didSet { store.set(lastTvId, forKey: "last_tv") } }
    /// Adresses de description déjà vues (vérifiées tout de suite à la recherche suivante).
    private var knownLocations: [String] { didSet { store.set(knownLocations, forKey: "known_tvs") } }
    /// Télés reconnues à leur service Google Cast (allumées ou éteintes : revérifiées toutes les 15 s).
    private var castHosts: Set<String> { didSet { store.set(Array(castHosts), forKey: "cast_hosts") } }

    /// Le contrôleur de l'appli (un seul) : la liaison avec le PC lui passe ce que le PC diffuse.
    private(set) static weak var shared: CastController?

    init() {
        lastTvId = store.string(forKey: "last_tv")
        knownLocations = store.stringArray(forKey: "known_tvs") ?? []
        castHosts = Set(store.stringArray(forKey: "cast_hosts") ?? [])
        // Ancienne version (build 1) : la télé choisie était gardée entière.
        if lastTvId == nil, let data = store.data(forKey: "selected_tv2"), let t = try? JSONDecoder().decode(TvTarget.self, from: data) {
            lastTvId = t.id
            if let loc = t.renderer?.location, !loc.isEmpty { knownLocations = [loc] }
        }
        try? RelayServer.shared.start()
        gcast.onDevices = { [weak self] devices in
            guard let self else { return }
            for d in devices { self.add(TvTarget(cast: d)) }
            self.autoSelect()
        }
        gcast.onStatus = { [weak self] state, pos, dur in
            guard let self, self.selected?.kind == .cast, self.active, self.slides == nil else { return }
            // Liaison coupée un instant : aucune nouvelle de la télé, qui lit toujours. On garde la dernière position.
            guard let state else { return }
            self.applyTransport(state == "ERROR" ? "STOPPED" : state)
            if state == "ERROR" { self.error = tr("err_cast_format") }
            self.position = pos
            if dur > 0 { self.duration = dur }
        }
        gcast.onError = { [weak self] e in self?.error = tr("err_generic", e) }
        gcast.start()
        phoneObserver = phone.addPeriodicTimeObserver(forInterval: CMTime(seconds: 0.5, preferredTimescale: 600), queue: .main) { [weak self] t in
            MainActor.assumeIsolated {
                guard let self, self.onPhone else { return }
                self.position = t.seconds
                if let d = self.phone.currentItem?.duration.seconds, d.isFinite, d > 0 { self.duration = d }
                self.phase = self.phone.timeControlStatus == .playing ? .playing
                    : self.phone.timeControlStatus == .waitingToPlayAtSpecifiedRate ? .buffering : .paused
                self.saveProgress()
            }
        }
        captionObserver = phone.addPeriodicTimeObserver(forInterval: CMTime(seconds: 0.2, preferredTimescale: 600), queue: .main) { [weak self] t in
            MainActor.assumeIsolated {
                guard let self, self.onPhone, !self.cues.isEmpty || self.caption != nil else { return }
                let now = Int((t.seconds - (self.media?.subDelay ?? 0)) * 1000)
                let c = self.cues.first { $0.start <= now && now < $0.end }?.text
                if c != self.caption { self.caption = c }
            }
        }
        search()
        startWatching()
        Self.shared = self
    }

    // MARK: - Sous-titres (mêmes règles que `TvCast.kt`)

    /// Choisit des sous-titres (−1 : aucun). La télé relit la vidéo avec, là où elle en était.
    func selectSubtitle(_ i: Int) {
        guard media != nil else { return }
        media?.subIndex = i
        applySubtitle(after: 0)
    }

    /// Décale les sous-titres ; les appuis rapprochés sont regroupés (la télé ne relit qu'une fois).
    func shiftSubtitles(_ delta: Double) {
        guard let d = media?.subDelay else { return }
        media?.subDelay = min(max(((d + delta) * 10).rounded() / 10, -60), 60)
        applySubtitle(after: 1.3)
    }

    /// Ajoute un fichier de sous-titres du téléphone et le choisit.
    func addSubtitle(_ u: URL) {
        let access = u.startAccessingSecurityScopedResource()
        defer { if access { u.stopAccessingSecurityScopedResource() } }
        let copy = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString + "." + u.pathExtension)
        guard media != nil, (try? FileManager.default.copyItem(at: u, to: copy)) != nil else { return }
        media?.subs.append(SubTrack(uri: copy.absoluteString, name: u.deletingPathExtension().lastPathComponent))
        selectSubtitle((media?.subs.count ?? 0) - 1)
    }

    private func applySubtitle(after wait: Double) {
        subJob?.cancel()
        // Sur le téléphone, le décalage s'applique tout de suite à l'affichage.
        if onPhone { loadCues(); return }
        guard active else { return }
        subJob = Task {
            if wait > 0 { try? await Task.sleep(for: .seconds(wait)) }
            guard !Task.isCancelled, active, let m = media else { return }
            let at = position
            media?.startAt = at
            cast()
            media?.startAt = m.startAt
            position = at
        }
    }

    /// Les sous-titres choisis, en SRT (gardés : changer le décalage ne les retélécharge pas).
    private func srt(_ m: MediaItem) async -> Data? {
        guard let s = m.sub else { return nil }
        if let c = subCache, c.uri == s.uri { return c.srt }
        let raw: Data?
        if s.uri.hasPrefix("file:") { raw = URL(string: s.uri).flatMap { try? Data(contentsOf: $0) } }
        else { raw = try? await Http.fetch(s.uri, headers: m.headers, timeout: 10).body }
        guard let raw else { return nil }
        let out = Subtitles.toSrt(raw)
        subCache = (s.uri, out)
        return out
    }

    /// Adresse des sous-titres pour la télé, décalés ([from] : seconde où commence un flux recollé).
    private func subtitleUrl(_ m: MediaItem, from: Double = 0, vtt: Bool = false) async -> String? {
        guard let s = await srt(m) else { return nil }
        let data = Subtitles.shift(s, ms: Int((m.subDelay - from) * 1000))
        let relay = RelayServer.shared
        return relay.baseUrl() + (vtt ? relay.registerBytes(Subtitles.srtToVtt(data), mime: "text/vtt", ext: "vtt")
                                      : relay.registerBytes(data, mime: "text/srt", ext: "srt"))
    }

    private func loadCues() {
        cues = []
        caption = nil
        guard let m = media, m.sub != nil else { return }
        Task {
            guard let s = await srt(m), media?.sub == m.sub else { return }
            cues = Subtitles.cues(s)
        }
    }

    /// L'image large et le logo du film, cherchés d'après son titre (réglage « Affiches des films »).
    func enrich(title: String, url: String) async {
        let i = await Catalog.info(title, asSeries: false)
        guard media?.url == url else { return }
        if let b = i.backdrop { media?.image = b }
        if let l = i.logo { media?.logo = l }
    }

    /// Boutons de volume du téléphone pendant la diffusion : ils règlent la télé (Google Cast s'en charge lui-même).
    func phoneVolumeMoved(steps: Int) {
        guard active, !onPhone, !onLinked, remotePc == nil, steps != 0, let tv = selected, tv.kind == .dlna, let r = tv.renderer else { return }
        if volumeKnown { changeVolume(by: steps * 2); return }
        Task {
            guard let v = try? await Dlna.volume(r) else { return }
            volume = v
            volumeKnown = true
            changeVolume(by: steps * 2)
        }
    }

    /// Télécommande de l'écran verrouillé et maintien en éveil pendant la diffusion (voir NowPlaying).
    private func nowPlaying() { NowPlaying.shared.update(cast: self) }

    // MARK: - Télés

    /// Télés à montrer : les allumées, et celle où la vidéo passe (elle répond, par définition).
    var tvs: [TvTarget] {
        found.filter { $0.awake || ($0.id == selected?.id && active) }
            .sorted { $0.name.localizedCaseInsensitiveCompare($1.name) == .orderedAscending }
    }

    func search() {
        guard !searching else { return }
        searching = true
        for d in gcast.devices { add(TvTarget(cast: d)) }
        let known = Array(Set(knownLocations + found.compactMap { $0.renderer?.location }.filter { !$0.isEmpty }))
        // Une télé déjà vue allumée le reste le temps de la revérifier (pas de clignotement pendant la recherche).
        let before = Set(found.filter(\.awake).map(\.id))
        Task {
            await Discovery.discover(known: known, timeout: 5, multicast: true) { r in
                Task { @MainActor in
                    var t = TvTarget(r)
                    if !t.awake && before.contains(t.id) { t.awake = true }
                    self.add(t)
                    if !self.knownLocations.contains(r.location) && !r.location.isEmpty { self.knownLocations.append(r.location) }
                    // Trouvée sans répondre à la recherche (Philips Titan OS…) : on vérifie si elle est allumée.
                    if !r.awake { self.checkAwake(r) }
                    self.autoSelect()
                }
            }
            searching = false
            autoSelect()
            // Vidéo ouverte sans télé allumée en vue : elle se lit sur le téléphone, tout de suite.
            if pendingAuto {
                pendingAuto = false
                if selected == nil, media != nil, !active, !onPhone { toPhone() }
            }
        }
    }

    private func checkAwake(_ r: Renderer) {
        Task {
            let up = await Dlna.probeAwake(r)
            if up, await Dlna.castServiceUp(r.host) { castHosts.insert(r.host) }
            setAwake(r.udn, up)
        }
    }

    private func setAwake(_ id: String, _ up: Bool) {
        guard let i = found.firstIndex(where: { $0.id == id }), found[i].awake != up else { return }
        found[i].awake = up
        if !up, selected?.id == id, !active { selected = nil }
        autoSelect()
    }

    /// Pendant que l'appli est ouverte : une télé reconnue à son service Cast est revérifiée toutes les 15 s
    /// (elle apparaît quand on l'allume, disparaît quand on l'éteint), sans relancer de recherche.
    private func startWatching() {
        watch?.cancel()
        watch = Task { [weak self] in
            while !Task.isCancelled {
                try? await Task.sleep(nanoseconds: 15_000_000_000)
                guard let self, !self.searching, !self.active else { continue }
                for t in self.found where t.kind == .dlna {
                    guard let r = t.renderer, self.castHosts.contains(r.host) else { continue }
                    let up = await Dlna.probeAwake(r)
                    self.setAwake(t.id, up)
                }
            }
        }
    }

    private func add(_ t: TvTarget) {
        if let i = found.firstIndex(where: { $0.id == t.id }) {
            var merged = t
            merged.awake = t.awake || found[i].awake
            found[i] = merged
        } else {
            found.append(t)
        }
        if selected?.id == t.id, let now = found.first(where: { $0.id == t.id }) { selected = now }
    }

    /// Choix automatique : la dernière télé utilisée si elle est allumée, sinon la seule allumée.
    private func autoSelect() {
        guard selected == nil, PhoneLink.shared.selectedId == nil else { return }
        let awake = tvs
        if let t = awake.first(where: { $0.id == lastTvId }) ?? (awake.count == 1 ? awake.first : nil) { selected = t }
    }

    /// Télé choisie à la main (feuille « Télés sur ton Wi-Fi »).
    func chooseTv(_ t: TvTarget) {
        if active, selected?.id != t.id || onLinked { stopTv() }
        PhoneLink.shared.select(nil)
        selected = t
        lastTvId = t.id
        tvChosen = true
        if slides != nil { startSlides(); return }
        if castWhenChosen, media != nil {
            castWhenChosen = false
            cast()
        }
    }

    /// « Se déconnecter de X » : la télé est libérée, plus rien ne part dessus tout seul.
    func disconnect() {
        if active { stopTv() }
        PhoneLink.shared.select(nil)
        selected = nil
        tvChosen = false
        lastTvId = nil
    }

    /// Télé reliée choisie (appli Tivicast sur une télé Android) : elle lit la vidéo elle-même.
    func chooseLinked() {
        if active { stopTv() }
        selected = nil
        tvChosen = true
        if castWhenChosen, media != nil {
            castWhenChosen = false
            cast()
        }
    }

    /// Une télé reliée est choisie.
    var linkedChosen: Bool { PhoneLink.shared.selectedId != nil }
    /// Nom de la télé choisie (ordinaire ou reliée).
    var tvName: String? {
        if let id = PhoneLink.shared.selectedId { return PhoneLink.shared.linked.first { $0.id == id }?.name }
        return selected?.name
    }

    /// « Choisir une télé » depuis l'écran de lecture : la vidéo partira dès que la télé est choisie.
    func castWhenTvChosen() { castWhenChosen = true }

    func addByIp(_ ip: String) async -> Bool {
        guard var r = await Dlna.probe(ip.trimmingCharacters(in: .whitespaces)) else {
            error = tr("err_ip_not_found", ip)
            return false
        }
        // Elle vient de répondre : allumée.
        r.awake = true
        if !r.location.isEmpty, !knownLocations.contains(r.location) { knownLocations.append(r.location) }
        let t = TvTarget(r)
        add(t)
        chooseTv(t)
        error = nil
        return true
    }

    // MARK: - Ouvrir une vidéo

    /// Ouvre une vidéo (règles d'Android, `TvCast.open`) :
    /// - télé choisie à la main dans la session (ou [toTv]) : elle part tout de suite sur la télé ;
    /// - aucune télé : elle se lit sur le téléphone (après la recherche en cours, s'il y en a une) ;
    /// - sinon l'écran Lecture propose « Lire sur X » ou « Regarder sur le téléphone ».
    func open(_ m: MediaItem, toTv: Bool = false) {
        if ambianceOn { AmbianceEngine.shared.stop(cast: self) }
        saveProgress()
        // Une lecture du PC suivie d'ici : on la lâche sans rien dire à la télé (la nouvelle vidéo la remplace).
        if remotePc != nil { endRemote(); active = false }
        if active && !onLinked { stopTv() }
        stopSlides()
        stopPhone()
        media = m
        error = nil
        phase = .idle
        position = m.startAt
        duration = 0
        if m.url != audioFor { audioTracks = []; audioIndex = -1; audioFor = nil }
        skips = []
        identifyJob?.cancel()
        let go = { [weak self] in
            guard let self else { return }
            if (self.selected != nil || self.linkedChosen), toTv || self.tvChosen {
                self.cast()
            } else if self.selected == nil && !self.linkedChosen {
                if self.searching { self.pendingAuto = true } else { self.toPhone() }
            }
        }
        // Sous-titres et images cherchés d'après le nom du fichier, avant le premier envoi (5 s au plus), comme Android.
        // Vidéo du PC relié : les sous-titres rangés à côté d'elle sont proposés, qu'on reconnaisse le film ou non.
        let name = identifiableName(m)
        if name != nil || (PcLink.owns(m.url) && m.subs.isEmpty && !Demo.on) {
            phase = .loading
            identifyJob = Task { [weak self] in
                await self?.identify(m, name: name)
                guard let self, !Task.isCancelled, self.media?.url == m.url, self.phase == .loading else { return }
                self.phase = .idle
                go()
            }
        } else {
            go()
        }
        findSkips(m)
        if !m.isFile { History.shared.started(url: m.url, title: m.title, headers: m.headers, image: m.image, page: m.pageUrl) }
    }

    // MARK: - Sous-titres trouvés en ligne, passages à sauter, langue (comme `TvCast.kt`)

    /// Voix d'une liste HLS (Arte : VF, VO, audiodescription…), au choix sur une télé Google Cast.
    @Published private(set) var audioTracks: [Hls.Track] = []
    @Published private(set) var audioIndex = -1
    /// Générique de début, récapitulatif, générique de fin de l'épisode (bouton « Passer »).
    @Published private(set) var skips: [Skips.Segment] = []
    private var audioFor: String?
    private var identifyJob: Task<Void, Never>?
    private var skipJob: Task<Void, Never>?

    /// Le nom de fichier d'une vidéo qu'on peut reconnaître (NAS, ordinateur, fichier, lien direct vers un fichier vidéo) ;
    /// nil pour une chaîne, une liste HLS (« index.m3u8 ») ou une page.
    private func identifiableName(_ m: MediaItem) -> String? {
        guard !Demo.on, m.subs.isEmpty, !IptvStore.shared.isChannel(m) else { return nil }
        let name = LanStore.shared.mediaFor(m.url)?.fileName
            ?? m.filePath.map { ($0 as NSString).lastPathComponent }
            ?? URL(string: m.url)?.lastPathComponent.removingPercentEncoding
        guard let name, Lan.videoExt.contains(Lan.ext(name)) else { return nil }
        return FileName.parse(name).title.count >= 2 ? name : nil
    }

    private func identify(_ m: MediaItem, name: String?) async {
        let lang = Locale.current.language.languageCode?.identifier ?? "en"
        let preferred = lang == "en" ? ["en"] : [lang, "en"]
        // Ceux du PC d'abord (rangés à côté de la vidéo), puis ceux trouvés en ligne.
        let near = m.subs.isEmpty ? await PcLink.shared.subs(m.url) : []
        if !near.isEmpty, var cur = media, cur.url == m.url {
            cur.subs = near.map(\.track)
            cur.subIndex = preferred.lazy.compactMap { l in near.firstIndex { $0.lang.map(SubtitleFinder.norm) == l } }.first ?? -1
            media = cur
        }
        guard let name, !Task.isCancelled else { return }
        let p = FileName.parse(name)
        let parsed = ParsedName(title: p.title, year: p.year, season: p.season, episode: p.episode)
        let size: Int64? = m.filePath.flatMap { (try? FileManager.default.attributesOfItem(atPath: $0)[.size] as? NSNumber)?.int64Value }
        let result: SubtitleFinder.Result? = await withTaskGroup(of: SubtitleFinder.Result?.self) { g in
            g.addTask { await SubtitleFinder.find(parsed, fileName: name, videoSize: size, preferred: preferred) }
            g.addTask { try? await Task.sleep(for: .seconds(5)); return nil }
            let first = await g.next() ?? nil
            g.cancelAll()
            return first
        }
        guard let result, var cur = media, cur.url == m.url else { return }
        var counts: [String: Int] = [:]
        cur.subs = near.map(\.track) + result.subs.map { f -> SubTrack in
            let label = SubtitleFinder.label(f.lang)
            counts[label, default: 0] += 1
            let n = counts[label]!
            return SubTrack(uri: f.url, name: n == 1 ? label : "\(label) \(n)")
        }
        // Choisis d'office : la langue du téléphone, sinon l'anglais (ceux du PC d'abord).
        let langs = near.map(\.lang) + result.subs.map { Optional($0.lang) }
        cur.subIndex = preferred.lazy.compactMap { l in langs.firstIndex { $0.map(SubtitleFinder.norm) == l } }.first ?? -1
        // Titre qui n'est que le nom du fichier : le vrai titre (« Dune », « The Office S02E05 »).
        if cur.title == name || (cur.title.contains(".") && !cur.title.contains(" ")) || cur.title == (name as NSString).deletingPathExtension {
            cur.title = result.name
        }
        if cur.image == nil { cur.image = result.art?.backdrop ?? result.art?.poster }
        if cur.logo == nil { cur.logo = result.art?.logo }
        if parsed.isSeries { cur.season = parsed.season; cur.episode = parsed.episode }
        media = cur
    }

    /// Cherche les passages à sauter d'un épisode, une fois la durée connue (AniSkip la compare). Pas pour un direct.
    private func findSkips(_ m: MediaItem) {
        skipJob?.cancel()
        let lan = LanStore.shared.mediaFor(m.url)
        let name = lan?.fileName ?? m.filePath.map { ($0 as NSString).lastPathComponent }
        var ep: (String, Int, Int)?
        if let name { let p = FileName.parse(name); if let s = p.season, let e = p.episode { ep = (p.title, s, e) } }
        if ep == nil, let s = m.season ?? lan?.season, let e = m.episode ?? lan?.episode {
            ep = (name.map { FileName.parse($0).title } ?? m.title, s, e)
        }
        guard let ep, ep.0.count >= 2, !Demo.on else { return }
        let (title, season, episode) = ep
        skipJob = Task { [weak self] in
            var waited = 0
            while let self, self.duration <= 0, waited < 40, !Task.isCancelled {
                try? await Task.sleep(for: .seconds(1)); waited += 1
            }
            guard let self, !Task.isCancelled, !self.isLive, self.media?.url == m.url else { return }
            let found = await Skips.find(series: title, season: season, episode: episode, duration: self.duration)
            if !found.isEmpty, self.media?.url == m.url { self.skips = found }
        }
    }

    /// Passe le passage en cours, ou lance l'épisode suivant pendant le générique de fin.
    func skipSegment(_ seg: Skips.Segment) {
        if seg.kind == .credits, let next = LanStore.shared.nextMedia(after: media?.url ?? "") { playNow(next.item); return }
        seek(to: seg.end ?? duration)
    }

    /// Choisit la voix sur la télé : la vidéo reprend au même endroit avec elle.
    func selectAudio(_ i: Int) {
        guard audioTracks.indices.contains(i), i != audioIndex else { return }
        audioIndex = i
        guard active, !onPhone, var m = media else { return }
        let at = position
        m.startAt = at
        media = m
        cast()
        media?.startAt = 0
        position = at
    }

    /// Envoie la vidéo ouverte à la télé choisie.
    func cast() {
        if linkedChosen, var m = media {
            if onPhone { m.startAt = position; stopPhone() }
            pendingAuto = false
            sendLinked(m)
            return
        }
        guard let tv = selected, var m = media else { return }
        if onPhone {
            m.startAt = position
            stopPhone()
        }
        pendingAuto = false
        lastTvId = tv.id
        // Le dernier qui lance gagne : les PC reliés lâchent la télé avant qu'elle reçoive la vidéo (1,5 s au plus).
        if PcCast.shared.reachable.isEmpty { send(m, to: tv); return }
        let item = m
        phase = .loading
        Task {
            await PcLink.shared.announceTaking(tv: tv, title: item.title, image: item.image, start: item.startAt)
            guard media?.url == item.url, selected?.id == tv.id, phase == .loading, !active else { return }
            send(item, to: tv)
        }
    }

    /// « Regarder sur le téléphone » : la vidéo continue ici, au même moment.
    func toPhone() {
        guard var m = media else { return }
        if let pc = remotePc {
            // Lecture du PC : seulement une vidéo que le téléphone sait lire lui-même ; la télé s'arrête, il reprend ici.
            guard remoteHandOff else { return }
            m.startAt = position
            media = m
            endRemote()
            active = false
            Task { await PcLink.shared.castControl(pc, "stop") }
        }
        if active {
            m.startAt = position
            stopTv()
        }
        pendingAuto = false
        onPhone = true
        phase = .loading
        error = nil
        if LanPlayback.isSmb(m.url) || LanPlayback.isPc(m.url) {
            // Partage SMB : lu par le relais du téléphone lui-même ; Tivicast sur l'ordinateur : lien du PC.
            let item = m
            Task {
                guard let s = try? await LanPlayback.resolved(item.url, mime: item.mime, host: "127.0.0.1"), let u = URL(string: s) else { return }
                var local = item
                local.url = u.absoluteString
                playOnPhone(local, url: u)
            }
            return
        }
        let u: URL? = m.filePath.map { URL(fileURLWithPath: $0) } ?? URL(string: m.url)
        guard let u else { return }
        playOnPhone(m, url: u)
    }

    private func playOnPhone(_ m: MediaItem, url u: URL) {
        let asset = m.headers.isEmpty || m.isFile ? AVURLAsset(url: u) : AVURLAsset(url: u, options: ["AVURLAssetHTTPHeaderFieldsKey": m.headers])
        try? AVAudioSession.sharedInstance().setCategory(.playback, mode: .moviePlayback)
        try? AVAudioSession.sharedInstance().setActive(true)
        phone.replaceCurrentItem(with: AVPlayerItem(asset: asset))
        if m.startAt > 1 { phone.seek(to: CMTime(seconds: m.startAt, preferredTimescale: 600)) }
        loadCues()
        phone.play()
        UIApplication.shared.isIdleTimerDisabled = true
    }

    /// « Regarder sur la télé » : la vidéo du téléphone part sur la télé, au même moment.
    func toTv() {
        if selected == nil { castWhenChosen = true; return }
        cast()
    }

    /// « Annuler » pendant la préparation ou l'envoi.
    func cancel() {
        identifyJob?.cancel()
        poll?.cancel()
        if active || phase == .sending || phase == .loading { stopTv() }
        phase = .idle
    }

    // MARK: - Télé reliée (appli sur la télé)

    /// La vidéo passe par l'appli de la télé reliée.
    private var onLinked = false
    private var linkFollow: Task<Void, Never>?

    private func sendLinked(_ m: MediaItem) {
        begin()
        phase = .sending
        Task {
            do {
                try await PhoneLink.shared.send(m)
                onLinked = true
                phase = .buffering
                linkFollow = PhoneLink.shared.follow(onStatus: { [weak self] st in
                    guard let self else { return }
                    self.phase = st.playing ? .playing : .paused
                    self.position = st.position
                    if st.duration > 0 { self.duration = st.duration }
                    self.saveProgress()
                }, onEnd: { [weak self] in
                    guard let self else { return }
                    self.onLinked = false
                    self.active = false
                    self.phase = .stopped
                    self.saveProgress()
                })
            } catch {
                fail(tr("link_tv_unreachable"))
            }
        }
    }

    // MARK: - Envoi à la télé

    private func begin() {
        idleShown = false
        isLive = false
        liveBehind = 0
        poll?.cancel()
        error = nil
        phase = .loading
        position = 0
        duration = 0
        hls = nil
        offset = 0
        active = true
        // L'écran peut s'éteindre : l'appli reste active pendant la diffusion (NowPlaying).
        let relay = RelayServer.shared
        relay.reset()
        relay.onSourceError = { code in Task { @MainActor in self.error = tr("err_source", String(code)) } }
    }

    private func send(_ m: MediaItem, to tv: TvTarget) {
        begin()
        if let p = m.filePath { sendFile(path: p, mime: m.mime ?? "video/mp4", title: m.title, to: tv); return }
        let relay = RelayServer.shared
        let srcUrl = m.url, headers = m.headers, title = m.title, image = m.image, startAt = m.startAt
        Task {
            do {
                // Fichier d'un partage SMB (NAS, ordinateur) : le relais le lit par morceaux. Tivicast sur l'ordinateur :
                // la télé le prend sur le PC, par un lien temporaire.
                var url = srcUrl
                let smb = LanPlayback.isSmb(url)
                if let r = try await LanPlayback.resolved(url, mime: m.mime) { url = r }
                // Type réel annoncé par le site si l'adresse ne le dit pas (« /video?id=… »).
                var mime = m.mime ?? Media.guessMime(url)
                if mime == "video/mp4", let probe = try? await Http.request(url, headers: headers.merging(["Range": "bytes=0-1023"]) { a, _ in a }, timeout: 8),
                   Hls.isPlaylist(probe.body) || (probe.header("Content-Type") ?? "").lowercased().contains("mpegurl") {
                    mime = "application/vnd.apple.mpegurl"
                }
                let isHls = Media.isHls(url, mime: mime)
                var plan: Hls.Plan?
                if isHls { plan = try? await Hls.load(url, headers: headers) }
                guard active else { return }
                phase = .sending

                // Lien qui n'exige rien (pas d'en-tête du site) : la télé le lit elle-même. Elle continue alors même si
                // iOS endort l'appli. Les télés DLNA lisent mal le HTTPS : seulement en HTTP pour elles.
                let direct = !smb && headers.isEmpty && (tv.kind == .cast ? url.hasPrefix("http") : url.hasPrefix("http://"))
                if tv.kind == .cast {
                    guard let d = gcast.device(id: tv.id) else { fail(tr("err_tv_busy")); return }
                    // Le lecteur Cast lit le HLS lui-même ; les autres vidéos passent par le relais (en-têtes du site).
                    var u = isHls || smb || direct ? url : relay.baseUrl() + relay.register(url: url, headers: headers, mime: mime, hls: false)
                    // Plusieurs voix (VF, VO…) : au choix ; la voix choisie, si ce n'est pas celle d'office, part seule.
                    if isHls, plan?.endList != false, let f = try? await Http.fetch(url, headers: headers, timeout: 8) {
                        let tracks = Hls.audioTracks(master: f.text, base: f.finalUrl)
                        if tracks.count >= 2, audioFor != m.url {
                            audioTracks = tracks
                            audioIndex = tracks.firstIndex { $0.isDefault } ?? 0
                            audioFor = m.url
                        }
                        let def = tracks.firstIndex { $0.isDefault } ?? 0
                        if tracks.count >= 2, audioIndex != def, audioTracks.indices.contains(audioIndex) {
                            let text = Hls.keepAudio(master: f.text, base: f.finalUrl, uri: audioTracks[audioIndex].uri)
                            u = relay.baseUrl() + relay.registerBytes(Data(text.utf8), mime: "application/x-mpegURL", ext: "m3u8")
                        }
                    }
                    if let plan, !plan.endList { IptvStore.shared.noteWatched(url: m.url, name: m.title, logo: m.image, headers: m.headers, page: m.pageUrl); isLive = true; liveClock.start(behind: 0) }
                    let sub = await subtitleUrl(m, vtt: true)
                    guard active else { return }
                    gcast.load(device: d, url: u, mime: isHls ? "application/x-mpegURL" : mime, title: title, image: image, subtitle: sub,
                               live: plan.map { !$0.endList } ?? false, start: startAt)
                    startPolling()
                    return
                }

                guard let r = tv.renderer else { return }
                if isHls { mime = "video/mp2t" }
                let sinks = (try? await Dlna.sinkMimes(r)) ?? []
                let mm = Dlna.adaptMime(mime, sinks: sinks)
                let base = smb || (direct && !isHls) ? url : relay.baseUrl() + relay.register(url: url, headers: headers, mime: mm, hls: isHls)
                hls = isHls ? (base, title, mm) : nil
                // Reprise d'un flux recollé : il part directement de la bonne seconde.
                let relayed = isHls && startAt > 0 ? base + "?start=\(Int(startAt))" : base
                if isHls { offset = startAt }
                let subUrl = await subtitleUrl(m, from: isHls ? startAt : 0)
                if let plan, plan.endList { duration = plan.duration }
                // Un direct (liste HLS sans fin) lancé d'ailleurs : retenu dans les chaînes regardées.
                if let plan, !plan.endList { IptvStore.shared.noteWatched(url: m.url, name: m.title, logo: m.image, headers: m.headers, page: m.pageUrl); isLive = true; liveClock.start(behind: 0) }
                try? await Dlna.stop(r)
                guard active else { return }
                try await Dlna.setUri(r, url: relayed, meta: Dlna.didl(title: title, url: relayed, mime: mm, subtitleUrl: subUrl, seekable: !isHls,
                                                                        artUrl: image, durationSec: isHls ? duration : 0))
                try await Dlna.play(r)
                phase = .buffering
                startPolling()
                if !isHls && startAt > 0 {
                    // La télé n'accepte souvent le déplacement qu'une fois la lecture partie.
                    try? await Task.sleep(nanoseconds: 3_000_000_000)
                    try? await Dlna.seek(r, seconds: startAt)
                }
            } catch {
                show(error)
            }
        }
    }

    private func sendFile(path: String, mime: String, title: String, to tv: TvTarget) {
        let relay = RelayServer.shared
        phase = .sending
        Task {
            do {
                if tv.kind == .cast {
                    guard let d = gcast.device(id: tv.id) else { fail(tr("err_tv_busy")); return }
                    let u = relay.baseUrl() + relay.registerFile(path: path, mime: mime)
                    gcast.load(device: d, url: u, mime: mime, title: title, image: nil, live: false)
                    startPolling()
                    return
                }
                guard let r = tv.renderer else { return }
                let sinks = (try? await Dlna.sinkMimes(r)) ?? []
                let m = Dlna.adaptMime(mime, sinks: sinks)
                let u = relay.baseUrl() + relay.registerFile(path: path, mime: m)
                try? await Dlna.stop(r)
                try await Dlna.setUri(r, url: u, meta: Dlna.didl(title: title, url: u, mime: m))
                try await Dlna.play(r)
                phase = .buffering
                startPolling()
            } catch { show(error) }
        }
    }

    // MARK: - Ambiance (vidéo en direct fabriquée sur le téléphone)

    /// L'ambiance prend la télé : la vidéo ou le diaporama en cours s'arrête.
    func prepareForAmbiance() {
        saveProgress()
        if active { stopTv() }
        stopSlides()
        stopPhone()
        media = nil
        error = nil
        ambianceOn = true
        phase = .sending
        Nav.shared.tab = .player
    }

    /// Envoie la vidéo en direct à la télé : flux continu pour le DLNA, liste HLS pour Google Cast.
    func sendLive(_ live: LiveStream, title: String, to tv: TvTarget) async -> Bool {
        let relay = RelayServer.shared
        relay.reset()
        let paths = relay.registerLive(live)
        // Le dernier qui lance gagne : le PC relié qui passait quelque chose sur cette télé l'apprend avant l'envoi.
        await PcLink.shared.announceTaking(tv: tv, title: AmbianceEngine.shared.announceName, image: nil, start: 0, live: true)
        active = true
        // L'écran peut s'éteindre : l'appli reste active pendant la diffusion (NowPlaying).
        do {
            if tv.kind == .cast {
                guard let d = gcast.device(id: tv.id) else { fail(tr("err_tv_busy")); return false }
                // Trois segments (6 s, son compris) prêts avant l'envoi : le lecteur Google Cast règle ses pistes au départ.
                await live.waitSegments(3, seconds: 20)
                guard live.running else { return false }
                gcast.load(device: d, url: relay.baseUrl() + paths.hls, mime: "application/x-mpegURL", title: title, image: nil, live: true)
                phase = .playing
                return true
            }
            guard let r = tv.renderer else { return false }
            let u = relay.baseUrl() + paths.ts
            try? await Dlna.stop(r)
            try await Dlna.setUri(r, url: u, meta: Dlna.didl(title: title, url: u, mime: "video/mp2t", seekable: false))
            try await Dlna.play(r)
            phase = .playing
            return true
        } catch {
            show(error)
            return false
        }
    }

    /// L'ambiance est arrêtée : la télé aussi.
    func ambianceStopped() {
        ambianceOn = false
        stopTv()
        phase = .idle
        showIdle()
    }

    // MARK: - Diaporama

    /// Ouvre des photos (JPEG) : diaporama sur la télé, une toutes les 6 s, en boucle (comme Android).
    func openPhotos(_ paths: [String]) {
        guard !paths.isEmpty else { return }
        if ambianceOn { AmbianceEngine.shared.stop(cast: self) }
        saveProgress()
        if active { stopTv() }
        stopPhone()
        media = nil
        slides = paths
        slideIndex = 0
        slidesPaused = false
        error = nil
        if selected != nil { startSlides() }
    }

    private var slideTask: Task<Void, Never>?

    /// Lance (ou relance) le diaporama sur la télé choisie.
    func startSlides() {
        guard let tv = selected, let paths = slides else { return }
        slideTask?.cancel()
        active = true
        phase = .playing
        let relay = RelayServer.shared
        relay.reset()
        let urls = paths.map { relay.baseUrl() + relay.registerFile(path: $0, mime: "image/jpeg") }
        let title = tr("home_photos_short")
        let device = tv.kind == .cast ? gcast.device(id: tv.id) : nil
        slideTask = Task { [weak self] in
            while !Task.isCancelled {
                guard let self else { return }
                let u = urls[self.slideIndex % urls.count]
                if let device {
                    self.gcast.load(device: device, url: u, mime: "image/jpeg", title: title, image: nil, live: false)
                } else if let r = tv.renderer {
                    do {
                        try await Dlna.setUri(r, url: u, meta: Dlna.didl(title: title, url: u, mime: "image/jpeg"), quick: true)
                        try? await Dlna.play(r, quick: true)
                    } catch { self.show(error) }
                }
                if urls.count == 1 { return }
                try? await Task.sleep(nanoseconds: 6_000_000_000)
                while self.slidesPaused && !Task.isCancelled { try? await Task.sleep(nanoseconds: 300_000_000) }
                if Task.isCancelled { return }
                self.slideIndex = (self.slideIndex + 1) % urls.count
            }
        }
    }

    /// Photo précédente / suivante (le diaporama repart de là).
    func showSlide(_ i: Int) {
        guard let n = slides?.count, n > 0 else { return }
        slideIndex = (i % n + n) % n
        if selected != nil { startSlides() }
    }

    private func stopSlides() {
        slideTask?.cancel()
        slideTask = nil
        slides = nil
    }

    // MARK: - Télécommande

    func togglePause() {
        if let pc = remotePc {
            phase = phase == .playing ? .paused : .playing
            Task { await PcLink.shared.castControl(pc, "toggle") }
            return
        }
        if onLinked {
            phase = phase == .playing ? .paused : .playing
            Task { try? await PhoneLink.shared.togglePause() }
            return
        }
        if onPhone {
            if phone.timeControlStatus == .paused { phone.play() } else { phone.pause() }
            return
        }
        if slides != nil { slidesPaused.toggle(); phase = slidesPaused ? .paused : .playing; return }
        guard let tv = selected, active else { if media != nil { cast() }; return }
        let playing = phase == .playing || phase == .buffering
        if tv.kind == .cast {
            if playing { gcast.pause(); phase = .paused } else { gcast.play(); phase = .playing }
            return
        }
        guard let r = tv.renderer else { return }
        Task {
            do {
                if playing { try await Dlna.pause(r); phase = .paused }
                else { try await Dlna.play(r); phase = .playing }
            } catch { show(error) }
        }
    }

    func skip(_ seconds: Double) { seek(to: max(0, position + seconds)) }

    func seek(to seconds: Double) {
        position = seconds
        if let pc = remotePc {
            holdUntil = Date().addingTimeInterval(2.5)
            Task { await PcLink.shared.castControl(pc, "seek", seconds) }
            return
        }
        if onPhone { phone.seek(to: CMTime(seconds: seconds, preferredTimescale: 600)); return }
        if onLinked { Task { try? await PhoneLink.shared.seek(to: seconds) }; return }
        guard let tv = selected, active else { return }
        if tv.kind == .cast { gcast.seek(seconds); return }
        guard let r = tv.renderer else { return }
        if let h = hls {
            // Flux recollé : relancé à partir de la bonne seconde.
            offset = seconds
            let u = h.url + "?start=\(Int(seconds))"
            let m = media
            Task {
                do {
                    let sub = if let m { await subtitleUrl(m, from: seconds) } else { String?.none }
                    try await Dlna.setUri(r, url: u, meta: Dlna.didl(title: h.title, url: u, mime: h.mime, subtitleUrl: sub, seekable: false))
                    try await Dlna.play(r)
                } catch { show(error) }
            }
            return
        }
        Task { do { try await Dlna.seek(r, seconds: seconds) } catch { show(error) } }
    }

    /// « Revenir au direct » : le flux repart à l'instant présent.
    func goLive() {
        if onPhone, let r = phone.currentItem?.seekableTimeRanges.last?.timeRangeValue {
            phone.seek(to: r.end); phone.play(); return
        }
        guard active, var m = media else { return }
        m.startAt = 0
        media = m
        cast()
    }

    /// Arrêt : la télé s'arrête, la vidéo reste ouverte (on peut la relancer).
    func stop() {
        if let pc = remotePc {
            endRemote()
            active = false
            phase = .stopped
            Task { await PcLink.shared.castControl(pc, "stop") }
            return
        }
        if onPhone { stopPhone(); phase = .stopped; return }
        if slides != nil { stopTv(); stopSlides(); phase = .idle; showIdle(); return }
        stopTv()
        phase = .stopped
        showIdle()
    }

    /// L'écran d'attente de l'appli sur la télé (elle reste sur le lecteur au lieu de repartir sur sa dernière source).
    @Published private(set) var idleShown = false
    func showIdle() {
        guard !linkedChosen, let tv = selected, let data = IdleScreen.jpeg() else { return }
        let relay = RelayServer.shared
        let u = relay.baseUrl() + relay.registerBytes(data, mime: "image/jpeg", ext: "jpg")
        let name = tr("app_name")
        idleShown = true
        Task {
            // Laisser la télé finir de s'arrêter avant de lui donner l'image.
            try? await Task.sleep(nanoseconds: 600_000_000)
            // Une vidéo (ou une ambiance) vient de partir : elle garde la télé.
            guard !self.active, !self.ambianceOn, self.selected?.id == tv.id else { return }
            if tv.kind == .cast {
                if let d = gcast.device(id: tv.id) { gcast.load(device: d, url: u, mime: "image/jpeg", title: name, image: nil, live: false) }
            } else if let r = tv.renderer {
                try? await Dlna.setUri(r, url: u, meta: Dlna.didl(title: name, url: u, mime: "image/jpeg"), quick: true)
                try? await Dlna.play(r, quick: true)
            }
        }
    }

    func changeVolume(by delta: Int) {
        if let pc = remotePc {
            let v = max(0, min(100, volume + delta))
            volume = v
            Task { await PcLink.shared.castControl(pc, "volume", Double(v)) }
            return
        }
        guard !onLinked, let tv = selected else { return }
        let v = max(0, min(100, volume + delta))
        volume = v
        if tv.kind == .cast { gcast.setVolume(v); return }
        if let r = tv.renderer { Task { try? await Dlna.setVolume(r, v) } }
    }

    private func stopTv() {
        saveProgress()
        if let pc = remotePc {
            endRemote()
            active = false
            Task { await PcLink.shared.castControl(pc, "stop") }
            return
        }
        if onLinked {
            onLinked = false
            linkFollow?.cancel()
            active = false
            Task { try? await PhoneLink.shared.stop() }
            return
        }
        poll?.cancel()
        slideTask?.cancel()
        let wasActive = active
        active = false
        UIApplication.shared.isIdleTimerDisabled = onPhone
        guard wasActive, let tv = selected else { return }
        if tv.kind == .cast { gcast.stop(); return }
        if let r = tv.renderer { Task { try? await Dlna.stop(r) } }
    }

    private func stopPhone() {
        guard onPhone else { return }
        saveProgress()
        phone.pause()
        phone.replaceCurrentItem(with: nil)
        onPhone = false
        cues = []
        caption = nil
        UIApplication.shared.isIdleTimerDisabled = false
    }

    private func saveProgress() {
        // Lecture du PC : c'est lui qui la retient (et la partage par « Reprendre »).
        if remotePc != nil { return }
        if let m = media, !m.isFile { History.shared.progress(url: m.url, position: position, duration: duration) }
        if let m = media { LanStore.shared.progress(url: m.url, pos: position, dur: duration) }
    }

    private func applyTransport(_ s: String) {
        switch s {
        case "PLAYING": phase = .playing
        case "PAUSED_PLAYBACK": phase = .paused
        case "TRANSITIONING": phase = .buffering
        case "STOPPED", "NO_MEDIA_PRESENT":
            // Une télé dit « arrêté » un court instant avant de lire : on attend d'avoir vu la lecture.
            if phase == .playing || phase == .paused { phase = .stopped; active = false; saveProgress(); if !ambianceOn { showIdle() } }
        default: break
        }
    }

    private func startPolling() {
        poll?.cancel()
        poll = Task { [weak self] in
            guard let tv = self?.selected else { return }
            if tv.kind == .cast {
                // Google Cast prévient lui-même ; on suit seulement la position entre deux nouvelles.
                while !Task.isCancelled {
                    guard let self else { return }
                    self.volume = self.gcast.volume
                    if self.phase == .playing { self.position = self.gcast.position }
                    if self.isLive { self.liveBehind = self.liveClock.update(playing: self.phase == .playing) }
                    self.saveProgress()
                    try? await Task.sleep(nanoseconds: 1_000_000_000)
                }
                return
            }
            guard let r = tv.renderer else { return }
            self?.volumeKnown = false
            if let v = try? await Dlna.volume(r) { self?.volume = v; self?.volumeKnown = true }
            while !Task.isCancelled {
                guard let self else { return }
                if let (p, d) = try? await Dlna.position(r) {
                    self.position = p + self.offset
                    if d > 0 && self.hls == nil { self.duration = d }
                }
                if let s = try? await Dlna.transportState(r) { self.applyTransport(s) }
                if self.isLive { self.liveBehind = self.liveClock.update(playing: self.phase == .playing) }
                if !self.active { return }
                self.saveProgress()
                try? await Task.sleep(nanoseconds: 1_000_000_000)
            }
        }
    }

    // MARK: - Lecture lancée par le PC relié (« /v1/cast »), montrée et pilotée d'ici (comme `PcRemote.kt`)

    /// Le PC dont la lecture est suivie ici (nil : aucune) ; [remoteName] : sa télé, pour la ligne d'état.
    @Published private(set) var remotePc: String?
    @Published private(set) var remoteName: String?
    /// Le téléphone sait lire lui-même la vidéo du PC (une de ses vidéos, un partage) : « Regarder sur le téléphone » possible.
    @Published private(set) var remoteHandOff = false
    /// Une lecture du PC proposée par le bandeau « Rejoindre la lecture », pendant que le téléphone a la sienne.
    @Published private(set) var offer: PcOffer?
    private var dismissedOffers: Set<String> = []
    private var remoteFollow: Task<Void, Never>?
    private var remoteSince = Date()
    private var holdUntil = Date.distantPast

    /// Adresse d'une lecture du PC que le téléphone ne sait pas lire lui-même (elle ne sert qu'à la reconnaître).
    nonisolated static let pcCastScheme = "tivicast-pc-cast://"

    /// « Regarder sur le téléphone » possible (faux pendant une lecture du PC que le téléphone ne sait pas lire).
    var canHandOff: Bool { remotePc == nil || remoteHandOff }

    /// Le nom de la télé où passe la lecture en cours.
    var playingOn: String? { remoteName ?? selected?.name }

    /// Le PC [pc] passe [m] sur sa télé [tv]. Rien ne passe ici : l'écran de lecture la montre et la pilote. Le téléphone
    /// lit déjà quelque chose : le bandeau propose de la rejoindre (sauf si cette lecture-là a été écartée).
    func showRemote(pc: String, tv: String, media m: MediaItem, handOff: Bool, offer o: PcOffer) {
        if remotePc == pc {
            if media?.title != m.title || media?.url != m.url { media = m; position = m.startAt; duration = 0 }
            remoteName = tv
            remoteHandOff = handOff
            if offer != nil { offer = nil }
            return
        }
        if remotePc != nil || active || onPhone || phase == .loading || phase == .sending || slides != nil || ambianceOn {
            if !dismissedOffers.contains(o.id), offer?.id != o.id { offer = o }
            return
        }
        takeRemote(pc: pc, tv: tv, media: m, handOff: handOff)
    }

    private func takeRemote(pc: String, tv: String, media m: MediaItem, handOff: Bool) {
        identifyJob?.cancel()
        media = m
        error = nil
        onPhone = false
        phase = .buffering
        position = m.startAt
        duration = 0
        isLive = false
        audioTracks = []; audioIndex = -1
        skips = []
        idleShown = false
        active = true
        remotePc = pc
        remoteName = tv
        remoteHandOff = handOff
        offer = nil
        remoteSince = Date()
        followRemote(pc)
    }

    /// L'état de la télé du PC, relu chaque seconde ; trois silences de suite, ou la fin de la lecture : fini.
    private func followRemote(_ pc: String) {
        remoteFollow?.cancel()
        remoteFollow = Task { [weak self] in
            var misses = 0
            var seen = false
            while !Task.isCancelled {
                try? await Task.sleep(nanoseconds: 1_000_000_000)
                guard let self, self.remotePc == pc, !Task.isCancelled else { return }
                guard let st = await PcLink.shared.castStatus(pc) else {
                    misses += 1
                    if misses >= 3 { break } else { continue }
                }
                guard self.remotePc == pc else { return }
                misses = 0
                if st.active { seen = true } else if seen || Date().timeIntervalSince(self.remoteSince) > 15 { break } else { continue }
                self.phase = st.playing ? .playing : .paused
                self.isLive = st.live
                if Date() >= self.holdUntil { self.position = st.position }
                if st.duration > 0 { self.duration = st.duration }
                if st.volume >= 0 { self.volume = st.volume }
            }
            guard let self, self.remotePc == pc else { return }
            self.endRemote()
            self.active = false
            self.phase = .stopped
            // Une vidéo que le téléphone ne sait pas lire : rien à relancer, l'écran se vide.
            if self.media?.url.hasPrefix(Self.pcCastScheme) == true { self.media = nil }
        }
    }

    /// Plus de suivi de la lecture du PC (sans rien lui envoyer).
    private func endRemote() {
        remoteFollow?.cancel()
        remoteFollow = nil
        remotePc = nil
        remoteName = nil
        remoteHandOff = false
    }

    /// La lecture proposée par [pc] s'est arrêtée (ou le PC n'est plus suivi) : le bandeau disparaît.
    func dropOffer(pc: String) { if offer?.pc == pc { offer = nil } }

    /// Bandeau fermé : cette lecture-là n'est plus proposée.
    func dismissOffer() {
        if let o = offer { dismissedOffers.insert(o.id) }
        offer = nil
    }

    /// « Rejoindre la lecture » : le téléphone laisse la sienne, sans rien envoyer à la télé (elle passe peut-être déjà
    /// celle du PC ; où il en était reste dans l'historique), et montre celle du PC, pilotée par lui.
    func joinOffer() {
        guard let o = offer else { return }
        saveProgress()
        if remotePc != nil { endRemote() }
        stopPhone()
        if onLinked { onLinked = false; linkFollow?.cancel() }
        poll?.cancel()
        stopSlides()
        identifyJob?.cancel()
        active = false
        takeRemote(pc: o.pc, tv: o.tv, media: o.media, handOff: o.handOff)
    }

    /// Le PC a lancé une autre vidéo sur la télé de ce téléphone : il l'a reprise. Le téléphone la lâche, sans rien lui envoyer.
    func takenBack(host: String, tv: String) {
        guard let t = selected, PcLink.sameTv(t, host: host, name: tv) else { return }
        guard !onPhone, remotePc == nil, !onLinked, active || phase == .sending else { return }
        saveProgress()
        poll?.cancel()
        slideTask?.cancel()
        active = false
        phase = .stopped
    }

    /// Ce que ce téléphone passe lui-même sur une télé, tel que les PC reliés l'affichent (« PUT /v1/cast ») ; « rien » pendant
    /// une lecture sur le téléphone, une lecture du PC pilotée d'ici ou une télé reliée.
    func announcement() -> [String: Any] {
        guard let tv = selected, active, !onPhone, remotePc == nil, !onLinked, slides == nil else { return ["playing": false] }
        let state = phase == .playing ? "playing" : phase == .paused ? "paused" : "loading"
        if let m = media {
            return PcLink.castBody(tv: tv, title: m.title, image: m.image, state: state, pos: position, dur: duration, live: isLive)
        }
        // Une ambiance n'a pas de « media » : elle s'annonçait « rien » et le PC ne la voyait pas (2026-12-23). Comme un direct.
        guard ambianceOn else { return ["playing": false] }
        return PcLink.castBody(tv: tv, title: AmbianceEngine.shared.announceName, image: nil, state: state, pos: 0, dur: 0, live: true)
    }

    private func fail(_ message: String) {
        error = message
        active = false
        phase = .idle
    }

    private func show(_ e: Error) {
        switch e {
        case TvError.busy: fail(tr("err_tv_busy"))
        case TvError.upnp(let d): fail(tr("err_tv", d))
        // Tivicast sur l'ordinateur : la vraie raison (éteint, disque débranché, vidéo partie…).
        case let p as PcError: fail(p.text)
        default: fail(tr("err_generic", "\(e)"))
        }
    }
}
