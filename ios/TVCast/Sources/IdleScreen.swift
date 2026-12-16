import UIKit
import SwiftUI

/// Écran d'attente affiché sur la télé quand on arrête une vidéo (comme `IdleScreen` d'Android) : la télé reste sur
/// le lecteur au lieu de repartir sur sa dernière source (HDMI…), et la vidéo suivante démarre plus vite.
/// Image fixe 1920 × 1080 dessinée sur le téléphone, aux couleurs de l'appli.
enum IdleScreen {
    @MainActor
    static func jpeg() -> Data? {
        let size = CGSize(width: 1920, height: 1080)
        let format = UIGraphicsImageRendererFormat()
        format.scale = 1
        let accent = UIColor(Palette.amber)
        let img = UIGraphicsImageRenderer(size: size, format: format).image { ctx in
            let c = ctx.cgContext
            UIColor(Palette.background).setFill()
            c.fill(CGRect(origin: .zero, size: size))
            let space = CGColorSpaceCreateDeviceRGB()
            // Lueurs de la couleur d'accent (haut gauche) et turquoise (bas droite), comme la carte d'accueil.
            if let g = CGGradient(colorsSpace: space, colors: [accent.withAlphaComponent(0.4).cgColor, accent.withAlphaComponent(0).cgColor] as CFArray, locations: nil) {
                c.drawRadialGradient(g, startCenter: CGPoint(x: 260, y: 120), startRadius: 0, endCenter: CGPoint(x: 260, y: 120), endRadius: 1100, options: [])
            }
            let teal = UIColor(red: 0x39 / 255, green: 0xA8 / 255, blue: 0x9A / 255, alpha: 1)
            if let g = CGGradient(colorsSpace: space, colors: [teal.withAlphaComponent(0.33).cgColor, teal.withAlphaComponent(0).cgColor] as CFArray, locations: nil) {
                c.drawRadialGradient(g, startCenter: CGPoint(x: 1700, y: 1000), startRadius: 0, endCenter: CGPoint(x: 1700, y: 1000), endRadius: 1000, options: [])
            }
            // Ondes de diffusion discrètes en bas à droite.
            c.setStrokeColor(UIColor.white.withAlphaComponent(0.08).cgColor)
            c.setLineWidth(14)
            for i in 1...4 {
                let r = 260 * CGFloat(i)
                c.addArc(center: CGPoint(x: size.width + 60, y: size.height + 60), radius: r, startAngle: .pi, endAngle: .pi * 1.5, clockwise: false)
                c.strokePath()
            }
            let cx = size.width / 2
            if let logo = UIImage(named: "Logo")?.withTintColor(accent, renderingMode: .alwaysOriginal) {
                logo.draw(in: CGRect(x: cx - 90, y: 250, width: 180, height: 180))
            }
            let center = NSMutableParagraphStyle()
            center.alignment = .center
            func draw(_ s: String, _ y: CGFloat, _ font: UIFont, _ color: UIColor, kern: CGFloat = 0) {
                let a: [NSAttributedString.Key: Any] = [.font: font, .foregroundColor: color, .paragraphStyle: center, .kern: kern]
                let h = (s as NSString).size(withAttributes: a).height
                (s as NSString).draw(in: CGRect(x: 0, y: y - h * 0.8, width: size.width, height: h + 10), withAttributes: a)
            }
            draw("Tivicast", 650, UIFont(name: "InterDisplay-ExtraBold", size: 150) ?? .boldSystemFont(ofSize: 150), UIColor(Palette.onSurface), kern: -3)
            draw(tr("tv_idle_line"), 800, UIFont(name: "Inter-Regular", size: 44) ?? .systemFont(ofSize: 44), UIColor(Palette.muted))
            // Signature du studio en bas, petite et discrète.
            if let studio = UIImage(named: "RollandoStudio") {
                let lw: CGFloat = 180
                let lh = lw * studio.size.height / studio.size.width
                let by: [NSAttributedString.Key: Any] = [.font: UIFont(name: "Inter-Regular", size: 30) ?? .systemFont(ofSize: 30),
                                                         .foregroundColor: UIColor.white.withAlphaComponent(0.6)]
                let byW = ("by" as NSString).size(withAttributes: by).width
                let left = cx - (byW + 14 + lw) / 2
                let top = size.height - 60 - lh
                ("by" as NSString).draw(at: CGPoint(x: left, y: top + lh * 0.6 - 26), withAttributes: by)
                studio.draw(in: CGRect(x: left + byW + 14, y: top, width: lw, height: lh), blendMode: .normal, alpha: 0.6)
            }
        }
        return img.jpegData(compressionQuality: 0.9)
    }
}
