import SwiftUI
import TVCastKit

/// Mode Ambiance (comme `Ambiance` d'Android) : la télé devient un cadre vivant. De belles photos défilent sans fin
/// en plein écran (fondu lent, zoom très doux), l'heure par-dessus, et une radio en fond si on veut. Le tout en une
/// seule vidéo en direct ([FrameMaker]) que la télé lit comme un film (DLNA ou Google Cast).
/// Gratuit : les idées toutes faites ; le pack soutien ouvre tout le reste.
@MainActor
final class AmbianceEngine: ObservableObject {
    static let shared = AmbianceEngine()
    private let d = UserDefaults.standard

    // Réglages (gardés).
    @Published var theme: AmbTheme { didSet { d.set(theme.rawValue, forKey: "amb_theme") } }
    @Published var mood: AmbMood { didSet { d.set(mood.rawValue, forKey: "amb_mood") } }
    @Published var clock: Bool { didSet { d.set(clock, forKey: "amb_clock") } }
    @Published var seconds: Int { didSet { d.set(seconds, forKey: "amb_seconds") } }
    @Published var vizSet: [String] { didSet { d.set(vizSet, forKey: "amb_viz") } }
    @Published var myRadios: [Radio.Station] { didSet { save(myRadios, "amb_my_radios") } }
    @Published var myRadio: Radio.Station? { didSet { save(myRadio, "amb_my_radio") } }
    @Published var presets: [AmbPreset] { didSet { save(presets, "amb_presets") } }
    /// Photos choisies pour « Mes photos » (chemins JPEG gardés dans l'appli).
    @Published var myPhotos: [String] { didSet { d.set(myPhotos, forKey: "amb_photos") } }
    /// Styles de musique retirés de la fenêtre (« Gérer »).
    @Published var hiddenMoods: Set<AmbMood> { didSet { d.set(hiddenMoods.map(\.rawValue).sorted(), forKey: "amb_hidden_moods") } }

    // En cours.
    struct Now: Equatable {
        var theme: AmbTheme
        var mood: AmbMood
        var station: String?
        var credit: String?
        var track: String?
    }
    @Published private(set) var now: Now?
    @Published private(set) var starting = false
    @Published private(set) var preview: UIImage?
    @Published var error: String?

    private var maker: FrameMaker?
    private var feed: Radio.Feed?
    /// « Ma musique » : les morceaux choisis, à la place d'une radio.
    private var music: MusicFeed?
    private var feedTask: Task<Void, Never>?
    private var loop: Task<Void, Never>?
    private var overlayTask: Task<Void, Never>?
    private var images: CommonsImages?
    private var visualizer: Visualizer?

    init() {
        theme = AmbTheme(rawValue: d.string(forKey: "amb_theme") ?? "") ?? .landscapes
        mood = AmbMood(rawValue: d.string(forKey: "amb_mood") ?? "") ?? .lounge
        clock = d.object(forKey: "amb_clock") as? Bool ?? true
        seconds = d.object(forKey: "amb_seconds") as? Int ?? 60
        vizSet = d.stringArray(forKey: "amb_viz") ?? Visualizer.defaultSet
        myPhotos = Self.movedPhotos(d.stringArray(forKey: "amb_photos") ?? [])
        hiddenMoods = Set((d.stringArray(forKey: "amb_hidden_moods") ?? []).compactMap { AmbMood(rawValue: $0) })
        myRadios = Self.load("amb_my_radios") ?? []
        myRadio = Self.load("amb_my_radio")
        presets = Self.load("amb_presets") ?? []
    }

    /// Les chemins des photos, dans le dossier actuel de l'appli : iOS le déplace à chaque mise à jour.
    private static func movedPhotos(_ paths: [String]) -> [String] {
        let support = FileManager.default.urls(for: .applicationSupportDirectory, in: .userDomainMask)[0]
        return paths.map { (p: String) -> String in
            guard let r = p.range(of: "/Application Support/") else { return p }
            return support.appendingPathComponent(String(p[r.upperBound...])).path
        }
    }

    private static func load<T: Decodable>(_ key: String) -> T? {
        UserDefaults.standard.data(forKey: key).flatMap { try? JSONDecoder().decode(T.self, from: $0) }
    }
    private func save<T: Encodable>(_ v: T, _ key: String) {
        if let data = try? JSONEncoder().encode(v) { d.set(data, forKey: key) }
    }

    var running: Bool { now != nil }
    private var packOn: Bool { Supporter.shared.unlocked }

    // MARK: Idées et ambiances gardées

    func apply(_ idea: AmbIdea) {
        theme = idea.theme
        mood = idea.mood
        if let v = idea.viz { vizSet = v }
        seconds = idea.seconds
    }

    func matches(_ idea: AmbIdea) -> Bool {
        guard idea.theme == theme, idea.mood == mood else { return false }
        guard let v = idea.viz else { return true }
        return Set(v) == Set(vizSet)
    }

    /// Les réglages du moment sont-ils ceux de cette ambiance gardée ?
    func matches(_ p: AmbPreset) -> Bool {
        guard p.theme == theme, p.mood == mood, p.clock == clock, p.seconds == seconds else { return false }
        if p.mood == .myRadio, p.radio?.url != myRadio?.url { return false }
        guard p.theme == .visualizer, let v = p.viz else { return true }
        return Set(v) == Set(vizSet)
    }

    /// Sans le pack soutien, l'ambiance réglée est toujours une des idées, avec sa durée (sinon : la première).
    func limitToIdeas() {
        guard !packOn else { return }
        apply(AmbIdea.all.first { matches($0) } ?? AmbIdea.all[0])
    }

    /// Garde l'ambiance réglée sous [name] (40 caractères au plus) ; le même nom remplace la précédente.
    func savePreset(name raw: String) {
        let trimmed = raw.trimmingCharacters(in: .whitespaces)
        let name = String((trimmed.isEmpty ? suggestedName : trimmed).prefix(40))
        presets.removeAll { $0.name == name }
        presets.insert(AmbPreset(name: name, theme: theme, mood: mood, radio: mood == .myRadio ? myRadio : nil, clock: clock,
                                 seconds: seconds, viz: theme == .visualizer ? vizSet : nil), at: 0)
    }

    func applyPreset(_ p: AmbPreset) {
        theme = p.theme; mood = p.mood; clock = p.clock; seconds = p.seconds
        if let r = p.radio { myRadio = r }
        if let v = p.viz { vizSet = v }
    }

    func deletePreset(_ p: AmbPreset) { presets.removeAll { $0.id == p.id } }

    /// Une idée toute faite est dans les favoris (étoile).
    func isFavorite(_ idea: AmbIdea) -> Bool { presets.contains { $0.idea == idea.id } }

    /// Étoile d'une idée toute faite : gratuite (décision du 22/12), elle la met dans les favoris de l'accueil ou l'en retire.
    func toggleFavorite(_ idea: AmbIdea) {
        if isFavorite(idea) { presets.removeAll { $0.idea == idea.id }; return }
        presets.insert(AmbPreset(name: idea.title, theme: idea.theme, mood: idea.mood, radio: nil, clock: clock,
                                 seconds: idea.seconds, viz: idea.viz, idea: idea.id), at: 0)
    }

    var suggestedName: String {
        let sound = mood == .myRadio ? (myRadio?.name ?? mood.label) : mood.label
        return theme.label + " · " + sound
    }

    // MARK: Mes radios

    /// Écoute une radio de « Mes radios » d'un toucher (sans la remonter en tête).
    func useRadio(_ st: Radio.Station) {
        myRadio = st
        mood = .myRadio
    }

    /// Ajoute une radio à « Mes radios » (en tête, 20 au plus) et la choisit.
    func pickRadio(_ st: Radio.Station) {
        let others = myRadios.filter { $0.url != st.url }
        myRadios = Array(([st] + others).prefix(20))
        useRadio(st)
    }

    /// Retire une radio de « Mes radios » ; si c'était celle choisie, la première prend sa place.
    func forgetRadio(_ st: Radio.Station) {
        myRadios.removeAll { $0.url == st.url }
        if myRadio?.url == st.url { myRadio = myRadios.first }
    }

    func setHidden(_ m: AmbMood, _ hidden: Bool) {
        if hidden { hiddenMoods.insert(m) } else { hiddenMoods.remove(m) }
    }

    /// Nom de l'ambiance en cours pour les autres appareils (écran « En cours » du PC) : « Ambiance · Paysages · la radio ».
    var announceName: String {
        let th = now?.theme ?? theme
        return ([tr("amb_title"), th.label] + [now?.station].compactMap { $0 }.filter { !$0.isEmpty }).joined(separator: " · ")
    }

    // MARK: Lancer, arrêter

    private var waitTv: Task<Void, Never>?

    /// Sans télé choisie : l'ambiance part dès qu'on en choisit une (deux minutes au plus). Autre chose lancé entre-temps :
    /// on n'y touche pas.
    func startWhenTvChosen(cast: CastController) {
        waitTv?.cancel()
        let url = cast.media?.url
        let slides = cast.slides
        waitTv = Task { [weak self] in
            for _ in 0..<400 {
                try? await Task.sleep(nanoseconds: 300_000_000)
                guard let self, !Task.isCancelled else { return }
                if cast.active || cast.ambianceOn || cast.media?.url != url || cast.slides != slides { return }
                if cast.selected != nil { self.start(cast: cast); return }
            }
        }
    }

    /// Lance l'ambiance sur la télé choisie (ou la relance avec les nouveaux réglages).
    func start(cast: CastController) {
        guard let tv = cast.selected else { error = tr("notice_pick_tv"); return }
        waitTv?.cancel()
        waitTv = nil
        watch?.cancel()
        watch = nil
        stopEngine()
        error = nil
        starting = true
        let th = packOn ? theme : (AmbIdea.all.first { matches($0) }?.theme ?? theme)
        let md = mood
        now = Now(theme: th, mood: md)
        cast.prepareForAmbiance()
        guard let m = FrameMaker(hd720: tv.kind == .cast) else { fail(tr("amb_failed")); return }
        maker = m
        m.slideSeconds = TimeInterval(seconds)
        // Après chaque attente : l'ambiance a pu être arrêtée ou relancée (maker !== m), on ne touche alors plus à rien.
        Task {
            // Le son d'abord : le flux annonce sa piste son dès le départ.
            let f = await openRadio(md)
            guard maker === m else { f?.stop(); return }
            var chosen: MusicFeed?
            if md == .myMusic { chosen = await MyMusic.shared.feed() }
            guard maker === m else { return }
            let mine = chosen
            if let f { useFeed(f, in: m) }
            if let mine { useMusic(mine, in: m) }
            if md != .none, f == nil, mine == nil { AmbLog.add("aucun son joignable (\(md.rawValue)) : sans musique") }
            if th == .visualizer {
                guard f != nil || mine != nil else { fail(tr("amb_viz_need_music")); return }
                let rate = mine != nil ? MusicFeed.rate : (f?.sampleRate ?? 44100)
                let v = Visualizer(styles: vizSet, sampleRate: rate, seconds: TimeInterval(seconds))
                visualizer = v
                f?.onFrame = { frame, _ in v.feed(frame) }
                mine?.onFrame = { frame in v.feed(frame) }
                m.visual = { ctx, size, t in v.draw(ctx, size, t) }
            } else {
                let imgs = CommonsImages(theme: th, mine: myPhotos)
                images = imgs
                let first = await imgs.next()
                guard maker === m else { return }
                guard let first else { fail(tr(th == .mine ? "amb_no_photos" : "amb_failed")); return }
                show(first)
            }
            m.start()
            startOverlay()
            if let f { feedTask = Task.detached { await f.run(into: m.live, clock: { m.ptsNow }) } }
            if let mine { feedTask = Task.detached { await mine.run(into: m.live, clock: { m.ptsNow }) } }
            // Photos suivantes, toutes les [seconds] secondes.
            if th != .visualizer {
                let s = UInt64(max(10, seconds)) * 1_000_000_000
                loop = Task { [weak self] in
                    while !Task.isCancelled {
                        try? await Task.sleep(nanoseconds: s)
                        guard let self, let imgs = self.images, !Task.isCancelled else { return }
                        let img = await imgs.next()
                        guard self.maker === m, !Task.isCancelled else { return }
                        if let img { self.show(img) }
                    }
                }
            }
            let ok = await cast.sendLive(m.live, title: tr("amb_title"), to: tv)
            guard maker === m else { return }
            starting = false
            if ok {
                AmbLog.add("départ sur \(tv.name) (\(tv.kind.rawValue)) : \(th.rawValue), son \(now?.station ?? "aucun")")
                watchTv(m.live, tv: tv, cast: cast)
            } else {
                AmbLog.add("la télé \(tv.name) refuse le flux : \(cast.error ?? "sans message")")
                stop(cast: cast)
            }
        }
    }

    /// Branche une radio : son converti en AAC 48 kHz stéréo, le format des chaînes de télé, quelle que soit la radio.
    private func useFeed(_ f: Radio.Feed, in m: FrameMaker) {
        m.live.mux.audioType = 0x0F
        f.transcode = Self.toAac()
        feed = f
        let name = f.station.name
        now?.station = name
        f.onTitle = { [weak self] t in Task { @MainActor in self?.setTrack(t, station: name) } }
    }

    /// Branche « Ma musique » (déjà en AAC 48 kHz stéréo).
    private func useMusic(_ mine: MusicFeed, in m: FrameMaker) {
        m.live.mux.audioType = 0x0F
        music = mine
        now?.station = tr("amb_mood_mymusic")
        mine.onTitle = { [weak self, weak mine] t in
            Task { @MainActor in
                guard let self, let mine, self.music === mine else { return }
                self.now?.track = t
                self.drawOverlay()
            }
        }
    }

    private var watch: Task<Void, Never>?

    /// Télé éteinte (ou ambiance quittée à la télécommande) : l'ambiance s'arrête d'elle-même, au lieu de rester « en cours »
    /// sur le téléphone (retour du 2026-12-23, sur Android). Une télé DLNA qui lit est branchée sur le flux ;
    /// une télé Google Cast le redemande toutes les 2 s. 30 s sans rien (hors pause) : on arrête.
    private func watchTv(_ live: LiveStream, tv: TvTarget, cast: CastController) {
        watch?.cancel()
        watch = Task { [weak self] in
            var away: Date?
            while !Task.isCancelled {
                try? await Task.sleep(nanoseconds: 3_000_000_000)
                guard let self, !Task.isCancelled, live.running, cast.ambianceOn else { return }
                // Lecteur Cast fermé ou lecture arrêtée sur la télé : la télé l'a dit.
                if !cast.active && cast.phase == .stopped {
                    AmbLog.add("ambiance arrêtée sur la télé")
                    self.stop(cast: cast, quiet: true)
                    return
                }
                if cast.phase == .paused { away = nil; continue }
                let here = tv.kind == .cast ? (live.lastPull.map { Date().timeIntervalSince($0) < 10 } ?? true) : live.clients > 0
                if here { away = nil; continue }
                guard let a = away else {
                    away = Date()
                    AmbLog.add("la télé ne lit plus le flux")
                    continue
                }
                if Date().timeIntervalSince(a) > 30 {
                    AmbLog.add("télé partie depuis 30 s : ambiance arrêtée")
                    self.stop(cast: cast, quiet: true)
                    return
                }
            }
        }
    }

    /// Arrête l'ambiance ; [quiet] : la télé est éteinte ou déjà partie, on ne lui renvoie rien.
    func stop(cast: CastController, quiet: Bool = false) {
        if now != nil, !quiet { AmbLog.add("ambiance arrêtée") }
        waitTv?.cancel()
        waitTv = nil
        watch?.cancel()
        watch = nil
        stopEngine()
        now = nil
        starting = false
        cast.ambianceStopped(quiet: quiet)
    }

    private func stopEngine() {
        loop?.cancel(); loop = nil
        overlayTask?.cancel(); overlayTask = nil
        feed?.stop(); feed = nil
        music?.stop(); music = nil
        feedTask?.cancel(); feedTask = nil
        maker?.stop(); maker = nil
        images = nil
        visualizer = nil
        preview = nil
    }

    private func fail(_ message: String) {
        stopEngine()
        now = nil
        starting = false
        error = message
        AmbLog.add("ambiance impossible : \(message)")
        // [prepareForAmbiance] a mis l'écran Lecture en « préparation » : on l'en sort.
        CastController.shared?.ambianceStopped()
    }

    /// Photo (ou visualiseur) suivant tout de suite.
    func skip() {
        if let v = visualizer { v.next(); return }
        guard let imgs = images, let m = maker else { return }
        Task {
            guard let img = await imgs.next(), maker === m else { return }
            show(img)
        }
    }

    private func show(_ img: CommonsImages.Image) {
        maker?.show(img.image)
        now?.credit = img.credit
        preview = img.image.preparingThumbnail(of: CGSize(width: 480, height: 270))
        drawOverlay()
    }

    // MARK: Radio

    private func openRadio(_ md: AmbMood) async -> Radio.Feed? {
        switch md {
        case .none, .myMusic: return nil
        case .myRadio: return await myRadio.asyncMap { await Radio.Feed.open($0) } ?? nil
        default:
            for st in md.picks { if let f = await Radio.Feed.open(st) { return f } }
            return nil
        }
    }

    /// Les radios proposées par « Choisir une radio » pendant l'ambiance.
    var radioChoices: [Radio.Station] {
        guard let n = now else { return [] }
        if n.mood == .myRadio { return myRadios }
        return n.mood.picks
    }

    /// Change de radio sans couper l'image (tous les formats : le son est converti).
    func switchRadio(_ st: Radio.Station) {
        guard let m = maker else { return }
        Task {
            let opened = await Radio.Feed.open(st)
            // Ambiance arrêtée ou relancée pendant la connexion.
            guard maker === m else { opened?.stop(); return }
            guard let f = opened else { error = tr("amb_radio_failed"); return }
            feed?.stop()
            feedTask?.cancel()
            useFeed(f, in: m)
            now?.track = nil
            AmbLog.add("radio choisie : \(st.name)")
            if let v = visualizer { f.onFrame = { frame, _ in v.feed(frame) } }
            feedTask = Task.detached { await f.run(into: m.live, clock: { m.ptsNow }) }
        }
    }

    private static func toAac() -> (@Sendable (Data, Int64) -> [(Data, Int64)]) {
        let t = AacTranscoder()
        return { t.push($0, pts: $1) }
    }

    private func setTrack(_ raw: String, station: String) {
        let t = raw.trimmingCharacters(in: .whitespaces)
        let fold = { (s: String) in s.folding(options: [.caseInsensitive, .diacriticInsensitive], locale: nil).filter(\.isLetter) }
        // Un indicatif de la radio (pas un morceau) : on garde le titre d'avant.
        guard t.count > 2, !fold(station).contains(fold(t)) else { return }
        now?.track = t
        drawOverlay()
    }

    // MARK: Calque : heure, date, crédit, morceau

    private func startOverlay() {
        overlayTask = Task { [weak self] in
            while !Task.isCancelled {
                self?.drawOverlay()
                try? await Task.sleep(nanoseconds: 1_000_000_000)
            }
        }
    }

    private func drawOverlay() {
        guard let m = maker, let n = now else { return }
        let showClock = packOn ? clock : true
        let size = CGSize(width: FrameMaker.width, height: FrameMaker.height)
        let format = UIGraphicsImageRendererFormat()
        format.scale = 1
        format.opaque = false
        let accent = UIColor(Palette.amber)
        let img = UIGraphicsImageRenderer(size: size, format: format).image { ctx in
            let c = ctx.cgContext
            if showClock || n.credit != nil || n.track != nil {
                let colors = [UIColor.black.withAlphaComponent(0).cgColor, UIColor.black.withAlphaComponent(0.6).cgColor] as CFArray
                if let g = CGGradient(colorsSpace: CGColorSpaceCreateDeviceRGB(), colors: colors, locations: [0, 1]) {
                    c.drawLinearGradient(g, start: CGPoint(x: 0, y: size.height * 0.62), end: CGPoint(x: 0, y: size.height), options: [])
                }
            }
            let shadow = NSShadow()
            shadow.shadowColor = UIColor.black.withAlphaComponent(0.45)
            shadow.shadowBlurRadius = 14
            shadow.shadowOffset = CGSize(width: 0, height: 3)
            if showClock {
                let date = Date()
                let time = date.formatted(date: .omitted, time: .shortened)
                let day = date.formatted(.dateTime.weekday(.wide).day().month(.wide)).capitalizedFirst
                (time as NSString).draw(at: CGPoint(x: 96, y: size.height - 150 - 120), withAttributes: [
                    .font: UIFont(name: "InterDisplay-ExtraBold", size: 120) ?? .boldSystemFont(ofSize: 120),
                    .foregroundColor: UIColor.white, .shadow: shadow])
                (day as NSString).draw(at: CGPoint(x: 100, y: size.height - 92 - 42), withAttributes: [
                    .font: UIFont(name: "Inter-Regular", size: 40) ?? .systemFont(ofSize: 40),
                    .foregroundColor: UIColor.white.withAlphaComponent(0.9), .shadow: shadow])
            }
            let right = NSMutableParagraphStyle()
            right.alignment = .right
            if let song = n.track {
                let parts = song.components(separatedBy: " - ")
                let title = parts.count >= 2 ? parts.dropFirst().joined(separator: " - ") : song
                let artist = parts.count >= 2 ? parts[0] : ""
                let box = CGRect(x: 0, y: 0, width: size.width - 40, height: 40)
                let yTitle = artist.isEmpty ? size.height - 62 - 32 : size.height - 92 - 32
                let titleText = NSMutableAttributedString(string: "♪  ", attributes: [.font: UIFont.systemFont(ofSize: 30), .foregroundColor: accent, .shadow: shadow])
                titleText.append(NSAttributedString(string: String(title.prefix(48)), attributes: [
                    .font: UIFont(name: "Inter-SemiBold", size: 30) ?? .boldSystemFont(ofSize: 30),
                    .foregroundColor: UIColor.white.withAlphaComponent(0.95), .shadow: shadow]))
                titleText.addAttribute(.paragraphStyle, value: right, range: NSRange(location: 0, length: titleText.length))
                titleText.draw(in: box.offsetBy(dx: 0, dy: yTitle))
                if !artist.isEmpty {
                    (String(artist.prefix(56)) as NSString).draw(in: box.offsetBy(dx: 0, dy: size.height - 60 - 26), withAttributes: [
                        .font: UIFont(name: "Inter-Regular", size: 23) ?? .systemFont(ofSize: 23),
                        .foregroundColor: UIColor.white.withAlphaComponent(0.7), .paragraphStyle: right, .shadow: shadow])
                }
            }
            // Crédit de la photo : obligatoire (licence), mais discret.
            if let credit = n.credit {
                (credit as NSString).draw(in: CGRect(x: 0, y: size.height - 28 - 20, width: size.width - 40, height: 26), withAttributes: [
                    .font: UIFont(name: "Inter-Regular", size: 18) ?? .systemFont(ofSize: 18),
                    .foregroundColor: UIColor.white.withAlphaComponent(0.45), .paragraphStyle: right])
            }
        }
        m.setOverlay(img)
    }
}

/// Une ambiance gardée (« Mes ambiances ») : ses réglages, pour la relancer d'un toucher.
struct AmbPreset: Codable, Identifiable, Hashable {
    var id = UUID().uuidString
    var name: String
    var theme: AmbTheme
    var mood: AmbMood
    var radio: Radio.Station?
    var clock: Bool
    var seconds: Int
    var viz: [String]?
    /// L'idée toute faite d'où vient ce favori (étoile, gratuite) ; nil : ambiance réglée et gardée (pack soutien).
    var idea: String?
}

extension String {
    var capitalizedFirst: String { prefix(1).uppercased() + dropFirst() }
}

extension Optional {
    func asyncMap<T>(_ f: (Wrapped) async -> T) async -> T? {
        guard let w = self else { return nil }
        return await f(w)
    }
}

/// Les photos d'un thème : celles du téléphone (« Mes photos »), ou des images remarquables de Wikimedia Commons,
/// tirées au hasard sans répétition ; « Aléatoire » passe chaque thème une fois par tour.
final class CommonsImages: @unchecked Sendable {
    struct Image { let image: UIImage; let credit: String? }
    let theme: AmbTheme
    let mine: [String]
    private var queues: [AmbTheme: [String]] = [:]
    private var bag: [AmbTheme] = []
    private var last: AmbTheme?
    private var mineQueue: [String] = []

    init(theme: AmbTheme, mine: [String]) { self.theme = theme; self.mine = mine }

    func next() async -> Image? {
        if theme == .mine {
            guard !mine.isEmpty else { return nil }
            if mineQueue.isEmpty { mineQueue = mine.shuffled() }
            let p = mineQueue.removeFirst()
            return UIImage(contentsOfFile: p).map { Image(image: $0, credit: nil) }
        }
        for _ in 0..<8 {
            let th = theme == .mix ? nextMixed() : theme
            if queues[th, default: []].isEmpty { queues[th] = await Self.titles(th).shuffled() }
            guard var q = queues[th], !q.isEmpty else { continue }
            let title = q.removeFirst()
            queues[th] = q
            if let img = await Self.commons(title, th) { return img }
        }
        return nil
    }

    private func nextMixed() -> AmbTheme {
        if bag.isEmpty {
            var order = AmbTheme.mixed.shuffled()
            if order.first == last, order.count > 1 { order.append(order.removeFirst()) }
            bag = order
        }
        let t = bag.removeFirst()
        last = t
        return t
    }

    // MARK: Wikimedia Commons

    private static func api(_ params: String) async -> [String: Any]? {
        guard let u = URL(string: "https://commons.wikimedia.org/w/api.php?format=json&" + params) else { return nil }
        var r = URLRequest(url: u, timeoutInterval: 20)
        r.setValue("UniversalTVCast-iOS/1.0 (https://rollandostudio.com)", forHTTPHeaderField: "User-Agent")
        guard let (data, _) = try? await URLSession.shared.data(for: r) else { return nil }
        return (try? JSONSerialization.jsonObject(with: data)) as? [String: Any]
    }

    private static func enc(_ s: String) -> String { s.addingPercentEncoding(withAllowedCharacters: .alphanumerics) ?? s }

    private static let notArt = try! NSRegularExpression(pattern: "coin|münze|monnaie|obverse|reverse|stater|dinar|aureus|solidus|mouton|ducat|florin|denier|gulden|medal|médaille|\\bmap\\b|carte|atlas|karte", options: .caseInsensitive)
    private static let notPhoto = try! NSRegularExpression(pattern: "map|carte|diagram|panorama|pano|chart|comparison|size")
    private static let skip = ["Windpark Gollenberg", "Super moon over City of London"]

    /// Ce qu'on garde d'un thème (tout doit remplir un écran 16/9 et rester net sur une grande télé).
    static func keep(_ theme: AmbTheme, _ title: String, _ w: Int, _ h: Int) -> Bool {
        let l = title.lowercased()
        if w <= 0 || h <= 0 || skip.contains(where: { title.contains($0) }) { return false }
        func match(_ r: NSRegularExpression, _ s: String) -> Bool { r.firstMatch(in: s, range: NSRange(s.startIndex..., in: s)) != nil }
        let jpg = l.hasSuffix(".jpg") || l.hasSuffix(".jpeg")
        let wd = Double(w), hd = Double(h)
        switch theme {
        case .textures: return l.hasSuffix(" color.png") && min(w, h) >= 2000
        case .museum: return jpg && w >= 2400 && wd >= hd * 1.4 && wd <= hd * 2.1 && !match(notArt, title)
        default: return jpg && w >= 2400 && wd >= hd * 1.4 && wd <= hd * 2.2 && !match(notPhoto, l)
        }
    }

    /// Les fichiers d'un thème (gardés une semaine sur le téléphone).
    static func titles(_ theme: AmbTheme) async -> [String] {
        guard let category = theme.category else { return [] }
        let cacheDir = FileManager.default.urls(for: .cachesDirectory, in: .userDomainMask)[0].appendingPathComponent("ambiance")
        let cache = cacheDir.appendingPathComponent("v2-\(theme.rawValue).txt")
        if let attrs = try? FileManager.default.attributesOfItem(atPath: cache.path), let date = attrs[.modificationDate] as? Date,
           Date().timeIntervalSince(date) < 7 * 86400, let text = try? String(contentsOf: cache, encoding: .utf8) {
            return text.split(separator: "\n").map(String.init)
        }
        var all: [String] = []
        for c in category.split(separator: "|").map(String.init) {
            var cats = [c]
            if c.hasSuffix("/*") {
                let root = String(c.dropLast(2))
                cats = [root] + (await subcats(root))
            }
            for cat in cats {
                var list = await files(cat, theme)
                if theme == .textures { list = Array(list.shuffled().prefix(12)) }
                all += list
            }
        }
        all = Array(NSOrderedSet(array: all)) as? [String] ?? all
        if !all.isEmpty {
            try? FileManager.default.createDirectory(at: cacheDir, withIntermediateDirectories: true)
            try? all.joined(separator: "\n").write(to: cache, atomically: true, encoding: .utf8)
        }
        return all
    }

    private static func subcats(_ category: String) async -> [String] {
        let o = await api("action=query&list=categorymembers&cmtype=subcat&cmlimit=500&cmtitle=" + enc("Category:\(category)"))
        let members = (o?["query"] as? [String: Any])?["categorymembers"] as? [[String: Any]] ?? []
        return members.compactMap { ($0["title"] as? String)?.replacingOccurrences(of: "Category:", with: "") }
    }

    private static func files(_ category: String, _ theme: AmbTheme) async -> [String] {
        var out: [String] = []
        var cont = ""
        repeat {
            guard let o = await api("action=query&generator=categorymembers&gcmtype=file&gcmlimit=50&prop=imageinfo&iiprop=size&gcmtitle=" +
                                    enc("Category:\(category)") + cont) else { break }
            if let pages = (o["query"] as? [String: Any])?["pages"] as? [String: [String: Any]] {
                for pg in pages.values {
                    guard let ii = (pg["imageinfo"] as? [[String: Any]])?.first, let t = pg["title"] as? String else { continue }
                    if keep(theme, t, ii["width"] as? Int ?? 0, ii["height"] as? Int ?? 0) { out.append(t) }
                }
            }
            if let c = o["continue"] as? [String: Any] {
                cont = c.map { "&\($0.key)=" + enc("\($0.value)") }.joined()
                try? await Task.sleep(nanoseconds: 120_000_000)
            } else { cont = "" }
        } while !cont.isEmpty && out.count < 800
        return out
    }

    /// Une image de Commons en 1920 px de large, avec son crédit (et le titre de l'œuvre pour l'art).
    static func commons(_ title: String, _ theme: AmbTheme) async -> Image? {
        guard let o = await api("action=query&prop=imageinfo&iiprop=url|size|extmetadata&iiurlwidth=1920&titles=" + enc(title)),
              let pages = (o["query"] as? [String: Any])?["pages"] as? [String: [String: Any]],
              let info = (pages.values.first?["imageinfo"] as? [[String: Any]])?.first,
              keep(theme, title, info["width"] as? Int ?? 0, info["height"] as? Int ?? 0),
              let thumb = info["thumburl"] as? String, let u = URL(string: thumb) else { return nil }
        let meta = info["extmetadata"] as? [String: [String: Any]]
        func field(_ k: String) -> String {
            ((meta?[k]?["value"] as? String) ?? "")
                .replacingOccurrences(of: "<[^>]+>", with: " ", options: .regularExpression)
                .replacingOccurrences(of: "\\s+", with: " ", options: .regularExpression)
                .trimmingCharacters(in: .whitespaces)
        }
        let artist = String(field("Artist").prefix(60))
        let license = field("LicenseShortName")
        let work = theme == .museum ? String(field("ObjectName").replacingOccurrences(of: "\\s*(label|title)\\s+QS:.*$", with: "", options: .regularExpression).prefix(70)) : ""
        var r = URLRequest(url: u, timeoutInterval: 20)
        r.setValue("UniversalTVCast-iOS/1.0 (https://rollandostudio.com)", forHTTPHeaderField: "User-Agent")
        guard let (data, _) = try? await URLSession.shared.data(for: r), let img = UIImage(data: data) else { return nil }
        return Image(image: img, credit: [work, artist, license, "Wikimedia Commons"].filter { !$0.isEmpty }.joined(separator: " · "))
    }
}
