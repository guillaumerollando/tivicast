import SwiftUI
import UIKit

/// L'iPhone reste debout partout, sauf sur l'onglet Lecture, qui se couche comme sur Android (vidéo du téléphone en
/// plein écran, ou image à gauche et commandes à droite pendant que la télé lit).
final class OrientationDelegate: NSObject, UIApplicationDelegate {
    static var allowed: UIInterfaceOrientationMask = .portrait

    func application(_ application: UIApplication, supportedInterfaceOrientationsFor window: UIWindow?) -> UIInterfaceOrientationMask {
        Self.allowed
    }

    /// Autorise (onglet Lecture) ou non le paysage ; en quittant la Lecture couché, l'appli se remet debout.
    @MainActor static func allowLandscape(_ on: Bool) {
        allowed = on ? .allButUpsideDown : .portrait
        guard let scene = UIApplication.shared.connectedScenes.compactMap({ $0 as? UIWindowScene }).first else { return }
        for w in scene.windows { w.rootViewController?.setNeedsUpdateOfSupportedInterfaceOrientations() }
        if !on { scene.requestGeometryUpdate(.iOS(interfaceOrientations: .portrait)) { _ in } }
    }
}

/// Mise en page commune des écrans de lecture (ambiance, vidéo ou musique sur la télé, chaîne, album photo), sur le
/// modèle d'Android (PlayerLayout.kt). Debout : l'image en haut sur toute la largeur, puis les commandes, le tout
/// défile. Couché : l'image à gauche, la plus grande qui tienne en hauteur, les commandes à droite, qui défilent seules.
struct PlayerLayout<Preview: View, Controls: View>: View {
    @Environment(\.verticalSizeClass) private var vClass
    var ratio: CGFloat = 16 / 9
    var spacing: CGFloat = 12
    @ViewBuilder let preview: () -> Preview
    @ViewBuilder let controls: () -> Controls

    var body: some View {
        if vClass == .compact {
            GeometryReader { geo in
                // Comme Android : 1,15 part pour l'image, 1 pour les commandes ; l'image ne dépasse pas la hauteur.
                let avail = geo.size.width - Metrics.edge * 2 - 16
                let w = max(0, min(avail * 1.15 / 2.15, (geo.size.height - Metrics.tabBarSpace - 16) * ratio))
                HStack(alignment: .center, spacing: 16) {
                    preview().frame(width: w).frame(maxHeight: .infinity)
                    ScrollView {
                        VStack(alignment: .leading, spacing: spacing) { controls() }.padding(.vertical, 8)
                    }
                }
                .padding(.horizontal, Metrics.edge)
                .padding(.bottom, Metrics.tabBarSpace)
            }
        } else {
            ScrollView {
                VStack(alignment: .leading, spacing: spacing) {
                    preview()
                    controls()
                }
                .padding(.horizontal, Metrics.edge)
                .padding(.vertical, 8)
            }
            .contentMargins(.bottom, Metrics.tabBarSpace, for: .scrollContent)
        }
    }
}
