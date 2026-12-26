import Foundation

/// Quand proposer de noter l'appli (fenêtre officielle de l'App Store), sans jamais déranger (`data/ReviewPrompt.kt`) :
/// - après de vrais bons moments : des vidéos regardées 10 minutes ou plus (ou jusqu'au bout) sur au moins 2 jours
///   différents ;
/// - au calme : en revenant sur l'accueil après la lecture, jamais pendant une lecture ;
/// - rarement : 3 fois au plus en tout, espacées de 2 mois (et Apple en limite encore le nombre de son côté).
/// Aucune question avant (« Vous aimez l'appli ? »), aucune récompense.
@MainActor
enum ReviewPrompt {
    private static let minGood = 2
    private static let minDays = 2
    private static let gap: TimeInterval = 60 * 86_400
    private static let maxAsks = 3
    private static var d: UserDefaults { .standard }

    /// Une vidéo a été bien regardée (appelé à chaque point d'avancement ; compté une fois par vidéo).
    static func watched(_ url: String, position: Double, duration: Double, finished: Bool) {
        guard position >= 600 || (finished && duration >= 300) else { return }
        let key = String(Iptv.javaHash(url))
        var seen = d.stringArray(forKey: "review_seen") ?? []
        guard !seen.contains(key) else { return }
        seen.append(key)
        d.set(Array(seen.suffix(50)), forKey: "review_seen")
        d.set(d.integer(forKey: "review_good") + 1, forKey: "review_good")
        let day = String(Int(Date().timeIntervalSince1970 / 86_400))
        var days = d.stringArray(forKey: "review_days") ?? []
        if !days.contains(day) { days.append(day) }
        d.set(Array(days.suffix(10)), forKey: "review_days")
    }

    /// Le bon moment est-il venu ? (À demander en arrivant sur l'accueil, rien en lecture.)
    static func due() -> Bool {
        guard !Demo.on, d.integer(forKey: "review_good") >= minGood, d.integer(forKey: "review_asks") < maxAsks else { return false }
        guard (d.stringArray(forKey: "review_days") ?? []).count >= minDays else { return false }
        return Date().timeIntervalSince1970 - d.double(forKey: "review_asked") >= gap
    }

    /// La fenêtre a été demandée : on repart pour 2 mois au moins.
    static func asked() {
        d.set(Date().timeIntervalSince1970, forKey: "review_asked")
        d.set(d.integer(forKey: "review_asks") + 1, forKey: "review_asks")
        d.set(0, forKey: "review_good")
        d.removeObject(forKey: "review_days")
    }
}
