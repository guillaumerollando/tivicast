import UIKit
import TVCastKit

/// Le texte du mail « Signaler un problème » (comme `Report` d'Android) : ce qui aide à comprendre une panne à distance.
/// Jamais de paramètres ni d'identifiants dans les adresses. Rien n'est envoyé sans la personne.
enum ProblemReport {
    @MainActor
    static func body(cast: CastController) -> String {
        let d = UIDevice.current
        var lines: [String] = []
        lines.append("Tivicast \(AppLinks.version) (iOS)")
        lines.append("\(d.systemName) \(d.systemVersion) · \(machine())")
        lines.append("Langue : \(Locale.current.identifier)")
        lines.append("TV : \(tv(cast))")
        lines.append("Télés trouvées : \(cast.tvs.count)")
        lines.append("Source : \(source(cast.media))")
        if let flux = stream(cast) { lines.append("Flux : \(flux)") }
        lines.append("État : \(state(cast))")
        lines.append("Dernier message : \(scrub(cast.error ?? AmbianceEngine.shared.error ?? "—"))")
        let log = AmbLog.tail(60)
        // Un mail prérempli trop long n'est pas ouvert : la fin du journal suffit.
        if !log.isEmpty { lines.append("Journal de l'Ambiance :\n\(log.suffix(6000))") }
        return tr("report_intro") + "\n\n\n\n—\n" + lines.joined(separator: "\n")
    }

    /// Modèle de l'iPhone (« iPhone15,2 »).
    private static func machine() -> String {
        var sys = utsname()
        uname(&sys)
        return withUnsafeBytes(of: &sys.machine) { String(decoding: $0.prefix { $0 != 0 }, as: UTF8.self) }
    }

    @MainActor
    private static func tv(_ cast: CastController) -> String {
        guard let t = cast.selected else { return "—" }
        var parts: [String] = [t.name]
        for p in [t.manufacturer, t.model] {
            if let p, !p.isEmpty, !parts.contains(p) { parts.append(p) }
        }
        parts.append(t.kind == .cast ? "Google Cast" : "DLNA")
        return parts.joined(separator: " · ")
    }

    /// Le site d'origine (celui de la page), et celui de la vidéo s'il est différent.
    private static func source(_ media: MediaItem?) -> String {
        guard let m = media else { return "—" }
        if m.isFile { return "fichier du téléphone" }
        let page = m.pageUrl.map { Bookmark.host($0) } ?? ""
        let video = Bookmark.host(m.url)
        var hosts: [String] = []
        for h in [page, video] where !h.isEmpty && !hosts.contains(h) { hosts.append(h) }
        return hosts.isEmpty ? "—" : hosts.joined(separator: " · ")
    }

    private static func isHls(_ m: MediaItem) -> Bool { Media.isHls(m.url, mime: m.mime ?? Media.guessMime(m.url)) }

    /// Chaînes et directs : l'adresse du flux dit de quelle liste vient la chaîne.
    @MainActor
    private static func stream(_ cast: CastController) -> String? {
        guard let m = cast.media, !m.isFile, cast.isLive || isHls(m) else { return nil }
        return String(safeUrl(m.url).prefix(160))
    }

    @MainActor
    private static func state(_ cast: CastController) -> String {
        var parts: [String] = ["\(cast.phase)"]
        if cast.ambianceOn { parts.append("ambiance") }
        if cast.onPhone { parts.append("sur le téléphone") }
        if cast.isLive { parts.append("direct") }
        if let m = cast.media, !m.isFile, isHls(m) {
            // Google Cast lit la liste lui-même ; une télé DLNA reçoit toujours le flux recollé par le relais.
            parts.append(cast.selected?.kind == .dlna && !cast.onPhone ? "HLS continu" : "HLS direct")
        }
        return parts.joined(separator: " · ")
    }

    // MARK: Adresses sans rien de personnel

    /// L'adresse sans paramètres, ancre, nom ni mot de passe. Les listes de chaînes mettent aussi les identifiants dans le
    /// chemin (« /live/nom/motdepasse/123.ts ») et des sites y mettent un jeton : remplacés par « *** ».
    static func safeUrl(_ url: String) -> String {
        guard let c = URLComponents(string: url), let scheme = c.scheme, let host = c.host else {
            return "***"
        }
        let port = c.port.map { ":\($0)" } ?? ""
        var parts = c.path.split(separator: "/").map(String.init)
        for i in hiddenParts(parts) { parts[i] = "***" }
        return "\(scheme)://\(host)\(port)/" + parts.joined(separator: "/")
    }

    private static func hiddenParts(_ parts: [String]) -> Set<Int> {
        var out: Set<Int> = []
        let accounts: Set<String> = ["live", "movie", "series", "timeshift", "hls", "hlsr", "play", "streaming"]
        if let i = parts.firstIndex(where: { accounts.contains($0.lowercased()) }), parts.count >= i + 4 {
            out.insert(i + 1)
            out.insert(i + 2)
        }
        // « /nom/motdepasse/123 » ou « /nom/motdepasse/123.ts ».
        if parts.count >= 3, let stem = parts.last?.components(separatedBy: ".").first, !stem.isEmpty, stem.allSatisfy(\.isNumber) {
            out.insert(parts.count - 2)
            out.insert(parts.count - 3)
        }
        for (k, p) in parts.enumerated() where looksSecret(p) { out.insert(k) }
        return out
    }

    /// Un jeton : long, avec des lettres et des chiffres mêlés ; ou un morceau « clé=valeur ».
    private static func looksSecret(_ p: String) -> Bool {
        if p.contains("=") || p.contains("@") { return true }
        guard p.count >= 20 else { return false }
        return p.contains(where: \.isNumber) && p.contains(where: \.isLetter)
    }

    /// Un texte libre (message d'erreur, journal) : chaque adresse qu'il contient passe par [safeUrl].
    static func scrub(_ text: String) -> String {
        guard text.contains("://"), let re = try? NSRegularExpression(pattern: "[a-zA-Z][a-zA-Z0-9+.-]*://[^\\s\"'<>«»]+") else { return text }
        var out = text
        let all = re.matches(in: text, range: NSRange(text.startIndex..., in: text))
        for m in all.reversed() {
            guard let r = Range(m.range, in: out) else { continue }
            let url = String(out[r])
            out.replaceSubrange(r, with: safeUrl(url))
        }
        return out
    }
}
