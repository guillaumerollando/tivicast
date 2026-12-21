import Foundation

/// Titres et adresses des services gratuits (Arte, Plex…) et nettoyage des titres de page : la partie sans écran ni
/// réseau de `data/FreeServices.kt` et `browser/PageTitle.kt`, avec les mêmes tests.
public enum FreeTitles {
    // MARK: Adresses

    /// « The Man from Earth » → « the-man-from-earth ».
    public static func slug(_ s: String) -> String {
        s.folding(options: .diacriticInsensitive, locale: Locale(identifier: "en_US_POSIX")).lowercased()
            .rx("['’.]", "").replacingOccurrences(of: "&", with: "and").rx("[^a-z0-9]+", "-")
            .trimmingCharacters(in: CharacterSet(charactersIn: "-"))
    }

    /// Un sous-titre ajouté par la traduction (« Flow, le chat qui… ») perd la recherche d'Arte : le titre d'origine.
    public static func shortName(_ name: String, english: String?) -> String {
        guard let english, english.count >= 3 else { return name }
        let p = "(?i)^" + NSRegularExpression.escapedPattern(for: english) + "\\s*[,:(–-]"
        return name.range(of: p, options: .regularExpression) != nil ? english : name
    }

    /// Plex dit dans le titre anglais de la page si le film y est gratuit.
    public static func freeOnPlex(_ englishTitle: String) -> Bool {
        let t = englishTitle.trimmingCharacters(in: .whitespacesAndNewlines)
        return !t.lowercased().hasPrefix("where") && t.range(of: "(?i)\\bfree\\b.*\\bplex\\b", options: .regularExpression) != nil
    }

    /// Services (numéros TMDB) où le titre est gratuit, avec ou sans pub ; la location et l'abonnement ne comptent pas.
    public static func freeProviders(_ country: [String: Any]?) -> [Int] {
        var out: [Int] = []
        for k in ["free", "ads"] {
            for p in country?[k] as? [[String: Any]] ?? [] {
                if let id = p["provider_id"] as? Int, !out.contains(id) { out.append(id) }
            }
        }
        return out
    }

    /// Le contenu de <title>.
    public static func htmlTitle(_ html: String) -> String {
        guard let a = html.range(of: "<title"), let b = html.range(of: ">", range: a.upperBound..<html.endIndex),
              let c = html.range(of: "</title>", range: b.upperBound..<html.endIndex) else { return "" }
        return String(html[b.upperBound..<c.lowerBound])
    }

    // MARK: Titre d'une page

    private static let plexTitle = "(?i)^(?:regardez|watch|film|mira la película completa|mira|guarda il film|guarda|vê|kijk de volledige film|kijk|assista ao filme|assista)?\\s*(.+? \\(\\d{4}\\)).*plex.*$"

    /// Titre passe-partout, que Plex met pendant la lecture : garder celui du film.
    public static func generic(_ title: String, host: String) -> Bool {
        host.hasSuffix("plex.tv") && plex(title) == nil
    }

    /// « Watch Rashomon (1950) Full Movie Free on Plex » → « Rashomon (1950) ».
    private static func plex(_ title: String) -> String? {
        let t = title.trimmingCharacters(in: .whitespacesAndNewlines)
        guard let rx = try? NSRegularExpression(pattern: plexTitle),
              let m = rx.firstMatch(in: t, range: NSRange(t.startIndex..., in: t)), let r = Range(m.range(at: 1), in: t) else { return nil }
        return t[r].trimmingCharacters(in: .whitespaces)
    }

    private static func letters(_ s: String) -> String { s.lowercased().filter { $0.isLetter || $0.isNumber } }

    /// Sans le nom du site ni les formules d'accroche (« Regarder maintenant : », « … en streaming »).
    public static func clean(_ title: String, host: String) -> String {
        let full = title.trimmingCharacters(in: .whitespacesAndNewlines)
        if full.isEmpty { return title }
        if host.hasSuffix("plex.tv"), let p = plex(full) { return p }
        let bare = host.hasPrefix("www.") ? String(host.dropFirst(4)) : host
        let site = letters(bare.split(separator: ".").first.map(String.init) ?? "")
        let parts = full.rx("\\s+[·|•–—-]\\s+", "\u{1}").components(separatedBy: "\u{1}").filter { p in
            let n = letters(p)
            return !(site.count >= 3 && (n.contains(site) || (n.count >= 4 && site.contains(n))))
        }
        var t = parts.joined(separator: " – ").trimmingCharacters(in: .whitespaces)
        if t.isEmpty { t = full }
        for _ in 0..<2 {
            t = t.rx("(?i)^(regarder( maintenant)?|voir( maintenant)?|watch( now)?|stream(ing)?|ver|guarda|assistir|ansehen|kijk)\\s*[:\\-–]?\\s+", "")
                .trimmingCharacters(in: .whitespaces)
                .rx("(?i)\\s+(en streaming|streaming( vf| vostfr)?( gratuit)?|online free|online|free online|gratuit|en ligne|hd)$", "")
                .trimmingCharacters(in: .whitespaces)
        }
        return t.isEmpty ? full : t
    }

    /// Titre à montrer pour une vidéo : nettoyé, sans « – Regarder la série » ni extension de fichier.
    public static func display(_ title: String, host: String) -> String {
        let c = clean(title, host: host)
        let t = c.rx("(?i)\\s*[–—|:-]\\s*(regarder|voir|watch|ansehen|hier anschauen|guarda|ver|kijk|free download|téléchargement)\\b.*$", "")
            .trimmingCharacters(in: .whitespaces)
            .rx("(?i)^(file|fichier|datei|archivo|bestand|ficheiro|arquivo|plik|soubor|файл|dosya):\\s*|\\.(webm|ogv|ogg|mp4|m4v|mkv|mov)$", "")
            .trimmingCharacters(in: .whitespaces)
        return t.isEmpty ? c : t
    }

    /// Morceaux d'un flux, en-têtes de pistes (« video_init.mp4 ») et vidéo muette d'essai de Plex : pas des vidéos.
    public static func notAVideo(_ url: String) -> Bool {
        let path = url.split(separator: "?", maxSplits: 1).first.map(String.init) ?? url
        let file = path.split(separator: "/").last.map(String.init) ?? ""
        return file.range(of: "(?i)_init\\.(mp4|m4a|webm)$|^auto-?play-(sample|test)\\.|^(init|chunk|segment|seg|frag|fragment)[-_.]?\\d*([-_.]\\d+)*[-_.]",
                          options: .regularExpression) != nil
    }
}

private extension String {
    func rx(_ pattern: String, _ with: String) -> String {
        replacingOccurrences(of: pattern, with: with, options: .regularExpression)
    }
}
