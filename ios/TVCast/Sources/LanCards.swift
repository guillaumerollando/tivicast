import SwiftUI
import UIKit
import TVCastKit

// Les cartes de films, séries et vidéos (ui/MediaCard.kt d'Android), communes au réseau, à la vidéothèque de l'accueil
// et à Rechercher : l'affiche seule ; le titre n'apparaît que s'il le faut.

/// Mise en page des vignettes (Tiles d'Android).
enum LanTiles {
    /// Largeur minimale d'une affiche en grille (trois colonnes sur un téléphone).
    static let poster: CGFloat = 104
    /// Largeur d'une affiche (2:3) dans une rangée.
    static let card: CGFloat = 112
    static let grid = [GridItem(.adaptive(minimum: poster), spacing: Metrics.tileGap, alignment: .top)]
}

/// Images prises sur un partage (smb://), gardées en mémoire le temps de la session.
final class LanImageCache: @unchecked Sendable {
    static let shared = LanImageCache()
    private let cache = NSCache<NSString, UIImage>()
    init() { cache.countLimit = 300 }

    func get(_ url: String) -> UIImage? { cache.object(forKey: url as NSString) }

    func load(_ url: String) async -> UIImage? {
        if let i = get(url) { return i }
        guard let data = try? await LanSmb.readSmall(url, max: 8 * 1024 * 1024) else { return nil }
        // Réduite à 600 px : une affiche de NAS peut peser plusieurs Mo.
        guard let full = UIImage(data: data) else { return nil }
        let scale = min(1, 600 / max(full.size.width, full.size.height, 1))
        let img: UIImage
        if scale < 1 {
            let size = CGSize(width: full.size.width * scale, height: full.size.height * scale)
            img = UIGraphicsImageRenderer(size: size).image { _ in full.draw(in: CGRect(origin: .zero, size: size)) }
        } else { img = full }
        cache.setObject(img, forKey: url as NSString)
        return img
    }
}

/// Une image : adresse http(s), ou fichier d'un partage (smb://) lu par le téléphone.
struct LanImage: View {
    let url: String?
    var fill = true
    var onLoad: (Bool) -> Void = { _ in }
    @State private var smb: UIImage?
    @State private var tries = 0

    var body: some View {
        Group {
            if let url, LanPlayback.isSmb(url) {
                if let img = smb ?? LanImageCache.shared.get(url) { shown(Image(uiImage: img)) } else { Color.clear }
            } else if let url, let u = URL(string: url) {
                AsyncImage(url: u) { phase in
                    if let img = phase.image { shown(img).onAppear { onLoad(true) } }
                    else if phase.error != nil {
                        // AsyncImage ne réessaie jamais (chargement annulé quand la rangée bouge, coupure) : deux nouveaux essais.
                        Color.clear.task {
                            guard tries < 2 else { onLoad(false); return }
                            try? await Task.sleep(for: .seconds(1))
                            if !Task.isCancelled { tries += 1 }
                        }
                    } else { Color.clear }
                }
                .id(tries)
            } else {
                Color.clear
            }
        }
        .task(id: url) {
            guard let url, LanPlayback.isSmb(url), smb == nil else { return }
            smb = await LanImageCache.shared.load(url)
            onLoad(smb != nil)
        }
    }

    @ViewBuilder private func shown(_ img: Image) -> some View {
        if fill { Color.clear.overlay { img.resizable().scaledToFill() }.clipped() } else { img.resizable().scaledToFit() }
    }
}

/// L'image d'une carte : l'affiche (ou l'image locale [local], prioritaire) sur une jaquette sobre (icône et titre)
/// qui se voit tant qu'il n'y a pas d'image.
struct MediaArt: View {
    let title: String
    let image: String?
    var wide = false
    var icon = "film"
    var local: String?

    var body: some View {
        LinearGradient(colors: [Palette.surfaceHighest, Palette.surfaceHigh], startPoint: .top, endPoint: .bottom)
            .overlay {
                VStack(spacing: 6) {
                    Image(systemName: icon).font(.system(size: 24)).foregroundStyle(Palette.amber.opacity(0.8))
                    if !title.isEmpty {
                        Text(title).font(AppFont.labelMedium).foregroundStyle(Palette.muted).multilineTextAlignment(.center)
                            .lineLimit(wide ? 2 : 4)
                    }
                }
                .padding(10)
            }
            .overlay { LanImage(url: local ?? image) }
            .clipShape(RoundedRectangle(cornerRadius: Radius.tile))
    }
}

/// Coche « vu » posée sur une image.
struct SeenMark: View {
    var body: some View {
        Image(systemName: "checkmark").font(.system(size: 11, weight: .bold)).foregroundStyle(Palette.onPrimary)
            .frame(width: 22, height: 22).background(Palette.amber, in: Circle())
            .padding(6)
            .accessibilityLabel(tr("lan_watched"))
    }
}

/// Barre d'avancement d'une vidéo commencée.
struct WatchStrip: View {
    let value: Double
    var body: some View {
        GeometryReader { g in
            ZStack(alignment: .leading) {
                Capsule().fill(.white.opacity(0.3))
                Capsule().fill(Palette.amber).frame(width: g.size.width * min(1, max(0, value)))
            }
        }
        .frame(height: 4)
    }
}

/// Petit texte en haut à droite d'une affiche (année, note).
struct ImageBadge: View {
    let text: String
    var body: some View {
        Text(text).font(AppFont.labelSmall).foregroundStyle(.white)
            .padding(.horizontal, 6).padding(.vertical, 3)
            .background(.black.opacity(0.65), in: RoundedRectangle(cornerRadius: 6))
            .padding(6)
    }
}

/// La carte de tout film, série ou vidéo : l'affiche seule. [below] : titre écrit sous l'image (option « Titres sous
/// les affiches ») ; [progress] / [seen] : avancement, coche « vu » ; [marker] : petite étiquette (dossier).
struct MediaCard: View {
    let title: String
    let image: String?
    var wide = false
    var badge: String?
    var rating: Double?
    var icon = "film"
    var local: String?
    var progress: Double?
    var seen = false
    var marker: String?
    var below: String?
    var belowSub: String?
    let action: () -> Void

    var body: some View {
        Button(action: action) {
            VStack(alignment: .leading, spacing: 0) {
                MediaArt(title: title, image: image, wide: wide, icon: icon, local: local)
                    .aspectRatio(wide ? 16.0 / 9.0 : 2.0 / 3.0, contentMode: .fit)
                    .overlay(alignment: .bottom) {
                        if let progress { WatchStrip(value: progress).padding(8) }
                    }
                    .overlay(alignment: .topTrailing) {
                        if let corner = badge ?? rating.flatMap({ LanText.ratingValue($0) }).map({ LanText.rating($0) }) {
                            ImageBadge(text: corner)
                        } else if seen && marker == nil {
                            SeenMark()
                        }
                    }
                    .overlay(alignment: .topLeading) {
                        if let marker {
                            Image(systemName: marker).font(.system(size: 11, weight: .semibold)).foregroundStyle(Palette.amber)
                                .frame(width: 22, height: 22)
                                .background(Palette.surface.opacity(0.85), in: RoundedRectangle(cornerRadius: 6))
                                .padding(6)
                        } else if seen && (badge != nil || rating != nil) {
                            SeenMark()
                        }
                    }
                if let below {
                    Text(below).font(AppFont.labelLarge).foregroundStyle(Palette.onSurface).lineLimit(2)
                        .multilineTextAlignment(.leading).padding(.top, 6)
                    if let belowSub { Text(belowSub).font(AppFont.labelSmall).foregroundStyle(Palette.muted) }
                }
            }
            .contentShape(Rectangle())
        }
        .buttonStyle(PressStyle())
        .accessibilityLabel(title)
    }
}

/// Une rangée d'éléments du réseau (dossier ou fichier) : icône ou miniature, nom, durée et taille.
struct LanEntryRow: View {
    let e: LanFile
    let action: () -> Void

    var body: some View {
        Button(action: action) {
            HStack(spacing: 12) {
                ZStack {
                    Palette.surfaceHigh
                    Image(systemName: e.folder ? "folder.fill" : e.kind == .audio ? "music.note" : e.kind == .photo ? "photo" : "film")
                        .foregroundStyle(e.folder ? Palette.amber : Palette.muted)
                    if let t = e.thumb { LanImage(url: t) }
                }
                .frame(width: 64, height: 40)
                .clipShape(RoundedRectangle(cornerRadius: Radius.badge))
                VStack(alignment: .leading, spacing: 2) {
                    Text(e.name).font(AppFont.bodyLarge).foregroundStyle(Palette.onSurface).lineLimit(2).multilineTextAlignment(.leading)
                    let info = [LanText.runtime(e.duration), e.size.flatMap { $0 > 0 ? LanText.size($0) : nil }].compactMap { $0 }
                    if !info.isEmpty { Text(info.joined(separator: " · ")).font(AppFont.bodySmall).foregroundStyle(Palette.muted) }
                }
                .frame(maxWidth: .infinity, alignment: .leading)
            }
            .padding(8)
            .contentShape(Rectangle())
        }
        .buttonStyle(PressStyle())
    }
}
