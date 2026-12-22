import Foundation

/// Ce que dit un nom de fichier : titre, année, saison, épisode (`SubtitleFinder.Parsed` d'Android). L'analyse du nom
/// elle-même reste dans l'appli (`FileName.parse`) ; le moteur reçoit son résultat.
public struct ParsedName: Hashable, Sendable {
    public var title: String
    public var year: Int?
    public var season: Int?
    public var episode: Int?
    public init(title: String, year: Int? = nil, season: Int? = nil, episode: Int? = nil) {
        self.title = title; self.year = year; self.season = season; self.episode = episode
    }
    public var isSeries: Bool { season != nil && episode != nil }
    /// « Spider-Man (2026) » ou « The Office S02E05 ».
    public var display: String {
        if let s = season, let e = episode { return String(format: "%@ S%02dE%02d", title, s, e) }
        if let y = year { return "\(title) (\(y))" }
        return title
    }
}

/// Trouve des sous-titres sans compte ni clé, comme Stremio (même logique que `subs/SubtitleFinder.kt` d'Android) :
/// Cinemeta (l'annuaire de Stremio) donne l'identifiant IMDb, OpenSubtitles v3 (celui de Stremio) la liste par langue.
/// Seuls le titre nettoyé, l'année, les numéros, le nom du fichier et sa taille partent en ligne.
public enum SubtitleFinder {
    public struct Found: Hashable, Sendable { public let lang: String; public let url: String }
    public struct Art: Hashable, Sendable { public let poster: String?; public let backdrop: String?; public let logo: String? }
    public struct Result: Sendable { public let name: String; public let subs: [Found]; public let art: Art? }
    struct Meta: Sendable { let id: String; let name: String; let poster: String?; let background: String? }

    private static func enc(_ s: String) -> String {
        s.addingPercentEncoding(withAllowedCharacters: .alphanumerics.union(CharacterSet(charactersIn: "-._~"))) ?? s
    }

    private static func json(_ url: String) async throws -> [String: Any] {
        let r = try await Http.fetch(url, timeout: 8)
        return (try JSONSerialization.jsonObject(with: r.body)) as? [String: Any] ?? [:]
    }

    // MARK: Titres semblables

    private static let stop: Set<String> = ["the", "les", "des", "and", "une", "with", "from", "dans", "pour", "season", "saison", "part", "partie"]

    /// Mots importants : sans accents, en minuscules, au moins 4 lettres (ou un nombre), hors mots vides.
    static func words(_ s: String) -> Set<String> {
        let folded = s.folding(options: [.diacriticInsensitive, .caseInsensitive], locale: nil).lowercased()
        let parts = folded.components(separatedBy: CharacterSet.alphanumerics.inverted).filter { !$0.isEmpty }
        return Set(parts.filter { ($0.count >= 4 || $0.allSatisfy(\.isNumber)) && !stop.contains($0) })
    }

    /// Le titre trouvé ressemble-t-il à celui cherché ? Il faut au moins un mot important en commun (l'annuaire renvoie
    /// toujours quelque chose, même sans rapport : « Mon Anime » → « I Love You, Man »).
    public static func similar(_ query: String, _ found: String) -> Bool {
        let a = words(query), b = words(found)
        if a.isEmpty || b.isEmpty {
            return query.trimmingCharacters(in: .whitespaces).caseInsensitiveCompare(found.trimmingCharacters(in: .whitespaces)) == .orderedSame
        }
        return !a.isDisjoint(with: b)
    }

    // MARK: Identifiant IMDb

    private actor Cache {
        var found: [ParsedName: Meta?] = [:]
        var order: [ParsedName] = []
        func get(_ p: ParsedName) -> Meta?? { found[p] }
        func put(_ p: ParsedName, _ m: Meta?) {
            if found[p] == nil { order.append(p) }
            found[p] = .some(m)
            if order.count > 32 { found[order.removeFirst()] = nil }
        }
    }
    private static let cache = Cache()

    /// Cinemeta (le bon type, puis l'autre), puis l'annuaire des animés (Kitsu, titres japonais). La même vidéo cherchée
    /// deux fois (sous-titres, puis passages à sauter) ne fait qu'une recherche.
    static func imdb(_ p: ParsedName) async -> Meta? {
        if let hit = await cache.get(p) { return hit }
        var sure = true // « introuvable » n'est retenu que si aucun annuaire n'a échoué en route
        var m: Meta?
        for type in p.isSeries ? ["series", "movie"] : ["movie", "series"] where m == nil {
            do { m = try await cinemeta(p, type) } catch { sure = false }
        }
        if m == nil { do { m = try await kitsu(p) } catch { sure = false } }
        if m != nil || sure { await cache.put(p, m) }
        return m
    }

    static func pick(_ p: ParsedName, _ metas: [[String: Any]]) -> Meta? {
        var best: [String: Any]?
        for m in metas {
            let name = m["name"] as? String ?? ""
            guard similar(p.title, name) else { continue }
            let ri = m["releaseInfo"] as? String ?? ""
            let y = Int(ri.prefix(4))
            // Film dont l'année est connue des deux côtés et ne colle pas (à un an près) : une autre œuvre au titre voisin.
            // Sans année chez l'annuaire, seul un titre identique compte.
            if !p.isSeries, let py = p.year {
                if let y { if abs(y - py) > 1 { continue } } else if words(p.title) != words(name) { continue }
            }
            if best == nil { best = m }
            if let py = p.year, ri.hasPrefix(String(py)) { best = m; break }
        }
        guard let b = best else { return nil }
        let id = (b["imdb_id"] as? String).flatMap { $0.isEmpty ? nil : $0 } ?? (b["id"] as? String ?? "")
        guard id.hasPrefix("tt") else { return nil }
        return Meta(id: id, name: b["name"] as? String ?? p.title, poster: nonEmpty(b["poster"]), background: nonEmpty(b["background"]))
    }

    private static func nonEmpty(_ v: Any?) -> String? { (v as? String).flatMap { $0.isEmpty ? nil : $0 } }

    private static func cinemeta(_ p: ParsedName, _ type: String) async throws -> Meta? {
        let j = try await json("https://v3-cinemeta.strem.io/catalog/\(type)/top/search=\(enc(p.title)).json")
        return pick(p, j["metas"] as? [[String: Any]] ?? [])
    }

    private static func kitsu(_ p: ParsedName) async throws -> Meta? {
        let j = try await json("https://anime-kitsu.strem.fun/catalog/anime/kitsu-anime-list/search=\(enc(p.title)).json")
        for m in j["metas"] as? [[String: Any]] ?? [] {
            guard let id = m["imdb_id"] as? String, id.hasPrefix("tt") else { continue }
            let aliases = (m["aliases"] as? [String])?.joined(separator: " ") ?? (m["aliases"] as? String ?? "")
            guard similar(p.title, m["name"] as? String ?? "") || similar(p.title, aliases) else { continue }
            return Meta(id: id, name: m["name"] as? String ?? p.title, poster: nonEmpty(m["poster"]), background: nonEmpty(m["background"]))
        }
        return nil
    }

    static func metahub(_ kind: String, _ id: String) -> String { "https://images.metahub.space/\(kind)/medium/\(id)/img" }

    // MARK: Sous-titres

    /// Les sous-titres disponibles (au plus 3 par langue), langues [preferred] d'abord ; nil si le titre est introuvable.
    public static func find(_ p: ParsedName, fileName: String, videoSize: Int64? = nil, preferred: [String]) async -> Result? {
        guard p.title.count >= 2, let meta = await imdb(p) else { return nil }
        let id = meta.id
        let art = Art(poster: meta.poster?.replacingOccurrences(of: "/poster/small/", with: "/poster/medium/") ?? metahub("poster", id),
                      backdrop: p.isSeries ? "https://episodes.metahub.space/\(id)/\(p.season!)/\(p.episode!)/w780.jpg"
                                           : meta.background ?? metahub("background", id),
                      logo: metahub("logo", id))
        let type = p.isSeries ? "series" : "movie"
        let fullId = p.isSeries ? "\(id):\(p.season!):\(p.episode!)" : id
        var extra = ["filename=" + enc((fileName as NSString).lastPathComponent)]
        if let s = videoSize, s > 0 { extra.append("videoSize=\(s)") }
        guard let j = try? await json("https://opensubtitles-v3.strem.io/subtitles/\(type)/\(enc(fullId))/\(extra.joined(separator: "&")).json")
        else { return nil }
        var all: [Found] = []
        for o in j["subtitles"] as? [[String: Any]] ?? [] {
            if let u = o["url"] as? String, let l = o["lang"] as? String, !u.isEmpty, !l.isEmpty { all.append(Found(lang: l, url: u)) }
        }
        let display = p.isSeries ? String(format: "%@ S%02dE%02d", meta.name, p.season!, p.episode!) : meta.name
        return Result(name: display, subs: sorted(all, preferred: preferred), art: art)
    }

    /// Au plus 3 par langue ; langues préférées d'abord, puis les autres par code.
    static func sorted(_ all: [Found], preferred: [String]) -> [Found] {
        var byLang: [String: [Found]] = [:]
        var langs: [String] = []
        for f in all {
            let k = norm(f.lang)
            if byLang[k] == nil { langs.append(k) }
            if (byLang[k]?.count ?? 0) < 3 { byLang[k, default: []].append(f) }
        }
        var order: [String] = []
        for l in preferred.map(norm) where !order.contains(l) { order.append(l) }
        return order.flatMap { byLang[$0] ?? [] } + langs.filter { !order.contains($0) }.sorted().flatMap { byLang[$0] ?? [] }
    }

    private static let iso3: [String: String] = [
        "pob": "pt-BR", "pt-br": "pt-BR", "ptbr": "pt-BR", "fre": "fr", "fra": "fr", "ger": "de", "deu": "de", "dut": "nl", "nld": "nl",
        "spa": "es", "spn": "es", "ea": "es", "ita": "it", "eng": "en", "por": "pt", "chi": "zh", "zho": "zh", "cze": "cs", "ces": "cs",
        "gre": "el", "ell": "el", "rum": "ro", "ron": "ro", "per": "fa", "fas": "fa", "alb": "sq", "sqi": "sq", "jpn": "ja", "kor": "ko",
        "rus": "ru", "pol": "pl", "swe": "sv", "nor": "no", "dan": "da", "fin": "fi", "tur": "tr", "ara": "ar", "heb": "he", "hun": "hu",
        "ukr": "uk", "vie": "vi", "tha": "th", "hin": "hi", "ind": "id", "may": "ms", "msa": "ms", "bul": "bg", "hrv": "hr", "srp": "sr",
        "slv": "sl", "slo": "sk", "slk": "sk", "est": "et", "lav": "lv", "lit": "lt", "cat": "ca", "baq": "eu", "eus": "eu", "glg": "gl",
        "ice": "is", "isl": "is", "mac": "mk", "mkd": "mk", "bos": "bs", "ben": "bn", "tam": "ta", "tel": "te", "mal": "ml", "urd": "ur",
    ]

    /// Codes ISO 639-2 (eng, fre, pob…) ramenés à un code court (en, fr, pt-BR…).
    public static func norm(_ code: String) -> String {
        let c = code.lowercased()
        return iso3[c] ?? c
    }

    /// Nom de la langue dans la langue du téléphone (« Anglais », « Néerlandais »…).
    public static func label(_ code: String, locale: Locale = .current) -> String {
        let n = norm(code)
        let name = locale.localizedString(forIdentifier: n) ?? locale.localizedString(forLanguageCode: n) ?? code
        return name.prefix(1).uppercased() + name.dropFirst()
    }
}

/// Où sont le générique de début, le récapitulatif et le générique de fin d'un épisode, pour un bouton « Passer »
/// (`cast/Skips.kt` d'Android). TheIntroDB (séries, d'après l'identifiant IMDb), puis AniSkip (animés, d'après
/// l'identifiant MyAnimeList trouvé par Kitsu), retenu seulement si la durée de l'épisode concorde.
public enum Skips {
    public enum Kind: String, Sendable { case intro, recap, credits }
    /// Passage à sauter, en secondes ; [end] nil : jusqu'à la fin de la vidéo.
    public struct Segment: Hashable, Sendable {
        public let kind: Kind
        public let start: Double
        public let end: Double?
        public init(kind: Kind, start: Double, end: Double?) { self.kind = kind; self.start = start; self.end = end }
    }

    /// Le passage en cours : montré dès une demi-seconde avant son début, caché 1,5 s avant sa fin ; jamais pendant un
    /// direct ; pas pendant le générique de fin d'un film (rien vers quoi passer). [hasNext] : épisode suivant connu.
    public static func current(_ skips: [Segment], position pos: Double, duration dur: Double, live: Bool, hasNext: Bool) -> Segment? {
        guard !live, let seg = skips.first(where: { g in
            let end = g.end ?? dur
            return pos >= g.start - 0.5 && end > 0 && pos < end - 1.5
        }) else { return nil }
        if seg.kind == .credits && !hasNext && (seg.end == nil || seg.end! >= dur - 5) { return nil }
        return seg
    }

    /// Tous les passages trouvés pour cet épisode ([duration] : durée connue, ou 0).
    public static func find(series title: String, season: Int, episode: Int, duration: Double) async -> [Segment] {
        if let s = try? await introDb(title, season, episode), !s.isEmpty { return s }
        if let s = try? await aniSkip(title, season, episode, duration), !s.isEmpty { return s }
        return []
    }

    private static func json(_ url: String) async throws -> [String: Any] {
        let r = try await Http.fetch(url, timeout: 6)
        return (try JSONSerialization.jsonObject(with: r.body)) as? [String: Any] ?? [:]
    }

    private static func enc(_ s: String) -> String {
        s.addingPercentEncoding(withAllowedCharacters: .alphanumerics.union(CharacterSet(charactersIn: "-._~"))) ?? s
    }

    private static func num(_ v: Any?) -> Double? { (v as? NSNumber)?.doubleValue ?? (v as? Double) }

    static func parseIntroDb(_ j: [String: Any]) -> [Segment] {
        func list(_ key: String, _ kind: Kind) -> [Segment] {
            (j[key] as? [[String: Any]] ?? []).compactMap { o in
                guard let s = num(o["start_ms"]), s >= 0 else { return nil }
                return Segment(kind: kind, start: s / 1000, end: num(o["end_ms"]).map { $0 / 1000 })
            }
        }
        return list("recap", .recap) + list("intro", .intro) + list("credits", .credits)
    }

    private static func introDb(_ title: String, _ season: Int, _ episode: Int) async throws -> [Segment] {
        guard let meta = await SubtitleFinder.imdb(ParsedName(title: title, season: season, episode: episode)) else { return [] }
        return parseIntroDb(try await json("https://api.theintrodb.org/v2/media?imdb_id=\(enc(meta.id))&season=\(season)&episode=\(episode)"))
    }

    private static func malId(_ title: String, _ season: Int) async throws -> Int? {
        let queries = season > 1 ? ["\(title) Season \(season)", "\(title) \(season)"] : [title]
        for q in queries {
            let j = try await json("https://kitsu.io/api/edge/anime?filter%5Btext%5D=\(enc(q))&page%5Blimit%5D=1&include=mappings")
            // L'animé trouvé doit ressembler au titre cherché (sinon un autre animé : mauvais passages).
            guard let a = (j["data"] as? [[String: Any]])?.first?["attributes"] as? [String: Any] else { continue }
            let titles = (a["titles"] as? [String: Any])?.values.compactMap { $0 as? String } ?? []
            let names = [a["canonicalTitle"] as? String ?? ""] + titles + (a["abbreviatedTitles"] as? [String] ?? [])
            guard names.contains(where: { SubtitleFinder.similar(title, $0) }) else { continue }
            for inc in j["included"] as? [[String: Any]] ?? [] {
                guard let at = inc["attributes"] as? [String: Any], at["externalSite"] as? String == "myanimelist/anime" else { continue }
                if let id = Int(at["externalId"] as? String ?? "") { return id }
            }
        }
        return nil
    }

    static func parseAniSkip(_ j: [String: Any], duration: Double) -> [Segment] {
        guard j["found"] as? Bool == true else { return [] }
        return (j["results"] as? [[String: Any]] ?? []).compactMap { o in
            // Durée de l'épisode trop différente : sans doute une autre version, ou un autre animé du même nom.
            let l = num(o["episodeLength"]) ?? 0
            if duration > 0 && l > 0 && abs(l - duration) > 45 { return nil }
            guard let iv = o["interval"] as? [String: Any], let s = num(iv["startTime"]), let e = num(iv["endTime"]) else { return nil }
            let kind: Kind
            switch o["skipType"] as? String {
            case "op", "mixed-op": kind = .intro
            case "ed", "mixed-ed": kind = .credits
            case "recap": kind = .recap
            default: return nil
            }
            return Segment(kind: kind, start: s, end: e)
        }
    }

    private static func aniSkip(_ title: String, _ season: Int, _ episode: Int, _ duration: Double) async throws -> [Segment] {
        guard let mal = try await malId(title, season) else { return [] }
        let len = duration > 0 ? String(format: "%.3f", duration) : "0"
        return parseAniSkip(try await json("https://api.aniskip.com/v2/skip-times/\(mal)/\(episode)?types=op&types=ed&types=recap&types=mixed-op&types=mixed-ed&episodeLength=\(len)"),
                            duration: duration)
    }
}
