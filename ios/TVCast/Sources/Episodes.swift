import Foundation

/// Repère un numéro d'épisode dans l'adresse d'une page (« …/episode-12 », « …-ep-12-vostfr/ », « ?ep=12 »,
/// « …/saison-1/12 ») et construit l'adresse de l'épisode suivant (`browser/Episodes.kt`, mêmes règles). Sans garantie :
/// c'est le site qui décide, mais la plupart des sites suivent ces formes.
enum Episodes {
    /// [explicit] : le mot « épisode » (ou ep=) est dans l'adresse, pas seulement un nombre à la fin.
    /// [at], [len] : où est le numéro (positions UTF-16) ; [next] vide : dernière partie, pas de suite.
    struct Ep: Hashable {
        var number: Int
        var next: String
        var explicit = true
        var at = 0
        var len = 0
    }

    private static let query = LanRx(#"(?i)([?&](?:ep|episode|e)=)(\d{1,4})(?!\d)"#)
    // Le mot doit commencer là (« prisonnier-e-951 » n'est pas « e951 ») : pas de lettre juste avant.
    private static let named = LanRx(#"(?i)(?<![a-z])(?:episode|episodio|épisode|folge|ep|e)[-_ ./]?(\d{1,4})(?!\d)"#)
    /// « …-1-4/ » : partie 1 sur 4 (Arte et d'autres écrivent ainsi « (1/4) »).
    private static let partOf = LanRx(#"[-_](\d{1,2})[-_](\d{1,2})/?$"#)
    private static let trailing = LanRx(#"(?i)[-_/](\d{1,4})(?=(?:[-_/.](?:vostfr|vf|vo|fr|en|sub|dub|hd|html?|php))*/?$)"#)
    /// Identifiant de programme qui porte aussi le numéro de partie (Arte : « 130430-001-A » → « 130430-002-A »).
    private static let programId = LanRx(#"/(\d{4,})-(\d{3})-([A-Z])/"#)

    private static let videoIds: Set<String> = ["v", "id", "vid", "video", "video_id", "videoid", "watch"]

    /// Clé d'une série : l'adresse sans le numéro d'épisode (ni http, www, #ancre). Deux épisodes de la même série ont
    /// la même clé ; deux séries d'un même site, non.
    static func seriesKey(_ url: String) -> String {
        let u: String = url.components(separatedBy: "#").first ?? url
        var base: String
        if let ep = find(u) {
            let whole = u as NSString
            base = whole.replacingCharacters(in: NSRange(location: ep.at, length: ep.len), with: "#")
            // Sans l'identifiant, chaque épisode aurait sa propre clé et « Reprendre » montrerait la série plusieurs fois.
            base = programId.replace(base, "/$1-#-$3/")
        } else {
            // « watch?v=… » : ce qui désigne la vidéo reste dans la clé, le reste (jetons, suivi) non.
            let ids: [String] = (URLComponents(string: u)?.queryItems ?? [])
                .filter { videoIds.contains($0.name.lowercased()) }
                .map { "\($0.name)=\($0.value ?? "")" }
            base = (u.components(separatedBy: "?").first ?? u) + (ids.isEmpty ? "" : "?" + ids.joined(separator: "&"))
        }
        if let r = base.range(of: "://") { base = String(base[r.upperBound...]) }
        if base.hasPrefix("www.") { base.removeFirst(4) }
        while base.hasSuffix("/") { base.removeLast() }
        return base.lowercased()
    }

    static func find(_ url: String) -> Ep? {
        let whole = url as NSString
        let stop = whole.rangeOfCharacter(from: CharacterSet(charactersIn: "?#"))
        let cut: Int = stop.location == NSNotFound ? whole.length : stop.location
        let path = whole.substring(to: cut) as NSString
        let rest = whole.substring(from: cut)
        if let m = query.first(rest) {
            let r = m.range(at: 2)
            return build(whole, at: cut + r.location, len: r.length)
        }
        // Le nom du site ne compte pas : on regarde après lui.
        var after = 0
        let scheme = path.range(of: "://")
        if scheme.location != NSNotFound {
            let from = scheme.location + 3
            let slash = path.range(of: "/", options: [], range: NSRange(location: from, length: path.length - from))
            after = slash.location == NSNotFound ? 0 : slash.location
        }
        let p = path.substring(from: after)
        if let m = named.matches(p).last {
            let r = m.range(at: 1)
            return build(whole, at: after + r.location, len: r.length)
        }
        if let m = partOf.first(p), let n = Int(LanRx.group(m, 1, in: p) ?? ""), let of = Int(LanRx.group(m, 2, in: p) ?? ""),
           n >= 1, n <= of, of >= 2 {
            let r = m.range(at: 1)
            guard var e = build(whole, at: after + r.location, len: r.length) else { return nil }
            // Dernière partie : pas de suivant.
            e.next = n == of ? "" : bumpProgramId(e.next, n)
            return e
        }
        guard let m = trailing.first(p) else { return nil }
        let r = m.range(at: 1)
        guard var e = build(whole, at: after + r.location, len: r.length) else { return nil }
        e.explicit = false
        return e
    }

    private static func bumpProgramId(_ next: String, _ n: Int) -> String {
        guard let m = programId.first(next), let id = LanRx.group(m, 1, in: next), let part = LanRx.group(m, 2, in: next),
              let letter = LanRx.group(m, 3, in: next), Int(part) == n else { return next }
        let fresh = "/" + id + "-" + String(format: "%03d", n + 1) + "-" + letter + "/"
        return (next as NSString).replacingCharacters(in: m.range, with: fresh)
    }

    private static func build(_ url: NSString, at: Int, len: Int) -> Ep? {
        let range = NSRange(location: at, length: len)
        let digits = url.substring(with: range)
        guard let n = Int(digits) else { return nil }
        if n >= 1900 && n <= 2100 { return nil }  // une année, pas un épisode
        var next = String(n + 1)
        while next.count < digits.count { next = "0" + next }
        return Ep(number: n, next: url.replacingCharacters(in: range, with: next), at: at, len: len)
    }
}

/// Le nom de la série et le numéro d'épisode écrits dans le titre d'une page (`browser/PageTitle.kt` ; le nettoyage du
/// titre lui-même est dans `FreeTitles`).
enum PageTitle {
    private static let episodeTail = LanRx(
        #"(?i)\s*[–—:|·-]?\s*(?<!\p{L})(épisode|episode|episodio|folge|ep\.?|e)\s*\d+.*$|\s*S\d{1,2}E\d{1,3}.*$"#)
    private static let number = LanRx(
        #"(?i)(?<!\p{L})(?:épisode|episode|episodio|folge|ep\.?|e)\s*(\d{1,4})(?!\d)|\bS\d{1,2}E(\d{1,4})"#)
    /// « Prisonnière 951 (1/4) » : partie 1 sur 4.
    private static let partOf = LanRx(#"\((\d{1,2})\s*/\s*(\d{1,2})\)"#)

    /// Nom de la série seul : « Mon Anime – Épisode 12 » → « Mon Anime ».
    static func series(_ title: String) -> String {
        let s = episodeTail.replace(title, "").trimmingCharacters(in: .whitespacesAndNewlines)
        return s.isEmpty ? title : s
    }

    /// Numéro d'épisode écrit dans le titre (« Mon Anime – Épisode 12 » → 12), quand l'adresse n'en a pas.
    static func episode(_ title: String) -> Int? {
        if let m = number.first(title), let g = LanRx.group(m, 1, in: title) ?? LanRx.group(m, 2, in: title), let n = Int(g) {
            return n
        }
        guard let m = partOf.first(title), let n = Int(LanRx.group(m, 1, in: title) ?? ""),
              let of = Int(LanRx.group(m, 2, in: title) ?? "") else { return nil }
        return n >= 1 && n <= of && of >= 2 ? n : nil
    }
}
