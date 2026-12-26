import SwiftUI
import TVCastKit
import UIKit
import WebKit

/// Ce qui empêche la page de s'afficher, dit clairement à la place d'un écran blanc (`WebProblem` d'Android).
struct WebProblem: Equatable {
    enum Kind { case offline, notFound, timeout, ssl, other, blank }
    let kind: Kind
    let url: String
    var code = 0

    var host: String {
        let h = Bookmark.host(url)
        return h.isEmpty ? url : h
    }
}

extension WebProblem {
    /// nil : pas une erreur à montrer (chargement annulé, remplacé par un autre, vidéo ou téléchargement pris en charge
    /// autrement, lien vers une appli, adresse arrêtée par le bloqueur de pubs) ; la page affichée reste là.
    init?(_ error: Error, requested: String) {
        let e = error as NSError
        let failed = (e.userInfo[NSURLErrorFailingURLErrorKey] as? URL)?.absoluteString ?? requested
        guard failed.hasPrefix("http") else { return nil }
        // Erreurs propres à WebKit : seul le port interdit (105) empêche vraiment d'ouvrir la page.
        if e.domain == "WebKitErrorDomain" {
            guard e.code == 105 else { return nil }
            self.init(kind: .other, url: failed)
            return
        }
        guard e.domain == NSURLErrorDomain else {
            self.init(kind: .other, url: failed)
            return
        }
        let kind: Kind
        switch e.code {
        case NSURLErrorCancelled, NSURLErrorUnsupportedURL, NSURLErrorUserCancelledAuthentication:
            return nil
        case NSURLErrorNotConnectedToInternet, NSURLErrorDataNotAllowed, NSURLErrorInternationalRoamingOff:
            kind = .offline
        case NSURLErrorCannotFindHost, NSURLErrorDNSLookupFailed, NSURLErrorCannotConnectToHost:
            kind = .notFound
        case NSURLErrorTimedOut:
            kind = .timeout
        case NSURLErrorSecureConnectionFailed, NSURLErrorServerCertificateHasBadDate, NSURLErrorServerCertificateUntrusted,
             NSURLErrorServerCertificateHasUnknownRoot, NSURLErrorServerCertificateNotYetValid,
             NSURLErrorClientCertificateRejected, NSURLErrorClientCertificateRequired:
            kind = .ssl
        default:
            kind = .other
        }
        self.init(kind: kind, url: failed)
    }
}

/// À la place d'un écran blanc : ce qui se passe, en clair, et quoi faire.
struct ProblemPanel: View {
    @EnvironmentObject var model: BrowserModel
    @EnvironmentObject var library: Library
    let problem: WebProblem

    var body: some View {
        ScrollView {
            VStack(spacing: 12) {
                EmptyState(icon: icon, title: title, text: text, problem: true) { buttons }
                Button(tr("web_back_home")) { model.goHome() }
                    .font(AppFont.labelLarge).foregroundStyle(Palette.amber)
                    .frame(minHeight: 44)
            }
            .padding(.horizontal, 28).padding(.vertical, 40)
        }
        .contentMargins(.bottom, Metrics.tabBarSpace, for: .scrollContent)
        .frame(maxWidth: .infinity, maxHeight: .infinity)
        .background(Palette.background.ignoresSafeArea(edges: .bottom))
    }

    @ViewBuilder private var buttons: some View {
        BigButton(text: tr("web_retry"), icon: "arrow.clockwise") { model.retry() }
        if problem.kind == .blank && library.adblock {
            BigButton(text: tr("web_retry_noads"), kind: .tonal) { model.retry(withoutAds: true) }
        }
        if problem.kind != .offline {
            BigButton(text: tr("web_open_outside"), icon: "safari", kind: .outlined) {
                if let u = URL(string: problem.url) { UIApplication.shared.open(u) }
            }
        }
    }

    private var icon: String {
        switch problem.kind {
        case .offline: return "wifi.slash"
        case .ssl: return "exclamationmark.shield"
        default: return "exclamationmark.circle"
        }
    }

    private var title: String {
        switch problem.kind {
        case .offline: return tr("web_err_offline")
        case .notFound: return tr("web_err_notfound")
        case .timeout: return tr("web_err_timeout")
        case .ssl: return tr("web_err_ssl")
        case .other: return tr("web_err_generic")
        case .blank: return tr("web_blank")
        }
    }

    private var text: String {
        let host = problem.host
        let body: String
        switch problem.kind {
        case .offline: body = tr("web_err_offline_body")
        case .notFound: body = tr("web_err_notfound_body", host)
        case .ssl: body = tr("web_err_ssl_body", host) + " " + tr("web_err_ssl_hint")
        case .blank: body = tr("web_blank_body")
        case .timeout, .other: body = host
        }
        return problem.code >= 400 ? body + "\n" + tr("web_err_code", problem.code) : body
    }
}

/// Les messages posés sur la page : « Touche la vidéo pour la lancer », lien copié, série suivie ; le choix de l'appui
/// long sur la vidéo ; et, au retour sur l'onglet, la vérification qu'elle n'est pas restée vide.
struct BrowserNotices: ViewModifier {
    @ObservedObject var model: BrowserModel

    func body(content: Content) -> some View {
        content
            .overlay(alignment: .top) {
                VStack(spacing: 8) {
                    if model.tapToPlay {
                        pill(tr("browser_tap_to_play"), icon: "hand.tap.fill", back: Palette.amber, front: Palette.onPrimary)
                    }
                    if let text = model.notice {
                        pill(text, icon: "checkmark.circle.fill", back: Palette.surfaceHighest, front: Palette.onSurface)
                    }
                }
                .padding(.horizontal, Metrics.edge).padding(.top, model.popupBlocked ? 124 : 64)
                .allowsHitTesting(false)
                .animation(.easeOut(duration: 0.2), value: model.tapToPlay)
                .animation(.easeOut(duration: 0.2), value: model.notice)
            }
            .confirmationDialog(tr("browser_lp_find"), isPresented: $model.videoPressed) {
                Button(tr("browser_lp_find")) { model.playVideoNow() }
                Button(tr("action_cancel"), role: .cancel) {}
            } message: { Text(tr("browser_lp_find_sub")) }
            .onReceive(Nav.shared.$tab) { t in if t == .browser { model.checkBlankNow() } }
    }

    private func pill(_ text: String, icon: String, back: Color, front: Color) -> some View {
        Label(text, systemImage: icon)
            .font(AppFont.labelLarge).foregroundStyle(front)
            .padding(.horizontal, 16).padding(.vertical, 10)
            .background(back, in: RoundedRectangle(cornerRadius: Radius.panel))
            .shadow(color: .black.opacity(0.35), radius: 6, y: 2)
            .transition(.opacity)
    }
}

/// Une vidéo repérée dans la page : son titre, sa durée (ou « Direct »), et de quoi la reconnaître.
struct FoundRow: View {
    let video: FoundVideo
    let title: String
    let info: VideoInfo?
    let best: Bool

    var body: some View {
        VStack(alignment: .leading, spacing: 3) {
            HStack(spacing: 8) {
                Text(title).lineLimit(1).foregroundStyle(Palette.onSurface)
                // La durée tout de suite visible : 25 min, c'est l'épisode ; 0:12, une pub.
                if let d = duration { Text(d).font(AppFont.labelLarge).foregroundStyle(Palette.amber).fixedSize() }
            }
            Text(details).font(.footnote).foregroundStyle(Palette.muted).lineLimit(1)
        }
    }

    private var duration: String? {
        if info?.live == true { return tr("browser_live") }
        let d = video.duration
        if d <= 0 { return nil }
        return d < 60 ? String(format: "0:%02d", Int(d)) : LanText.runtime(d)
    }

    private var details: String {
        var parts: [String] = []
        if info?.silent == true { parts.append(tr("browser_silent")) }
        if let info, info.qualities > 0 {
            parts.append(tr("browser_auto_quality", info.qualities))
            if info.maxHeight > 0 { parts.append("\(info.maxHeight)p") }
        } else {
            parts.append(video.hls ? "HLS" : Media.ext(forMime: Media.guessMime(video.url)).uppercased())
        }
        let host = Bookmark.host(video.url)
        if !host.isEmpty { parts.append(host) }
        if best { parts.append(tr("browser_best")) }
        return parts.joined(separator: " · ")
    }
}

/// L'adresse de la page à partager.
struct SharedPage: Identifiable {
    let url: URL
    var id: String { url.absoluteString }
}

/// La feuille de partage de l'iPhone. (Pas `ShareLink` : la barre d'adresse retire ses boutons en rendant le clavier.)
struct PageShareSheet: UIViewControllerRepresentable {
    let url: URL
    func makeUIViewController(context: Context) -> UIActivityViewController {
        UIActivityViewController(activityItems: [url], applicationActivities: nil)
    }
    func updateUIViewController(_ controller: UIActivityViewController, context: Context) {}
}
