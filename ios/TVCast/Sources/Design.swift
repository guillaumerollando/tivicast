import SwiftUI

// Le style de l'appli Android (ui-common/Theme.kt, ui/Design.kt) : mêmes couleurs, polices, arrondis et mesures.

// MARK: - Couleurs

/// Couleurs du thème sombre d'Android : ambre sur fond nuit, sarcelle en touche secondaire. L'accent et le fond noir
/// OLED suivent la Personnalisation (pack soutien) ; l'ambre d'origine reste exactement le même.
enum Palette {
    private static var accent: Look.Accent { Look.currentAccent }
    private static var oled: Bool { Look.currentOled }
    private static let night = Color(hex: 0x0F1115)

    static var amber: Color { Color(hex: accent.hex) }
    static var onPrimary: Color { accent == .amber ? Color(hex: 0x3A2000) : amber.mixed(with: .black, 0.78) }
    static var primaryContainer: Color { accent == .amber ? Color(hex: 0x5B3A12) : amber.mixed(with: night, 0.62) }
    static var onPrimaryContainer: Color { accent == .amber ? Color(hex: 0xFFDDBA) : amber.mixed(with: .white, 0.65) }
    static let teal = Color(hex: 0x7DD3C8)
    static let secondaryContainer = Color(hex: 0x1E4A44)
    static let onSecondaryContainer = Color(hex: 0xB6F0E6)
    static var background: Color { oled ? .black : night }
    static var surfaceLow: Color { oled ? Color(hex: 0x0A0A0B) : Color(hex: 0x15181D) }
    static var surface: Color { oled ? Color(hex: 0x111113) : Color(hex: 0x1A1D23) }
    static var surfaceHigh: Color { oled ? Color(hex: 0x18181B) : Color(hex: 0x22262D) }
    static var surfaceHighest: Color { oled ? Color(hex: 0x202024) : Color(hex: 0x2B2F37) }
    static let outline = Color(hex: 0x7A746C)
    static let outlineVariant = Color(hex: 0x3A3E46)
    static let onSurface = Color(hex: 0xECE7E1)
    static let muted = Color(hex: 0xBDB6AD)
    static let error = Color(hex: 0xFFB4AB)
    static let errorContainer = Color(hex: 0x5C1A16)
    static let live = Color(hex: 0xE53935)
    /// Verre teinté de la barre d'onglets (vert nuit).
    static let tabGlass = Color(hex: 0x12241F)
    /// Fond sombre des vignettes (favoris, chaînes, tuiles d'action).
    static let tileDark = Color(hex: 0x1B1D22)
}

/// Couleurs franches des tuiles (actions de l'accueil, sites, favoris) : la palette commune d'Android.
enum Vivid {
    static let red = Color(hex: 0xE53950)
    static let orange = Color(hex: 0xF08A24)
    static let yellow = Color(hex: 0xF2C230)
    static let green = Color(hex: 0x13A86F)
    static let teal = Color(hex: 0x16A3B8)
    static let blue = Color(hex: 0x2F7BF5)
    static let violet = Color(hex: 0x7C4DFF)
    static let pink = Color(hex: 0xE0457B)
    static let slate = Color(hex: 0x4E7396)
    static let all = [red, orange, yellow, green, teal, blue, violet, pink, slate]

    /// Couleur stable d'un nom (site, chaîne), comme `Channels.colorFor` d'Android.
    static func forName(_ name: String) -> Color {
        // Même calcul que String.hashCode() de Java, pour que chaque site ait la même couleur que sur Android.
        var h: Int32 = 0
        for u in name.utf16 { h = h &* 31 &+ Int32(u) }
        return all[Int(h & 0x7fffffff) % all.count]
    }
}

/// La couleur de chaque façon de caster : la même partout (tuiles de l'accueil, grandes tuiles du nouveau venu).
enum ActionColors {
    static let web = Vivid.blue
    static let album = Vivid.pink
    static let network = Vivid.green
    static let link = Vivid.orange
    static let lists = Vivid.violet
    static let files = Vivid.slate
    static let movies = Vivid.red
    static let ambiance = Vivid.teal
}

extension Color {
    init(hex: UInt32, alpha: Double = 1) {
        self.init(.sRGB, red: Double((hex >> 16) & 0xFF) / 255, green: Double((hex >> 8) & 0xFF) / 255,
                  blue: Double(hex & 0xFF) / 255, opacity: alpha)
    }

    /// Mélange avec une autre couleur (t = 0 : celle-ci, t = 1 : l'autre).
    func mixed(with other: Color, _ t: Double) -> Color {
        let a = UIColor(self).rgba, b = UIColor(other).rgba
        return Color(.sRGB, red: a.0 + (b.0 - a.0) * t, green: a.1 + (b.1 - a.1) * t, blue: a.2 + (b.2 - a.2) * t, opacity: 1)
    }
}

extension UIColor {
    var rgba: (Double, Double, Double, Double) {
        var r: CGFloat = 0, g: CGFloat = 0, b: CGFloat = 0, a: CGFloat = 0
        getRed(&r, green: &g, blue: &b, alpha: &a)
        return (r, g, b, a)
    }
}

/// Fond d'une tuile : la couleur en dégradé (85 % → 35 %) fondu dans le fond sombre des vignettes.
func tileGradient(_ color: Color) -> LinearGradient {
    LinearGradient(colors: [Palette.tileDark.mixed(with: color, 0.85), Palette.tileDark.mixed(with: color, 0.35)],
                   startPoint: .topLeading, endPoint: .bottomTrailing)
}

// MARK: - Polices

/// Inter Display extra-gras (titres, lettres resserrées) et Inter (le reste), les polices d'Android.
enum AppFont {
    static func display(_ size: CGFloat, relativeTo style: Font.TextStyle = .title) -> Font {
        .custom("InterDisplay-ExtraBold", size: size, relativeTo: style)
    }
    static func regular(_ size: CGFloat, relativeTo style: Font.TextStyle = .body) -> Font {
        .custom("Inter-Regular", size: size, relativeTo: style)
    }
    static func semibold(_ size: CGFloat, relativeTo style: Font.TextStyle = .body) -> Font {
        .custom("Inter-SemiBold", size: size, relativeTo: style)
    }

    // Les styles de Material 3, aux mêmes tailles.
    static let headlineSmall = display(24, relativeTo: .title)
    static let titleLarge = display(22, relativeTo: .title2)
    static let section = display(20, relativeTo: .title3)
    static let titleMedium = semibold(16, relativeTo: .headline)
    static let titleSmall = semibold(14, relativeTo: .subheadline)
    static let bodyLarge = regular(16, relativeTo: .body)
    static let bodyMedium = regular(14, relativeTo: .callout)
    static let bodySmall = regular(12, relativeTo: .footnote)
    static let labelLarge = semibold(14, relativeTo: .callout)
    static let labelMedium = semibold(12, relativeTo: .caption)
    static let labelSmall = semibold(11, relativeTo: .caption2)
}

extension View {
    /// Lettres resserrées des titres en Inter Display (−0,02 em).
    func displayTracking(_ size: CGFloat) -> some View { tracking(-0.02 * size) }
}

// MARK: - Mesures

/// Les arrondis de toute l'appli (Radius d'Android).
enum Radius {
    static let badge: CGFloat = 8
    static let tile: CGFloat = 12
    static let row: CGFloat = 14
    static let card: CGFloat = 16
    static let panel: CGFloat = 20
    static let hero: CGFloat = 28
}

/// Marges et écarts (Screen, Tiles, Gaps, Buttons d'Android).
enum Metrics {
    static let edge: CGFloat = 16
    static let tileGap: CGFloat = 4
    static let gapUnderText: CGFloat = 8
    static let chipGap: CGFloat = 6
    static let stack: CGFloat = 8
    static let section: CGFloat = 14
    static let headerHeight: CGFloat = 64
    static let buttonHeight: CGFloat = 52
    static let sheetEdge: CGFloat = 20
    /// Largeur d'une tuile de favori ou de chaîne (16:10).
    static let favWidth: CGFloat = 80
    /// Hauteur réservée en bas par la barre d'onglets flottante.
    static let tabBarSpace: CGFloat = 96
}

// MARK: - Pièces communes

/// Titre de rubrique (« Reprendre », « Mes sites »…), le même partout.
struct SectionTitle: View {
    let text: String
    var action: String?
    var onAction: () -> Void = {}

    init(_ text: String, action: String? = nil, onAction: @escaping () -> Void = {}) {
        self.text = text; self.action = action; self.onAction = onAction
    }

    var body: some View {
        HStack {
            Text(text).font(AppFont.section).displayTracking(20).lineLimit(1)
                .accessibilityAddTraits(.isHeader)
            Spacer()
            if let action { Button(action, action: onAction).font(AppFont.labelLarge) }
        }
        .frame(height: 36)
        .padding(.horizontal, Metrics.edge)
    }
}

enum Tone { case neutral, info, advice, problem }

/// Carte d'information ou de conseil : icône à gauche, titre, texte, boutons ; croix facultative.
struct InfoCard<Actions: View>: View {
    var title: String?
    var text: String?
    var icon: String?
    var tone: Tone = .neutral
    var onDismiss: (() -> Void)?
    @ViewBuilder var actions: () -> Actions

    var body: some View {
        let (bg, accent): (Color, Color) = switch tone {
        case .neutral: (Palette.surfaceHigh, Palette.amber)
        case .info: (Palette.secondaryContainer, Palette.teal)
        case .advice: (Color(hex: 0x3D3520), Color(hex: 0xFFE6A8))
        case .problem: (Palette.errorContainer, Palette.error)
        }
        HStack(alignment: .top, spacing: 12) {
            if let icon { Image(systemName: icon).font(.system(size: 20)).foregroundStyle(accent).frame(width: 24) }
            VStack(alignment: .leading, spacing: 4) {
                if let title { Text(title).font(AppFont.titleSmall).foregroundStyle(Palette.onSurface) }
                if let text { Text(text).font(AppFont.bodyMedium).foregroundStyle(Palette.onSurface.opacity(0.85)) }
                actions()
            }
            .frame(maxWidth: .infinity, alignment: .leading)
            if let onDismiss {
                Button(action: onDismiss) { Image(systemName: "xmark").font(.system(size: 14, weight: .semibold)) }
                    .foregroundStyle(Palette.muted)
                    .accessibilityLabel(tr("cd_dismiss"))
            }
        }
        .padding(.horizontal, 16).padding(.vertical, 14)
        .background(bg, in: RoundedRectangle(cornerRadius: Radius.panel))
    }
}

extension InfoCard where Actions == EmptyView {
    init(title: String?, text: String? = nil, icon: String? = nil, tone: Tone = .neutral, onDismiss: (() -> Void)? = nil) {
        self.init(title: title, text: text, icon: icon, tone: tone, onDismiss: onDismiss) { EmptyView() }
    }
}

enum ButtonKind { case primary, tonal, outlined }

/// Grand bouton d'action (Lire, Caster, Réessayer…) : une seule hauteur, en pilule.
struct BigButton: View {
    let text: String
    var icon: String?
    var kind: ButtonKind = .primary
    var enabled = true
    var loading = false
    let action: () -> Void

    var body: some View {
        Button(action: action) {
            HStack(spacing: 8) {
                if loading { ProgressView().tint(fg) } else if let icon { Image(systemName: icon).font(.system(size: 16, weight: .semibold)) }
                Text(text).font(AppFont.labelLarge).lineLimit(2).multilineTextAlignment(.center)
            }
            .frame(maxWidth: .infinity, minHeight: Metrics.buttonHeight)
            .padding(.horizontal, 16)
            .foregroundStyle(fg)
            .background(bg, in: Capsule())
            .overlay { if kind == .outlined { Capsule().strokeBorder(Palette.outline, lineWidth: 1) } }
            .contentShape(Capsule())
        }
        .buttonStyle(PressStyle())
        .disabled(!enabled)
        .opacity(enabled ? 1 : 0.38)
    }

    private var fg: Color {
        switch kind { case .primary: Palette.onPrimary; case .tonal: Palette.onSecondaryContainer; case .outlined: Palette.amber }
    }
    private var bg: Color {
        switch kind { case .primary: Palette.amber; case .tonal: Palette.secondaryContainer; case .outlined: .clear }
    }
}

/// Léger enfoncement au toucher (les boutons et tuiles sur mesure).
struct PressStyle: ButtonStyle {
    func makeBody(configuration: Configuration) -> some View {
        configuration.label
            .scaleEffect(configuration.isPressed ? 0.97 : 1)
            .opacity(configuration.isPressed ? 0.85 : 1)
            .animation(.easeOut(duration: 0.12), value: configuration.isPressed)
    }
}

/// Pastille d'icône teintée (couleur d'accent légère).
struct IconBadge: View {
    let icon: String
    var color: Color = Palette.amber
    var small = false

    var body: some View {
        let size: CGFloat = small ? 32 : 42
        Image(systemName: icon)
            .font(.system(size: small ? 16 : 20, weight: .semibold))
            .foregroundStyle(color)
            .frame(width: size, height: size)
            .background(color.opacity(color == .white ? 0.2 : 0.16),
                        in: small ? AnyShape(Circle()) : AnyShape(RoundedRectangle(cornerRadius: Radius.row)))
    }
}

/// Écran ou bloc vide : grande icône teintée, titre, explication, puis les boutons.
struct EmptyState<Actions: View>: View {
    let icon: String
    let title: String
    var text: String?
    var problem = false
    var compact = false
    @ViewBuilder var actions: () -> Actions

    var body: some View {
        let accent = problem ? Palette.error : Palette.amber
        VStack(spacing: 0) {
            if compact {
                Image(systemName: icon).font(.system(size: 36)).foregroundStyle(accent)
            } else {
                Image(systemName: icon).font(.system(size: 44)).foregroundStyle(accent)
                    .frame(width: 96, height: 96)
                    .background(accent.opacity(0.16), in: RoundedRectangle(cornerRadius: Radius.hero))
            }
            Text(title).font(compact ? AppFont.titleMedium : AppFont.titleLarge).multilineTextAlignment(.center)
                .padding(.top, compact ? 12 : 20)
            if let text {
                Text(text).font(compact ? AppFont.bodyMedium : AppFont.bodyLarge).foregroundStyle(Palette.muted)
                    .multilineTextAlignment(.center).padding(.top, Metrics.stack)
            }
            VStack(spacing: Metrics.stack) { actions() }.padding(.top, compact ? 16 : 24)
        }
        .frame(maxWidth: .infinity)
    }
}

extension EmptyState where Actions == EmptyView {
    init(icon: String, title: String, text: String? = nil, problem: Bool = false, compact: Bool = false) {
        self.init(icon: icon, title: title, text: text, problem: problem, compact: compact) { EmptyView() }
    }
}

/// Le logo de l'appli (télé et ondes), à la couleur demandée.
struct AppLogo: View {
    var size: CGFloat = 30
    var color: Color = Palette.amber
    var body: some View {
        Image("Logo").renderingMode(.template).resizable().scaledToFit()
            .frame(width: size, height: size).foregroundStyle(color)
            .accessibilityHidden(true)
    }
}

/// Arcs de diffusion décoratifs, dans le coin bas droit d'une carte (carte de présentation du nouveau venu).
struct CastArcs: View {
    var color: Color
    var body: some View {
        Canvas { ctx, size in
            let origin = CGPoint(x: size.width * 0.98, y: size.height * 1.02)
            for i in 1...4 {
                let r = size.height * 0.28 * CGFloat(i)
                var p = Path()
                p.addArc(center: origin, radius: r, startAngle: .degrees(180), endAngle: .degrees(270), clockwise: false)
                ctx.stroke(p, with: .color(color.opacity(0.16 - Double(i) * 0.025)),
                           style: StrokeStyle(lineWidth: 6, lineCap: .round))
            }
        }
        .allowsHitTesting(false)
    }
}

/// Petites barres d'égaliseur qui dansent pendant la lecture (immobiles en pause).
struct EqualizerBars: View {
    var active: Bool
    var color: Color = Palette.amber

    var body: some View {
        let moving = self.active && !Library.shared.powerSaver
        TimelineView(.animation(paused: !moving)) { tl in
            let t = tl.date.timeIntervalSinceReferenceDate
            HStack(alignment: .bottom, spacing: 2) {
                ForEach(0..<4, id: \.self) { i in
                    let periods = [0.52, 0.68, 0.45, 0.61]
                    let still = [0.5, 0.8, 0.35, 0.65]
                    let v = moving ? 0.25 + 0.75 * (0.5 + 0.5 * sin(t * .pi / periods[i] + Double(i))) : still[i]
                    Capsule().fill(color).frame(width: 3, height: 14 * v)
                }
            }
            .frame(width: 18, height: 14, alignment: .bottom)
        }
        .accessibilityHidden(true)
    }
}

/// Halo qui respire derrière la télé du cadre de lecture.
struct CastHalo: View {
    var color: Color = Palette.amber
    var size: CGFloat = 300

    var body: some View {
        TimelineView(.animation(paused: Library.shared.powerSaver)) { tl in
            let t = tl.date.timeIntervalSinceReferenceDate
            let b = Library.shared.powerSaver ? 0.6 : 0.5 + 0.5 * sin(t * .pi / 1.8)
            let r = size / 2 * (0.82 + 0.26 * b)
            let a = 0.55 + 0.45 * b
            Circle()
                .fill(RadialGradient(stops: [
                    .init(color: color.opacity(0.30 * a), location: 0),
                    .init(color: color.opacity(0.10 * a), location: 0.45),
                    .init(color: .clear, location: 0.72),
                ], center: .center, startRadius: 0, endRadius: r))
                .frame(width: r * 2, height: r * 2)
        }
        .frame(width: size, height: size)
        .allowsHitTesting(false)
    }
}

/// Fond d'ambiance en haut de l'écran : une lueur vert sombre qui se fond dans le fond de l'appli
/// (ou l'image du film très floutée, sur l'écran de lecture).
struct AmbientBackdrop: View {
    var image: String?

    var body: some View {
        ZStack(alignment: .top) {
            Palette.background
            if let image, let u = URL(string: image) {
                // En surimpression d'un cadre vide : posée directement, une image large (16:9) prenait 818 points
                // et élargissait tout l'écran, commandes comprises.
                Color.clear.frame(height: 460)
                    .overlay { AsyncImage(url: u) { img in img.resizable().scaledToFill() } placeholder: { Color.clear } }
                    // Recoupé après le flou : son débord faisait une bande plus claire sous le dégradé.
                    .clipped().blur(radius: 56).clipped().opacity(0.55)
                    .allowsHitTesting(false)
            } else {
                RadialGradient(colors: [Palette.secondaryContainer.opacity(0.85), .clear],
                               center: UnitPoint(x: 0.15, y: -0.1), startRadius: 0, endRadius: 520)
                    .frame(height: 460)
            }
            LinearGradient(stops: [.init(color: Palette.background.opacity(0.15), location: 0),
                                   .init(color: Palette.background.opacity(0.6), location: 0.55),
                                   .init(color: Palette.background, location: 1)],
                           startPoint: .top, endPoint: .bottom)
                .frame(height: 460)
        }
        .ignoresSafeArea()
        .animation(.easeInOut(duration: 0.6), value: image)
    }
}

/// Image distante (affiche, logo de site) avec un fond en attendant.
struct RemoteImage: View {
    let url: String?
    var fill = true

    var body: some View {
        if let url, let u = URL(string: url) {
            AsyncImage(url: u) { phase in
                if let img = phase.image {
                    // « Remplir » en surimpression d'un cadre vide : l'image prend la place donnée, jamais plus.
                    if fill { Color.clear.overlay { img.resizable().scaledToFill() }.clipped() } else { img.resizable().scaledToFit() }
                } else { Palette.surfaceHighest }
            }
        } else {
            Palette.surfaceHighest
        }
    }
}

/// Fenêtre glissante au style de l'appli : titre, contenu qui défile, fond de l'appli.
struct AppSheet<Content: View>: View {
    let title: String
    var large = false
    @ViewBuilder var content: () -> Content
    @Environment(\.dismiss) private var dismiss
    /// Hauteur choisie en tirant la fenêtre ; à l'ouverture, toujours la moitié (sinon iOS ouvre parfois en grand).
    @State private var detent: PresentationDetent? = nil

    var body: some View {
        NavigationStack {
            ScrollView {
                VStack(alignment: .leading, spacing: Metrics.stack) { content() }
                    .padding(.horizontal, Metrics.sheetEdge)
                    .padding(.bottom, 32)
            }
            .background(Palette.surfaceLow.ignoresSafeArea())
            .navigationTitle(title)
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button(tr("action_close")) { dismiss() } }
            }
        }
        .presentationDetents(large ? [.large] : [.medium, .large],
                             selection: Binding(get: { detent ?? (large ? .large : .medium) }, set: { detent = $0 }))
        .presentationDragIndicator(.visible)
        .presentationBackground(Palette.surfaceLow)
    }
}

/// Rangée de réglage : icône d'accent, titre, explication, et à droite ce qu'il faut.
struct SettingRow<Trailing: View>: View {
    let icon: String?
    let title: String
    var sub: String?
    @ViewBuilder var trailing: () -> Trailing

    var body: some View {
        HStack(spacing: 16) {
            if let icon { Image(systemName: icon).font(.system(size: 20)).foregroundStyle(Palette.amber).frame(width: 24) }
            VStack(alignment: .leading, spacing: 2) {
                Text(title).font(AppFont.bodyLarge).foregroundStyle(Palette.onSurface)
                if let sub { Text(sub).font(AppFont.bodyMedium).foregroundStyle(Palette.muted) }
            }
            .frame(maxWidth: .infinity, alignment: .leading)
            trailing()
        }
        .padding(.vertical, 12)
        .contentShape(Rectangle())
    }
}

extension SettingRow where Trailing == EmptyView {
    init(icon: String?, title: String, sub: String? = nil) {
        self.init(icon: icon, title: title, sub: sub) { EmptyView() }
    }
}

/// Rangée avec interrupteur (réglage oui / non).
struct SwitchRow: View {
    let icon: String?
    let title: String
    var sub: String?
    @Binding var on: Bool

    var body: some View {
        Toggle(isOn: $on) {
            SettingRow(icon: icon, title: title, sub: sub)
        }
        .tint(Palette.amber)
    }
}
