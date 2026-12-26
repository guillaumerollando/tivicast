import ImageIO
import SwiftUI
import UIKit
import WidgetKit

/// Widgets de l'écran d'accueil (mêmes usages que ceux d'Android) :
/// - « Reprendre + chaînes » et « Reprendre + sites » : la vidéo en cours, puis une rangée de chaînes ou de sites ;
/// - « Mes vidéos en cours » : toutes les reprises, en petites affiches ;
/// - « Mes chaînes » : la télé en direct seulement ;
/// - « Reprendre » : la dernière vidéo, affiche en grand ;
/// - « Photos et vidéos » : ouvre l'album pour caster.
/// Les données viennent de l'appli (dossier commun, `AppGroup.publish`).
@main
struct TVCastWidgets: WidgetBundle {
    var body: some Widget {
        HomeWidget()
        SitesWidget()
        StackWidget()
        ChannelsWidget()
        ResumeWidget()
        PhotosWidget()
    }
}

private let group = "group.com.rollandostudio.universaltvcast"
private let amber = Color(red: 1, green: 0xB8 / 255, blue: 0x6B / 255)
private let night = Color(red: 0x0F / 255, green: 0x11 / 255, blue: 0x15 / 255)
private let pink = Color(red: 0xE0 / 255, green: 0x45 / 255, blue: 0x7B / 255)

// MARK: - Données

/// Une case (`AppGroup.Cell`) : [id] la retrouve dans l'appli.
struct Cell: Codable, Hashable {
    var id: String
    var title: String
    var sub: String
    var progress: Double?
    var image: String?
}

struct Feed: Codable {
    var resume: [Cell] = []
    var channels: [Cell] = []
    var sites: [Cell] = []

    static func load() -> Feed {
        guard let d = UserDefaults(suiteName: group)?.data(forKey: "widget_feed"),
              let v = try? JSONDecoder().decode(Feed.self, from: d) else { return Feed() }
        return v
    }

    /// Galerie des widgets : un exemple parlant tant que rien n'a été regardé.
    static var sample: Feed {
        let one = Cell(id: "", title: String(localized: "widget_sample_title"), sub: String(localized: "widget_sample_sub"),
                       progress: 0.4, image: nil)
        let names = ["Arte", "BBC", "ZDF", "RAI"]
        let channels = names.map { Cell(id: $0, title: $0, sub: "", progress: nil, image: nil) }
        return Feed(resume: [one], channels: channels, sites: [Cell(id: "a", title: "arte.tv", sub: "arte.tv", progress: nil, image: nil)])
    }
}

struct FeedEntry: TimelineEntry {
    let date: Date
    let feed: Feed
    /// Affiches et logos déjà chargés (un widget ne peut rien charger lui-même).
    var images: [String: UIImage] = [:]

    func image(_ c: Cell) -> UIImage? { c.image.flatMap { images[$0] } }
}

struct FeedProvider: TimelineProvider {
    /// Ce que ce widget montre (pour ne charger que ses images).
    let shown: (Feed, WidgetFamily) -> [Cell]

    func placeholder(in context: Context) -> FeedEntry { FeedEntry(date: Date(), feed: .sample) }

    func getSnapshot(in context: Context, completion: @escaping (FeedEntry) -> Void) {
        let feed = Feed.load()
        if context.isPreview && feed.resume.isEmpty && feed.channels.isEmpty {
            completion(placeholder(in: context))
            return
        }
        build(feed, context.family, completion)
    }

    func getTimeline(in context: Context, completion: @escaping (Timeline<FeedEntry>) -> Void) {
        // L'appli redemande un dessin à chaque changement : pas de mise à jour à heure fixe.
        build(Feed.load(), context.family) { completion(Timeline(entries: [$0], policy: .never)) }
    }

    private func build(_ feed: Feed, _ family: WidgetFamily, _ done: @escaping (FeedEntry) -> Void) {
        let wanted = shown(feed, family).compactMap(\.image)
        Task {
            var images: [String: UIImage] = [:]
            await withTaskGroup(of: (String, UIImage?).self) { g in
                for u in Set(wanted) { g.addTask { (u, await Picture.load(u)) } }
                for await (u, i) in g { if let i { images[u] = i } }
            }
            done(FeedEntry(date: Date(), feed: feed, images: images))
        }
    }
}

/// Une image réduite : un widget n'a droit qu'à peu de mémoire.
enum Picture {
    static func load(_ s: String) async -> UIImage? {
        if s.hasPrefix("group:") {
            guard let root = FileManager.default.containerURL(forSecurityApplicationGroupIdentifier: group) else { return nil }
            let f = root.appendingPathComponent("widget-art", isDirectory: true).appendingPathComponent(String(s.dropFirst(6)))
            guard let data = try? Data(contentsOf: f) else { return nil }
            return small(data)
        }
        guard s.hasPrefix("http"), let u = URL(string: s) else { return nil }
        let r = URLRequest(url: u, cachePolicy: .returnCacheDataElseLoad, timeoutInterval: 6)
        guard let (data, resp) = try? await URLSession.shared.data(for: r) else { return nil }
        if let h = resp as? HTTPURLResponse, h.statusCode >= 400 { return nil }
        return small(data)
    }

    private static func small(_ data: Data) -> UIImage? {
        guard let src = CGImageSourceCreateWithData(data as CFData, nil) else { return nil }
        let options: [CFString: Any] = [
            kCGImageSourceCreateThumbnailFromImageAlways: true,
            kCGImageSourceCreateThumbnailWithTransform: true,
            kCGImageSourceThumbnailMaxPixelSize: 400,
        ]
        guard let img = CGImageSourceCreateThumbnailAtIndex(src, 0, options as CFDictionary) else { return nil }
        return UIImage(cgImage: img)
    }
}

/// L'adresse ouverte dans l'appli au toucher.
private func link(_ what: String, _ name: String, _ value: String) -> URL {
    let v = value.addingPercentEncoding(withAllowedCharacters: .alphanumerics) ?? ""
    return URL(string: "universaltvcast://" + what + "?" + name + "=" + v) ?? homeLink
}
private let homeLink = URL(string: "universaltvcast://home")!
private func resumeLink(_ c: Cell?) -> URL {
    guard let c, !c.id.isEmpty else { return homeLink }
    return link("resume", "key", c.id)
}

// MARK: - Les widgets

struct HomeWidget: Widget {
    var body: some WidgetConfiguration {
        let provider = FeedProvider { f, _ in Array(f.resume.prefix(1)) + Array(f.channels.prefix(4)) }
        return StaticConfiguration(kind: "home", provider: provider) { e in
            WideView(entry: e, sites: false).containerBackground(night, for: .widget)
        }
        .configurationDisplayName(String(localized: "widget_name_home"))
        .description(String(localized: "widget_desc"))
        .supportedFamilies([.systemMedium])
    }
}

struct SitesWidget: Widget {
    var body: some WidgetConfiguration {
        let provider = FeedProvider { f, _ in Array(f.resume.prefix(1)) + Array(f.sites.prefix(4)) }
        return StaticConfiguration(kind: "sites", provider: provider) { e in
            WideView(entry: e, sites: true).containerBackground(night, for: .widget)
        }
        .configurationDisplayName(String(localized: "widget_name_sites"))
        .description(String(localized: "widget_desc_sites"))
        .supportedFamilies([.systemMedium])
    }
}

struct StackWidget: Widget {
    var body: some WidgetConfiguration {
        let provider = FeedProvider { f, family in Array(f.resume.prefix(StackView.count(family))) }
        return StaticConfiguration(kind: "stack", provider: provider) { e in
            StackView(entry: e).containerBackground(night, for: .widget)
        }
        .configurationDisplayName(String(localized: "widget_name_stack"))
        .description(String(localized: "widget_desc_stack"))
        .supportedFamilies([.systemMedium, .systemLarge])
    }
}

struct ChannelsWidget: Widget {
    var body: some WidgetConfiguration {
        let provider = FeedProvider { f, family in Array(f.channels.prefix(ChannelsView.count(family))) }
        return StaticConfiguration(kind: "channels", provider: provider) { e in
            ChannelsView(entry: e).containerBackground(night, for: .widget)
        }
        .configurationDisplayName(String(localized: "widget_name_channels"))
        .description(String(localized: "widget_desc_channels"))
        .supportedFamilies([.systemMedium, .systemLarge])
    }
}

struct ResumeWidget: Widget {
    var body: some WidgetConfiguration {
        let provider = FeedProvider { f, _ in Array(f.resume.prefix(1)) }
        return StaticConfiguration(kind: "resume", provider: provider) { e in
            ResumeView(entry: e)
        }
        .configurationDisplayName(String(localized: "widget_name_resume"))
        .description(String(localized: "widget_desc_resume"))
        .supportedFamilies([.systemSmall, .systemMedium])
    }
}

// MARK: - Les vues

/// L'affiche, ou un fond sombre avec une icône.
struct Poster: View {
    let image: UIImage?

    var body: some View {
        // L'image déborde de son cadre : c'est le fond qui donne la taille.
        Color.white.opacity(0.1)
            .overlay {
                if let image {
                    Image(uiImage: image).resizable().scaledToFill()
                } else {
                    Image(systemName: "play.fill").font(.system(size: 18)).foregroundStyle(amber)
                }
            }
            .clipped()
    }
}

/// L'avancement, en ambre.
struct Bar: View {
    let value: Double?

    var body: some View {
        if let value {
            GeometryReader { g in
                ZStack(alignment: .leading) {
                    Capsule().fill(.white.opacity(0.3))
                    Capsule().fill(amber).frame(width: g.size.width * min(1, max(0, value)))
                }
            }
            .frame(height: 3)
        }
    }
}

/// « Reprendre » : la dernière vidéo, affiche en grand. Un seul lien pour tout le widget : les `Link` ne marchent pas
/// dans le petit format.
struct ResumeView: View {
    let entry: FeedEntry

    var body: some View {
        let r = entry.feed.resume.first
        VStack(alignment: .leading, spacing: 4) {
            Text(String(localized: "home_resume")).font(.system(size: 12, weight: .heavy)).foregroundStyle(amber)
            Spacer(minLength: 0)
            if let r {
                Text(r.title).font(.system(size: 15, weight: .bold)).foregroundStyle(.white).lineLimit(2)
                if !r.sub.isEmpty {
                    Text(r.sub).font(.system(size: 11)).foregroundStyle(.white.opacity(0.8)).lineLimit(1)
                }
                Bar(value: r.progress)
            } else {
                Text(String(localized: "widget_empty")).font(.footnote).foregroundStyle(.white.opacity(0.8))
            }
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        .widgetURL(resumeLink(r))
        .containerBackground(for: .widget) {
            ZStack {
                night
                if let r, let img = entry.image(r) {
                    Color.clear.overlay { Image(uiImage: img).resizable().scaledToFill() }.clipped()
                    LinearGradient(colors: [.black.opacity(0.35), .black.opacity(0.85)], startPoint: .top, endPoint: .bottom)
                }
            }
        }
    }
}

/// La vidéo à reprendre, puis une rangée de chaînes ou de sites.
struct WideView: View {
    let entry: FeedEntry
    let sites: Bool

    var body: some View {
        let r = entry.feed.resume.first
        let row = Array((sites ? entry.feed.sites : entry.feed.channels).prefix(4))
        VStack(alignment: .leading, spacing: 10) {
            Link(destination: resumeLink(r)) { top(r) }
            if !row.isEmpty {
                HStack(spacing: 8) {
                    ForEach(row, id: \.self) { c in
                        Link(destination: link(sites ? "site" : "channel", "url", c.id)) {
                            if sites { SiteCell(cell: c, image: entry.image(c)) } else { ChannelCell(cell: c, image: entry.image(c)) }
                        }
                    }
                }
                .frame(height: 44)
            }
        }
    }

    private func top(_ r: Cell?) -> some View {
        HStack(spacing: 12) {
            Poster(image: r.flatMap { entry.image($0) })
                .frame(width: 104, height: 60)
                .clipShape(RoundedRectangle(cornerRadius: 10))
            VStack(alignment: .leading, spacing: 3) {
                Text(String(localized: "home_resume")).font(.system(size: 11, weight: .heavy)).foregroundStyle(amber)
                Text(r?.title ?? "Tivicast").font(.system(size: 14, weight: .bold)).foregroundStyle(.white).lineLimit(1)
                Text(r?.sub ?? String(localized: "widget_empty")).font(.system(size: 11)).foregroundStyle(.white.opacity(0.75))
                    .lineLimit(r == nil ? 2 : 1)
                Bar(value: r?.progress)
            }
            .frame(maxWidth: .infinity, alignment: .leading)
        }
    }
}

/// Une chaîne : son logo s'il se charge, sinon son nom. Logo sombre : tuile claire, sinon il disparaît.
struct ChannelCell: View {
    let cell: Cell
    let image: UIImage?

    var body: some View {
        let light = image.map { Ink.dark($0) } ?? false
        RoundedRectangle(cornerRadius: 10)
            .fill(light ? Color.white.opacity(0.92) : Color.white.opacity(0.12))
            .overlay {
                if let image {
                    Image(uiImage: image).resizable().scaledToFit().padding(6)
                } else {
                    Text(cell.title).font(.system(size: 11, weight: .semibold)).foregroundStyle(.white)
                        .lineLimit(2).multilineTextAlignment(.center).minimumScaleFactor(0.7).padding(4)
                }
            }
            .accessibilityLabel(cell.title)
    }
}

/// Un site : son icône et son nom.
struct SiteCell: View {
    let cell: Cell
    let image: UIImage?

    var body: some View {
        VStack(spacing: 3) {
            if let image {
                Image(uiImage: image).resizable().scaledToFill().frame(width: 24, height: 24)
                    .clipShape(RoundedRectangle(cornerRadius: 6))
            } else {
                Image(systemName: "globe").font(.system(size: 18)).foregroundStyle(amber).frame(width: 24, height: 24)
            }
            Text(cell.title).font(.system(size: 9, weight: .semibold)).foregroundStyle(.white).lineLimit(1).padding(.horizontal, 3)
        }
        .frame(maxWidth: .infinity, maxHeight: .infinity)
        .background(.white.opacity(0.12), in: RoundedRectangle(cornerRadius: 10))
    }
}

/// Un logo détouré dont une bonne part est noire.
enum Ink {
    static func dark(_ image: UIImage) -> Bool {
        guard let cg = image.cgImage else { return false }
        let n = 24
        var px = [UInt8](repeating: 0, count: n * n * 4)
        let info = CGImageAlphaInfo.premultipliedLast.rawValue
        let ok: Bool = px.withUnsafeMutableBytes { b in
            guard let c = CGContext(data: b.baseAddress, width: n, height: n, bitsPerComponent: 8, bytesPerRow: n * 4,
                                    space: CGColorSpaceCreateDeviceRGB(), bitmapInfo: info) else { return false }
            c.draw(cg, in: CGRect(x: 0, y: 0, width: n, height: n))
            return true
        }
        guard ok else { return false }
        var seen = 0, black = 0, clear = 0
        for i in 0..<(n * n) {
            let a = Int(px[i * 4 + 3])
            if a < 40 { clear += 1; continue }
            seen += 1
            let sum = Int(px[i * 4]) + Int(px[i * 4 + 1]) + Int(px[i * 4 + 2])
            if sum * 255 / a < 180 { black += 1 }
        }
        return clear > 0 && seen > 0 && Double(black) / Double(seen) > 0.18
    }
}

/// « Mes chaînes » : une grille de logos, un toucher et le direct part.
struct ChannelsView: View {
    @Environment(\.widgetFamily) private var family
    let entry: FeedEntry
    static func count(_ f: WidgetFamily) -> Int { f == .systemLarge ? 16 : 8 }

    var body: some View {
        let list = Array(entry.feed.channels.prefix(Self.count(family)))
        VStack(alignment: .leading, spacing: 8) {
            Text(String(localized: "widget_name_channels")).font(.system(size: 13, weight: .heavy)).foregroundStyle(amber)
            if list.isEmpty {
                Text(String(localized: "widget_empty_channels")).font(.footnote).foregroundStyle(.white.opacity(0.75))
            }
            LazyVGrid(columns: Array(repeating: GridItem(.flexible(), spacing: 8), count: 4), spacing: 8) {
                ForEach(list, id: \.self) { c in
                    Link(destination: link("channel", "url", c.id)) { ChannelCell(cell: c, image: entry.image(c)).frame(height: 44) }
                }
            }
            Spacer(minLength: 0)
        }
        .frame(maxWidth: .infinity, alignment: .leading)
    }
}

/// « Mes vidéos en cours » : toutes les reprises, en petites affiches.
struct StackView: View {
    @Environment(\.widgetFamily) private var family
    let entry: FeedEntry
    static func count(_ f: WidgetFamily) -> Int { f == .systemLarge ? 9 : 3 }

    var body: some View {
        let list = Array(entry.feed.resume.prefix(Self.count(family)))
        VStack(alignment: .leading, spacing: 8) {
            Text(String(localized: "widget_name_stack")).font(.system(size: 13, weight: .heavy)).foregroundStyle(amber)
            if list.isEmpty {
                Text(String(localized: "widget_empty")).font(.footnote).foregroundStyle(.white.opacity(0.75))
            }
            LazyVGrid(columns: Array(repeating: GridItem(.flexible(), spacing: 8), count: 3), spacing: 8) {
                ForEach(list, id: \.self) { c in
                    Link(destination: resumeLink(c)) { card(c) }
                }
            }
            Spacer(minLength: 0)
        }
        .frame(maxWidth: .infinity, alignment: .leading)
    }

    private func card(_ c: Cell) -> some View {
        VStack(alignment: .leading, spacing: 3) {
            Poster(image: entry.image(c)).frame(height: 58)
                .overlay(alignment: .bottom) { Bar(value: c.progress).padding(5) }
                .clipShape(RoundedRectangle(cornerRadius: 9))
            Text(c.title).font(.system(size: 11, weight: .semibold)).foregroundStyle(.white).lineLimit(1)
        }
    }
}

// MARK: - Photos et vidéos

struct PhotosWidget: Widget {
    var body: some WidgetConfiguration {
        StaticConfiguration(kind: "photos", provider: StaticProvider()) { _ in
            VStack(alignment: .leading) {
                Image(systemName: "photo.on.rectangle.angled").font(.system(size: 28, weight: .semibold)).foregroundStyle(.white)
                Spacer()
                Text(String(localized: "home_photos")).font(.system(size: 16, weight: .heavy)).foregroundStyle(.white)
                Text(String(localized: "home_photos_short")).font(.caption).foregroundStyle(.white.opacity(0.85))
            }
            .frame(maxWidth: .infinity, alignment: .leading)
            .widgetURL(URL(string: "universaltvcast://photos"))
            .containerBackground(LinearGradient(colors: [pink, pink.opacity(0.45)], startPoint: .topLeading, endPoint: .bottomTrailing), for: .widget)
        }
        .configurationDisplayName(String(localized: "home_photos"))
        .description(String(localized: "widget_desc_photos"))
        .supportedFamilies([.systemSmall])
    }
}

struct StaticProvider: TimelineProvider {
    struct E: TimelineEntry { let date: Date }
    func placeholder(in context: Context) -> E { E(date: Date()) }
    func getSnapshot(in context: Context, completion: @escaping (E) -> Void) { completion(E(date: Date())) }
    func getTimeline(in context: Context, completion: @escaping (Timeline<E>) -> Void) { completion(Timeline(entries: [E(date: Date())], policy: .never)) }
}
