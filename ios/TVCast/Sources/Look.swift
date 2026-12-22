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

    @Published var accent: Accent { didSet { save() } }
    @Published var oled: Bool { didSet { save() } }
    @Published private(set) var icon: AppIcon
    /// Change à chaque modification du style : l'appli se redessine avec les nouvelles couleurs.
    @Published private(set) var version = 0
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
struct StyleSheet: View {
    @EnvironmentObject var nav: Nav
    @ObservedObject var look = Look.shared
    @ObservedObject var pack = Supporter.shared
    @Environment(\.dismiss) private var dismiss

    var body: some View {
        let enabled = pack.unlocked
        AppSheet(title: tr("style_title"), large: true) {
            PackCard()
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
private struct StyleSection: View {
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
