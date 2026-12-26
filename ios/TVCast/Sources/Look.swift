import SwiftUI
import UIKit

/// Le style de l'appli (pack soutien), comme `Look` d'Android : couleur d'accent, fond noir OLED, icône de l'appli.
/// Gratuit pour tous : l'ambre, le fond nuit, l'icône d'origine.
@MainActor
final class Look: ObservableObject {
    static let shared = Look()

    /// Couleurs d'accent d'Android (la première, l'ambre, est celle d'origine).
    enum Accent: String, CaseIterable {
        case amber, coral, mint, azure, lavender, rose, flame, turquoise, gold
        var hex: UInt32 {
            switch self {
            case .amber: 0xFFB86B
            case .coral: 0xFF8F7A
            case .mint: 0x7FE0B8
            case .azure: 0x7EB8FF
            case .lavender: 0xC4A8FF
            case .rose: 0xFF8AC6
            case .flame: 0xFF6E4A
            case .turquoise: 0x3FD6E0
            case .gold: 0xFFD23F
            }
        }
    }

    /// Icônes de l'appli (icônes alternatives d'iOS) : la première est celle d'origine.
    enum AppIcon: String, CaseIterable {
        case night, ocean, plum, forest, black
        /// Nom de l'icône dans le catalogue (nil : l'icône d'origine).
        var assetName: String? { self == .night ? nil : "AppIcon-" + rawValue.capitalized }
        var background: UInt32 {
            switch self {
            case .night: 0x14171D
            case .ocean: 0x0B2A3A
            case .plum: 0x2A1035
            case .forest: 0x0F2A1E
            case .black: 0x000000
            }
        }
    }

    // Écran d'attente de la télé (pack soutien) : disposition, puis les choix guidés du message.
    enum Idle: String, CaseIterable {
        case classic, photo, message
        var label: String {
            switch self {
            case .classic: tr("style_idle_classic")
            case .photo: tr("style_idle_photo")
            case .message: tr("style_idle_message")
            }
        }
    }
    enum ClockBg: String, CaseIterable {
        case glow, duo, gradient, black
        var label: String {
            switch self {
            case .glow: tr("clock_bg_glow")
            case .duo: tr("clock_bg_duo")
            case .gradient: tr("clock_bg_gradient")
            case .black: tr("clock_bg_black")
            }
        }
    }
    enum Script: String, CaseIterable {
        case poster, elegant, handwritten
        var label: String {
            switch self {
            case .poster: tr("script_poster")
            case .elegant: tr("script_elegant")
            case .handwritten: tr("script_hand")
            }
        }
    }
    enum Place: String, CaseIterable {
        case center, corner
        var label: String {
            switch self {
            case .center: tr("place_center")
            case .corner: tr("place_corner")
            }
        }
    }
    enum Motif: String, CaseIterable {
        case waves, dots, none
        var label: String {
            switch self {
            case .waves: tr("motif_waves")
            case .dots: tr("motif_dots")
            case .none: tr("motif_none")
            }
        }
    }
    /// Deux couleurs qui vont ensemble ; « app » : la couleur d'accent et le turquoise.
    enum IdleTheme: String, CaseIterable {
        case app, sunset, ocean, forest, night, ember, silver
        var colors: (UInt32, UInt32) {
            switch self {
            case .app: (Look.currentAccent.hex, 0x39A89A)
            case .sunset: (0xFFA24C, 0xFF5E8A)
            case .ocean: (0x3A8DFF, 0x2FD3C6)
            case .forest: (0x46B873, 0xE3B341)
            case .night: (0x8A5CFF, 0x3A6BFF)
            case .ember: (0xFF7A2F, 0xE02D3C)
            case .silver: (0xE8E8EE, 0x8C93A3)
            }
        }
        var label: String {
            switch self {
            case .app: tr("theme_app")
            case .sunset: tr("theme_sunset")
            case .ocean: tr("theme_ocean")
            case .forest: tr("theme_forest")
            case .night: tr("theme_night")
            case .ember: tr("theme_ember")
            case .silver: tr("theme_silver")
            }
        }
    }

    @Published var idle: Idle { didSet { d.set(idle.rawValue, forKey: "look_idle") } }
    @Published var clockBg: ClockBg { didSet { d.set(clockBg.rawValue, forKey: "look_clock_bg") } }
    @Published var idleTheme: IdleTheme { didSet { d.set(idleTheme.rawValue, forKey: "look_theme") } }
    @Published var script: Script { didSet { d.set(script.rawValue, forKey: "look_script") } }
    @Published var place: Place { didSet { d.set(place.rawValue, forKey: "look_place") } }
    @Published var motif: Motif { didSet { d.set(motif.rawValue, forKey: "look_motif") } }
    /// Le message (60 caractères au plus) et la petite ligne (40).
    @Published var message: String { didSet { d.set(message, forKey: "look_message") } }
    @Published var subline: String { didSet { d.set(subline, forKey: "look_subline") } }
    /// Monte quand la photo ou l'image ronde change (ce sont des fichiers).
    @Published private(set) var idleFiles = 0

    @Published var accent: Accent { didSet { save() } }
    @Published var oled: Bool { didSet { save() } }
    @Published private(set) var icon: AppIcon
    /// Change à chaque modification du style : l'appli se redessine avec les nouvelles couleurs.
    @Published private(set) var version = 0
    /// La fenêtre Personnalisation est ouverte.
    @Published var choosing = false
    /// Date du dernier choix de couleur ou de noir intégral (millisecondes, 0 : jamais choisi), pour garder le plus
    /// récent avec un PC relié (`/v1/look`).
    @Published private(set) var lookAt: Int64
    private var takingPc = false

    private let d = UserDefaults.standard

    init() {
        accent = Accent(rawValue: d.string(forKey: "look_accent") ?? "") ?? .amber
        oled = d.bool(forKey: "look_oled")
        icon = AppIcon(rawValue: d.string(forKey: "look_icon") ?? "") ?? .night
        lookAt = (d.object(forKey: "look_at") as? NSNumber)?.int64Value ?? 0
        idle = Idle(rawValue: d.string(forKey: "look_idle") ?? "") ?? .classic
        clockBg = ClockBg(rawValue: d.string(forKey: "look_clock_bg") ?? "") ?? .duo
        idleTheme = IdleTheme(rawValue: d.string(forKey: "look_theme") ?? "") ?? .app
        script = Script(rawValue: d.string(forKey: "look_script") ?? "") ?? .poster
        place = Place(rawValue: d.string(forKey: "look_place") ?? "") ?? .center
        motif = Motif(rawValue: d.string(forKey: "look_motif") ?? "") ?? .waves
        message = d.string(forKey: "look_message") ?? ""
        subline = d.string(forKey: "look_subline") ?? ""
        Self.apply(accent: accent, oled: oled)
    }

    func setIcon(_ i: AppIcon) {
        icon = i
        d.set(i.rawValue, forKey: "look_icon")
        UIApplication.shared.setAlternateIconName(i.assetName)
    }

    /// Le pack vient d'être acheté ou retiré : les couleurs suivent (sans rien effacer des choix).
    func packChanged() {
        Self.apply(accent: accent, oled: oled)
        version += 1
        if !Supporter.shared.unlocked, icon != .night, UIApplication.shared.alternateIconName != nil {
            UIApplication.shared.setAlternateIconName(nil)
        }
    }

    /// Le choix fait sur le PC relié (plus récent qu'ici) : repris tel quel, avec sa date. Couleur inconnue : on garde la nôtre.
    func fromPc(accent a: Accent?, oled o: Bool, at: Int64) {
        takingPc = true
        if let a, a != accent { accent = a }
        if o != oled { oled = o }
        takingPc = false
        lookAt = at
        d.set(NSNumber(value: at), forKey: "look_at")
    }

    private func save() {
        d.set(accent.rawValue, forKey: "look_accent")
        d.set(oled, forKey: "look_oled")
        if !takingPc {
            lookAt = Int64(Date().timeIntervalSince1970 * 1000)
            d.set(NSNumber(value: lookAt), forKey: "look_at")
        }
        Self.apply(accent: accent, oled: oled)
        version += 1
    }

    // MARK: Écran d'attente (sans le pack : toujours le classique, sans texte)

    var idleNow: Idle { Supporter.shared.unlocked ? idle : .classic }
    var messageNow: String { Supporter.shared.unlocked ? message.trimmingCharacters(in: .whitespaces) : "" }
    var sublineNow: String { Supporter.shared.unlocked ? subline.trimmingCharacters(in: .whitespaces) : "" }

    /// La photo entière (pour la recadrer plus tard), la même recadrée en 16:9, et l'image ronde.
    private static var idleFolder: URL {
        FileManager.default.urls(for: .applicationSupportDirectory, in: .userDomainMask)[0].appendingPathComponent("attente", isDirectory: true)
    }
    private static var originalFile: URL { idleFolder.appendingPathComponent("original.jpg") }
    private static var screenFile: URL { idleFolder.appendingPathComponent("ecran.jpg") }
    private static var emblemFile: URL { idleFolder.appendingPathComponent("embleme.png") }

    private static func existing(_ u: URL) -> String? { FileManager.default.fileExists(atPath: u.path) ? u.path : nil }
    var idlePhotoPath: String? { Self.existing(Self.screenFile) }
    var idleOriginalPath: String? { Self.existing(Self.originalFile) }
    var emblemPath: String? { Self.existing(Self.emblemFile) }

    /// Garde la photo choisie (3000 px au plus, remise à l'endroit) ; elle sert une fois recadrée ([crop]).
    func setIdleOriginal(_ img: UIImage) -> Bool {
        let s = img.size
        guard s.width > 0, s.height > 0 else { return false }
        let k = min(1, 3000 / max(s.width, s.height))
        let small = Self.drawn(CGSize(width: (s.width * k).rounded(), height: (s.height * k).rounded()), opaque: true) { r in img.draw(in: r) }
        return Self.write(small.jpegData(compressionQuality: 0.9), to: Self.originalFile)
    }

    /// Le cadre choisi, en parts de la photo (0 à 1) : l'image 1920 × 1080 de l'écran d'attente.
    func crop(_ part: CGRect) {
        guard let p = idleOriginalPath, let img = UIImage(contentsOfFile: p) else { return }
        let s = img.size
        guard part.width > 0, part.height > 0 else { return }
        let out = CGSize(width: 1920, height: 1080)
        let kx = out.width / (part.width * s.width)
        let ky = out.height / (part.height * s.height)
        let whole = CGRect(x: -part.minX * s.width * kx, y: -part.minY * s.height * ky, width: s.width * kx, height: s.height * ky)
        let screen = Self.drawn(out, opaque: true) { _ in img.draw(in: whole) }
        guard Self.write(screen.jpegData(compressionQuality: 0.88), to: Self.screenFile) else { return }
        idle = .photo
        idleFiles += 1
    }

    /// L'image ronde : carré de 512 px pris au centre ; nil la retire.
    func setEmblem(_ img: UIImage?) {
        if let img, img.size.width > 0, img.size.height > 0 {
            let side: CGFloat = 512
            let k = side / min(img.size.width, img.size.height)
            let iw = img.size.width * k
            let ih = img.size.height * k
            let square = Self.drawn(CGSize(width: side, height: side), opaque: false) { _ in
                img.draw(in: CGRect(x: (side - iw) / 2, y: (side - ih) / 2, width: iw, height: ih))
            }
            _ = Self.write(square.pngData(), to: Self.emblemFile)
        } else {
            try? FileManager.default.removeItem(at: Self.emblemFile)
        }
        idleFiles += 1
    }

    private static func drawn(_ size: CGSize, opaque: Bool, _ draw: @escaping (CGRect) -> Void) -> UIImage {
        let format = UIGraphicsImageRendererFormat()
        format.scale = 1
        format.opaque = opaque
        return UIGraphicsImageRenderer(size: size, format: format).image { _ in draw(CGRect(origin: .zero, size: size)) }
    }

    private static func write(_ data: Data?, to file: URL) -> Bool {
        guard let data else { return false }
        try? FileManager.default.createDirectory(at: idleFolder, withIntermediateDirectories: true)
        do { try data.write(to: file, options: .atomic); return true } catch { return false }
    }

    // MARK: Couleurs en cours (lues par Palette)

    nonisolated(unsafe) static var currentAccent: Accent = .amber
    nonisolated(unsafe) static var currentOled = false

    private static func apply(accent: Accent, oled: Bool) {
        let unlocked = UserDefaults.standard.bool(forKey: "pack")
        currentAccent = unlocked ? accent : .amber
        currentOled = unlocked && oled
    }
}

/// Personnalisation (pack soutien) : couleur, noir OLED, icône de l'appli. Sans le pack, tout se voit mais reste grisé,
/// avec l'invitation à soutenir.
/// Changer de couleur redessine toute l'appli, donc ferme les fenêtres ouvertes : on attend qu'elles le soient.
struct RedrawLater: ViewModifier {
    @ObservedObject var look = Look.shared
    @ObservedObject var nav: Nav
    @Binding var drawn: Int

    private var busy: Bool { look.choosing || nav.showSettings || nav.showStyle }

    func body(content: Content) -> some View {
        content
            .onChange(of: look.version) { _, v in if !busy { drawn = v } }
            .onChange(of: busy) { _, b in if !b { drawn = look.version } }
    }
}

struct StyleSheet: View {
    @EnvironmentObject var nav: Nav
    @ObservedObject var look = Look.shared
    @ObservedObject var pack = Supporter.shared
    @Environment(\.dismiss) private var dismiss

    var body: some View {
        let enabled = pack.unlocked
        AppSheet(title: tr("style_title"), large: true) {
            PackCard()
                .onAppear { look.choosing = true }
                .onDisappear { look.choosing = false }
            // L'Ambiance, l'autre grande fonction du pack.
            Button {
                dismiss()
                DispatchQueue.main.asyncAfter(deadline: .now() + 0.35) { nav.showAmbiance = true }
            } label: {
                HStack(spacing: 12) {
                    Image(systemName: "sparkles").foregroundStyle(.white)
                    VStack(alignment: .leading, spacing: 2) {
                        Text(tr("amb_title")).font(AppFont.titleMedium).foregroundStyle(.white)
                        Text(tr("amb_sub")).font(AppFont.bodySmall).foregroundStyle(.white.opacity(0.85))
                    }
                    Spacer()
                }
                .padding(16)
                .background(tileGradient(ActionColors.ambiance), in: RoundedRectangle(cornerRadius: Radius.card))
            }
            .buttonStyle(PressStyle())
            .padding(.top, 6)
            StyleSection(text: tr("style_color"), locked: !enabled)
            LazyVGrid(columns: Array(repeating: GridItem(.fixed(44), spacing: 14), count: 5), alignment: .leading, spacing: 10) {
                ForEach(Look.Accent.allCases, id: \.self) { a in
                    let on = a == look.accent
                    Button { look.accent = a } label: {
                        ZStack {
                            Circle().fill(Color(hex: a.hex))
                            if on { Image(systemName: "checkmark").font(.system(size: 16, weight: .bold)).foregroundStyle(Color(hex: 0x1A1A1A)) }
                        }
                        .frame(width: 44, height: 44)
                        .overlay(Circle().strokeBorder(Palette.onSurface, lineWidth: on ? 3 : 0))
                    }
                    .buttonStyle(PressStyle())
                    .accessibilityLabel(a.rawValue)
                    .accessibilityAddTraits(on ? .isSelected : [])
                }
            }
            .disabled(!enabled).opacity(enabled ? 1 : 0.45)
            SwitchRow(icon: nil, title: tr("style_oled"), sub: tr("style_oled_sub"), on: $look.oled)
                .disabled(!enabled).opacity(enabled ? 1 : 0.45)
            PcSharedNote()

            IdleStyleSection()

            StyleSection(text: tr("style_icon"), locked: !enabled)
            HStack(spacing: 12) {
                ForEach(Look.AppIcon.allCases, id: \.self) { i in
                    let on = i == look.icon
                    Button { look.setIcon(i) } label: {
                        Image(i.assetName.map { $0 + "-Preview" } ?? "AppIcon-Night-Preview").resizable().scaledToFit()
                            .frame(width: 56, height: 56)
                            .clipShape(RoundedRectangle(cornerRadius: 13))
                            .overlay(RoundedRectangle(cornerRadius: 13).strokeBorder(Palette.amber, lineWidth: on ? 3 : 0))
                    }
                    .buttonStyle(PressStyle())
                    .accessibilityLabel(i.rawValue)
                    .accessibilityAddTraits(on ? .isSelected : [])
                }
            }
            .disabled(!enabled).opacity(enabled ? 1 : 0.45)
        }
    }
}

/// Titre d'une rubrique de la Personnalisation, avec un cadenas sans le pack.
struct StyleSection: View {
    let text: String
    var locked: Bool
    var body: some View {
        HStack(spacing: 6) {
            Text(text).font(AppFont.titleSmall).foregroundStyle(Palette.amber)
            if locked { Image(systemName: "lock.fill").font(.system(size: 12)).foregroundStyle(Palette.muted).accessibilityLabel(tr("pack_locked")) }
        }
        .padding(.top, 14)
    }
}

/// Carte du pack soutien : l'invitation (achat unique, l'appli reste gratuite), ou le remerciement.
struct PackCard: View {
    @ObservedObject var pack = Supporter.shared

    var body: some View {
        VStack(alignment: .leading, spacing: 10) {
            HStack(spacing: 10) {
                Image(systemName: "heart.fill").foregroundStyle(Palette.amber)
                Text(tr(pack.unlocked ? "pack_thanks" : "pack_title")).font(AppFont.titleMedium)
            }
            if !pack.unlocked {
                Text(tr("pack_body")).font(AppFont.bodyMedium)
                BigButton(text: pack.price.map { tr("pack_buy", $0) } ?? tr("pack_buy_noprice"), icon: "heart.fill",
                          loading: pack.buying) { pack.buy() }
                HStack {
                    Text(tr("pack_once")).font(AppFont.bodySmall).foregroundStyle(Palette.muted)
                    Spacer()
                    Button(tr("ios_pack_restore")) { pack.restore() }.font(AppFont.labelMedium)
                }
                if let m = pack.message { Text(m).font(AppFont.bodySmall).foregroundStyle(Palette.error) }
            }
        }
        .padding(16)
        .frame(maxWidth: .infinity, alignment: .leading)
        .background(Palette.primaryContainer.opacity(0.55), in: RoundedRectangle(cornerRadius: Radius.panel))
    }
}
