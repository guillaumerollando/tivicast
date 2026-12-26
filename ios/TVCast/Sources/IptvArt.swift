import SwiftUI
import UIKit

// Visuel d'une chaîne, le même partout (accueil, mosaïque, zapping, lecteur) : port de `ui/ChannelArt.kt` d'Android.

/// Un seul format de tuile de chaîne dans toute l'appli (16:10). [width] : 80 pt, pour que la mosaïque tienne en
/// 4 colonnes dès 375 pt de large. [small] : le logo en petit, à côté d'un texte.
enum ChannelTiles {
    static let width: CGFloat = Metrics.favWidth
    static let gap: CGFloat = Metrics.tileGap
    static let corner: CGFloat = Radius.tile
    static let logoPad: CGFloat = 8
    static let edge: CGFloat = Metrics.edge
    static let smallCorner: CGFloat = 10
    static let smallPad: CGFloat = 6
    /// Fonds neutres d'un logo détouré (AppColors d'Android).
    static let tileLight = Color(hex: 0xF4F2EF)
    static let tileLightEnd = Color(hex: 0xE4E1DC)
    static let tileDarkTop = Color(hex: 0x2A2D35)
    static let tileDarkSolid = Color(hex: 0x23262D)
}

/// Fond choisi pour chaque logo (couleur unie), repris ailleurs (notification, écran verrouillé). Port de
/// `cast/ChannelArtColors.kt`.
@MainActor
enum ChannelArtColors {
    static var background: [String: Color] = [:]
}

/// Comment poser un logo : sur sa propre couleur de fond (logo « en carré »), ou sur un fond qui le fait ressortir.
final class LogoLook: @unchecked Sendable {
    let image: UIImage
    /// Couleur des bords du logo (opaques et d'une seule couleur) ; nil : logo détouré.
    let background: (r: Double, g: Double, b: Double)?
    /// Clarté moyenne du dessin (0 à 1).
    let ink: Double

    init(image: UIImage, background: (r: Double, g: Double, b: Double)?, ink: Double) {
        self.image = image; self.background = background; self.ink = ink
    }

    var backgroundColor: Color? { background.map { Color(.sRGB, red: $0.r, green: $0.g, blue: $0.b, opacity: 1) } }
    var backgroundLuminance: Double? { background.map { LogoLooks.luminance($0.r, $0.g, $0.b) } }
}

/// Logos prêts à poser, en mémoire (les images sont petites : 256 px au plus).
enum LogoLooks {
    private static let cache: NSCache<NSString, LogoLook> = {
        let c = NSCache<NSString, LogoLook>()
        c.countLimit = 400
        return c
    }()
    private static let side: CGFloat = 256

    static func peek(_ url: String?) -> LogoLook? { url.flatMap { cache.object(forKey: $0 as NSString) } }

    static func get(_ url: String) async -> LogoLook? {
        if let l = peek(url) { return l }
        guard let u = URL(string: url) else { return nil }
        var r = URLRequest(url: u, cachePolicy: .returnCacheDataElseLoad, timeoutInterval: 15)
        r.setValue("Mozilla/5.0 (iPhone; CPU iPhone OS 18_0 like Mac OS X)", forHTTPHeaderField: "User-Agent")
        guard let result = try? await URLSession.shared.data(for: r) else { return nil }
        let (data, resp) = result
        if let h = resp as? HTTPURLResponse, h.statusCode >= 400 { return nil }
        let look: LogoLook? = await Task.detached(priority: .utility) { analyse(data) }.value
        if let look { cache.setObject(look, forKey: url as NSString) }
        return look
    }

    /// Luminance relative (W3C), comme `Color.luminance()` de Compose.
    static func luminance(_ r: Double, _ g: Double, _ b: Double) -> Double {
        func lin(_ c: Double) -> Double { c <= 0.04045 ? c / 12.92 : pow((c + 0.055) / 1.055, 2.4) }
        return 0.2126 * lin(r) + 0.7152 * lin(g) + 0.0722 * lin(b)
    }

    static func luminance(hex: UInt32) -> Double {
        luminance(Double((hex >> 16) & 0xFF) / 255, Double((hex >> 8) & 0xFF) / 255, Double(hex & 0xFF) / 255)
    }

    /// Réduit le logo, retire ses marges transparentes, trouve la couleur de ses bords et la clarté de son dessin.
    private static func analyse(_ data: Data) -> LogoLook? {
        guard let src = UIImage(data: data)?.cgImage, src.width > 0, src.height > 0 else { return nil }
        let scale = min(1, side / CGFloat(max(src.width, src.height)))
        let w = max(1, Int(CGFloat(src.width) * scale)), h = max(1, Int(CGFloat(src.height) * scale))
        var px = [UInt8](repeating: 0, count: w * h * 4)
        let made: CGImage? = px.withUnsafeMutableBytes { buf -> CGImage? in
            guard let ctx = CGContext(data: buf.baseAddress, width: w, height: h, bitsPerComponent: 8, bytesPerRow: w * 4,
                                      space: CGColorSpaceCreateDeviceRGB(),
                                      bitmapInfo: CGImageAlphaInfo.premultipliedLast.rawValue) else { return nil }
            ctx.interpolationQuality = .high
            ctx.draw(src, in: CGRect(x: 0, y: 0, width: w, height: h))
            return ctx.makeImage()
        }
        guard let full = made else { return nil }
        func alpha(_ x: Int, _ y: Int) -> Int { Int(px[(y * w + x) * 4 + 3]) }
        func rgb(_ x: Int, _ y: Int) -> (Double, Double, Double) {
            let i = (y * w + x) * 4
            let a = max(1, Double(px[i + 3]))
            return (min(1, Double(px[i]) / a), min(1, Double(px[i + 1]) / a), min(1, Double(px[i + 2]) / a))
        }
        // Marges transparentes retirées (sinon un logo « en carré » flotte au milieu de vide).
        var l = w, t = h, r = -1, bo = -1
        for y in 0..<h { for x in 0..<w where alpha(x, y) > 24 {
            if x < l { l = x }; if x > r { r = x }; if y < t { t = y }; if y > bo { bo = y }
        } }
        if r < l || bo < t { l = 0; t = 0; r = w - 1; bo = h - 1 }
        let image: CGImage = (l == 0 && t == 0 && r == w - 1 && bo == h - 1) ? full
            : (full.cropping(to: CGRect(x: l, y: t, width: r - l + 1, height: bo - t + 1)) ?? full)
        let cw = r - l + 1, ch = bo - t + 1
        // Bords opaques et d'une seule couleur : c'est le fond du logo, on le prolonge.
        var edge: [(Int, Int)] = []
        let step = max(1, min(cw, ch) / 40)
        for x in stride(from: 0, to: cw, by: step) { edge.append((l + x, t)); edge.append((l + x, bo)) }
        for y in stride(from: 0, to: ch, by: step) { edge.append((l, t + y)); edge.append((r, t + y)) }
        let opaque = edge.filter { alpha($0.0, $0.1) > 220 }
        var bg: (r: Double, g: Double, b: Double)?
        if !edge.isEmpty && Double(opaque.count) >= Double(edge.count) * 0.9 {
            var groups: [Int: [(Double, Double, Double)]] = [:]
            for p in opaque {
                let c = rgb(p.0, p.1)
                let k = Int(c.0 * 255 / 24) * 10000 + Int(c.1 * 255 / 24) * 100 + Int(c.2 * 255 / 24)
                groups[k, default: []].append(c)
            }
            if let top = groups.values.max(by: { $0.count < $1.count }), Double(top.count) >= Double(edge.count) * 0.7 {
                let n = Double(top.count)
                bg = (top.map { $0.0 }.reduce(0, +) / n, top.map { $0.1 }.reduce(0, +) / n, top.map { $0.2 }.reduce(0, +) / n)
            }
        }
        // Clarté du dessin (pixels visibles) : pour choisir un fond contrasté quand le logo est détouré.
        var sum = 0.0, n = 0
        let s2 = max(1, min(cw, ch) / 30)
        for y in stride(from: t, through: bo, by: s2) {
            for x in stride(from: l, through: r, by: s2) where alpha(x, y) > 128 {
                let c = rgb(x, y)
                sum += luminance(c.0, c.1, c.2); n += 1
            }
        }
        return LogoLook(image: UIImage(cgImage: image), background: bg, ink: n == 0 ? 0.5 : sum / Double(n))
    }
}

/// Visuel d'une chaîne : son logo s'il y en a un (fourni, ou trouvé dans une liste importée), posé sur un fond
/// assorti ; sinon son nom sur sa couleur. Remplit le cadre donné par le parent.
struct ChannelArt: View {
    let name: String
    let logo: String?
    var streamUrl: String?
    var pad: CGFloat = ChannelTiles.logoPad
    var font: Font = AppFont.titleSmall
    var label: String?
    /// Halo qui respire derrière le logo (lecture sur la télé), seulement sur un fond sombre.
    var halo = false

    @State private var found: (url: String, look: LogoLook)?

    init(name: String, logo: String?, streamUrl: String? = nil, pad: CGFloat = ChannelTiles.logoPad,
         font: Font = AppFont.titleSmall, label: String? = nil, halo: Bool = false) {
        self.name = name; self.logo = logo; self.streamUrl = streamUrl; self.pad = pad
        self.font = font; self.label = label; self.halo = halo
        // Logo déjà prêt : posé tout de suite (pas de nom qui s'affiche puis se remplace).
        if let logo, let l = LogoLooks.peek(logo) { _found = State(initialValue: (url: logo, look: l)) }
    }

    var body: some View {
        let brandHex = Channels.find(name)?.hex ?? Channels.hexFor(name)
        let brand = Color(hex: brandHex)
        let brandLum = LogoLooks.luminance(hex: brandHex)
        let look = found?.look
        ZStack {
            background(look, brand: brand, brandLum: brandLum)
            if halo && !lightBackground(look, brandLum: brandLum) { CastHalo(color: .white, size: 360) }
            if let look {
                Image(uiImage: look.image).resizable().interpolation(.high).scaledToFit()
                    .padding(look.background != nil ? pad / 2 : pad)
            } else {
                Text(label ?? name).font(font).foregroundStyle(.white).lineLimit(2).multilineTextAlignment(.center)
                    .minimumScaleFactor(0.7)
                    .padding(.horizontal, pad)
            }
        }
        .frame(maxWidth: .infinity, maxHeight: .infinity)
        .clipped()
        .accessibilityHidden(true)
        .task(id: "\(logo ?? "")|\(name)|\(streamUrl ?? "")") {
            var l: (String, LogoLook)?
            if let logo, let v = await LogoLooks.get(logo) { l = (logo, v) }
            if l == nil, let other = IptvStore.shared.logoFor(name: name, url: streamUrl), other != logo,
               let v = await LogoLooks.get(other) { l = (other, v) }
            if let l {
                found = (l.0, l.1)
                ChannelArtColors.background[l.0] = solid(l.1, brand: Color(hex: brandHex), brandLum: LogoLooks.luminance(hex: brandHex))
            } else if found != nil {
                found = nil
            }
        }
    }

    @ViewBuilder
    private func background(_ l: LogoLook?, brand: Color, brandLum: Double) -> some View {
        let brandBrush = LinearGradient(colors: [brand, brand.mixed(with: .black, 0.45)], startPoint: .topLeading, endPoint: .bottomTrailing)
        if let l {
            if let c = l.backgroundColor {
                c
            } else if abs(l.ink - brandLum) > 0.3 {
                // Logo détouré : la couleur de la chaîne s'il s'en détache, sinon un fond neutre clair ou sombre.
                brandBrush
            } else if l.ink < 0.35 {
                LinearGradient(colors: [ChannelTiles.tileLight, ChannelTiles.tileLightEnd], startPoint: .topLeading, endPoint: .bottomTrailing)
            } else {
                LinearGradient(colors: [ChannelTiles.tileDarkTop, Palette.tileDark], startPoint: .topLeading, endPoint: .bottomTrailing)
            }
        } else {
            brandBrush
        }
    }

    private func solid(_ l: LogoLook, brand: Color, brandLum: Double) -> Color {
        if let c = l.backgroundColor { return c }
        if abs(l.ink - brandLum) > 0.3 { return brand }
        return l.ink < 0.35 ? ChannelTiles.tileLight : ChannelTiles.tileDarkSolid
    }

    /// Fond clair (logo sombre) : pas de halo blanc, il ne ferait qu'une ombre grise.
    private func lightBackground(_ l: LogoLook?, brandLum: Double) -> Bool {
        guard let l else { return false }
        if let bl = l.backgroundLuminance { return bl > 0.55 }
        return abs(l.ink - brandLum) <= 0.3 && l.ink < 0.35
    }
}

/// Case de la mosaïque : le logo (ou le nom), au format des favoris (16:10). Appui long : favori, retirer des
/// récentes, masquer. [width] nil : prend la largeur de la colonne.
struct ChannelTile: View {
    @EnvironmentObject var cast: CastController
    @ObservedObject private var store = IptvStore.shared
    let channel: Iptv.Channel
    var width: CGFloat? = ChannelTiles.width
    /// Toucher : nil → lance la chaîne.
    var onPlay: (() -> Void)?
    var onHide: (() -> Void)?
    var onForget: (() -> Void)?
    @State private var renaming = false
    @State private var newName = ""

    var body: some View {
        Button {
            if let onPlay { onPlay() } else { store.play(channel, cast: cast) }
        } label: {
            Group {
                if let width {
                    ChannelArt(name: channel.name, logo: channel.logo).frame(width: width, height: width * 10 / 16)
                } else {
                    ChannelArt(name: channel.name, logo: channel.logo).aspectRatio(16 / 10, contentMode: .fit)
                }
            }
            .clipShape(RoundedRectangle(cornerRadius: ChannelTiles.corner))
            .contentShape(RoundedRectangle(cornerRadius: ChannelTiles.corner))
        }
        .buttonStyle(PressStyle())
        .accessibilityLabel(channel.name)
        .contextMenu {
            // Une chaîne est une source : elle peut aller dans « Mes favoris » de l'accueil.
            let fav = store.isFav(channel.url)
            Button { store.toggleFav(channel) } label: {
                Label(tr(fav ? "cd_bookmark_remove" : "cd_bookmark_add"), systemImage: fav ? "star.slash" : "star")
            }
            if let onForget {
                // Une chaîne regardée : le nom qu'on veut (celui d'un lien est souvent illisible).
                Button { newName = channel.name; renaming = true } label: { Label(tr("channel_rename"), systemImage: "pencil") }
                Button(action: onForget) { Label(tr("iptv_remove_recent"), systemImage: "clock.arrow.circlepath") }
            }
            Button(role: .destructive) {
                if let onHide { onHide() } else { store.hide(channel.url) }
            } label: { Label(tr("iptv_hide"), systemImage: "eye.slash") }
        }
        .modifier(RenameAlert(title: tr("channel_rename"), label: tr("channel_name"), shown: $renaming, name: $newName) {
            store.renameRecent(channel.url, $0)
        })
    }
}

/// Le logo de la chaîne sur un fond assorti, en petit ; à défaut, ses initiales sur sa couleur.
struct ChannelLogo: View {
    let name: String
    let logo: String?
    var width: CGFloat = 64
    var height: CGFloat = 44

    var body: some View {
        let initials = name.split(separator: " ").prefix(2).compactMap { $0.first.map(String.init) }.joined().uppercased()
        ChannelArt(name: name, logo: logo, pad: ChannelTiles.smallPad, label: initials)
            .frame(width: width, height: height)
            .clipShape(RoundedRectangle(cornerRadius: ChannelTiles.smallCorner))
    }
}

/// Chaîne en favori, pour la rangée « Mes favoris » de l'accueil : son logo ; appui long pour la retirer.
struct IptvFavTile: View {
    @EnvironmentObject var cast: CastController
    @ObservedObject private var store = IptvStore.shared
    let channel: Iptv.Channel
    @State private var renaming = false
    @State private var newName = ""

    var body: some View {
        Button {
            if let page = channel.page { Nav.shared.browse(page) } else { store.play(channel, cast: cast) }
        } label: {
            ChannelArt(name: channel.name, logo: channel.logo, streamUrl: channel.url)
                .frame(width: ChannelTiles.width, height: ChannelTiles.width * 10 / 16)
                .clipShape(RoundedRectangle(cornerRadius: ChannelTiles.corner))
        }
        .buttonStyle(PressStyle())
        .accessibilityLabel(channel.name)
        .contextMenu {
            Button { newName = channel.name; renaming = true } label: { Label(tr("fav_rename"), systemImage: "pencil") }
            Button(role: .destructive) { store.toggleFav(channel) } label: { Label(tr("cd_bookmark_remove"), systemImage: "star.slash") }
        }
        .modifier(RenameAlert(title: tr("fav_rename"), label: tr("channel_name"), shown: $renaming, name: $newName) {
            store.renameFav(channel.url, $0)
        })
    }
}

/// Rangée « Chaînes » de l'accueil : les chaînes regardées (au direct d'un toucher), puis « Tout voir » qui ouvre
/// l'écran plein « Chaînes ». Rien tant qu'aucune chaîne n'a été regardée (comme sur Android).
struct HomeChannelsRow: View {
    @ObservedObject private var store = IptvStore.shared
    var limit = 8

    var body: some View {
        if !store.recents.isEmpty {
            VStack(alignment: .leading, spacing: 0) {
                SectionTitle(tr("home_channels"))
                ScrollView(.horizontal, showsIndicators: false) {
                    LazyHStack(spacing: ChannelTiles.gap) {
                        ForEach(store.recents.prefix(limit)) { ch in
                            ChannelTile(channel: ch, onForget: { store.forgetRecent(ch.url) })
                        }
                        // Toujours au bout : toutes les chaînes des listes importées (bien plus que les récentes).
                        SeeAllChannelsTile { store.open() }
                    }
                    .padding(.horizontal, Metrics.edge)
                }
            }
        }
    }
}

/// Tuile « Tout voir » au bout d'une rangée de chaînes.
struct SeeAllChannelsTile: View {
    let action: () -> Void
    var body: some View {
        Button(action: action) {
            VStack(spacing: 4) {
                Image(systemName: "arrow.right").font(.system(size: 18, weight: .semibold))
                Text(tr("home_see_all")).font(AppFont.labelSmall).lineLimit(1)
            }
            .foregroundStyle(Palette.amber)
            .frame(width: ChannelTiles.width, height: ChannelTiles.width * 10 / 16)
            .background(Palette.surfaceHigh, in: RoundedRectangle(cornerRadius: ChannelTiles.corner))
        }
        .buttonStyle(PressStyle())
    }
}
