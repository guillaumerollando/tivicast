import SwiftUI
import StoreKit
import UIKit
import TVCastKit

/// Liens propres à la version iPhone.
enum AppLinks {
    /// Identifiant App Store de l'appli (fiche « Tivicast: Cast to TV » créée le 2026-12-08).
    static let appStoreId = "6844310720"
    static var storePage: String { "https://apps.apple.com/app/id\(appStoreId)" }
    static let support = "support@rollandostudio.com"
    static let studio = "https://rollandostudio.com"
    static var version: String { Bundle.main.object(forInfoDictionaryKey: "CFBundleShortVersionString") as? String ?? "1.0" }
}

/// Les réglages d'Android, dans le même ordre, en fenêtre ouverte par la roue dentée de l'en-tête.
struct SettingsSheet: View {
    @EnvironmentObject var nav: Nav
    @EnvironmentObject var library: Library
    @Environment(\.openURL) private var openURL
    @Environment(\.dismiss) private var dismiss
    @ObservedObject private var profiles = Profiles.shared
    // Mêmes clés et mêmes valeurs de départ que sur Android.
    @AppStorage("embed_subs") private var embedSubs = true
    @AppStorage("catalog_online") private var filmArt = true
    @AppStorage("smooth_slides_v2") private var smoothSlides = false
    @State private var cleared = false
    @State private var showStyle = false

    var body: some View {
        AppSheet(title: tr("settings_title"), large: true) {
            Group {
            Button { showStyle = true } label: {
                SettingRow(icon: "paintpalette", title: tr("style_title"), sub: tr("style_sub")) {
                    Image(systemName: "chevron.right").foregroundStyle(Palette.muted)
                }
            }
            .buttonStyle(.plain)
            .sheet(isPresented: $showStyle) { StyleSheet() }
            ProfileSettingsRow()
            LinkTvSettingsRow()
            LinkPcSettingsRow()
            // Un profil enfant ne choisit pas les sources.
            if !profiles.kid { sourcesRow }
            SwitchRow(icon: "hand.raised", title: tr("settings_adblock"), sub: tr("settings_adblock_sub"), on: $library.adblock)
            Button {
                History.shared.clear()
                cleared = true
            } label: {
                SettingRow(icon: "clock.arrow.circlepath", title: tr("settings_clear"), sub: cleared ? tr("ios_cleared") : nil)
            }
            .buttonStyle(.plain)
            }
            Divider().padding(.vertical, 8)
            Group {
            SwitchRow(icon: "captions.bubble", title: tr("settings_embed"), sub: tr("settings_embed_sub"), on: $embedSubs)
            SwitchRow(icon: "photo.on.rectangle", title: tr("settings_art"), sub: tr("ios_art_sub"), on: $filmArt)
            SwitchRow(icon: "leaf", title: tr("settings_power"), sub: tr("settings_power_sub"), on: $library.powerSaver)
            SwitchRow(icon: "photo.stack", title: tr("settings_smooth_slides"), sub: tr("settings_smooth_slides_sub"), on: $smoothSlides)
            SwitchRow(icon: "iphone.radiowaves.left.and.right", title: tr("settings_shake"), sub: tr("settings_shake_sub"), on: $library.shakeHelp)
            }
            Divider().padding(.vertical, 8)
            BackupRows()
            Divider().padding(.vertical, 8)
            ShareLink(item: tr("share_text", AppLinks.storePage)) {
                SettingRow(icon: "square.and.arrow.up", title: tr("settings_share"), sub: tr("settings_share_sub"))
            }
            .buttonStyle(.plain)
            Button {
                if let u = URL(string: "https://apps.apple.com/app/id\(AppLinks.appStoreId)?action=write-review") { openURL(u) }
            } label: {
                SettingRow(icon: "star", title: tr("settings_rate"), sub: tr("settings_rate_sub"))
            }
            .buttonStyle(.plain)

            // À propos.
            VStack(alignment: .leading, spacing: Metrics.stack) {
                HStack(spacing: 12) {
                    AppLogo(size: 40)
                    VStack(alignment: .leading, spacing: 0) {
                        Text(tr("app_name")).font(AppFont.titleMedium)
                        Text(tr("about_version", AppLinks.version)).font(AppFont.bodySmall).foregroundStyle(Palette.muted)
                    }
                }
                Text(tr("about_body")).font(AppFont.bodyMedium)
                // Mention et logo exigés par TMDB (textes en anglais, comme sur Android).
                Button { if let u = URL(string: "https://www.themoviedb.org") { openURL(u) } } label: {
                    Image("TmdbLogo").resizable().scaledToFit().frame(height: 12).accessibilityLabel("TMDB")
                }
                .buttonStyle(.plain)
                Text(verbatim: "Film and series data and images: TMDB. This product uses the TMDB API but is not endorsed or certified by TMDB. Streaming availability: JustWatch.")
                    .font(AppFont.bodySmall).foregroundStyle(Palette.muted)
            }
            .padding(.vertical, 16)

            // La signature du studio.
            Button { if let u = URL(string: AppLinks.studio) { openURL(u) } } label: {
                VStack(spacing: 0) {
                    Text(tr("about_made_by")).font(AppFont.labelLarge).foregroundStyle(Palette.muted)
                    Image("RollandoStudio").resizable().scaledToFit().frame(width: 210).padding(.top, 10)
                        .accessibilityLabel("Rollando Studio")
                    Text(tr("about_more")).font(AppFont.labelLarge)
                        .foregroundStyle(Palette.onSecondaryContainer)
                        .padding(.horizontal, 20).padding(.vertical, 10)
                        .background(Palette.secondaryContainer, in: Capsule())
                        .padding(.top, 16)
                }
                .frame(maxWidth: .infinity)
                .padding(.vertical, 22).padding(.horizontal, 16)
                .background(Palette.surfaceHighest.opacity(0.6), in: RoundedRectangle(cornerRadius: Radius.panel))
            }
            .buttonStyle(PressStyle())
        }
    }
}

extension SettingsSheet {
    private var sourcesRow: some View {
        Button {
            dismiss()
            DispatchQueue.main.asyncAfter(deadline: .now() + 0.35) { nav.showSources = true }
        } label: {
            SettingRow(icon: "film.stack", title: tr("sources_title"), sub: tr("sources_settings_sub")) {
                Image(systemName: "chevron.right").foregroundStyle(Palette.muted)
            }
        }
        .buttonStyle(.plain)
    }
}

/// « Sources » : les catalogues gratuits et légaux à parcourir et à chercher (désactivés par défaut).
struct SourcesSheet: View {
    @EnvironmentObject var nav: Nav
    @EnvironmentObject var library: Library
    @Environment(\.dismiss) private var dismiss

    var body: some View {
        AppSheet(title: tr("sources_title")) {
            Text(tr("sources_sub")).font(AppFont.bodyMedium).foregroundStyle(Palette.muted).padding(.bottom, 6)
            sourceRow("film", tr("free_title"), tr("free_sub"), $library.freeFilms)
            sourceRow("play.rectangle", "PeerTube", tr("sources_peertube"), $library.peertube)
            sourceRow("building.columns", "Internet Archive", tr("sources_archive"), $library.archive)
            // Services gratuits du pays (Arte, Plex…) : rien n'est ajouté d'office, chacun choisit.
            let services = FreeServices.available
            if !services.isEmpty {
                Text(tr("sources_services")).font(AppFont.titleSmall).foregroundStyle(Palette.amber).padding(.top, 12)
                Text(tr("sources_services_sub")).font(AppFont.bodySmall).foregroundStyle(Palette.muted)
                ForEach(services) { s in
                    // Pubs laissées sur tous ces services (Arte compris) ; Plex refuse même de lire sans elles.
                    sourceRow("theatermasks", s.name, tr(s.ads ? "sources_service_ads" : "sources_service_ads_kept"),
                              Binding(get: { library.services.contains(s) },
                                      set: { if $0 { library.services.insert(s) } else { library.services.remove(s) } }))
                }
                // Mention demandée par TMDB pour ces données, et ce que Tivicast garantit (rien : TMDB fait foi).
                Text(tr("sources_services_tmdb")).font(AppFont.bodySmall).foregroundStyle(Palette.muted)
            }
            VideothequeSources(onAdd: { dismiss(); DispatchQueue.main.asyncAfter(deadline: .now() + 0.35) { nav.showNetwork = true } })
            Text(tr("sources_yours")).font(AppFont.titleSmall).foregroundStyle(Palette.amber).padding(.top, 12)
            Button {
                dismiss()
                DispatchQueue.main.asyncAfter(deadline: .now() + 0.35) { nav.showNetwork = true }
            } label: {
                SettingRow(icon: "externaldrive.connected.to.line.below", title: tr("home_network"), sub: tr("sources_lan_sub")) {
                    Image(systemName: "arrow.right").foregroundStyle(Palette.muted)
                }
                .padding(.horizontal, 14)
                .background(Palette.surface, in: RoundedRectangle(cornerRadius: Radius.card))
            }
            .buttonStyle(.plain)
            Button {
                dismiss()
                DispatchQueue.main.asyncAfter(deadline: .now() + 0.35) { IptvStore.shared.open() }
            } label: {
                SettingRow(icon: "antenna.radiowaves.left.and.right", title: tr("sources_iptv"), sub: tr("sources_iptv_sub")) {
                    Image(systemName: "arrow.right").foregroundStyle(Palette.muted)
                }
                .padding(.horizontal, 14)
                .background(Palette.surface, in: RoundedRectangle(cornerRadius: Radius.card))
            }
            .buttonStyle(.plain)
            Text(tr("sources_where")).font(AppFont.bodySmall).foregroundStyle(Palette.muted).padding(.top, 8)
        }
    }
}

extension SourcesSheet {
    /// Une source qu'on allume ou éteint ; la première ajoutée, une fenêtre dit où la retrouver.
    func sourceRow(_ icon: String, _ title: String, _ sub: String, _ on: Binding<Bool>) -> some View {
        SwitchRow(icon: icon, title: title, sub: sub, on: Binding(get: { on.wrappedValue }, set: { v in
            on.wrappedValue = v
            if v && library.firstSourceAdded() {
                dismiss()
                DispatchQueue.main.asyncAfter(deadline: .now() + 0.4) { nav.sourceAdded = true }
            }
        }))
        .padding(.horizontal, 14)
        .background(Palette.surface, in: RoundedRectangle(cornerRadius: Radius.card))
    }
}

/// L'aide « ? » : les problèmes courants avec ce que l'appli constate et les bons boutons, puis « Signaler un problème ».
struct HelpSheet: View {
    @EnvironmentObject var cast: CastController
    @EnvironmentObject var nav: Nav
    @Environment(\.dismiss) private var dismiss
    @State private var open: Set<String> = []
    @State private var copied = false

    private var problems: [(String, String, String)] {[
        ("tv", tr("help_tv_title"), tr("help_tv_body")),
        ("format", tr("help_format_title"), tr("help_format_body")),
        ("subs", tr("help_subs_title"), tr("help_subs_body")),
        ("hdmi", tr("help_hdmi_title"), tr("help_hdmi_body")),
        ("sleep", tr("help_sleep_title"), tr("ios_help_sleep_body")),
    ]}

    var body: some View {
        AppSheet(title: tr("help_title"), large: true) {
            Text(tr("help_section")).font(AppFont.titleMedium).padding(.vertical, 8).accessibilityAddTraits(.isHeader)
            ForEach(problems, id: \.0) { id, title, text in
                VStack(alignment: .leading, spacing: 10) {
                    Button {
                        withAnimation { if open.contains(id) { open.remove(id) } else { open.insert(id) } }
                    } label: {
                        HStack {
                            Text(title).font(AppFont.bodyLarge).foregroundStyle(Palette.onSurface).multilineTextAlignment(.leading)
                            Spacer()
                            Image(systemName: open.contains(id) ? "chevron.up" : "chevron.down").foregroundStyle(Palette.muted)
                        }
                        .padding(.vertical, 12)
                        .contentShape(Rectangle())
                    }
                    .buttonStyle(.plain)
                    .accessibilityValue(tr(open.contains(id) ? "state_expanded" : "state_collapsed"))
                    if open.contains(id) {
                        Text(text).font(AppFont.bodyMedium).foregroundStyle(Palette.muted)
                        diag(id)
                    }
                }
            }
            Text(tr("help_report_hint")).font(AppFont.bodySmall).foregroundStyle(Palette.muted).padding(.top, 16)
            BigButton(text: tr("help_report"), icon: "ladybug", kind: .tonal) { report() }
            if copied { Text(tr("report_no_mail", AppLinks.support)).font(AppFont.bodySmall).foregroundStyle(Palette.muted) }
        }
    }

    /// Ce que l'appli sait de la situation, avec les boutons utiles.
    @ViewBuilder private func diag(_ id: String) -> some View {
        VStack(alignment: .leading, spacing: 6) {
            switch id {
            case "tv":
                let ip = LocalNet.localIPv4()
                status(ip != nil, ip.map { tr("diag_wifi_ok", $0) } ?? tr("diag_wifi_none"))
                status(!cast.tvs.isEmpty, tr("diag_tvs_found", cast.tvs.count))
                HStack {
                    Button(tr(cast.searching ? "tv_searching" : "tv_search_again")) { cast.search() }
                        .buttonStyle(.borderedProminent).disabled(cast.searching)
                    Button(tr("tv_add_ip")) { dismiss(); DispatchQueue.main.asyncAfter(deadline: .now() + 0.35) { nav.showTvs = true } }
                }
                .font(AppFont.labelLarge)
            case "format":
                if let m = cast.media {
                    let via = cast.selected.map { $0.kind == .cast ? "Google Cast" : "DLNA" } ?? "—"
                    let ext = Media.isHls(m.url, mime: m.mime ?? Media.guessMime(m.url)) ? "HLS"
                        : Media.ext(forMime: m.mime ?? Media.guessMime(m.url)).uppercased()
                    Text(tr("diag_current", ext.isEmpty ? "?" : ext, via)).font(AppFont.bodyMedium)
                    Button(tr("action_send_again")) { dismiss(); cast.cast() }
                        .buttonStyle(.borderedProminent).font(AppFont.labelLarge).disabled(cast.selected == nil)
                } else {
                    Text(tr("diag_no_video")).font(AppFont.bodyMedium)
                }
            case "subs":
                Text(tr(cast.selected == nil ? "diag_no_tv" : cast.selected?.kind == .cast ? "diag_tv_cast" : "diag_tv_dlna")).font(AppFont.bodyMedium)
            case "hdmi":
                status(cast.selected != nil, cast.selected?.name ?? tr("diag_no_tv"))
                if let tv = cast.selected {
                    Button(tr("tv_disconnect", tv.name)) { dismiss(); cast.disconnect() }.font(AppFont.labelLarge)
                }
            default:
                EmptyView()
            }
        }
        .padding(16)
        .frame(maxWidth: .infinity, alignment: .leading)
        .background(Palette.surfaceHigh, in: RoundedRectangle(cornerRadius: Radius.panel))
        .padding(.bottom, 12)
    }

    private func status(_ ok: Bool, _ text: String) -> some View {
        HStack(spacing: 8) {
            Image(systemName: ok ? "checkmark.circle.fill" : "exclamationmark.circle").foregroundStyle(ok ? Palette.teal : Palette.amber)
            Text(text).font(AppFont.bodyMedium)
        }
    }

    /// Mail prérempli vers le support : version, système, modèle, télé, site d'origine, état de la lecture, dernier message
    /// et journal de l'Ambiance ([ProblemReport]).
    private func report() {
        let body = ProblemReport.body(cast: cast)
        var c = URLComponents()
        c.scheme = "mailto"
        c.path = AppLinks.support
        c.queryItems = [URLQueryItem(name: "subject", value: "[Bug] Tivicast \(AppLinks.version) iOS"),
                        URLQueryItem(name: "body", value: body)]
        guard let u = c.url else { return }
        UIApplication.shared.open(u) { ok in
            if !ok {
                UIPasteboard.general.string = AppLinks.support
                copied = true
            }
        }
    }
}

/// Secouer le téléphone ouvre l'aide (réglage « Secouer pour obtenir de l'aide », comme sur Android).
extension UIWindow {
    open override func motionEnded(_ motion: UIEvent.EventSubtype, with event: UIEvent?) {
        super.motionEnded(motion, with: event)
        guard motion == .motionShake else { return }
        Task { @MainActor in if Library.shared.shakeHelp { Nav.shared.showHelp = true } }
    }
}
