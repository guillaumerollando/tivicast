import SwiftUI

/// Un site gratuit et légal où l'appli trouve bien la vidéo (la même liste qu'Android, `Starter.kt`).
/// [countries] : pays où il est proposé (télé publique du pays) ; nil = partout.
struct StarterSite {
    let host: String
    let name: String
    let url: String
    let desc: String
    let icon: String
    var countries: Set<String>?
}

enum Starters {
    static let europe: Set<String> = [
        "FR", "DE", "AT", "CH", "BE", "LU", "NL", "IT", "ES", "PT", "PL", "IE", "GB", "DK", "SE", "FI", "NO", "CZ",
        "SK", "HU", "SI", "HR", "RO", "BG", "GR", "CY", "MT", "EE", "LV", "LT", "MC", "AD", "LI", "SM", "IS",
    ]

    static let sites: [StarterSite] = [
        StarterSite(host: "ardmediathek.de", name: "ARD Mediathek", url: "https://www.ardmediathek.de", desc: tr("start_ard"),
                    icon: "https://www.ardmediathek.de/apple-touch-icon.png", countries: ["DE", "AT", "CH", "LU", "LI"]),
        StarterSite(host: "zdf.de", name: "ZDF", url: "https://www.zdf.de", desc: tr("start_zdf"),
                    icon: "https://upload.wikimedia.org/wikipedia/commons/thumb/2/21/ZDF_logo%21_Logo_2021.svg/250px-ZDF_logo%21_Logo_2021.svg.png",
                    countries: ["DE", "AT", "CH"]),
        StarterSite(host: "rtve.es", name: "RTVE Play", url: "https://www.rtve.es/play/", desc: tr("start_rtve"),
                    icon: "https://upload.wikimedia.org/wikipedia/commons/thumb/e/ee/Logo_RTVE.svg/250px-Logo_RTVE.svg.png", countries: ["ES", "AD"]),
        StarterSite(host: "arte.tv", name: "Arte", url: "https://www.arte.tv", desc: tr("start_arte"),
                    icon: "https://static-cdn.arte.tv/replay/favicons/favicon-194x194.png", countries: europe),
        StarterSite(host: "dw.com", name: "DW", url: "https://www.dw.com/en/live-tv/channel-english", desc: tr("start_dw"),
                    icon: "https://upload.wikimedia.org/wikipedia/commons/thumb/7/75/Deutsche_Welle_symbol_2012.svg/250px-Deutsche_Welle_symbol_2012.svg.png"),
        StarterSite(host: "archive.org", name: "Internet Archive", url: "https://archive.org/details/feature_films", desc: tr("start_archive"),
                    icon: "https://archive.org/offshoot_assets/apple-touch-icon.png"),
        StarterSite(host: "sepiasearch.org", name: "PeerTube", url: "https://sepiasearch.org", desc: tr("start_peertube"),
                    icon: "https://joinpeertube.org/img/icons/apple-touch-icon.png"),
        StarterSite(host: "video.blender.org", name: "Blender Studio", url: "https://video.blender.org/c/blender_open_movies/videos?sort=-views",
                    desc: tr("start_blender"),
                    icon: "https://upload.wikimedia.org/wikipedia/commons/thumb/0/0c/Blender_logo_no_text.svg/250px-Blender_logo_no_text.svg.png"),
        StarterSite(host: "commons.wikimedia.org", name: "Wikimedia Commons",
                    url: "https://commons.wikimedia.org/w/index.php?title=Special:MediaSearch&type=video&search=film", desc: tr("start_commons"),
                    icon: "https://commons.wikimedia.org/static/apple-touch/commons.png"),
        StarterSite(host: "plus.nasa.gov", name: "NASA+", url: "https://plus.nasa.gov", desc: tr("start_nasa"),
                    icon: "https://plus.nasa.gov/wp-content/uploads/2023/03/cropped-nasa-png-placeholder.png?w=192"),
    ]

    /// Pays du téléphone, sans autorisation : la région réglée, et celle de la langue (« fr-FR »).
    static var countries: Set<String> { Set(countryList) }
    /// Les mêmes, la région réglée d'abord.
    static var countryList: [String] {
        var out: [String] = []
        for r in [Locale.current.region?.identifier] + Locale.preferredLanguages.map({ Locale(identifier: $0).region?.identifier }) {
            if let r = r?.uppercased(), r.count == 2, !out.contains(r) { out.append(r) }
        }
        return out
    }

    /// Sites pas encore dans « Mes sites », ni écartés, et proposés dans ce pays ; la télé du pays d'abord.
    static func sites(known: Set<String>, dismissed: Set<String>) -> [StarterSite] {
        let c = countries
        return sites.filter { s in
            !dismissed.contains(s.host) && !known.contains { $0.hasSuffix(s.host) } && (s.countries.map { !$0.isDisjoint(with: c) } ?? true)
        }
        .sorted { ($0.countries == nil ? 1 : 0) < ($1.countries == nil ? 1 : 0) }
    }
}

/// « À découvrir » : de quoi essayer l'appli tout de suite (sources libres, sites gratuits et légaux).
/// Appui long sur une carte : « Ne plus proposer ».
struct StarterSection: View {
    @EnvironmentObject var nav: Nav
    @EnvironmentObject var library: Library
    var showSites = true

    var body: some View {
        let sites = showSites ? Starters.sites(known: Set(library.sites.map(\.host)), dismissed: library.dismissedStarters) : []
        let films = !library.anySource && !library.dismissedStarters.contains("free-films")
        let tv = FreeChannels.visible(library) && IptvStore.shared.lists.isEmpty
        if tv || films || !sites.isEmpty {
            VStack(alignment: .leading, spacing: 0) {
                SectionTitle(tr("start_title"))
                ScrollView(.horizontal, showsIndicators: false) {
                    LazyHStack(spacing: Metrics.tileGap) {
                        if tv { FreeChannelsCard() }
                        if films {
                            StarterCard(title: tr("sources_card"), desc: tr("sources_card_sub"), color: ActionColors.movies, id: "free-films",
                                        action: { nav.showSources = true }) {
                                Image(systemName: "film").font(.system(size: 20, weight: .semibold)).foregroundStyle(.white)
                            }
                        }
                        ForEach(sites, id: \.host) { s in
                            StarterCard(title: s.name, desc: s.desc, color: Vivid.forName(s.host), id: s.host,
                                        action: { nav.browse(s.url) }) {
                                SiteIcon(host: s.host, size: 24, icon: s.icon)
                            }
                        }
                    }
                    .padding(.horizontal, Metrics.edge)
                }
            }
        }
    }
}

/// Une suggestion : plus large qu'une tuile (icône, nom, deux lignes qui donnent envie). Appui long : ne plus proposer.
struct StarterCard<Icon: View>: View {
    @EnvironmentObject var library: Library
    let title: String
    let desc: String
    let color: Color
    let id: String
    let action: () -> Void
    @ViewBuilder var icon: () -> Icon

    var body: some View {
        Button(action: action) {
            VStack(alignment: .leading, spacing: 6) {
                HStack(spacing: 8) {
                    icon().frame(width: 24, height: 24)
                    Text(title).font(AppFont.titleSmall).foregroundStyle(.white).lineLimit(1)
                }
                Text(desc).font(AppFont.bodySmall).foregroundStyle(.white.opacity(0.85)).lineLimit(3)
                    .multilineTextAlignment(.leading)
                Spacer(minLength: 0)
            }
            .padding(12)
            .frame(width: 206, height: 112, alignment: .topLeading)
            .background(tileGradient(color), in: RoundedRectangle(cornerRadius: Radius.tile + 2))
        }
        .buttonStyle(PressStyle())
        .accessibilityLabel("\(title), \(desc)")
        .contextMenu {
            Button { library.dismissStarter(id) } label: { Label(tr("start_dismiss"), systemImage: "eye.slash") }
        }
    }
}
