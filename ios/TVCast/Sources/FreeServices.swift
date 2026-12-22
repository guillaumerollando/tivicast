import Foundation
import TVCastKit

/// Services gratuits et légaux (Arte, Plex…), port de `data/FreeServices.kt` : leur catalogue du moment vient de TMDB
/// (données JustWatch, à citer), sans liste à tenir à jour. TMDB ne donne pas l'adresse du film chez le service : on
/// ouvre sa page, ou la recherche du service sur ce titre, dans le navigateur de l'appli.
/// N'y mettre qu'un service essayé jusqu'à la télé : sans compte, et dont la vidéo n'est pas protégée.
enum FreeServices {
    enum Service: String, CaseIterable, Identifiable {
        case arte, plex, ard, zdf
        var id: String { rawValue }

        var name: String {
            switch self { case .arte: "Arte"; case .plex: "Plex"; case .ard: "ARD Mediathek"; case .zdf: "ZDF" }
        }
        /// Numéro du service chez TMDB.
        var tmdb: Int {
            switch self { case .arte: 234; case .plex: 538; case .ard: 219; case .zdf: 537 }
        }
        var site: String {
            switch self { case .arte: "arte.tv"; case .plex: "plex.tv"; case .ard: "ardmediathek.de"; case .zdf: "zdf.de" }
        }
        /// Payé par la pub : sans elle, il refuse de lire (Plex). Les pubs de tous les services sont laissées par défaut
        /// (décision du 22/12 : Arte compris) ; « Bloquer les pubs sur ce site », dans le navigateur, les retire.
        var ads: Bool { self == .plex }
        var countries: Set<String> {
            switch self {
            case .arte: ["FR", "DE", "AT", "CH", "BE", "LU", "MC", "ES", "IT", "PL", "GB"]
            case .plex: ["FR", "BE", "CH", "LU", "MC", "DE", "AT", "ES", "IT", "PT", "NL", "GB", "IE", "US", "CA", "MX",
                         "BR", "AR", "CL", "CO", "PE", "AU", "NZ", "PL", "CZ", "SK", "HU", "RO", "SE", "NO", "DK", "FI", "GR", "JP"]
            case .ard: ["DE"]
            case .zdf: ["DE", "AT", "CH"]
            }
        }
        /// Le premier pays du téléphone où ce service existe.
        var region: String? { Starters.countryList.first { countries.contains($0) } }
    }

    /// Un film ou une série du catalogue.
    struct Title: Sendable {
        let id: Int
        let name: String
        let year: Int?
        let series: Bool
        /// Son titre anglais : les adresses des sites s'écrivent avec.
        func english() async -> String? {
            let r = try? await Tmdb.raw("\(series ? "tv" : "movie")/\(id)?language=en-US")
            return (r?[series ? "name" : "title"] as? String).flatMap { $0.isEmpty ? nil : $0 }
        }
    }

    /// Les services proposés ici : ceux du pays, et seulement si TMDB est là pour dire leur catalogue.
    static var available: [Service] { Tmdb.enabled ? Service.allCases.filter { $0.region != nil } : [] }

    /// Le service ajouté aux sources dont [host] est le site (ses pubs y sont laissées par défaut), s'il y en a un.
    @MainActor static func added(_ host: String?) -> Service? {
        guard let host else { return nil }
        return Library.shared.serviceList.first { host == $0.site || host.hasSuffix("." + $0.site) }
    }

    // MARK: Où chaque titre est gratuit

    private static let cache = DiskCache<[Int]>("free-services", max: 3000)
    private static func key(_ id: Int, _ series: Bool, _ region: String) -> String { "\(series ? "s" : "m")|\(id)|\(region)" }

    private static func freeOn(_ id: Int, _ series: Bool, _ region: String) async -> [Int] {
        let k = key(id, series, region)
        if let e = cache.entry(k), Date().timeIntervalSince1970 - e.t < 24 * 3600 { return e.v ?? [] }
        guard let r = try? await Tmdb.raw("\(series ? "tv" : "movie")/\(id)/watch/providers") else { return [] }
        let free = FreeTitles.freeProviders((r["results"] as? [String: Any])?[region] as? [String: Any])
        cache.set(k, free)
        return free
    }

    /// Un titre rendu par TMDB, réduit à ce qui sert (et qui passe d'une tâche à l'autre, et se garde sur le disque).
    /// [genres] : codes des genres TMDB (« Comedy », « Sci-Fi »…) ; [services] : où il est gratuit.
    struct Entry: Codable, Sendable {
        let id: Int
        let name: String
        let year: Int?
        let series: Bool
        let poster: String?
        var genres: [String] = []
        var services: [String] = []
        var title: Title { Title(id: id, name: name, year: year, series: series) }
    }
    private static func found(_ t: [String: Any], series: Bool) -> Entry? {
        guard let id = t["id"] as? Int, let name = t[series ? "name" : "title"] as? String, !name.isEmpty,
              !OpenSources.isUnsafe(name) else { return nil }
        let year = Int(((t[series ? "first_air_date" : "release_date"] as? String) ?? "").prefix(4))
        let poster = (t["poster_path"] as? String).flatMap { $0.hasPrefix("/") ? "https://image.tmdb.org/t/p/w342" + $0 : nil }
        var genres: [String] = []
        for g in (t["genre_ids"] as? [Int] ?? []).compactMap({ Tmdb.genreCodes[$0] }) where !genres.contains(g) { genres.append(g) }
        return Entry(id: id, name: name, year: year, series: series, poster: poster, genres: genres)
    }

    /// Les titres gratuits chez un des services ajoutés, avec les endroits où les voir (dans l'ordre reçu).
    private static func free(_ found: [Entry], on: [Service]) async -> [Entry] {
        let at: [Int: [Service]] = await withTaskGroup(of: (Int, [Service]).self) { group in
            for (i, f) in found.enumerated() {
                group.addTask {
                    var ok: [Service] = []
                    for s in on {
                        guard let r = s.region else { continue }
                        if await freeOn(f.id, f.series, r).contains(s.tmdb) { ok.append(s) }
                    }
                    return (i, ok)
                }
            }
            var out: [Int: [Service]] = [:]
            for await (i, ok) in group { out[i] = ok }
            return out
        }
        return found.enumerated().compactMap { i, f in
            guard let services = at[i], !services.isEmpty else { return nil }
            var e = f
            e.services = services.map(\.rawValue)
            return e
        }
    }

    /// La carte d'un titre : un toucher ouvre sa page chez le service (ou fait choisir le service).
    static func hit(_ e: Entry) -> OpenSources.Hit {
        let t = e.title
        let services = e.services.compactMap(Service.init(rawValue:))
        return OpenSources.Hit(id: "fs:\(t.series ? "s" : "m")\(t.id)", title: t.name, image: e.poster,
                               sub: services.map(\.name).joined(separator: " · "), wide: false, caption: e.poster == nil,
                               places: services.map { s in OpenSources.Place(service: s) { await page(t, s) } },
                               genres: e.genres, series: t.series) { nil }
    }

    /// Films et séries dont le titre contient [query], gratuits chez un des services [on].
    static func search(_ query: String, on: [Service]) async -> [OpenSources.Hit] {
        guard !on.isEmpty, Tmdb.enabled else { return [] }
        let r = try? await Tmdb.raw("search/multi?include_adult=false&language=\(Tmdb.locale)&query=\(OpenSources.enc(query))")
        let list = (r?["results"] as? [[String: Any]] ?? []).compactMap { t -> Entry? in
            guard let kind = t["media_type"] as? String, kind == "movie" || kind == "tv" else { return nil }
            return found(t, series: kind == "tv")
        }
        return await free(list, on: on).map(hit)
    }

    // MARK: Catalogue (tuiles de l'accueil et de Rechercher)

    /// Catalogues déjà faits, gardés 24 h sur le téléphone : l'accueil ne refait pas des centaines de demandes à TMDB.
    private static let catalogs = DiskCache<[Entry]>("free-services-catalog", max: 40)
    private static func catalogKey(_ s: Service, _ on: [Service]) -> String {
        "\(s.rawValue)|\(s.region ?? "")|\(Tmdb.locale)|" + on.map(\.rawValue).joined(separator: "+")
    }

    /// Le catalogue d'un service : ses films gratuits les plus connus (une centaine) et ses séries (une cinquantaine),
    /// avec leurs genres. Les titres présents ailleurs gardent tous les endroits où les voir ([on] : services ajoutés).
    static func catalog(_ s: Service, on: [Service]) async -> [Entry] {
        guard let region = s.region, Tmdb.enabled else { return [] }
        let k = catalogKey(s, on)
        if let e = catalogs.entry(k), let v = e.v, !v.isEmpty, Date().timeIntervalSince1970 - e.t < 24 * 3600 { return v }
        func list(_ kind: String, _ want: Int, _ pages: Int) async -> [Entry] {
            var out: [Entry] = []
            for page in 1...pages {
                guard let r = try? await Tmdb.raw("discover/\(kind)?language=\(Tmdb.locale)&watch_region=\(region)&with_watch_providers=\(s.tmdb)"
                    + "&with_watch_monetization_types=free%7Cads&sort_by=popularity.desc&include_adult=false&page=\(page)") else { break }
                let l = (r["results"] as? [[String: Any]] ?? []).compactMap { found($0, series: kind == "tv") }.filter { $0.poster != nil }
                // Une recherche « ce service + gratuit » ne lie pas les deux : seul le détail du titre le dit.
                out += await free(l, on: on).filter { $0.services.contains(s.rawValue) }
                if out.count >= want || page >= (r["total_pages"] as? Int ?? 1) { break }
            }
            return Array(out.prefix(want))
        }
        async let films = list("movie", 100, 8)
        async let series = list("tv", 50, 5)
        let all = await films + series
        // Rien reçu (hors ligne) : l'ancien catalogue sert encore, et on redemandera.
        if all.isEmpty { return catalogs.value(k) ?? [] }
        catalogs.set(k, all)
        return all
    }

    /// Un film n'est plus gratuit chez [s] : il sort des catalogues gardés.
    private static func drop(_ t: Title, _ s: Service) {
        for k in catalogs.keys() where k.hasPrefix(s.rawValue + "|") {
            if let v = catalogs.value(k) { catalogs.set(k, v.filter { !($0.id == t.id && $0.series == t.series) }) }
        }
    }

    // MARK: Adresses

    /// L'adresse à ouvrir, cherchée au toucher ; nil : plus gratuit (retiré jusqu'à la prochaine mise à jour).
    private static func page(_ t: Title, _ s: Service) async -> String? {
        switch s {
        case .arte: return await artePage(t)
        case .ard: return "https://www.ardmediathek.de/suche/" + OpenSources.enc(t.name)
        case .zdf: return "https://www.zdf.de/suche?q=" + OpenSources.enc(t.name)
        case .plex:
            if let u = await plexPage(t) { return u }
            if let r = s.region {
                let k = key(t.id, t.series, r)
                cache.set(k, (cache.value(k) ?? []).filter { $0 != s.tmdb })
            }
            drop(t, s)
            await MainActor.run { HomeCatalog.shared.forget("fs:\(t.series ? "s" : "m")\(t.id)") }
            return nil
        }
    }

    private static var language: String { Locale.current.language.languageCode?.identifier ?? "en" }

    private static func artePage(_ t: Title) async -> String {
        let l = ["fr", "de", "en", "es", "it", "pl"].contains(language) ? language : "en"
        return "https://www.arte.tv/\(l)/search/?q=" + OpenSources.enc(FreeTitles.shortName(t.name, english: await t.english()))
    }

    /// La page du film chez Plex (« /movie/rashomon-1950 »), sinon sa recherche ; nil si Plex ne le montre plus
    /// gratuitement. Plex refuse les demandes en rafale : vérifié seulement au toucher, jamais en série.
    private static func plexPage(_ t: Title) async -> String? {
        var lang = ["fr", "de", "es", "it", "pt", "nl"].contains(language) ? "/\(language)" : ""
        if language == "pt", Locale.current.region?.identifier == "BR" { lang = "/pt-br" }
        let name = await t.english() ?? t.name
        let path = "/\(t.series ? "show" : "movie")/\(FreeTitles.slug(name))"
        // Avec l'année d'abord : sans elle, un autre film du même titre peut répondre.
        for p in [t.year.map { "\(path)-\($0)" }, path].compactMap({ $0 }) {
            // En anglais : c'est ce titre-là qui dit « Free on Plex ».
            guard let r = try? await Http.request("https://watch.plex.tv\(p)", headers: ["Accept-Language": "en"], timeout: 12) else {
                return "https://watch.plex.tv\(lang)\(p)"
            }
            if r.code == 404 { continue }
            if r.code >= 400 { return "https://watch.plex.tv\(lang)\(p)" }
            let title = FreeTitles.htmlTitle(r.text)
            if t.year.map({ title.contains("(\($0))") }) ?? true {
                return FreeTitles.freeOnPlex(title) ? "https://watch.plex.tv\(lang)\(p)" : nil
            }
        }
        return "https://watch.plex.tv\(lang)/search?q=" + OpenSources.enc(name)
    }
}
