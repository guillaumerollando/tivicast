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

    private func add(_ u: String, duration d: Double, hls isHls: Bool) {
        // Le même film en plusieurs qualités ne compte qu'une fois.
        let list = PageVideos.adding(.init(url: u, duration: d, hls: isHls),
                                     to: videos.map { .init(url: $0.url, duration: $0.duration, hls: $0.hls) }, page: address)
            .map { FoundVideo(url: $0.url, duration: $0.duration, hls: $0.hls) }
        if list != videos { videos = list }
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
    var onAutoCast: ((FoundVideo) -> Void)?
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
        config.userContentController = ucc
        webView = WKWebView(frame: .zero, configuration: config)
        super.init()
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
        guard started, let u = webView.url?.absoluteString, u.hasPrefix("http") else { return }
        // L'ancre et la position (?t=…), que certains lecteurs ajoutent en cours de lecture, ne font pas une nouvelle page.
        let page = (u.components(separatedBy: "#").first ?? u)
            .replacingOccurrences(of: "([?&])(t|time|start|pos|position)=[^&]*&?", with: "$1", options: .regularExpression)
            .trimmingCharacters(in: CharacterSet(charactersIn: "?&"))
        guard page != lastPage else { return }
        lastPage = page
        // Un vrai chargement a déjà tout remis à zéro (didStartProvisionalNavigation).
        if !webView.isLoading { videos = []; tracks = []; drm = false; popupsBlocked = 0; nextUrl = nil; pageImage = nil; notFound = false; resetInline() }
        syncState()
        checkBottom()
    }

    // MARK: Pubs

    private let adSwitch = AdSwitch()
    /// Pubs bloquées, sauf chez un service gratuit que l'utilisateur a ajouté à ses sources (Arte, Plex… : leurs pubs
    /// sont laissées, Plex refuse même de lire sans elles), et sauf choix contraire pour ce site (« Bloquer les pubs sur
    /// ce site », menu du bouton Recharger). Les fenêtres surgissantes, elles, restent refusées.
    private func updateBlocking() {
        let on = Library.shared.blocksAds(webView.url?.host)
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
                guard self.started else { self.needsBottom = false; return }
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
    var blocksAdsHere: Bool { Library.shared.blocksAds(host) }
    /// « Bloquer les pubs sur ce site » : retenu pour ce site, et la page est rechargée.
    func setBlocksAdsHere(_ on: Bool) {
        guard let host else { return }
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
        started = true
        webView.load(URLRequest(url: u))
    }

    /// Retour à l'accueil du navigateur (Mes sites, À découvrir).
    func goHome() {
        webView.stopLoading()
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
                if let best = self.sortedVideos.first {
                    self.manualSearch = false
                    await self.webView.pauseAllMediaPlayback()
                    self.onAutoCast?(best)
                    return
                }
                if self.drm { self.manualSearch = false; return }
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

    /// La vidéo la plus probable d'abord : liste HLS, puis la plus longue (les vidéos de moins d'une minute, souvent
    /// des pubs ou des bandes-annonces, sont mises de côté quand il y a mieux).
    var sortedVideos: [FoundVideo] {
        let long = videos.filter { $0.hls || $0.duration == 0 || $0.duration >= 60 }
        return (long.isEmpty ? videos : long).sorted { a, b in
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
        case "next": nextUrl = (a.first as? String).flatMap { $0.hasPrefix("http") ? $0 : nil }
        case "played", "press": userPlayed()
        default: break
        }
    }

    // MARK: Navigation

    func webView(_ webView: WKWebView, didStartProvisionalNavigation navigation: WKNavigation!) {
        nextUrl = nil
        notFound = false
        waitTask?.cancel()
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
        syncState()
    }

    func webView(_ webView: WKWebView, didFinish navigation: WKNavigation!) {
        loading = false
        syncState()
        checkBottom()
    }

    func webView(_ webView: WKWebView, didFail navigation: WKNavigation!, withError error: Error) { loading = false; syncState() }
    func webView(_ webView: WKWebView, didFailProvisionalNavigation navigation: WKNavigation!, withError error: Error) { loading = false; syncState() }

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
    @FocusState private var editing: Bool

    var body: some View {
        VStack(spacing: 0) {
            // Barre d'adresse d'Android : accueil du navigateur, retour, adresse, favori, suivant, recharger.
            HStack(spacing: 2) {
                barButton("house", tr("cd_browser_home"), enabled: model.started) { model.goHome() }
                barButton("chevron.left", tr("cd_back"), enabled: model.canGoBack) { model.webView.goBack() }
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
                if model.started {
                    let on = library.isBookmarked(model.address)
                    barButton(on ? "star.fill" : "star", tr(on ? "cd_bookmark_remove" : "cd_bookmark_add"), tint: on ? Palette.amber : nil) {
                        library.toggleBookmark(url: model.address, title: model.title, image: model.pageImage)
                    }
                }
                barButton("chevron.right", tr("cd_forward"), enabled: model.canGoForward) { model.webView.goForward() }
                // Un toucher recharge ; appui long : « Bloquer les pubs sur ce site ».
                Menu {
                    Button { model.webView.reload() } label: { Label(tr("cd_reload"), systemImage: "arrow.clockwise") }
                    if library.adblock && model.host != nil { siteAdsToggle }
                } label: {
                    Image(systemName: "arrow.clockwise").font(.system(size: 18, weight: .medium)).frame(width: 38, height: 40)
                        .foregroundStyle(Palette.onSurface)
                } primaryAction: { model.webView.reload() }
                .disabled(!model.started)
                .opacity(model.started ? 1 : 0.38)
                .accessibilityLabel(tr("cd_reload"))
            }
            .padding(.horizontal, 6).padding(.vertical, 6)
            .background(Palette.tabGlass.opacity(0.96))

            ZStack(alignment: .bottomTrailing) {
                if model.started {
                    WebViewHost(webView: model.webView)
                        .padding(.bottom, model.needsBottom ? BrowserModel.bar : 0)
                        .ignoresSafeArea(edges: model.needsBottom ? [] : .bottom)
                } else {
                    BrowserHome()
                }
                if model.started {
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
            model.onAutoCast = { v in if cast.media?.url != v.url || !(cast.active || cast.onPhone) { send(v) } }
        }
        .alert(missTitle, isPresented: $model.notFound) {
            if model.isYouTube {
                // L'appli YouTube a son propre bouton d'envoi, qui marche avec la télé.
                Button(tr("browser_youtube_open")) { openInYouTube() }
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
        .sheet(isPresented: $showVideos) { videoSheet }
        .onChange(of: library.adblock) { _, on in model.setAdblock(on) }
    }

    private var missTitle: String { tr(model.isYouTube ? "browser_youtube_title" : "browser_miss_title") }
    private var missBody: String { tr(model.isYouTube ? "browser_youtube_body" : "browser_miss_body") }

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
                        URLQueryItem(name: "body", value: "\(tr("report_intro"))\n\n\n————————\n\(model.address)\n\(model.reportDetails)")]
        if let u = c.url { UIApplication.shared.open(u) }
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
                            VStack(alignment: .leading, spacing: 3) {
                                Text(model.title.isEmpty ? Media.titleFromUrl(v.url) : model.title).lineLimit(1)
                                    .foregroundStyle(Palette.onSurface)
                                Text([i == 0 ? tr("browser_best") : nil, v.hls ? "HLS" : Media.ext(forMime: Media.guessMime(v.url)).uppercased(),
                                      v.duration > 0 ? Dlna.hms(v.duration) : nil, URL(string: v.url)?.host].compactMap { $0 }.joined(separator: " · "))
                                    .font(.footnote).foregroundStyle(Palette.muted).lineLimit(1)
                            }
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

    private func send(_ v: FoundVideo) {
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
            cast.playNow(MediaItem(url: url, title: title, headers: h, image: model.pageImage, subs: subs, subIndex: best,
                                   pageUrl: model.address))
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
