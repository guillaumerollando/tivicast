import UIKit
import SwiftUI

/// Écran d'attente affiché sur la télé quand on arrête une vidéo (comme `IdleScreen` d'Android) : la télé reste sur
/// le lecteur au lieu de repartir sur sa dernière source (HDMI…), et la vidéo suivante démarre plus vite.
/// Image fixe 1920 × 1080 dessinée sur le téléphone, aux couleurs de l'appli, selon le style choisi (pack soutien) :
/// classique, photo ou message.
@MainActor
enum IdleScreen {
    private static let w: CGFloat = 1920
    private static let h: CGFloat = 1080
    private static var cached: (key: String, data: Data)?

    static func jpeg() -> Data? {
        let k = key()
        if let c = cached, c.key == k { return c.data }
        let look = Look.shared
        let accent = rgb(Look.currentAccent.hex)
        let custom = look.messageNow
        let style = look.idleNow
        let img: UIImage
        if style == .message {
            // Sans texte choisi : l'exemple proposé dans le champ, plutôt qu'une consigne.
            img = message(custom.isEmpty ? tr("style_message_hint") : custom)
        } else if style == .photo, let p = photoPath(), let pic = UIImage(contentsOfFile: p) {
            img = photo(pic, accent: accent, message: custom)
        } else {
            img = classic(custom.isEmpty ? tr("tv_idle_line") : custom, accent: accent)
        }
        guard let data = img.jpegData(compressionQuality: 0.92) else { return nil }
        cached = (key: k, data: data)
        return data
    }

    /// Tout ce qui change l'image : l'aperçu se refait quand cette clé change.
    static func key() -> String {
        let look = Look.shared
        var parts: [String] = [look.idleNow.rawValue, Look.currentAccent.rawValue, look.messageNow, look.sublineNow]
        parts += [look.idleTheme.rawValue, look.clockBg.rawValue, look.script.rawValue, look.place.rawValue, look.motif.rawValue]
        parts += [stamp(photoPath()), stamp(look.emblemPath)]
        return parts.joined(separator: "|")
    }

    private static func stamp(_ path: String?) -> String {
        guard let path, let a = try? FileManager.default.attributesOfItem(atPath: path), let d = a[.modificationDate] as? Date else { return "-" }
        return "\(path)@\(d.timeIntervalSince1970)"
    }

    /// Photo recadrée de l'écran d'attente ; sinon la première photo de l'Ambiance.
    private static func photoPath() -> String? { Look.shared.idlePhotoPath ?? AmbianceEngine.shared.myPhotos.first }

    // MARK: Outils de dessin

    private static func rgb(_ hex: UInt32, _ alpha: CGFloat = 1) -> UIColor {
        let r = CGFloat((hex >> 16) & 0xFF) / 255
        let g = CGFloat((hex >> 8) & 0xFF) / 255
        let b = CGFloat(hex & 0xFF) / 255
        return UIColor(red: r, green: g, blue: b, alpha: alpha)
    }

    /// Mélange [a] avec [b] ([t] = part de [b]).
    private static func mix(_ a: UInt32, _ b: UInt32, _ t: CGFloat) -> UIColor {
        func ch(_ s: UInt32) -> UInt32 {
            let x = CGFloat((a >> s) & 0xFF), y = CGFloat((b >> s) & 0xFF)
            return UInt32(x * (1 - t) + y * t) << s
        }
        return rgb(ch(16) | ch(8) | ch(0))
    }

    private static func render(_ draw: (CGContext) -> Void) -> UIImage {
        let format = UIGraphicsImageRendererFormat()
        format.scale = 1
        format.opaque = true
        return UIGraphicsImageRenderer(size: CGSize(width: w, height: h), format: format).image { draw($0.cgContext) }
    }

    private static func fill(_ c: CGContext, _ color: UIColor) {
        c.setFillColor(color.cgColor)
        c.fill(CGRect(x: 0, y: 0, width: w, height: h))
    }

    private static func gradient(_ colors: [UIColor], _ stops: [CGFloat]) -> CGGradient? {
        CGGradient(colorsSpace: CGColorSpaceCreateDeviceRGB(), colors: colors.map(\.cgColor) as CFArray, locations: stops)
    }

    /// Une lueur ronde qui s'efface à la distance [radius].
    private static func glow(_ c: CGContext, _ x: CGFloat, _ y: CGFloat, _ radius: CGFloat, _ hex: UInt32, _ alpha: Int) {
        guard let g = gradient([rgb(hex, CGFloat(alpha) / 255), rgb(hex, 0)], [0, 1]) else { return }
        let p = CGPoint(x: x, y: y)
        c.drawRadialGradient(g, startCenter: p, startRadius: 0, endCenter: p, endRadius: radius, options: [])
    }

    /// Ondes de diffusion discrètes en bas à droite.
    private static func waves(_ c: CGContext) {
        c.setStrokeColor(UIColor.white.withAlphaComponent(20 / 255).cgColor)
        c.setLineWidth(14)
        for i in 1...4 {
            c.addArc(center: CGPoint(x: w + 60, y: h + 60), radius: 260 * CGFloat(i), startAngle: .pi, endAngle: .pi * 1.5, clockwise: false)
            c.strokePath()
        }
    }

    private static func regular(_ size: CGFloat) -> UIFont { UIFont(name: "Inter-Regular", size: size) ?? .systemFont(ofSize: size) }
    private static func display(_ size: CGFloat) -> UIFont { UIFont(name: "InterDisplay-ExtraBold", size: size) ?? .boldSystemFont(ofSize: size) }

    /// Police du message : affiche (Inter très grasse), élégant (à empattements), manuscrit.
    private static func scriptFont(_ s: Look.Script, _ size: CGFloat) -> UIFont {
        switch s {
        case .poster: return display(size)
        case .elegant:
            let base = UIFont.systemFont(ofSize: size)
            guard let d = base.fontDescriptor.withDesign(.serif) else { return base }
            return UIFont(descriptor: d, size: size)
        case .handwritten: return UIFont(name: "SnellRoundhand-Bold", size: size) ?? .italicSystemFont(ofSize: size)
        }
    }

    private enum Side { case left, center }

    /// Une ligne de texte posée sur [baseline] ; [x] : son bord gauche, ou son milieu.
    private static func line(_ s: String, _ x: CGFloat, _ baseline: CGFloat, _ font: UIFont, _ color: UIColor, kern: CGFloat = 0, side: Side = .left) {
        let a: [NSAttributedString.Key: Any] = [.font: font, .foregroundColor: color, .kern: kern]
        let t = NSAttributedString(string: s, attributes: a)
        let left = side == .center ? x - t.size().width / 2 : x
        t.draw(at: CGPoint(x: left, y: baseline - font.ascender))
    }

    /// Un trait à bouts ronds.
    private static func bar(_ c: CGContext, _ x1: CGFloat, _ x2: CGFloat, _ y: CGFloat, _ width: CGFloat, _ color: UIColor) {
        c.setStrokeColor(color.cgColor)
        c.setLineWidth(width)
        c.setLineCap(.round)
        c.move(to: CGPoint(x: x1, y: y))
        c.addLine(to: CGPoint(x: x2, y: y))
        c.strokePath()
        c.setLineCap(.butt)
    }

    /// L'image ronde (logo, photo de famille), avec un fin liseré.
    private static func drawEmblem(_ c: CGContext, _ img: UIImage, _ cx: CGFloat, _ cy: CGFloat, _ r: CGFloat, _ ring: UIColor) {
        c.setFillColor(UIColor.black.withAlphaComponent(85 / 255).cgColor)
        c.fillEllipse(in: CGRect(x: cx - r - 8, y: cy + 10 - r - 8, width: 2 * r + 16, height: 2 * r + 16))
        let box = CGRect(x: cx - r, y: cy - r, width: 2 * r, height: 2 * r)
        c.saveGState()
        c.addEllipse(in: box)
        c.clip()
        img.draw(in: box)
        c.restoreGState()
        c.setStrokeColor(ring.cgColor)
        c.setLineWidth(6)
        c.strokeEllipse(in: box.insetBy(dx: -3, dy: -3))
    }

    private static func emblem() -> UIImage? { Look.shared.emblemPath.flatMap { UIImage(contentsOfFile: $0) } }

    // MARK: Message

    /// Le texte choisi en grand, composé à partir de choix guidés (thème de deux couleurs, fond, écriture, place, motif,
    /// petite ligne, image ronde) : toutes les combinaisons restent lisibles. Pas de signature du studio.
    private static func message(_ text: String) -> UIImage {
        let look = Look.shared
        let (ca, cb) = look.idleTheme.colors
        let corner = look.place == .corner
        let pic = emblem()
        return render { c in
            background(c, look.clockBg, ca, cb, corner: corner)
            switch look.motif {
            case .waves: waves(c)
            case .dots: dots(c)
            case .none: break
            }
            composed(c, text, look, ca, corner: corner, pic: pic)
        }
    }

    private static func background(_ c: CGContext, _ bg: Look.ClockBg, _ ca: UInt32, _ cb: UInt32, corner: Bool) {
        let dark: UInt32 = 0x0B0C0F
        switch bg {
        case .black: fill(c, .black)
        case .gradient:
            fill(c, rgb(dark))
            let colors: [UIColor] = [mix(ca, dark, 0.5), rgb(dark), mix(cb, dark, 0.55)]
            if let g = gradient(colors, [0, 0.55, 1]) {
                c.drawLinearGradient(g, start: .zero, end: CGPoint(x: w, y: h), options: [])
            }
        case .glow:
            fill(c, rgb(dark))
            glow(c, corner ? w * 0.3 : w / 2, h / 2, 1100, ca, 0x60)
        case .duo:
            // Comme l'écran classique : une lueur en haut à gauche, l'autre couleur en bas à droite.
            fill(c, rgb(0x0F1115))
            glow(c, 260, 120, 1150, ca, 0x6A)
            glow(c, 1700, 1000, 1050, cb, 0x5A)
        }
    }

    /// Une trame de points qui s'efface vers le centre (le texte reste net).
    private static func dots(_ c: CGContext) {
        for y in stride(from: CGFloat(40), to: h, by: 56) {
            for x in stride(from: CGFloat(40), to: w, by: 56) {
                let dx = (x - w / 2) / (w / 2)
                let dy = (y - h / 2) / (h / 2)
                let far = ((dx * dx + dy * dy).squareRoot() - 0.55) / 0.6
                let e = min(1, max(0, far))
                guard e > 0.02 else { continue }
                c.setFillColor(UIColor.white.withAlphaComponent(e * 34 / 255).cgColor)
                c.fillEllipse(in: CGRect(x: x - 3.2, y: y - 3.2, width: 6.4, height: 6.4))
            }
        }
    }

    /// Le plus grand corps qui tienne en trois lignes au plus : (texte prêt, sa hauteur).
    private static func fitted(_ text: String, _ script: Look.Script, corner: Bool, width: CGFloat, limit: CGFloat) -> (NSAttributedString, CGFloat) {
        let big: CGFloat = script == .handwritten ? 210 : 190
        var size = corner ? big * 0.8 : big
        let style = NSMutableParagraphStyle()
        style.alignment = corner ? .left : .center
        style.lineHeightMultiple = 1.05
        while true {
            let font = scriptFont(script, size)
            let kern: CGFloat = script == .poster ? -0.01 * size : 0
            let a: [NSAttributedString.Key: Any] = [.font: font, .foregroundColor: UIColor.white, .paragraphStyle: style, .kern: kern]
            let t = NSAttributedString(string: text, attributes: a)
            let room = CGSize(width: width, height: .greatestFiniteMagnitude)
            let height = t.boundingRect(with: room, options: [.usesLineFragmentOrigin, .usesFontLeading], context: nil).height.rounded(.up)
            let lines = (height / (font.lineHeight * 1.05)).rounded()
            if (lines <= 3 && height < limit) || size <= 70 { return (t, height) }
            size -= 10
        }
    }

    private static func composed(_ c: CGContext, _ text: String, _ look: Look, _ ca: UInt32, corner: Bool, pic: UIImage?) {
        let width = w * (corner ? 0.62 : 0.8)
        let limit = h * (pic != nil ? 0.45 : 0.55)
        let (t, textH) = fitted(text, look.script, corner: corner, width: width, limit: limit)
        let sub = look.sublineNow
        let subFont = regular(54)
        let subColor = mix(0xFFFFFF, ca, 0.3)
        let er: CGFloat = 120 // rayon de l'image ronde
        let emblemH: CGFloat = pic != nil ? er * 2 + 60 : 0
        let subH: CGFloat = sub.isEmpty ? 0 : 110
        let color = rgb(ca)
        if corner {
            // En bas à gauche, façon affiche : trait de couleur, message, petite ligne ; l'image au-dessus.
            let left: CGFloat = 150
            let y = h - 140 - subH - textH
            if let pic { drawEmblem(c, pic, left + er, y - 60 - er - 70, er, color) }
            bar(c, left, left + 120, y - 40, 10, color)
            t.draw(with: CGRect(x: left, y: y, width: width, height: textH), options: [.usesLineFragmentOrigin, .usesFontLeading], context: nil)
            if !sub.isEmpty { line(sub, left, y + textH + 90, subFont, subColor, kern: 54 * 0.04) }
        } else {
            var y = (h - (emblemH + textH + 70 + subH)) / 2
            if let pic {
                drawEmblem(c, pic, w / 2, y + er, er, color)
                y += emblemH
            }
            t.draw(with: CGRect(x: (w - width) / 2, y: y, width: width, height: textH), options: [.usesLineFragmentOrigin, .usesFontLeading], context: nil)
            y += textH + 50
            bar(c, w / 2 - 70, w / 2 + 70, y, 8, color)
            if !sub.isEmpty { line(sub, w / 2, y + 100, subFont, subColor, kern: 54 * 0.04, side: .center) }
        }
    }

    // MARK: Photo

    /// Une photo du téléphone en plein écran, assombrie en bas pour le message.
    private static func photo(_ src: UIImage, accent: UIColor, message: String) -> UIImage {
        let look = Look.shared
        let sub = look.sublineNow
        let pic = emblem()
        return render { c in
            fill(c, .black)
            let k = max(w / src.size.width, h / src.size.height)
            let dw = src.size.width * k
            let dh = src.size.height * k
            src.draw(in: CGRect(x: (w - dw) / 2, y: (h - dh) / 2, width: dw, height: dh))
            if let g = gradient([UIColor.black.withAlphaComponent(0), UIColor.black.withAlphaComponent(0.8)], [0, 1]) {
                c.drawLinearGradient(g, start: CGPoint(x: 0, y: h * 0.55), end: CGPoint(x: 0, y: h), options: [])
            }
            // Le message dans l'écriture choisie, la petite ligne dessous, l'image ronde à gauche.
            var x: CGFloat = 90
            var y = h - 90
            if let pic {
                drawEmblem(c, pic, x + 70, h - 160, 70, accent)
                x += 180
            }
            if !sub.isEmpty {
                line(sub, x, y, regular(44), UIColor.white.withAlphaComponent(221 / 255), kern: 44 * 0.04)
                y -= 70
            } else if pic != nil { y -= 30 }
            if !message.isEmpty { line(message, x, y, scriptFont(look.script, look.script == .handwritten ? 92 : 80), .white) }
            // Petite marque de l'appli, en bas à droite, à la couleur d'accent.
            if let logo = UIImage(named: "Logo")?.withTintColor(accent, renderingMode: .alwaysOriginal) {
                logo.draw(in: CGRect(x: w - 150, y: h - 150, width: 70, height: 70), blendMode: .normal, alpha: 210 / 255)
            }
        }
    }

    // MARK: Classique

    /// L'écran d'origine (lueurs, logo, « Tivicast »), à la couleur d'accent.
    private static func classic(_ text: String, accent: UIColor) -> UIImage {
        render { c in
            fill(c, rgb(0x0F1115))
            // Lueurs de la couleur d'accent (haut gauche) et turquoise (bas droite), comme la carte d'accueil.
            glow(c, 260, 120, 1100, Look.currentAccent.hex, 0x66)
            glow(c, 1700, 1000, 1000, 0x39A89A, 0x55)
            waves(c)
            let cx = w / 2
            if let logo = UIImage(named: "Logo")?.withTintColor(accent, renderingMode: .alwaysOriginal) {
                logo.draw(in: CGRect(x: cx - 90, y: 250, width: 180, height: 180))
            }
            // Le nom, en dégradé du blanc au blanc cassé.
            c.beginTransparencyLayer(auxiliaryInfo: nil)
            line("Tivicast", cx, 650, display(150), .white, kern: -3, side: .center)
            c.setBlendMode(.sourceAtop)
            if let g = gradient([.white, rgb(0xECE7E1)], [0, 1]) {
                c.drawLinearGradient(g, start: CGPoint(x: 0, y: 530), end: CGPoint(x: 0, y: 670), options: [.drawsAfterEndLocation])
            }
            c.endTransparencyLayer()
            c.setBlendMode(.normal)
            line(text, cx, 800, regular(44), rgb(0xBDB6AD), kern: 0.44, side: .center)
            signature(cx)
        }
    }

    /// Signature du studio en bas, petite et discrète.
    private static func signature(_ cx: CGFloat) {
        guard let studio = UIImage(named: "RollandoStudio"), studio.size.width > 0 else { return }
        let lw: CGFloat = 180
        let lh = lw * studio.size.height / studio.size.width
        let font = regular(30)
        let byW = ("by" as NSString).size(withAttributes: [.font: font]).width
        let left = cx - (byW + 14 + lw) / 2
        let top = h - 60 - lh
        line("by", left, top + lh * 0.6, font, UIColor.white.withAlphaComponent(150 / 255))
        studio.draw(in: CGRect(x: left + byW + 14, y: top, width: lw, height: lh), blendMode: .normal, alpha: 150 / 255)
    }
}
