import Foundation

/// Petit cache sur le disque (Application Support), en JSON : réponses gardées d'une ouverture à l'autre.
/// [V] nil dans une entrée : « demandé, rien trouvé » (on ne redemande pas). Au-delà de [max], les plus anciennes partent.
final class DiskCache<V: Codable>: @unchecked Sendable {
    struct Entry: Codable { var v: V?; var t: Double }

    private let url: URL
    private let max: Int
    private let lock = NSLock()
    private var dict: [String: Entry] = [:]
    private var saveScheduled = false

    init(_ name: String, max: Int) {
        let dir = (FileManager.default.urls(for: .applicationSupportDirectory, in: .userDomainMask).first
                   ?? FileManager.default.temporaryDirectory).appendingPathComponent("lan", isDirectory: true)
        try? FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
        url = dir.appendingPathComponent(name + ".json")
        self.max = max
        if let d = try? Data(contentsOf: url), let v = try? JSONDecoder().decode([String: Entry].self, from: d) { dict = v }
    }

    /// L'entrée (même « rien trouvé »), ou nil si jamais demandé.
    func entry(_ key: String) -> Entry? { lock.lock(); defer { lock.unlock() }; return dict[key] }
    func contains(_ key: String) -> Bool { entry(key) != nil }
    func value(_ key: String) -> V? { entry(key)?.v }
    func keys() -> [String] { lock.lock(); defer { lock.unlock() }; return Array(dict.keys) }

    func set(_ key: String, _ value: V?) {
        lock.lock()
        dict[key] = Entry(v: value, t: Date().timeIntervalSince1970)
        if dict.count > max {
            for (k, _) in dict.sorted(by: { $0.value.t < $1.value.t }).prefix(dict.count - max) { dict[k] = nil }
        }
        let schedule = !saveScheduled
        saveScheduled = true
        lock.unlock()
        // Écrit 2 s après la dernière série de réponses (pas à chaque réponse).
        if schedule { DispatchQueue.global(qos: .utility).asyncAfter(deadline: .now() + 2) { self.save() } }
    }

    func clear() { lock.lock(); dict = [:]; lock.unlock(); save() }

    private func save() {
        lock.lock()
        let copy = dict
        saveScheduled = false
        lock.unlock()
        if let d = try? JSONEncoder().encode(copy) { try? d.write(to: url, options: .atomic) }
    }
}

/// TMDB (The Movie Database), comme `lan/Tmdb.kt` : titre, affiche, logo, fond, résumé, durée, genres et note d'un film
/// ou d'une série, dans la langue du téléphone ; titre et image des épisodes ; classification (profils enfants).
/// « This product uses the TMDB API but is not endorsed or certified by TMDB » (mention dans l'appli).
enum Tmdb {
    /// Clé publique du compte de développement de Rollando Studio (la même que gradle.properties, « tmdbKey »).
    static let key = "ae132d1b142a59e71dc6fe9d87890b69"
    static var enabled: Bool { !key.isEmpty }
    private static let img = "https://image.tmdb.org/t/p/"

    struct Meta: Codable, Hashable {
        var id: Int
        var series: Bool
        var title: String
        var year: Int?
        var poster: String?
        var backdrop: String?
        var logo: String?
        var overview: String?
        /// Minutes (film) ou minutes d'un épisode (série).
        var runtime: Int?
        var genres: [String]
        var rating: Double?
        var imdb: String?
        var seasons: Int?
        var episodes: Int?
    }

    /// Un épisode : titre, image.
    struct Ep: Codable, Hashable { var name: String?; var still: String? }
    /// Classifications : celle du pays du téléphone et celle des États-Unis.
    struct Certs: Codable, Hashable { var here: String?; var us: String? }

    /// TMDB injoignable : à distinguer de « rien trouvé ».
    struct Unreachable: Error {}

    private static let gate = LanGate(4)

    /// « fr-FR » pour les textes, « fr » pour les images.
    static var locale: String {
        let l = Locale.current
        var lang = l.language.languageCode?.identifier ?? "en"
        if lang == "in" { lang = "id" }
        if let r = l.region?.identifier, !r.isEmpty { return "\(lang)-\(r)" }
        return lang
    }
    static var lang: String { locale.components(separatedBy: "-").first ?? "en" }
    private static var country: String { Locale.current.region?.identifier ?? "US" }
    /// Marque de ce qui a été fait avec TMDB dans cette langue (pour refaire ce qui ne l'a pas été).
    static var tag: String { "tmdb3-\(locale)" }

    private static let metas = DiskCache<Meta>("tmdb-meta", max: 8000)
    private static let seasonsCache = DiskCache<[String: Ep]>("tmdb-seasons", max: 2000)
    private static let certsCache = DiskCache<Certs>("tmdb-certs", max: 4000)

    static let genreCodes: [Int: String] = [
        28: "Action", 12: "Adventure", 16: "Animation", 35: "Comedy", 80: "Crime", 99: "Documentary",
        18: "Drama", 10751: "Family", 14: "Fantasy", 36: "History", 27: "Horror", 10402: "Music", 9648: "Mystery",
        10749: "Romance", 878: "Sci-Fi", 53: "Thriller", 10752: "War", 37: "Western",
        10759: "Action", 10762: "Family", 10765: "Sci-Fi", 10768: "War",
    ]

    private static func enc(_ s: String) -> String {
        s.addingPercentEncoding(withAllowedCharacters: .alphanumerics) ?? s
    }

    private static func get(_ path: String) async throws -> [String: Any] {
        let sep = path.contains("?") ? "&" : "?"
        guard let u = URL(string: "https://api.themoviedb.org/3/\(path)\(sep)api_key=\(key)") else { return [:] }
        let (data, resp) = try await URLSession.shared.data(for: URLRequest(url: u, timeoutInterval: 10))
        let code = (resp as? HTTPURLResponse)?.statusCode ?? 0
        if code == 404 { return [:] }
        if code >= 400 { throw Unreachable() }
        return (try JSONSerialization.jsonObject(with: data)) as? [String: Any] ?? [:]
    }

    /// Demande libre (catalogues des services gratuits), avec la même limite que le reste.
    static func raw(_ path: String) async throws -> [String: Any] { try await gate.run { try await get(path) } }

    private static func keyOf(_ title: String, _ year: Int?, _ series: Bool) -> String {
        "\(locale)|\(series ? "s" : "m")|\(title.lowercased())|\(year.map(String.init) ?? "")"
    }

    /// Déjà demandé (trouvé ou non) : [cached] répond sans réseau.
    static func known(_ title: String, _ year: Int?, series: Bool) -> Bool { metas.contains(keyOf(title, year, series)) }
    static func cached(_ title: String, _ year: Int?, series: Bool) -> Meta? { metas.value(keyOf(title, year, series)) }

    /// Le film ou la série [title] ([year] si connue) : cherché, puis sa fiche complète. Gardé (même « rien trouvé ») ;
    /// une erreur de réseau lève [Unreachable] et n'est pas gardée.
    static func find(_ title: String, _ year: Int?, series: Bool) async throws -> Meta? {
        guard enabled, title.count >= 2 else { return nil }
        let k = keyOf(title, year, series)
        if let e = metas.entry(k) { return e.v }
        return try await gate.run {
            if let e = metas.entry(k) { return e.v }
            do {
                let kind = series ? "tv" : "movie"
                func search(_ y: Int?) async throws -> [[String: Any]] {
                    let yq = y.map { series ? "&first_air_date_year=\($0)" : "&year=\($0)" } ?? ""
                    return try await get("search/\(kind)?language=\(locale)&query=\(enc(title))\(yq)")["results"] as? [[String: Any]] ?? []
                }
                // Avec l'année d'abord ; sans, si rien (année du fichier parfois fausse d'un an).
                var res = try await search(year)
                if res.isEmpty && year != nil { res = try await search(nil) }
                var meta: Meta?
                if let hit = res.first, let id = hit["id"] as? Int {
                    meta = try await sheet(series: series, id: id, searchPoster: (hit["poster_path"] as? String).flatMap { $0.isEmpty ? nil : $0 })
                }
                metas.set(k, meta)
                return meta
            } catch {
                throw Unreachable()
            }
        }
    }

    /// L'image dans la langue du téléphone, sinon sans texte (fond) ou en anglais, sinon la première.
    private static func pick(_ a: [[String: Any]]?, _ size: String, noTextFirst: Bool = false) -> String? {
        guard let all = a, !all.isEmpty else { return nil }
        func of(_ l: String?) -> [String: Any]? {
            all.first { x in
                let v = (x["iso_639_1"] as? String).flatMap { $0.isEmpty ? nil : $0 }
                return v == l
            }
        }
        let best = (noTextFirst ? of(nil) : nil) ?? of(lang) ?? of("en") ?? all[0]
        return (best["file_path"] as? String).map { img + size + $0 }
    }

    /// Fiche complète du film ou de la série [id].
    private static func sheet(series: Bool, id: Int, searchPoster: String?) async throws -> Meta? {
        let kind = series ? "tv" : "movie"
        let d = try await get("\(kind)/\(id)?language=\(locale)&append_to_response=images,external_ids&include_image_language=\(lang),null,en")
        guard !d.isEmpty else { return nil }
        let images = d["images"] as? [String: Any]
        let date = (d[series ? "first_air_date" : "release_date"] as? String) ?? ""
        let genres = (d["genres"] as? [[String: Any]] ?? []).compactMap { ($0["id"] as? Int).flatMap { genreCodes[$0] } }
        var unique: [String] = []
        for g in genres where !unique.contains(g) { unique.append(g) }
        let posterPath = searchPoster ?? (d["poster_path"] as? String).flatMap { $0.isEmpty ? nil : $0 }
        let poster = posterPath.map { img + "w500" + $0 } ?? pick(images?["posters"] as? [[String: Any]], "w500")
        let backdrop = pick(images?["backdrops"] as? [[String: Any]], "w1280", noTextFirst: true)
            ?? (d["backdrop_path"] as? String).flatMap { $0.isEmpty ? nil : img + "w1280" + $0 }
        let runtime: Int? = series ? (d["episode_run_time"] as? [Int])?.first : (d["runtime"] as? Int).flatMap { $0 > 0 ? $0 : nil }
        let rating = (d["vote_average"] as? Double) ?? (d["vote_average"] as? Int).map(Double.init)
        let imdb = ((d["external_ids"] as? [String: Any])?["imdb_id"] as? String).flatMap { $0.isEmpty ? nil : $0 }
        let overview = (d["overview"] as? String).flatMap { $0.isEmpty ? nil : $0 }
        return Meta(id: id, series: series, title: (d[series ? "name" : "title"] as? String) ?? "", year: Int(date.prefix(4)),
                    poster: poster, backdrop: backdrop, logo: pick(images?["logos"] as? [[String: Any]], "w500"),
                    overview: overview, runtime: runtime, genres: unique,
                    rating: rating.flatMap { $0 > 0 ? $0 : nil }, imdb: imdb,
                    seasons: series ? (d["number_of_seasons"] as? Int) : nil, episodes: series ? (d["number_of_episodes"] as? Int) : nil)
    }

    /// Le film ou la série désigné sans ambiguïté par une fiche « .nfo » (identifiant TMDB ou IMDb) : retenu pour
    /// tous les [names] (titre et année sous lesquels l'appli le cherchera ensuite).
    @discardableResult
    static func pin(tmdbId: Int?, imdb: String?, series: Bool, names: [(String, Int?)]) async -> Meta? {
        guard enabled, tmdbId != nil || imdb != nil else { return nil }
        let mark = "\(locale)|id|\(series ? "s" : "m")|\(tmdbId.map(String.init) ?? imdb ?? "")"
        var meta: Meta?
        if let e = metas.entry(mark) { meta = e.v } else {
            meta = try? await gate.run { () async throws -> Meta? in
                var id = tmdbId
                if id == nil, let imdb {
                    let r = try await get("find/\(imdb)?external_source=imdb_id")[series ? "tv_results" : "movie_results"] as? [[String: Any]]
                    id = r?.first?["id"] as? Int
                }
                let m = try await id.asyncMap { try await sheet(series: series, id: $0, searchPoster: nil) } ?? nil
                metas.set(mark, m)
                return m
            }
        }
        guard let meta else { return nil }
        for (t, y) in names where t.count >= 2 {
            for yy in Set([y, meta.year]) { metas.set(keyOf(t, yy, series), meta) }
        }
        return meta
    }

    /// Titre et image d'un épisode (saison demandée une fois).
    static func episode(tvId: Int, season: Int, episode: Int) async -> Ep? {
        guard enabled else { return nil }
        let k = "\(locale)|\(tvId)|\(season)"
        if let e = seasonsCache.entry(k) { return e.v?[String(episode)] }
        let map: [String: Ep]? = try? await gate.run { () async throws -> [String: Ep] in
            let eps = try await get("tv/\(tvId)/season/\(season)?language=\(locale)")["episodes"] as? [[String: Any]] ?? []
            var m: [String: Ep] = [:]
            for e in eps {
                guard let n = e["episode_number"] as? Int else { continue }
                let name = (e["name"] as? String).flatMap { $0.isEmpty ? nil : $0 }
                let still = (e["still_path"] as? String).flatMap { $0.isEmpty ? nil : img + "w780" + $0 }
                m[String(n)] = Ep(name: name, still: still)
            }
            seasonsCache.set(k, m)
            return m
        }
        return map?[String(episode)]
    }

    /// Classifications d'un film ou d'une série (pays du téléphone, États-Unis) ; nil : TMDB injoignable.
    static func certs(id: Int, series: Bool) async -> Certs? {
        guard enabled else { return nil }
        let k = "\(series ? "s" : "m")|\(id)|\(country)"
        if let e = certsCache.entry(k) { return e.v }
        return try? await gate.run { () async throws -> Certs in
            let all = try await get(series ? "tv/\(id)/content_ratings" : "movie/\(id)/release_dates")["results"] as? [[String: Any]] ?? []
            func of(_ c: String) -> String? {
                guard let r = all.first(where: { ($0["iso_3166_1"] as? String) == c }) else { return nil }
                if series { return (r["rating"] as? String).flatMap { $0.isEmpty ? nil : $0 } }
                return (r["release_dates"] as? [[String: Any]] ?? []).compactMap { $0["certification"] as? String }
                    .first { !$0.trimmingCharacters(in: .whitespaces).isEmpty }
            }
            let c = Certs(here: of(country), us: of("US"))
            certsCache.set(k, c)
            return c
        }
    }
}

extension Optional {
    /// `map` pour une fonction asynchrone.
    func asyncMap<U>(_ f: (Wrapped) async throws -> U) async rethrows -> U? {
        switch self {
        case .some(let w): return try await f(w)
        case .none: return nil
        }
    }
}
