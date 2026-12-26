import SwiftUI
import WebKit
import TVCastKit

/// Une vidéo repérée dans la page.
struct FoundVideo: Identifiable, Hashable {
    let url: String
    var duration: Double
    let hls: Bool
    var id: String { url }
}

/// Le navigateur : WebKit, script de repérage des vidéos (le même qu'Android, voir tools/ios_resources.py),
/// bloqueur de pubs, fenêtres surgissantes refusées.
@MainActor
final class BrowserModel: NSObject, ObservableObject, WKScriptMessageHandler, WKNavigationDelegate, WKUIDelegate {
    @Published var videos: [FoundVideo] = []
    @Published var address = ""
    @Published var title = ""
    @Published var loading = false
    @Published var canGoBack = false
    @Published var canGoForward = false
    @Published var drm = false
    @Published var popupBlocked = false
    /// Fenêtre de pub bloquée (« Ouvrir quand même » la charge ici).
    var blockedPopup: URL?
    @Published var started = false
    /// Épisode suivant repéré sur la page (bouton « Épisode N+1 »).
    @Published var nextUrl: String?
    /// Vidéo lancée dans la page mais pas repérée : l'écran le dit (« Chercher encore », « Signaler ce site »).
    @Published var notFound = false
    /// Fenêtres de pub refusées sur la page affichée (pour « Signaler ce site »).
    private var popupsBlocked = 0
    /// Ce qui empêche la page de s'afficher (erreur, page restée vide), ou nil.
    @Published private(set) var problem: WebProblem?
    /// Appui long sur la vidéo de la page : « Lancer cette vidéo ».
    @Published var videoPressed = false
    /// Petit message en haut de la page (lien copié, série suivie, marque-page avancé), effacé tout seul.
    @Published private(set) var notice: String?
    private var noticeTask: Task<Void, Never>?

    /// Le navigateur de l'appli (un seul), pour les écrans qui n'ont pas accès à l'environnement.
    private(set) static weak var shared: BrowserModel?

    func say(_ text: String) {
        noticeTask?.cancel()
        notice = text
        noticeTask = Task { [weak self] in
            try? await Task.sleep(for: .milliseconds(4500))
            if !Task.isCancelled { self?.notice = nil }
        }
    }

    /// Page YouTube : son lecteur ne se laisse pas envoyer ailleurs (morceaux sans liste) ; on le dit tout de suite.
    var isYouTube: Bool { Self.isYouTube(webView.url?.host ?? URL(string: address)?.host) }
    static func isYouTube(_ host: String?) -> Bool {
        guard let h = host?.lowercased() else { return false }
        return ["youtube.com", "youtu.be", "youtube-nocookie.com"].contains { h == $0 || h.hasSuffix("." + $0) }
    }
    private var youTubeWarned = Set<String>()

    // MARK: « Vidéo pas encore repérée »

    /// Une seule fois par page quand l'utilisateur lance la vidéo (il peut vouloir la regarder sur le téléphone) ;
    /// toujours après « Chercher encore » ; jamais sur un site où il a choisi « Ne plus afficher pour ce site ».
    private var missShown: [String: Int] = [:]
    private var manualSearch = false
    private static let mutedKey = "browser_miss_muted"
    private var pageKey: String { lastPage.isEmpty ? address : lastPage }
    /// Le site de la page (« exemple.fr » pour « www.exemple.fr »).
    private var missSite: String {
        let h = (webView.url?.host ?? URL(string: address)?.host ?? "").lowercased()
        return h.split(separator: ".").suffix(2).joined(separator: ".")
    }
    private var missesMuted: Bool {
        (UserDefaults.standard.stringArray(forKey: Self.mutedKey) ?? []).contains(missSite)
    }

    /// « Ne plus afficher pour ce site ».
    func muteMisses() {
        notFound = false
        let site = missSite
        guard !site.isEmpty else { return }
        var muted = UserDefaults.standard.stringArray(forKey: Self.mutedKey) ?? []
        if !muted.contains(site) { muted.append(site) }
        UserDefaults.standard.set(muted, forKey: Self.mutedKey)
    }

    /// Fin de l'attente sans vidéo repérée : le message, s'il y a lieu.
    private func missed() {
        let manual = manualSearch
        manualSearch = false
        let n = missShown[pageKey] ?? 0
        guard !missesMuted, manual || n == 0 else { return }
        missShown[pageKey] = n + 1
        notFound = true
    }

    // MARK: Listes HLS fabriquées dans la page

    /// Clé AES-128 donnée au navigateur par la page (crypto.subtle.importKey) : certains lecteurs (xtremestream…)
    /// chiffrent eux-mêmes leurs morceaux HLS, sans « #EXT-X-KEY » dans la liste. Voir `InlineHls`.
    private var inlineKey: Data?
    /// Dernière liste HLS montée en mémoire par la page (blob:), et l'adresse du cadre qui l'a faite.
    private var inlineText: (text: String, frame: String)?
    private var inlineDone = Set<Int>()
    /// Page en cours : une liste finie après un changement de page n'est pas ajoutée à la nouvelle.
    private var pageGen = 0
    /// En-têtes des vidéos fabriquées dans un cadre (Referer et Origin du cadre, pas de la page).
    private var videoHeaders: [String: [String: String]] = [:]

    private func resetInline() {
        inlineKey = nil
        inlineText = nil
        inlineDone.removeAll()
        videoHeaders.removeAll()
        infos.removeAll()
        inspected.removeAll()
        hidden.removeAll()
        manualSearch = false
        pageGen += 1
    }

    private func buildInline(_ text: String, frame: String) {
        let key = inlineKey
        var hasher = Hasher()
        hasher.combine(text)
        hasher.combine(key)
        guard inlineDone.insert(hasher.finalize()).inserted else { return }
        let gen = pageGen
        let referer = frame.hasPrefix("http") ? frame : address
        Task { [weak self] in
            guard let self else { return }
            var headers: [String: String] = ["Referer": referer]
            if let u = URL(string: referer), let scheme = u.scheme, let host = u.host { headers["Origin"] = "\(scheme)://\(host)" }
            if let ua = try? await self.webView.evaluateJavaScript("navigator.userAgent") as? String { headers["User-Agent"] = ua }
            let fixed = headers
            let relay = RelayServer.shared
            try? relay.start()
            let result: InlineHls.Result? = await Task.detached {
                await InlineHls.build(text: text, referer: referer, key: key,
                                      fetchHead: { u in
                                          var h = fixed
                                          h["Range"] = "bytes=0-4095"
                                          let r = try? await Http.fetch(u, headers: h, timeout: 8)
                                          return r.map { Data($0.body.prefix(4096)) }
                                      },
                                      put: { relay.registerInline($0, mime: $1, name: $2) })
            }.value
            guard let result, gen == self.pageGen else { return }
            let url = relay.baseUrl() + result.path
            self.videoHeaders[url] = fixed
            self.add(url, duration: result.duration, hls: true)
        }
    }

    /// Ce que les listes HLS repérées disent d'elles-mêmes : direct, qualités, image sans le son.
    @Published private(set) var infos: [String: VideoInfo] = [:]
    private var inspected = Set<String>()
    /// Listes à ne pas proposer : une seule qualité d'une liste déjà proposée, ou le son seul.
    private var hidden = Set<String>()

    /// Lit une liste HLS repérée (une fois par page) : durée, qualités, direct, son absent.
    private func inspect(_ v: FoundVideo) {
        guard v.hls, inspected.insert(v.url).inserted else { return }
        let gen = pageGen
        let url = v.url
        Task { [weak self] in
            guard let h = await self?.headers(for: url) else { return }
            guard let info = await HlsInspector.inspect(url, headers: h) else { return }
            guard let self, gen == self.pageGen else { return }
            self.apply(info, to: url)
        }
    }

    private func apply(_ info: VideoInfo, to url: String) {
        hidden.formUnion(info.variants)
        hidden.remove(url)
        if info.audioOnly { hidden.insert(url) }
        infos[url] = info
        let skip = hidden
        let kept = videos.filter { !skip.contains($0.url) }
        if kept != videos { videos = kept }
        if info.duration > 0, videos.contains(where: { $0.url == url }) { add(url, duration: info.duration, hls: true) }
    }

    private func add(_ u: String, duration d: Double, hls isHls: Bool) {
        guard !hidden.contains(u.components(separatedBy: "#").first ?? u) else { return }
        // Le même film en plusieurs qualités ne compte qu'une fois.
        let list = PageVideos.adding(.init(url: u, duration: d, hls: isHls),
                                     to: videos.map { .init(url: $0.url, duration: $0.duration, hls: $0.hls) }, page: address)
            .map { FoundVideo(url: $0.url, duration: $0.duration, hls: $0.hls) }
        if list != videos { videos = list }
        for v in list where v.hls { inspect(v) }
    }

    /// Ce que l'appli a vu sur la page, joint à « Signaler ce site » (retour du 22/12 : sans ça, impossible de savoir
    /// si le bloqueur de pubs a arrêté le lecteur ou si la vidéo est protégée). WebKit ne dit pas quelles requêtes son
    /// bloqueur a arrêtées : seulement s'il était actif.
    var reportDetails: String {
        let wanted = UserDefaults.standard.object(forKey: "adblock") as? Bool ?? true
        let state: String = !wanted ? "coupé" : (adSwitch.on ? "actif" : "suspendu sur ce site")
        var lines: [String] = ["Bloqueur de pubs : \(state)"]
        if popupsBlocked > 0 { lines.append("Fenêtres de pub refusées : \(popupsBlocked)") }
        lines.append("Vidéo protégée (DRM) : \(drm ? "oui" : "non")")
        let short = videos.filter { $0.duration > 0 && $0.duration < 60 }.count
        lines.append("Vidéos repérées : \(videos.count)" + (videos.isEmpty ? "" : " (\(short) courtes)"))
        return lines.joined(separator: "\n")
    }
    /// Une vidéo vient d'être lancée par l'utilisateur dans la page : elle part toute seule vers l'appli.
    /// Le second argument : où la lancer (nil : là où l'historique de cette page s'était arrêté).
    var onAutoCast: ((FoundVideo, Double?) -> Void)?
    private var waitTask: Task<Void, Never>?
    var pageImage: String?
    /// Pistes de sous-titres de la page (<track>) : adresse, nom, langue.
    var tracks: [(url: String, label: String, lang: String)] = []

    let webView: WKWebView

    override init() {
        let config = WKWebViewConfiguration()
        config.allowsInlineMediaPlayback = true
        config.mediaTypesRequiringUserActionForPlayback = []
        config.websiteDataStore = .default()
        let ucc = WKUserContentController()
        if let u = Bundle.main.url(forResource: "sniffer", withExtension: "js"), let js = try? String(contentsOf: u, encoding: .utf8) {
            ucc.addUserScript(WKUserScript(source: js, injectionTime: .atDocumentStart, forMainFrameOnly: false))
        }
        ucc.addUserScript(WKUserScript(source: BrowserModel.pressJs, injectionTime: .atDocumentStart, forMainFrameOnly: false))
        config.userContentController = ucc
        webView = WKWebView(frame: .zero, configuration: config)
        super.init()
        Self.shared = self
        ucc.add(WeakHandler(self), name: "tvcast")
        webView.navigationDelegate = self
        webView.uiDelegate = self
        webView.allowsBackForwardNavigationGestures = true
        updateBlocking()
        // Sites « une seule page » (Arte…) : l'adresse change sans rechargement ; le titre et la liste doivent suivre.
        urlWatch = webView.observe(\.url, options: [.new]) { [weak self] _, _ in
            Task { @MainActor in self?.urlMoved() }
        }
    }

    private var urlWatch: NSKeyValueObservation?
    private var lastPage = ""
    private func urlMoved() {
        // Page en échec : l'adresse demandée reste affichée, WebKit revient de lui-même à la page d'avant.
        guard started, problem == nil, let u = webView.url?.absoluteString, u.hasPrefix("http") else { return }
        let page = Self.keyOf(u)
        guard page != lastPage else { return }
        lastPage = page
        // Un vrai chargement a déjà tout remis à zéro (didStartProvisionalNavigation).
        if !webView.isLoading { videos = []; tracks = []; drm = false; popupsBlocked = 0; nextUrl = nil; pageImage = nil; notFound = false; resetInline() }
        syncState()
        checkBottom()
        // Série suivie : ouvrir un épisode plus loin fait avancer le marque-page.
        if let m = Library.shared.nextMark(u, onlyForward: true) {
            Library.shared.advanceBookmark(u, image: nil)
            say(tr("bookmark_advanced", m.title, m.episode))
        }
    }

    /// Adresse d'une page sans l'ancre ni la position (?t=…), que certains lecteurs ajoutent en cours de lecture : elles
    /// ne font pas une nouvelle page.
    nonisolated static func keyOf(_ u: String) -> String {
        let bare: String = u.components(separatedBy: "#").first ?? u
        return bare
            .replacingOccurrences(of: "([?&])(t|time|start|pos|position)=[^&]*&?", with: "$1", options: .regularExpression)
            .trimmingCharacters(in: CharacterSet(charactersIn: "?&"))
    }

    // MARK: Pubs

    private let adSwitch = AdSwitch()
    /// Pubs bloquées, sauf chez un service gratuit que l'utilisateur a ajouté à ses sources (Arte, Plex… : leurs pubs
    /// sont laissées, Plex refuse même de lire sans elles), et sauf choix contraire pour ce site (« Bloquer les pubs sur
    /// ce site », menu du bouton Recharger). Les fenêtres surgissantes, elles, restent refusées.
    private func updateBlocking() {
        let on = adsAllowedHost == nil && Library.shared.blocksAds(webView.url?.host)
        guard on != adSwitch.on else { return }
        adSwitch.on = on
        let ucc = webView.configuration.userContentController
        if on { AdBlocker.apply(to: ucc, adSwitch) } else { ucc.removeAllContentRuleLists() }
    }

    // MARK: Bas de page

    /// La page a besoin du bas de l'écran : elle ne défile pas (panneau de Plex), ou un bouton y est fixé (bandeau de
    /// cookies). La barre d'onglets, qui passe sur la page, le cachait : l'écran laisse alors sa hauteur libre.
    @Published private(set) var needsBottom = false
    static let bar: CGFloat = 74
    private var bottomTask: Task<Void, Never>?
    func checkBottom() {
        bottomTask?.cancel()
        // Refait un peu plus tard : les panneaux s'ouvrent en glissant.
        bottomTask = Task { [weak self] in
            for wait in [700, 1300, 3000] {
                try? await Task.sleep(for: .milliseconds(wait))
                guard let self, !Task.isCancelled else { return }
                guard self.started, self.problem == nil else { self.needsBottom = false; return }
                let bar = Self.bar + (self.webView.window?.safeAreaInsets.bottom ?? 0)
                let js = Self.bottomJs.replacingOccurrences(of: "TAKEN", with: "\(self.needsBottom ? bar : 0)")
                    .replacingOccurrences(of: "BAR", with: "\(bar)")
                let r = try? await self.webView.evaluateJavaScript(js) as? Bool
                if !Task.isCancelled { self.needsBottom = r ?? false }
            }
        }
    }
    /// Le même contrôle qu'Android (`BOTTOM_CHECK`).
    private static let bottomJs = "(function(){try{var h=innerHeight+TAKEN,e=document.scrollingElement||document.documentElement;" +
        "if(e.scrollHeight<=h+4)return true;" +
        "var f=function(x){var o=getComputedStyle(x).overflowY;return o=='hidden'||o=='clip'};" +
        "if(f(document.documentElement)||f(document.body)&&getComputedStyle(document.documentElement).overflowY=='visible'||" +
        "getComputedStyle(document.body).position=='fixed')return true;" +
        "var y0=innerHeight-(TAKEN?0:BAR);for(var i=0;i<4;i++)for(var j=1;j<6;j++){" +
        "var n=document.elementFromPoint(innerWidth*j/6,TAKEN?innerHeight-6-i*BAR/4:y0+6+i*BAR/4),b=false;" +
        "while(n&&n!=document.body){if(/^(BUTTON|A|INPUT|IFRAME)$/.test(n.tagName)||n.getAttribute('role')=='button')b=true;" +
        "if(b&&getComputedStyle(n).position=='fixed')return true;n=n.parentElement||(n.getRootNode()&&n.getRootNode().host)}}" +
        "return false}catch(e){return false}})()"

    /// Titre du film pour la télé : celui de la page, nettoyé ; le titre passe-partout de Plex en lecture est ignoré.
    var filmTitle: String {
        let host = webView.url?.host ?? ""
        let t = [webView.title ?? "", title].first { !$0.isEmpty && !FreeTitles.generic($0, host: host) } ?? title
        return FreeTitles.display(t, host: host)
    }

    /// Réglage « Bloquer les pubs du navigateur » : appliqué tout de suite à la page.
    func setAdblock(_ on: Bool) {
        updateBlocking()
        if started { webView.reload() }
    }

    /// Le site affiché, et si ses pubs y sont bloquées (case du menu).
    var host: String? { webView.url?.host }
    var blocksAdsHere: Bool { adsAllowedHost == nil && Library.shared.blocksAds(host) }
    /// « Bloquer les pubs sur ce site » : retenu pour ce site, et la page est rechargée.
    func setBlocksAdsHere(_ on: Bool) {
        guard let host else { return }
        adsAllowedHost = nil
        Library.shared.setBlocksAds(host, on)
        setAdblock(on)
    }

    /// Adresse tapée : un site (« exemple.fr ») ou une recherche (DuckDuckGo, comme sur Android).
    func open(_ typed: String) {
        let t = typed.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !t.isEmpty else { return }
        let url: String
        if t.hasPrefix("http://") || t.hasPrefix("https://") { url = t }
        else if !t.contains(" ") && t.contains(".") { url = "https://" + t }
        else { url = "https://duckduckgo.com/?q=" + (t.addingPercentEncoding(withAllowedCharacters: .urlQueryAllowed) ?? t) }
        guard let u = URL(string: url) else { return }
        stopBackground()
        started = true
        problem = nil
        webView.load(URLRequest(url: u))
    }

    /// Retour à l'accueil du navigateur (Mes sites, À découvrir).
    func goHome() {
        stopBackground()
        blankTask?.cancel()
        webView.stopLoading()
        problem = nil
        started = false
        needsBottom = false
        lastPage = ""
        videos = []
        resetInline()
        address = ""
        title = ""
    }

    /// Lance la lecture dans la page (son coupé), pour que son lecteur charge la vidéo et qu'on la repère.
    func nudge() {
        guard let u = Bundle.main.url(forResource: "nudge", withExtension: "js"), let js = try? String(contentsOf: u, encoding: .utf8) else { return }
        webView.evaluateJavaScript(js)
    }

    /// En-têtes que le site exige pour la vidéo : page d'origine, navigateur, cookies du site de la vidéo.
    func headers(for video: String) async -> [String: String] {
        // Liste fabriquée dans un cadre : les en-têtes du cadre, pour ses morceaux (les listes viennent du relais).
        if let h = videoHeaders[video] { return h }
        var h = ["Referer": webView.url?.absoluteString ?? ""]
        if let ua = try? await webView.evaluateJavaScript("navigator.userAgent") as? String { h["User-Agent"] = ua }
        let host = URL(string: video)?.host ?? ""
        let cookies = await webView.configuration.websiteDataStore.httpCookieStore.allCookies()
        let match = cookies.filter { c in
            let d = c.domain.hasPrefix(".") ? String(c.domain.dropFirst()) : c.domain
            return host == d || host.hasSuffix("." + d)
        }
        if !match.isEmpty { h["Cookie"] = match.map { "\($0.name)=\($0.value)" }.joined(separator: "; ") }
        return h
    }

    /// Vidéo lancée dans la page : la meilleure repérée part vers l'appli (après une seconde de patience : la liste
    /// complète des qualités arrive souvent juste après un petit fichier) ; rien après 8 s : on le dit.
    private func userPlayed() {
        // Reprise ou épisode suivant en attente : la vidéo part déjà dès qu'elle est repérée.
        if autoActive { return }
        waitTask?.cancel()
        notFound = false
        // YouTube : rien ne sera repéré ; on le dit une fois par vidéo, sans attendre pour rien.
        if isYouTube {
            if youTubeWarned.insert(lastPage.isEmpty ? address : lastPage).inserted { notFound = true }
            return
        }
        waitTask = Task { [weak self] in
            try? await Task.sleep(nanoseconds: 1_000_000_000)
            for _ in 0..<14 {
                guard let self, !Task.isCancelled else { return }
                if let best = self.bestVideo {
                    self.manualSearch = false
                    await self.webView.pauseAllMediaPlayback()
                    self.onAutoCast?(best, nil)
                    return
                }
                try? await Task.sleep(nanoseconds: 500_000_000)
            }
            self?.missed()
        }
    }

    /// « Chercher encore » : on relance le lecteur du site (son coupé) et on attend la vidéo.
    func searchAgain() {
        if isYouTube { notFound = true; return }
        notFound = false
        manualSearch = true
        nudge()
        userPlayed()
    }

    /// « Lancer cette vidéo » (appui long sur la vidéo) : celle déjà repérée part tout de suite, sinon on la cherche.
    func playVideoNow() {
        guard let best = bestVideo else { searchAgain(); return }
        Task {
            await webView.pauseAllMediaPlayback()
            onAutoCast?(best, nil)
        }
    }

    /// Celle qui peut partir toute seule : ni une vidéo de moins d'une minute (pub, aperçu), ni une image sans le son.
    private var bestVideo: FoundVideo? {
        sortedVideos.first { !Self.short($0) && infos[$0.url]?.silent != true }
    }
    private static func short(_ v: FoundVideo) -> Bool { v.duration >= 0.5 && v.duration <= 60 }

    // MARK: Reprise et épisode suivant, en arrière-plan

    /// Page en cours de réouverture (« Reprendre ») : la carte de l'accueil montre l'attente.
    @Published private(set) var resuming: String?
    /// « Recherche de l'épisode suivant… »
    @Published private(set) var loadingNext = false
    /// La vidéo ne part pas toute seule : l'écran invite à la toucher.
    @Published private(set) var tapToPlay = false
    private var autoTask: Task<Void, Never>?
    private var autoActive = false
    /// La nouvelle page est là (les vidéos de la précédente ne comptent pas).
    private var autoReady = false
    private var autoStartAt: Double?
    /// Page où l'on est arrivé : si l'utilisateur part ailleurs entre-temps, la position ne vaut plus.
    private var autoLanding: String?

    /// Rouvre la page d'un site sans quitter l'écran, retrouve sa vidéo et la lance à [startAt] (le lien de la vidéo a
    /// souvent expiré). Pas retrouvée en quelques secondes : le navigateur s'affiche, et l'attente continue.
    func resume(page: String, startAt: Double) {
        guard resuming == nil else { return }
        playInBackground(page, startAt: startAt)
        if autoActive { resuming = page }
    }

    /// Adresse de l'épisode suivant d'une vidéo venue d'un site : lien repéré sur la page, sinon déduit de l'adresse.
    func nextEpisodeUrl(after media: MediaItem?) -> String? {
        guard !Profiles.shared.kid, let media, !media.isFile, let page = media.pageUrl, page.hasPrefix("http") else { return nil }
        guard !IptvStore.shared.isChannel(media) else { return nil }
        if Self.keyOf(page) == Self.keyOf(address), let n = nextUrl { return n }
        if let n = History.shared.items.first(where: { $0.page == page })?.nextUrl { return n }
        guard let n = Episodes.find(page)?.next, !n.isEmpty else { return nil }
        return n
    }

    func hasNextEpisode(after media: MediaItem?) -> Bool { nextEpisodeUrl(after: media) != nil }

    /// « Épisode suivant » : chargé en arrière-plan ; la vidéo en cours continue jusqu'à ce qu'il prenne le relais.
    func playNextEpisode(after media: MediaItem?) {
        guard !loadingNext, let next = nextEpisodeUrl(after: media) else { return }
        playInBackground(next, startAt: nil)
        loadingNext = autoActive
    }

    /// « Lancer la vidéo de ce lien » (appui long sur un lien) : comme l'épisode suivant.
    func playLink(_ link: URL) {
        let direct = ["mp4", "m4v", "mov", "mkv", "webm", "m3u8"].contains(link.pathExtension.lowercased())
        if direct, let cast = CastController.shared {
            let u = link.absoluteString
            cast.playNow(MediaItem(url: u, title: Media.titleFromUrl(u), headers: ["Referer": address]))
            return
        }
        playInBackground(link.absoluteString, startAt: nil)
        if autoActive { Nav.shared.tab = .player }
    }

    private func playInBackground(_ page: String, startAt: Double?) {
        stopBackground()
        // Profil enfant : pas de sites web, et le repli montrerait le navigateur.
        guard !Profiles.shared.kid, page.hasPrefix("http"), let u = URL(string: page) else { return }
        waitTask?.cancel()
        autoActive = true
        autoStartAt = startAt
        started = true
        problem = nil
        notFound = false
        videos = []
        tracks = []
        drm = false
        nextUrl = nil
        pageImage = nil
        resetInline()
        // Même page que celle affichée : elle est rechargée (la rouvrir à une autre ancre ne chargerait rien).
        let current = webView.url?.absoluteString ?? ""
        if Self.keyOf(current) == Self.keyOf(page) { webView.reload() } else { webView.load(URLRequest(url: u)) }
        autoTask = Task { [weak self] in await self?.waitForVideo() }
    }

    /// Fin de l'attente (vidéo lancée, abandon, ou l'utilisateur va ailleurs).
    private func stopBackground() {
        autoTask?.cancel()
        autoTask = nil
        autoActive = false
        autoReady = false
        autoStartAt = nil
        autoLanding = nil
        resuming = nil
        loadingNext = false
        tapToPlay = false
    }

    private func showPage() {
        resuming = nil
        loadingNext = false
        Nav.shared.tab = .browser
    }

    private func waitForVideo() async {
        let begin = Date()
        // Beaucoup de lecteurs ne chargent la vidéo qu'à la lecture : on la lance dans la page (son coupé).
        var nudges: [Double] = [2, 3.5, 5, 7, 10, 15, 20]
        var seenAt: Date?
        var shown = false
        while autoActive {
            try? await Task.sleep(for: .milliseconds(400))
            if Task.isCancelled || !autoActive { return }
            let now = Date()
            let elapsed: Double = now.timeIntervalSince(begin)
            // Page en échec : on montre ce qui se passe.
            if problem != nil { showPage(); stopBackground(); return }
            if autoReady, let best = bestVideo {
                // Une seconde de patience : la liste complète des qualités arrive souvent juste après un petit fichier.
                let since: Date = seenAt ?? now
                seenAt = since
                if now.timeIntervalSince(since) > 1 { await launch(best); return }
                continue
            }
            seenAt = nil
            if autoReady, let n = nudges.first, elapsed >= n {
                nudges.removeFirst()
                nudge()
            }
            if !shown, elapsed > 6 {
                shown = true
                showPage()
                tapToPlay = true
            }
            if tapToPlay, elapsed > 14 { tapToPlay = false }
            if elapsed > 25 {
                let locked = drm
                stopBackground()
                if locked { notFound = true }
                return
            }
        }
    }

    private func launch(_ video: FoundVideo) async {
        let landed: Bool = autoLanding == nil || autoLanding == Self.keyOf(address)
        let at: Double? = landed ? autoStartAt : nil
        // La tâche en cours est celle-ci : on ne l'annule pas.
        autoTask = nil
        stopBackground()
        await webView.pauseAllMediaPlayback()
        Nav.shared.tab = .player
        onAutoCast?(video, at)
    }

    // MARK: Page en échec ou vide

    /// Site pour lequel on a demandé de réessayer sans bloqueur de pubs (jusqu'à ce qu'on le quitte).
    private var adsAllowedHost: String?
    /// Adresse demandée, et réponse du site (404…).
    private var requested = ""
    private var status = 0
    private var blankTask: Task<Void, Never>?

    private func report(_ p: WebProblem) {
        problem = p
        loading = false
        address = p.url
        if p.kind != .blank { title = "" }
        needsBottom = false
    }

    /// Bouton « Recharger » : la page affichée, ou celle qui n'a pas pu s'ouvrir.
    func reload() { if problem != nil { retry() } else { webView.reload() } }

    /// La page demandée n'a pas pu s'ouvrir : celle d'avant est toujours chargée dessous, « Retour » la remontre.
    private var pageUnder: Bool {
        guard let p = problem, p.kind != .blank, let u = webView.url?.absoluteString else { return false }
        return u.hasPrefix("http") && u != p.url
    }
    var canStepBack: Bool { canGoBack || pageUnder }
    func stepBack() {
        guard pageUnder else { webView.goBack(); return }
        problem = nil
        syncState()
        checkBottom()
    }

    func retry(withoutAds: Bool = false) {
        guard let p = problem, let u = URL(string: p.url) else { return }
        if withoutAds { adsAllowedHost = Bookmark.host(p.url) }
        problem = nil
        updateBlocking()
        if webView.url?.absoluteString == p.url { webView.reload() } else { webView.load(URLRequest(url: u)) }
    }

    /// Page chargée mais rien à l'écran (ni texte, ni image, ni lecteur) après quelques secondes : souvent un script
    /// bloqué, ou un site qui refuse les navigateurs intégrés. On le dit, avec des solutions.
    private func checkBlank(after wait: Double) {
        blankTask?.cancel()
        guard started, problem == nil, let u = webView.url?.absoluteString, u.hasPrefix("http") else { return }
        blankTask = Task { [weak self] in
            try? await Task.sleep(for: .seconds(wait))
            guard let self, !Task.isCancelled, self.isBlankCandidate(u) else { return }
            let n = try? await self.webView.evaluateJavaScript(Self.blankJs) as? Int
            guard !Task.isCancelled, n == 0, self.isBlankCandidate(u) else { return }
            self.report(WebProblem(kind: .blank, url: u, code: self.status))
        }
    }
    private func isBlankCandidate(_ u: String) -> Bool {
        started && problem == nil && !webView.isLoading && webView.url?.absoluteString == u
    }

    /// Retour sur l'onglet : la page affichée est-elle restée vide ?
    func checkBlankNow() { if !webView.isLoading { checkBlank(after: 0.6) } }

    /// Le même contrôle qu'Android, composants web compris ; un PDF ou une image, affichés par WebKit, ne sont pas vides.
    private static let blankJs = "(function(){if(document.contentType&&document.contentType.indexOf('html')<0)return 1;" +
        "var b=document.body;if(!b)return 0;" +
        "var n=(b.innerText||'').trim().length+document.querySelectorAll('img,video,iframe,canvas,svg,embed,object').length;" +
        "if(n)return n;var a=document.querySelectorAll('*');for(var i=0;i<a.length;i++){if(a[i].shadowRoot)return 1;}" +
        "return 0;})()"

    // MARK: Appui long

    /// Appui long sur une vidéo : Safari n'envoie pas « contextmenu » à la page, on le reconnaît au doigt resté posé, dans
    /// chaque cadre. Le relâchement n'est alors pas un toucher (il mettrait la vidéo en pause).
    private static let pressJs = """
    (function(){
      if (window.__tvcastPress) return; window.__tvcastPress = true;
      var timer = 0, x = 0, y = 0, held = false;
      function look(root, depth){
        var els = root.elementsFromPoint ? root.elementsFromPoint(x, y) : [];
        for (var i = 0; i < els.length && i < 6; i++) {
          if (els[i].tagName === 'VIDEO') return !(els[i].closest && els[i].closest('a[href]'));
          if (els[i].tagName === 'A' && els[i].href) return false;
          if (els[i].shadowRoot && depth < 3 && look(els[i].shadowRoot, depth + 1)) return true;
        }
        return false;
      }
      function stop(){ if (timer) clearTimeout(timer); timer = 0; }
      document.addEventListener('touchstart', function(e){
        stop(); held = false;
        if (e.touches.length !== 1) return;
        x = e.touches[0].clientX; y = e.touches[0].clientY;
        timer = setTimeout(function(){ timer = 0;
          try { if (look(document, 0)) { held = true; window.webkit.messageHandlers.tvcast.postMessage({t: 'press', a: []}); } } catch(err){}
        }, 600);
      }, {capture: true, passive: true});
      document.addEventListener('touchmove', function(e){
        var t = e.touches[0];
        if (!t || Math.abs(t.clientX - x) > 10 || Math.abs(t.clientY - y) > 10) stop();
      }, {capture: true, passive: true});
      document.addEventListener('touchcancel', stop, true);
      document.addEventListener('touchend', function(e){
        stop();
        if (held) { held = false; if (e.cancelable) e.preventDefault(); e.stopPropagation(); }
      }, {capture: true, passive: false});
    })();
    """

    /// La vidéo la plus probable d'abord : liste HLS, puis la plus longue (les vidéos de moins d'une minute, souvent
    /// des pubs ou des bandes-annonces, sont mises de côté quand il y a mieux).
    var sortedVideos: [FoundVideo] {
        let long = videos.filter { $0.hls || $0.duration == 0 || $0.duration >= 60 }
        let known = infos
        return (long.isEmpty ? videos : long).sorted { a, b in
            // Une image sans le son passe après les vidéos complètes.
            let sa: Bool = known[a.url]?.silent ?? false
            let sb: Bool = known[b.url]?.silent ?? false
            if sa != sb { return sb }
            if a.hls != b.hls { return a.hls }
            return a.duration > b.duration
        }
    }

    // MARK: Messages du script

    nonisolated func userContentController(_ ucc: WKUserContentController, didReceive message: WKScriptMessage) {
        guard let body = message.body as? [String: Any], let t = body["t"] as? String else { return }
        let a = body["a"] as? [Any] ?? []
        Task { @MainActor in self.handle(t, a) }
    }

    private func handle(_ t: String, _ a: [Any]) {
        switch t {
        case "found", "hls":
            guard let u = a.first as? String, u.hasPrefix("http"), !FreeTitles.notAVideo(u) else { return }
            let d = (a.count > 1 ? a[1] as? Double : nil) ?? 0
            add(u, duration: d, hls: t == "hls" || Media.isHls(u))
        case "inline":
            // Liste HLS montée en mémoire par le lecteur de la page (blob:) : son texte, et l'adresse du cadre.
            guard let text = a.first as? String, text.hasPrefix("#EXTM3U"), text.utf8.count <= 4_000_000 else { return }
            let frame = a.count > 1 ? a[1] as? String ?? "" : ""
            inlineText = (text, frame)
            buildInline(text, frame: frame)
        case "key":
            // Clé AES-128 (16 octets, en hexadécimal) que la page vient de donner au navigateur.
            guard let hex = a.first as? String, let k = InlineHls.key(hex: hex), k != inlineKey else { return }
            inlineKey = k
            // Clé arrivée après la liste : on la reprend avec la clé.
            if let last = inlineText { buildInline(last.text, frame: last.frame) }
        case "image": pageImage = a.first as? String
        case "track":
            guard let u = a.first as? String, !tracks.contains(where: { $0.url == u }) else { return }
            tracks.append((u, a.count > 1 ? a[1] as? String ?? "" : "", a.count > 2 ? a[2] as? String ?? "" : ""))
        case "drm": drm = true
        case "next":
            guard let u = a.first as? String, u.hasPrefix("http"), u != address else { return }
            nextUrl = u
            // Repéré après le lancement de la vidéo : gardé avec sa carte « Reprendre ».
            History.shared.setNext(page: address, u)
        case "played": userPlayed()
        case "press": videoPressed = true
        default: break
        }
    }

    // MARK: Navigation

    func webView(_ webView: WKWebView, didStartProvisionalNavigation navigation: WKNavigation!) {
        nextUrl = nil
        notFound = false
        problem = nil
        videoPressed = false
        waitTask?.cancel()
        blankTask?.cancel()
        requested = webView.url?.absoluteString ?? ""
        status = 0
        // Site quitté : le bloqueur de pubs revient.
        if let h = adsAllowedHost, h != Bookmark.host(requested) { adsAllowedHost = nil }
        loading = true
        videos = []
        drm = false
        popupsBlocked = 0
        pageImage = nil
        tracks = []
        resetInline()
        updateBlocking()
        syncState()
    }

    func webView(_ webView: WKWebView, didCommit navigation: WKNavigation!) {
        // Après une redirection, le site n'est plus celui demandé.
        updateBlocking()
        // Reprise : à partir d'ici, ce que le script repère vient de la nouvelle page.
        if autoActive && !autoReady {
            autoReady = true
            videos = []
        }
        syncState()
        urlMoved()
    }

    func webView(_ webView: WKWebView, didFinish navigation: WKNavigation!) {
        loading = false
        syncState()
        checkBottom()
        if autoActive && autoLanding == nil { autoLanding = Self.keyOf(address) }
        checkBlank(after: 4)
    }

    /// Coupure en cours de route : ce qui est déjà affiché le reste ; rien d'affiché : la page est dite vide.
    func webView(_ webView: WKWebView, didFail navigation: WKNavigation!, withError error: Error) {
        loading = false
        syncState()
        checkBlank(after: 1)
    }

    func webView(_ webView: WKWebView, didFailProvisionalNavigation navigation: WKNavigation!, withError error: Error) {
        loading = false
        syncState()
        if started, let p = WebProblem(error, requested: requested) { report(p) }
    }

    /// Le code de la réponse (404, 503…) est gardé, pour le dire si la page reste vide. La décision est celle de WebKit.
    func webView(_ webView: WKWebView, decidePolicyFor navigationResponse: WKNavigationResponse,
                 decisionHandler: @escaping @MainActor (WKNavigationResponsePolicy) -> Void) {
        if navigationResponse.isForMainFrame, let r = navigationResponse.response as? HTTPURLResponse { status = r.statusCode }
        decisionHandler(navigationResponse.canShowMIMEType ? .allow : .cancel)
    }

    /// Appui long sur un lien (épisode, miniature), quand la page n'a encore aucune vidéo repérée : « Lancer la vidéo de ce
    /// lien », avant les choix habituels de l'iPhone (ouvrir, copier, partager…). Ailleurs : seulement ceux-ci.
    func webView(_ webView: WKWebView, contextMenuConfigurationForElement elementInfo: WKContextMenuElementInfo,
                 completionHandler: @escaping @MainActor (UIContextMenuConfiguration?) -> Void) {
        let link: URL? = elementInfo.linkURL
        let web: Bool = link?.scheme == "http" || link?.scheme == "https"
        let offer: Bool = web && !videos.contains { !Self.short($0) }
        let config = UIContextMenuConfiguration(identifier: nil, previewProvider: nil) { [weak self] suggested in
            var items: [UIMenuElement] = []
            if offer, let link {
                let play = UIAction(title: tr("browser_lp_link"), image: UIImage(systemName: "tv")) { _ in self?.playLink(link) }
                items.append(play)
            }
            items.append(contentsOf: suggested)
            return UIMenu(title: "", children: items)
        }
        completionHandler(config)
    }

    private func syncState() {
        address = webView.url?.absoluteString ?? address
        title = webView.title ?? ""
        canGoBack = webView.canGoBack
        canGoForward = webView.canGoForward
    }

    /// Fenêtres surgissantes : refusées (presque toujours des pubs) ; un lien « nouvelle fenêtre » touché par
    /// l'utilisateur s'ouvre dans la page actuelle.
    func webView(_ webView: WKWebView, createWebViewWith configuration: WKWebViewConfiguration,
                 for navigationAction: WKNavigationAction, windowFeatures: WKWindowFeatures) -> WKWebView? {
        if navigationAction.navigationType == .linkActivated, let u = navigationAction.request.url {
            webView.load(URLRequest(url: u))
        } else {
            blockedPopup = navigationAction.request.url
            popupBlocked = true
            popupsBlocked += 1
        }
        return nil
    }
}

/// Évite le cycle de rétention entre WebKit et le modèle.
final class WeakHandler: NSObject, WKScriptMessageHandler {
    weak var target: WKScriptMessageHandler?
    init(_ t: WKScriptMessageHandler) { target = t }
    func userContentController(_ ucc: WKUserContentController, didReceive message: WKScriptMessage) {
        target?.userContentController(ucc, didReceive: message)
    }
}

/// Le blocage est-il encore voulu ? (la liste arrive un peu après la demande)
final class AdSwitch: @unchecked Sendable { var on = false }

/// Bloqueur de pubs : règles WebKit compilées une fois (au premier lancement), puis relues.
enum AdBlocker {
    static let id = "adblock-1"

    @MainActor static func apply(to ucc: WKUserContentController, _ wanted: AdSwitch) {
        let store = WKContentRuleListStore.default()
        store?.lookUpContentRuleList(forIdentifier: id) { list, _ in
            if let list { if wanted.on { ucc.add(list) }; return }
            guard let u = Bundle.main.url(forResource: "adblock", withExtension: "json"),
                  let json = try? String(contentsOf: u, encoding: .utf8) else { return }
            store?.compileContentRuleList(forIdentifier: id, encodedContentRuleList: json) { list, _ in
                if let list, wanted.on { ucc.add(list) }
            }
        }
    }
}

struct WebViewHost: UIViewRepresentable {
    let webView: WKWebView
    func makeUIView(context: Context) -> WKWebView { webView }
    func updateUIView(_ uiView: WKWebView, context: Context) {}
}

/// L'onglet Navigateur.
struct BrowserView: View {
    @EnvironmentObject var cast: CastController
    @EnvironmentObject var model: BrowserModel
    @EnvironmentObject var library: Library
    @State private var typed = ""
    @State private var showVideos = false
    @State private var sharing: SharedPage?
    @FocusState private var editing: Bool

    var body: some View {
        VStack(spacing: 0) {
            addressBar

            ZStack(alignment: .bottomTrailing) {
                if model.started {
                    WebViewHost(webView: model.webView)
                        .padding(.bottom, model.needsBottom ? BrowserModel.bar : 0)
                        .ignoresSafeArea(edges: model.needsBottom ? [] : .bottom)
                    if let p = model.problem { ProblemPanel(problem: p) }
                } else {
                    BrowserHome()
                }
                if model.started && model.problem == nil {
                    VStack(alignment: .trailing, spacing: 10) {
                    if let next = model.nextUrl {
                        Button { model.open(next) } label: {
                            Label(tr("next_episode"), systemImage: "forward.end.fill")
                                .font(AppFont.labelLarge).padding(.horizontal, 16).frame(height: 44)
                                .background(Palette.surfaceHigh, in: Capsule()).foregroundStyle(Palette.onSurface)
                        }
                    }
                    Group {
                        if !model.videos.isEmpty {
                            Button { showVideos = true } label: {
                                Label(trp("browser_found", model.sortedVideos.count), systemImage: "tv")
                                    .font(AppFont.labelLarge).padding(.horizontal, 18).frame(height: 48)
                                    .background(Palette.amber, in: Capsule()).foregroundStyle(Palette.onPrimary)
                                    .shadow(color: .black.opacity(0.35), radius: 8, y: 3)
                            }
                            .accessibilityLabel(tr("browser_sheet_title"))
                        } else if !model.loading {
                            // La vidéo n'est pas encore repérée : lancer la lecture dans la page aide à la trouver.
                            Button { model.nudge() } label: {
                                Image(systemName: "play.rectangle").font(.system(size: 18, weight: .semibold))
                                    .frame(width: 48, height: 48).background(Palette.surfaceHigh, in: Circle())
                                    .foregroundStyle(Palette.onSurface)
                            }
                            .accessibilityLabel(tr("browser_lp_find"))
                        }
                    }
                    }
                    .padding(.trailing, 16).padding(.bottom, Metrics.tabBarSpace + 4)
                }
            }
        }
        .background(Palette.background.ignoresSafeArea())
        // Dès l'affichage aussi : une page ouverte en même temps que l'écran laissait parfois la barre d'adresse vide.
        .onChange(of: model.address, initial: true) { _, a in if !editing { typed = a } }
        .onAppear {
            if let u = Demo.url, !model.started { model.open(u) }
            // Vidéo lancée dans la page : elle part toute seule vers l'appli (sauf si c'est déjà elle qui passe).
            model.onAutoCast = { v, at in
                if cast.media?.url != v.url || !(cast.active || cast.onPhone) { send(v, startAt: at) }
            }
        }
        .alert(missTitle, isPresented: $model.notFound) {
            if model.isYouTube {
                // L'appli YouTube a son propre bouton d'envoi, qui marche avec la télé.
                Button(tr("browser_youtube_open")) { openInYouTube() }
                Button(tr("action_close"), role: .cancel) {}
            } else if model.drm {
                // Vidéo protégée : rien à chercher ni à signaler.
                Button(tr("browser_miss_mute")) { model.muteMisses() }
                Button(tr("action_close"), role: .cancel) {}
            } else {
                Button(tr("browser_miss_retry")) { model.searchAgain() }
                Button(tr("browser_miss_report")) { reportSite() }
                Button(tr("browser_miss_mute")) { model.muteMisses() }
                Button(tr("action_close"), role: .cancel) {}
            }
        } message: { Text(missBody) }
        .overlay(alignment: .top) {
            if model.popupBlocked {
                HStack(spacing: 10) {
                    Image(systemName: "hand.raised.fill").foregroundStyle(Palette.amber)
                    Text(tr("browser_popup_blocked")).font(AppFont.bodyMedium)
                    Spacer()
                    if model.blockedPopup != nil {
                        Button(tr("browser_popup_open")) {
                            if let u = model.blockedPopup { model.webView.load(URLRequest(url: u)) }
                            model.popupBlocked = false
                        }
                        .font(AppFont.labelLarge)
                    }
                    Button { model.popupBlocked = false } label: { Image(systemName: "xmark") }.accessibilityLabel(tr("cd_dismiss"))
                }
                .padding(.horizontal, 14).padding(.vertical, 10)
                .background(Palette.surfaceHigh, in: RoundedRectangle(cornerRadius: Radius.card))
                .padding(.horizontal, Metrics.edge).padding(.top, 60)
                .task { try? await Task.sleep(nanoseconds: 6_000_000_000); model.popupBlocked = false }
            }
        }
        .modifier(BrowserNotices(model: model))
        .sheet(isPresented: $showVideos) { videoSheet }
        .sheet(item: $sharing) { PageShareSheet(url: $0.url) }
        .onChange(of: library.adblock) { _, on in model.setAdblock(on) }
    }

    /// Barre d'adresse d'Android : accueil du navigateur, retour, adresse, favori, suivant, recharger.
    private var addressBar: some View {
        HStack(spacing: 2) {
            barButton("house", tr("cd_browser_home"), enabled: model.started) { model.goHome() }
            barButton("chevron.left", tr("cd_back"), enabled: model.canStepBack) { model.stepBack() }
            HStack(spacing: 6) {
                TextField(tr("browser_hint"), text: $typed)
                    .textInputAutocapitalization(.never)
                    .autocorrectionDisabled()
                    .keyboardType(.webSearch)
                    .submitLabel(.go)
                    .focused($editing)
                    .onSubmit { model.open(typed) }
                    .font(AppFont.bodyMedium)
                if editing && !typed.isEmpty {
                    Button { typed = "" } label: { Image(systemName: "xmark.circle.fill").foregroundStyle(Palette.muted) }
                        .accessibilityLabel(tr("cd_clear"))
                } else if model.loading { ProgressView().controlSize(.small) }
            }
            .padding(.horizontal, 14).frame(height: 40)
            .background(Palette.surfaceHigh, in: Capsule())
            .padding(.horizontal, 4)
            if editing && model.started && !model.address.isEmpty {
                // Barre touchée : copier ou partager l'adresse de la page (pour la finir ailleurs, l'envoyer…).
                barButton("doc.on.doc", tr("cd_copy_link")) { copyLink() }
                barButton("square.and.arrow.up", tr("cd_share_link")) { shareLink() }
            } else {
                pageButtons
            }
        }
        .padding(.horizontal, 6).padding(.vertical, 6)
        .background(Palette.tabGlass.opacity(0.96))
    }

    /// Favori, page suivante, recharger (cachés pendant qu'on tape une adresse, comme sur Android).
    @ViewBuilder private var pageButtons: some View {
        if model.started {
            // Étoile pleine aussi sur un autre épisode d'une série suivie.
            let on = library.followed(model.address) != nil
            barButton(on ? "star.fill" : "star", tr(on ? "cd_bookmark_remove" : "cd_bookmark_add"), tint: on ? Palette.amber : nil) {
                toggleStar()
            }
        }
        barButton("chevron.right", tr("cd_forward"), enabled: model.canGoForward) { model.webView.goForward() }
        // Un toucher recharge ; appui long : « Bloquer les pubs sur ce site ».
        Menu {
            Button { model.reload() } label: { Label(tr("cd_reload"), systemImage: "arrow.clockwise") }
            if library.adblock && model.host != nil { siteAdsToggle }
        } label: {
            Image(systemName: "arrow.clockwise").font(.system(size: 18, weight: .medium)).frame(width: 38, height: 40)
                .foregroundStyle(Palette.onSurface)
        } primaryAction: { model.reload() }
        .disabled(!model.started)
        .opacity(model.started ? 1 : 0.38)
        .accessibilityLabel(tr("cd_reload"))
    }

    private var missTitle: String {
        if model.isYouTube { return tr("browser_youtube_title") }
        return model.drm ? tr("browser_miss_drm_title") : tr("browser_miss_title")
    }
    private var missBody: String {
        if model.isYouTube { return tr("browser_youtube_body") }
        return model.drm ? tr("browser_miss_drm") : tr("browser_miss_body")
    }

    /// Étoile : épisode d'une série, le favori porte le nom de la série et suivra les épisodes ; site ou film, le titre
    /// tel quel.
    private func toggleStar() {
        let page = model.address
        if let b = library.followed(page) { library.remove(b); return }
        let clean = FreeTitles.clean(model.title, host: model.host ?? "")
        let inUrl: Bool = Episodes.find(page) != nil
        let name = inUrl || PageTitle.episode(clean) != nil ? PageTitle.series(clean) : clean
        library.toggleBookmark(url: page, title: name, image: model.pageImage)
        guard let b = library.followed(page) else { return }
        model.say(!b.isSite && inUrl ? tr("bookmark_followed_series", b.title) : tr("bookmark_added", b.title))
    }

    private func copyLink() {
        UIPasteboard.general.string = model.address
        editing = false
        model.say(tr("link_copied"))
    }

    private func shareLink() {
        editing = false
        if let u = URL(string: model.address) { sharing = SharedPage(url: u) }
    }

    /// Ouvre la vidéo dans l'appli YouTube si elle est installée, sinon dans Safari.
    private func openInYouTube() {
        guard let u = URL(string: model.address) else { return }
        var c = URLComponents(url: u, resolvingAgainstBaseURL: false)
        c?.scheme = "youtube"
        if let app = c?.url {
            UIApplication.shared.open(app, options: [:]) { ok in if !ok { UIApplication.shared.open(u) } }
        } else {
            UIApplication.shared.open(u)
        }
    }

    /// « Signaler ce site » : mail prérempli avec l'adresse de la page et ce que l'appli y a vu.
    private func reportSite() {
        var c = URLComponents()
        c.scheme = "mailto"
        c.path = AppLinks.support
        c.queryItems = [URLQueryItem(name: "subject", value: "[Site] Tivicast \(AppLinks.version) iOS"),
                        URLQueryItem(name: "body", value: "\(tr("report_intro"))\n\n\n————————\n\(ProblemReport.safeUrl(model.address))\n\(model.reportDetails)")]
        guard let u = c.url else { return }
        UIApplication.shared.open(u) { ok in
            // Pas d'appli Mail : l'adresse du support est copiée.
            if !ok { UIPasteboard.general.string = AppLinks.support }
        }
    }

    private func barButton(_ icon: String, _ label: String, enabled: Bool = true, tint: Color? = nil, action: @escaping () -> Void) -> some View {
        Button(action: action) {
            Image(systemName: icon).font(.system(size: 18, weight: .medium)).frame(width: 38, height: 40)
                .foregroundStyle(tint ?? Palette.onSurface)
        }
        .disabled(!enabled)
        .opacity(enabled ? 1 : 0.38)
        .accessibilityLabel(label)
    }

    /// « Bloquer les pubs sur ce site » (coché : bloquées). Chez Arte, Plex… les pubs sont laissées par défaut.
    private var siteAdsToggle: some View {
        Toggle(isOn: Binding(get: { model.blocksAdsHere }, set: { model.setBlocksAdsHere($0) })) {
            Label(tr("browser_block_ads_site"), systemImage: "hand.raised")
        }
    }

    private var videoSheet: some View {
        NavigationStack {
            List {
                Section {
                    ForEach(Array(model.sortedVideos.enumerated()), id: \.element.id) { i, v in
                        Button {
                            showVideos = false
                            send(v)
                        } label: {
                            FoundRow(video: v, title: model.title.isEmpty ? Media.titleFromUrl(v.url) : model.title,
                                     info: model.infos[v.url], best: i == 0)
                        }
                    }
                } footer: { Text(tr("browser_sheet_hint")) }
                if model.drm {
                    Section { Text(tr("err_drm")).foregroundStyle(Palette.error) }
                }
                if library.adblock && model.host != nil {
                    Section { siteAdsToggle } footer: { Text(tr("browser_block_ads_site_hint")) }
                }
            }
            .navigationTitle(tr("browser_sheet_title"))
            .navigationBarTitleDisplayMode(.inline)
            .toolbar { ToolbarItem(placement: .cancellationAction) { Button(tr("action_close")) { showVideos = false } } }
        }
        .presentationDetents([.medium, .large])
    }

    /// [startAt] nil : là où l'historique de cette page s'était arrêté (l'adresse de la vidéo change d'une fois à l'autre).
    private func send(_ v: FoundVideo, startAt: Double? = nil) {
        let page = model.address
        let next = model.nextUrl
        let live: Bool = model.infos[v.url]?.live ?? false
        let at: Double = live ? 0 : (startAt ?? History.shared.resumeAt(page: page))
        let image = model.pageImage ?? library.followed(page)?.image
        // Série suivie : l'historique fait avancer son marque-page au lancement ; ici, on le dit.
        let mark = library.nextMark(page, onlyForward: false)
        let title = model.filmTitle.isEmpty ? Media.titleFromUrl(v.url) : model.filmTitle
        Task {
            let h = await model.headers(for: v.url)
            // Liste fabriquée dans la page : servie par le relais, à son adresse actuelle sur le Wi-Fi.
            let url = RelayServer.shared.currentUrl(v.url)
            // Sous-titres : ceux dans la langue du téléphone d'abord, sinon le premier.
            let lang = Locale.current.language.languageCode?.identifier ?? ""
            let best = model.tracks.firstIndex { !lang.isEmpty && $0.lang.hasPrefix(lang) } ?? (model.tracks.isEmpty ? -1 : 0)
            let subs = model.tracks.enumerated().map { i, t in
                SubTrack(uri: t.url, name: !t.label.isEmpty ? t.label
                    : Locale.current.localizedString(forLanguageCode: t.lang)?.capitalized ?? "\(tr("subs_title")) \(i + 1)")
            }
            cast.playNow(MediaItem(url: url, title: title, headers: h, image: image, subs: subs, subIndex: best,
                                   pageUrl: page, startAt: at))
            if let next { History.shared.setNext(page: page, next) }
            if let mark { model.say(tr("bookmark_advanced", mark.title, mark.episode)) }
        }
    }
}

/// Accueil du navigateur : « Mes sites » en grille, puis des sites à découvrir.
struct BrowserHome: View {
    @EnvironmentObject var library: Library
    @EnvironmentObject var model: BrowserModel

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: Metrics.section) {
                if !library.sites.isEmpty {
                    VStack(alignment: .leading, spacing: 0) {
                        SectionTitle(tr("home_sites"))
                        LazyVGrid(columns: [GridItem(.adaptive(minimum: Metrics.favWidth), spacing: Metrics.tileGap)], spacing: Metrics.gapUnderText) {
                            ForEach(library.sites) { b in SiteTile(bookmark: b) }
                        }
                        .padding(.horizontal, Metrics.edge)
                    }
                } else {
                    EmptyState(icon: "globe", title: tr("browser_start_title"), text: tr("browser_start_body"))
                        .padding(.horizontal, 32).padding(.top, 32)
                }
                StarterSection(showSites: library.sites.count < 6)
                // Favoris : les séries suivies (une page d'épisode en favori).
                let series = library.bookmarks.filter { !$0.isSite }
                if !series.isEmpty {
                    VStack(alignment: .leading, spacing: 0) {
                        SectionTitle(tr("home_favorites"))
                        ScrollView(.horizontal, showsIndicators: false) {
                            LazyHStack(alignment: .top, spacing: Metrics.tileGap) {
                                ForEach(series) { b in
                                    Button { model.open(b.url) } label: {
                                        VStack(alignment: .leading, spacing: 4) {
                                            ZStack {
                                                if let img = b.image { RemoteImage(url: img) } else { ZStack { Palette.surfaceHighest; SiteIcon(host: b.host, size: 40) } }
                                            }
                                            .frame(width: 200, height: 112).clipShape(RoundedRectangle(cornerRadius: Radius.row))
                                            Text(b.title).font(AppFont.titleSmall).foregroundStyle(Palette.onSurface).lineLimit(1)
                                            Text(b.host).font(AppFont.bodySmall).foregroundStyle(Palette.muted).lineLimit(1)
                                        }
                                        .frame(width: 200, alignment: .leading)
                                    }
                                    .buttonStyle(PressStyle())
                                    .contextMenu { Button(role: .destructive) { library.remove(b) } label: { Label(tr("cd_bookmark_remove"), systemImage: "star.slash") } }
                                }
                            }
                            .padding(.horizontal, Metrics.edge)
                        }
                    }
                }
            }
            .padding(.top, 8)
        }
        .contentMargins(.bottom, Metrics.tabBarSpace, for: .scrollContent)
    }
}
