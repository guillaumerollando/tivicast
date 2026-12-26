import UIKit
import TVCastKit

/// Diaporama fluide (réglage « Diaporama fluide », comme `Album` d'Android) : l'album part comme une seule vidéo en
/// direct, avec un fondu entre deux photos, au lieu d'une image envoyée à la fois. Chaque photo est montrée entière, sur
/// fond noir. C'est CastController qui choisit la photo et l'envoie à la télé.
@MainActor
final class SmoothSlides {
    /// Réglage (non par défaut, même clé que sur Android).
    static let key = "smooth_slides_v2"
    static var on: Bool { UserDefaults.standard.bool(forKey: key) }

    private let maker: FrameMaker
    private var asked = 0
    private var started = false

    /// La vidéo à donner à la télé (`CastController.sendLive`).
    var live: LiveStream { maker.live }

    /// [hd720] : 720p, pour Google Cast.
    init?(hd720: Bool) {
        guard let m = FrameMaker(hd720: hd720) else { return nil }
        // Pas de zoom lent : une photo d'album reste entière.
        m.slideSeconds = .greatestFiniteMagnitude
        maker = m
    }

    /// Montre cette photo (fondu depuis la précédente) ; la première lance la vidéo. Faux si elle est illisible.
    @discardableResult
    func show(_ path: String) async -> Bool {
        asked += 1
        let mine = asked
        let img = await Task.detached(priority: .userInitiated) { Self.framed(path) }.value
        // Une autre photo a été demandée entre-temps.
        guard mine == asked else { return true }
        guard let img, maker.live.running else { return false }
        maker.show(img)
        if !started { started = true; maker.start() }
        return true
    }

    func stop() {
        asked += 1
        maker.stop()
    }

    /// La photo entière, centrée sur un fond noir 1920 × 1080.
    private nonisolated static func framed(_ path: String) -> UIImage? {
        guard let img = UIImage(contentsOfFile: path), img.size.width > 0, img.size.height > 0 else { return nil }
        let size = CGSize(width: FrameMaker.width, height: FrameMaker.height)
        let k = min(size.width / img.size.width, size.height / img.size.height)
        let w = img.size.width * k
        let h = img.size.height * k
        let format = UIGraphicsImageRendererFormat()
        format.scale = 1
        format.opaque = true
        return UIGraphicsImageRenderer(size: size, format: format).image { ctx in
            UIColor.black.setFill()
            ctx.fill(CGRect(origin: .zero, size: size))
            img.draw(in: CGRect(x: (size.width - w) / 2, y: (size.height - h) / 2, width: w, height: h))
        }
    }
}
