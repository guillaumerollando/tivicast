import Foundation
import SwiftUI

/// La vidéothèque de l'accueil (`lan/Videotheque.kt`) : les dossiers du réseau choisis (« Afficher sur l'accueil »)
/// sont inventoriés en arrière-plan, et leurs films et séries remontent sur l'accueil en rangées d'affiches.
/// L'inventaire est gardé sur le téléphone (l'accueil s'affiche tout de suite, même NAS éteint) ; on ne cherche
/// l'affiche que des vidéos nouvelles. Pas d'extraits, de bandes-annonces ni de dossiers techniques des NAS.
@MainActor
final class Videotheque: ObservableObject {
    static let shared = Videotheque()

    /// Un dossier qui alimente l'accueil ([on] : interrupteur dans Sources, sans l'oublier).
    struct Root: Codable, Hashable, Identifiable {
        var kind: LanDevice.Kind
        var host: String
        var port: Int
        var deviceName: String
        var ref: String
        var title: String
        var share: String?
        var location: String?
        var on = true
        var key: String { "\(kind.rawValue):\(host):\(port):\(ref)" }
        var id: String { key }
        func device() -> LanDevice { LanDevice(kind: kind, name: deviceName, host: host, port: port, location: location, share: share) }
    }

    /// Une vidéo inventoriée. [series] : nom de la série (épisode) ; [known] : reconnue (affiche…).
    struct Item: Codable, Hashable, Identifiable {
        var url: String
        var ref: String
        var name: String
        var root: String
        var mime: String?
        /// Date de modification (secondes depuis 1970).
        var date: Double?
        var series: String?
        var seriesRef: String?
        var seriesTitle: String?
        var title: String
        var year: Int?
        var poster: String?
        var backdrop: String?
        var logo: String?
        var genres: [String] = []
        var rating: Double?
        var known = false
        var imdb: String?
        /// Langue (et source) dans laquelle [title] a été traduit.
        var lang: String?
        /// Durée (s), quand le serveur la donne.
        var dur: Double?
        /// Ce que le propriétaire a rangé à côté (adresses smb://) : fiche « .nfo », affiche, fond, logo.
        var nfo: String?
        var lp: String?
        var lb: String?
        var ll: String?
        /// Âge conseillé (demandé seulement s'il y a un profil enfant) ; -1 : demandé, inconnu.
        var age: Int?
        var tmdb: Int?
        var id: String { url }
        var local: [String?] { [nfo, lp, lb, ll] }
    }

    @Published private(set) var roots: [Root] = []
    @Published private(set) var items: [Item] = []
    @Published private(set) var scanning = false

    private let d = UserDefaults.standard
    private let file: URL = {
        let dir = (FileManager.default.urls(for: .applicationSupportDirectory, in: .userDomainMask).first
                   ?? FileManager.default.temporaryDirectory).appendingPathComponent("lan", isDirectory: true)
        try? FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
        return dir.appendingPathComponent("videotheque.json")
    }()
    /// Ce qu'on a déjà demandé à l'annuaire (même sans réponse) : on ne redemande pas à chaque inventaire.
    private var asked = Set<String>()

    init() {
        roots = (d.data(forKey: "vt_roots").flatMap { try? JSONDecoder().decode([Root].self, from: $0) }) ?? []
        if let data = try? Data(contentsOf: file), let v = try? JSONDecoder().decode([Item].self, from: data) {
            items = v
            for i in v where i.known || i.poster != nil { asked.insert(i.url) }
        }
        // Titres pas encore traduits dans la langue du téléphone (langue changée) : tout de suite.
        if items.contains(where: { $0.lang != Tmdb.tag }) {
            Task { await self.enrichNow() }
        }
    }

    // MARK: Dossiers choisis

    func isRoot(_ d: LanDevice, _ ref: String?) -> Bool {
        roots.contains { $0.key == "\(d.kind.rawValue):\(d.host):\(d.port):\(ref ?? "")" }
    }

    /// Ajoute ce dossier à l'accueil (ou le retire), puis met l'inventaire à jour.
    func toggle(_ dev: LanDevice, ref: String?, title: String) {
        let r = Root(kind: dev.kind, host: dev.host, port: dev.port, deviceName: dev.name, ref: ref ?? "", title: title,
                     share: dev.share, location: dev.location)
        if roots.contains(where: { $0.key == r.key }) {
            remove(r.key)
        } else {
            saveRoots(roots + [r])
            refresh(force: true)
        }
    }

    /// Interrupteur de Sources : un dossier éteint ne nourrit plus l'accueil, mais reste dans la liste.
    func setOn(_ key: String, _ on: Bool) {
        saveRoots(roots.map { r in var x = r; if x.key == key { x.on = on }; return x })
        if on { refresh(force: true) }
    }

    func remove(_ key: String) {
        saveRoots(roots.filter { $0.key != key })
        items = items.filter { $0.root != key }
        writeItems()
    }

    private func saveRoots(_ next: [Root]) {
        roots = next
        if let data = try? JSONEncoder().encode(next) { d.set(data, forKey: "vt_roots") }
    }

    /// Ce que montre l'accueil : les vidéos des dossiers allumés, de l'âge du profil choisi.
    func visible() -> [Item] {
        let on = Set(roots.filter(\.on).map(\.key))
        let profiles = Profiles.shared
        return items.filter { on.contains($0.root) && profiles.allows($0.age) }
    }

    func count(_ root: Root) -> Int { items.filter { $0.root == root.key }.count }

    // MARK: Inventaire

    /// Met l'inventaire à jour : au plus toutes les 6 heures, sauf [force] (dossier ajouté, « Actualiser »).
    func refresh(force: Bool = false) {
        guard !scanning else { return }
        let active = roots.filter(\.on)
        guard !active.isEmpty else { return }
        // Un dossier dont on n'a rien (jamais lu jusqu'au bout, inventaire perdu) n'attend pas les 6 heures.
        let missing = active.contains { r in !items.contains { $0.root == r.key } }
        if !force && !missing && Date().timeIntervalSince1970 - d.double(forKey: "vt_scanned_at") < 6 * 3600 { return }
        scanning = true
        Task {
            let old = Dictionary(items.map { ($0.url, $0) }, uniquingKeysWith: { a, _ in a })
            var reached = false
            var next = items.filter { i in !active.contains { $0.key == i.root } && roots.contains { $0.key == i.root } }
            for root in active {
                guard let found = try? await Self.walk(root) else {
                    // Appareil éteint ou hors de la maison : on garde ce qu'on savait de lui.
                    next += items.filter { $0.root == root.key }
                    continue
                }
                reached = true
                next += found.map { f in
                    guard var o = old[f.url] else { return f }
                    o.date = f.date
                    o.dur = f.dur ?? o.dur
                    // Fiche ou image posée (ou retirée) depuis : à refaire.
                    if o.local != f.local { o.nfo = f.nfo; o.lp = f.lp; o.lb = f.lb; o.ll = f.ll; o.lang = nil }
                    return o
                }
            }
            items = next
            // Gardé dès maintenant : quitter l'appli pendant la recherche des affiches ne perd pas l'inventaire.
            writeItems()
            await enrich()
            writeItems()
            await ensureAges()
            // Aucun appareil joignable : ce n'est pas un inventaire, on réessaiera à la prochaine ouverture.
            if reached { d.set(Date().timeIntervalSince1970, forKey: "vt_scanned_at") }
            scanning = false
        }
    }

    private func enrichNow() async {
        guard !scanning else { return }
        scanning = true
        await enrich()
        writeItems()
        scanning = false
        await ensureAges()
    }

    /// Dossier technique d'un NAS (corbeille, @eaDir, miniatures…) : ni parcouru ni montré.
    nonisolated static func technicalFolder(_ name: String) -> Bool { skipDir.test(name) }
    private nonisolated static let skipDir = LanRx("^(\\.|@|#|\\$)|recycle|corbeille|snapshot|lost\\+found|system volume information|\\bthumbs?\\b|\\bextras?\\b|featurettes?|behind the scenes|bonus", [.caseInsensitive])
    private nonisolated static let notFilm = LanRx("\\bsample\\b|trailer|bande[ ._-]?annonce|teaser|featurette|making[ ._-]?of", [.caseInsensitive])
    private nonisolated static let seasonDir = LanRx("^(season|saison|staffel|temporada|stagione|seizoen|s)\\s*\\d{1,2}\\b|^specials?$", [.caseInsensitive])

    /// Les vidéos d'un dossier et de ses sous-dossiers (sans leurs affiches : [enrich] s'en charge).
    nonisolated static func walk(_ root: Root) async throws -> [Item] {
        var dev = root.device()
        if dev.kind == .mediaServer { dev = LanDevice.of(try await LanDlna.resolve(dev)) }
        let share = dev.kind == .share
        var out: [Item] = []
        // (dossier, chaîne de ses parents : nom et référence), en largeur, jusqu'à 12 niveaux.
        var queue: [(String, [(String, String)])] = [(root.ref, [(root.title, root.ref)])]
        var listed = 0
        var side: [String: [String: String]] = [:]
        while !queue.isEmpty && out.count < 30_000 && listed < 20_000 {
            let (ref, parents) = queue.removeFirst()
            let entries: [LanFile]
            do {
                if dev.kind == .mediaServer { entries = try await LanDlna.browse(dev, ref.isEmpty ? "0" : ref) }
                else if ref.isEmpty { entries = try await LanSmb.shares(dev) }
                else { entries = try await LanSmb.list(dev, ref, sidecars: true) }
            } catch {
                if listed == 0 { throw error }
                entries = []
            }
            listed += 1
            var here: [String: String] = [:]
            if share {
                for e in entries where !e.folder && (e.kind == .photo || e.name.lowercased().hasSuffix(".nfo")) {
                    here[e.name.lowercased()] = LanSmb.url(dev, ref: e.ref)
                }
            }
            side[ref] = here
            // Un dossier qui ne contient qu'un film : ses « poster.jpg », « movie.nfo »… sont à lui.
            let alone = entries.filter { !$0.folder && $0.kind == .video && !notFilm.test($0.name) }.count == 1
            for e in entries {
                if e.folder {
                    if parents.count < 12 && !skipDir.test(e.name) { queue.append((e.ref, parents + [(e.name, e.ref)])) }
                    continue
                }
                if e.kind != .video || notFilm.test(e.name) { continue }
                // Assez gros (100 Mo) ou assez long (15 min) pour être un film ou un épisode, quand on le sait.
                if let s = e.size, s > 0 && s < 100 * 1024 * 1024 { continue }
                if let du = e.duration, du >= 1 && du <= 900 { continue }
                let p = Catalog.parse(e.name)
                // Un épisode : sa série est le dossier qui le contient (ou celui au-dessus d'un dossier « Saison 2 »).
                var seriesDir: (String, String)?
                if p.isEpisode, let parent = parents.last {
                    seriesDir = seasonDir.test(parent.0) && parents.count >= 2 ? parents[parents.count - 2] : parent
                }
                let url = share ? LanSmb.url(dev, ref: e.ref) : e.ref
                let base = e.base
                let own = p.isEpisode ? (seriesDir.flatMap { side[$0.1] } ?? [:]) : here
                func art(_ names: String...) -> String? {
                    for n in names {
                        if !p.isEpisode, let x = ["jpg", "png", "webp"].lazy.compactMap({ own["\(base)-\(n).\($0)"] }).first { return x }
                        if p.isEpisode || alone, let x = ["jpg", "png", "webp"].lazy.compactMap({ own["\(n).\($0)"] }).first { return x }
                    }
                    return nil
                }
                let nfo = p.isEpisode ? own["tvshow.nfo"] : (here["\(base).nfo"] ?? (alone ? here["movie.nfo"] : nil))
                out.append(Item(url: url, ref: e.ref, name: e.name, root: root.key, mime: e.mime, date: e.date?.timeIntervalSince1970,
                                series: p.isEpisode ? p.title.lowercased() : nil, seriesRef: seriesDir?.1,
                                seriesTitle: seriesDir?.0 ?? (p.isEpisode ? p.title : nil),
                                title: p.title, year: p.year, dur: e.duration, nfo: nfo, lp: art("poster", "folder", "cover") ?? Demo.poster(e.name),
                                lb: art("fanart", "backdrop", "landscape"), ll: art("clearlogo", "logo")))
            }
        }
        return out
    }

    /// Affiches, titres et genres de ce qui n'est pas encore reconnu (ou pas dans la langue du téléphone), par lots de 4.
    private func enrich() async {
        let tag = Tmdb.tag
        func todo(_ i: Item) -> Bool { i.lang != tag || (!i.known && !asked.contains(i.url)) }
        let movies = items.filter { $0.series == nil && todo($0) }
        var shows: [String: [Item]] = [:]
        for i in items where i.series != nil && todo(i) { shows[i.root + "|" + i.series!, default: []].append(i) }
        var patch: [String: Item] = [:]
        func publish() {
            guard !patch.isEmpty else { return }
            items = items.map { patch[$0.url] ?? $0 }
            patch = [:]
        }
        var done = 0
        for start in stride(from: 0, to: movies.count, by: 4) {
            let batch = Array(movies[start..<min(start + 4, movies.count)])
            batch.forEach { asked.insert($0.url) }
            let got = await withTaskGroup(of: (Int, Item?).self, returning: [Int: Item].self) { g in
                for (n, i) in batch.enumerated() { g.addTask { (n, await Self.movie(i, tag: tag)) } }
                var r: [Int: Item] = [:]
                for await (n, x) in g { if let x { r[n] = x } }
                return r
            }
            for (_, x) in got { patch[x.url] = x; done += 1 }
            if done % 24 < 4 { publish() }
        }
        let groups = Array(shows.values)
        for start in stride(from: 0, to: groups.count, by: 4) {
            let batch = Array(groups[start..<min(start + 4, groups.count)])
            batch.flatMap { $0 }.forEach { asked.insert($0.url) }
            let got = await withTaskGroup(of: [Item]?.self, returning: [[Item]].self) { g in
                for eps in batch { g.addTask { await Self.show(eps, tag: tag) } }
                var r: [[Item]] = []
                for await x in g { if let x { r.append(x) } }
                return r
            }
            for eps in got { for e in eps { patch[e.url] = e } }
            publish()
        }
        publish()
    }

    /// Un film : sa fiche ; nil : rien de neuf (on garde ce qu'on savait).
    private nonisolated static func movie(_ i: Item, tag: String) async -> Item? {
        // Fiche « .nfo » : le bon film (identifiant), cherché sous son titre et son année plutôt que le nom du fichier.
        let nfo = await i.nfo.asyncMap { await Nfo.read($0) } ?? nil
        var name = i.name
        if let t = nfo?.title { name = nfo?.year.map { "\(t) (\($0))" } ?? t }
        if let nfo, nfo.hasId {
            let p = Catalog.parse(i.name), q = Catalog.parse(name)
            await Tmdb.pin(tmdbId: nfo.tmdb, imdb: nfo.imdb, series: false, names: [(p.title, p.year), (p.title, nfo.year), (q.title, q.year)])
        }
        let info = await Catalog.info(name, asSeries: false)
        // Rien obtenu (réseau coupé) pour un film déjà reconnu : on garde ce qu'on savait.
        if info.poster == nil && i.known && i.lp == nil { return nil }
        var x = i
        x.title = nfo?.title ?? info.title
        x.year = nfo?.year ?? info.year
        x.poster = i.lp ?? info.poster
        x.backdrop = i.lb ?? info.backdrop
        x.logo = i.ll ?? info.logo
        x.genres = info.genres
        x.rating = info.rating
        x.known = info.poster != nil || i.lp != nil || !Catalog.online
        x.imdb = info.imdb ?? nfo?.imdb
        x.tmdb = nfo?.tmdb ?? info.tmdb ?? i.tmdb
        // Pas trouvé (ou réseau coupé) : sans marque, il sera réessayé.
        x.lang = info.poster != nil ? tag : nil
        return x
    }

    /// Une série (tous ses épisodes) : une seule demande, d'après le nom de son dossier.
    private nonisolated static func show(_ eps: [Item], tag: String) async -> [Item]? {
        guard let f = eps.first else { return nil }
        let nfo = await f.nfo.asyncMap { await Nfo.read($0) } ?? nil
        let folder = f.seriesTitle ?? f.title
        var name = folder
        if let t = nfo?.title { name = nfo?.year.map { "\(t) (\($0))" } ?? t }
        if let nfo, nfo.hasId {
            var names: [(String, Int?)] = []
            for n in [folder, name] + Array(Set(eps.map(\.name))).prefix(50) {
                let p = Catalog.parse(n)
                names.append((p.title, p.year))
            }
            await Tmdb.pin(tmdbId: nfo.tmdb, imdb: nfo.imdb, series: true, names: names)
        }
        let info = await Catalog.series(name)
        if info == nil && f.known && f.lp == nil { return nil }
        return eps.map { e in
            var x = e
            x.seriesTitle = nfo?.title ?? info?.title ?? folder
            x.poster = e.lp ?? info?.poster
            x.backdrop = e.lb ?? info?.backdrop
            x.logo = e.ll ?? info?.logo
            x.known = info?.poster != nil || e.lp != nil || !Catalog.online
            x.imdb = info?.imdb ?? nfo?.imdb
            x.lang = info?.poster != nil ? tag : nil
            x.tmdb = nfo?.tmdb ?? info?.tmdb ?? e.tmdb
            return x
        }
    }

    /// L'âge conseillé de chaque film et série reconnus, pour les profils enfants (rien n'est demandé sans profil enfant).
    func ensureAges() async {
        guard Tmdb.enabled, Profiles.shared.all.contains(where: \.kid) else { return }
        let todo = items.filter { $0.age == nil && $0.known }
        guard !todo.isEmpty else { return }
        var groups: [String: [Item]] = [:]
        for i in todo { groups[i.series.map { i.root + "|" + $0 } ?? i.url, default: []].append(i) }
        var ages: [String: Int] = [:]
        for (_, g) in groups {
            guard let f = g.first else { continue }
            let series = f.series != nil
            let p = Catalog.parse(f.name)
            var meta: Tmdb.Meta?
            if let imdb = f.imdb { meta = await Tmdb.pin(tmdbId: nil, imdb: imdb, series: series, names: []) }
            if meta == nil, let id = f.tmdb {
                meta = await Tmdb.pin(tmdbId: id, imdb: nil, series: series, names: [])
            }
            if meta == nil { meta = (try? await Tmdb.find(p.title, series ? nil : f.year ?? p.year, series: series)) ?? nil }
            // Pas trouvé ou réseau coupé : on réessaiera (et en attendant, caché au profil enfant).
            guard let m = meta, let c = await Tmdb.certs(id: m.id, series: series) else { continue }
            // Le plus strict des deux (la classification française met presque tout en « tous publics »).
            let age = [Profiles.ageOf(c.here), Profiles.ageOf(c.us)].compactMap { $0 }.max() ?? -1
            for i in g { ages[i.url] = age }
        }
        items = items.map { i in var x = i; if let a = ages[i.url] { x.age = a }; return x }
        writeItems()
    }

    /// Un profil enfant vient d'être ajouté : les âges, en arrière-plan.
    func refreshAges() { Task { await ensureAges() } }

    private static let writer = DispatchQueue(label: "videotheque.write", qos: .utility)

    private func writeItems() {
        let list = items
        let f = file
        // Une file à elle : deux écritures rapprochées restent dans l'ordre.
        Self.writer.async {
            do { try JSONEncoder().encode(list).write(to: f, options: .atomic) }
            catch { NSLog("vidéothèque non enregistrée : \(error)") }
        }
    }

    // MARK: Rangées de l'accueil

    /// Une tuile : un film (lu d'un appui) ou une série (ses épisodes).
    struct Tile: Hashable, Identifiable {
        var key: String
        var title: String
        var poster: String?
        var rating: Double?
        var date: Double
        var movie: Item?
        var episodes: [Item]?
        var id: String { key }
        var isSeries: Bool { episodes != nil }
        var first: Item? { movie ?? episodes?.first }
    }

    enum RowKind: String { case recent, movies, series, genre, random, other }
    struct Row: Identifiable {
        var kind: RowKind
        var tiles: [Tile]
        var genre: String?
        var id: String { kind.rawValue + (genre ?? "") }
        var title: String {
            switch kind {
            case .recent: return tr("home_lib_recent")
            case .movies: return tr("fav_icon_movie")
            case .series: return tr("fav_icon_series")
            case .genre: return LanText.genre(genre ?? "")
            case .random: return tr("lan_random")
            case .other: return tr("home_lib_other")
            }
        }
    }

    /// Les films (une tuile chacun) et les séries (une tuile pour tous leurs épisodes).
    private func tiles(_ items: [Item]) -> (movies: [Tile], shows: [Tile]) {
        // Un même film en plusieurs fichiers : une seule tuile, le fichier le plus récent.
        var byFilm: [String: Item] = [:]
        for i in items where i.series == nil {
            let k = i.imdb ?? i.url
            if let o = byFilm[k], (o.date ?? 0) >= (i.date ?? 0) { continue }
            byFilm[k] = i
        }
        let movies = byFilm.values.map { Tile(key: $0.url, title: $0.title, poster: $0.poster, rating: $0.rating, date: $0.date ?? 0, movie: $0, episodes: nil) }
        var bySeries: [String: [Item]] = [:]
        for i in items { if let s = i.series { bySeries[i.root + "|" + s, default: []].append(i) } }
        let shows = bySeries.map { k, eps in
            Tile(key: k, title: eps[0].seriesTitle ?? eps[0].title, poster: eps[0].poster, rating: nil,
                 date: eps.map { $0.date ?? 0 }.max() ?? 0, movie: nil, episodes: eps)
        }
        return (movies, shows)
    }

    private static func byTitle(_ a: Tile, _ b: Tile) -> Bool { a.title.localizedStandardCompare(b.title) == .orderedAscending }

    /// Recherche dans la vidéothèque (instantanée, sans réseau) : titre du film ou de la série, ou nom du fichier.
    func search(_ query: String) -> [Tile] {
        let q = LanText.fold(query.trimmingCharacters(in: .whitespaces))
        guard q.count >= 2 else { return [] }
        let t = tiles(visible())
        func hit(_ x: Tile) -> Bool { LanText.fold(x.title).contains(q) || (x.movie.map { LanText.fold($0.name).contains(q) } ?? false) }
        return (t.movies.filter(hit) + t.shows.filter(hit)).sorted { a, b in
            let sa = LanText.fold(a.title).hasPrefix(q), sb = LanText.fold(b.title).hasPrefix(q)
            if sa != sb { return sa }
            return a.title < b.title
        }
    }

    /// Toute la vidéothèque (films et séries), par titre.
    func browse() -> [Tile] {
        let t = tiles(visible())
        return (t.movies + t.shows).sorted(by: Self.byTitle)
    }

    func seen(_ t: Tile, _ watched: [String: LanStore.Watch]) -> Bool {
        if let m = t.movie { return watched[m.url]?.finished == true }
        return (t.episodes ?? []).allSatisfy { watched[$0.url]?.finished == true }
    }

    /// Les rangées, comme Netflix : ajoutés récemment (sans le déjà vu), films, séries, les trois genres les plus fournis
    /// (6 titres au moins), au hasard (change chaque jour), puis les vidéos non reconnues.
    func homeRows(_ watched: [String: LanStore.Watch]) -> [Row] {
        let items = visible()
        guard !items.isEmpty else { return [] }
        let (movies, shows) = tiles(items)
        func known(_ t: Tile) -> Bool { t.first?.known == true }
        let k = (movies + shows).filter(known)
        var out: [Row] = []
        let recent = Array(k.filter { !seen($0, watched) }.sorted { $0.date > $1.date }.prefix(30))
        if !recent.isEmpty { out.append(Row(kind: .recent, tiles: recent)) }
        let km = movies.filter(known).sorted(by: Self.byTitle)
        if !km.isEmpty { out.append(Row(kind: .movies, tiles: km)) }
        let ks = shows.filter(known).sorted(by: Self.byTitle)
        if !ks.isEmpty { out.append(Row(kind: .series, tiles: ks)) }
        var counts: [String: Int] = [:]
        for t in km { for g in t.movie?.genres ?? [] { counts[g, default: 0] += 1 } }
        let genres = counts.filter { $0.value >= 6 }.sorted { $0.value > $1.value }.prefix(3).map { $0.key }
        for g in genres {
            out.append(Row(kind: .genre, tiles: km.filter { $0.movie?.genres.contains(g) == true }.sorted { $0.date > $1.date }, genre: g))
        }
        if k.count >= 8 {
            var rng = SeededRandom(seed: UInt64(Date().timeIntervalSince1970 / 86_400))
            out.append(Row(kind: .random, tiles: Array(k.shuffled(using: &rng).prefix(30))))
        }
        let other = (movies + shows).filter { !known($0) }.sorted { $0.date > $1.date }
        if !other.isEmpty { out.append(Row(kind: .other, tiles: other)) }
        return out
    }

    /// De quoi lire un film de la vidéothèque (reprise où on en était), et l'appareil qui le sert.
    func play(_ i: Item) -> (LanMedia, LanDevice)? {
        guard let root = roots.first(where: { $0.key == i.root }) else { return nil }
        let m = LanMedia(url: i.url, title: i.title, mime: i.mime ?? Lan.mimeOf(i.name), fileName: i.name,
                         poster: i.poster, backdrop: i.backdrop, logo: i.logo, startSec: LanStore.shared.resumeAt(i.url))
        return (m, root.device())
    }

    // MARK: Séries

    /// Les épisodes d'une série dans l'ordre : saison, épisode, puis nom.
    func episodes(_ t: Tile) -> [Item] {
        (t.episodes ?? []).sorted { a, b in
            let pa = Catalog.parse(a.name), pb = Catalog.parse(b.name)
            if (pa.season ?? 0) != (pb.season ?? 0) { return (pa.season ?? 0) < (pb.season ?? 0) }
            if (pa.episode ?? 0) != (pb.episode ?? 0) { return (pa.episode ?? 0) < (pb.episode ?? 0) }
            return Lan.natural(a.name, b.name)
        }
    }

    /// Saisons, épisodes, durée moyenne d'un épisode (s, quand le serveur la donne).
    func facts(_ t: Tile) -> (seasons: Int, episodes: Int, avgSec: Double?) {
        let eps = t.episodes ?? []
        let durs = eps.compactMap { $0.dur }.filter { $0 > 60 }
        let seasons = Set(eps.compactMap { Catalog.parse($0.name).season }).count
        return (max(1, seasons), eps.count, durs.isEmpty ? nil : durs.reduce(0, +) / Double(durs.count))
    }

    /// L'épisode à lancer : celui en cours, sinon celui qui suit le dernier vu, sinon le premier.
    func nextEpisode(_ t: Tile, _ watched: [String: LanStore.Watch]) -> Item? {
        let eps = episodes(t)
        guard let last = eps.lastIndex(where: { e in watched[e.url].map { $0.finished || $0.progress != nil } ?? false }) else { return eps.first }
        if watched[eps[last].url]?.finished == true { return last + 1 < eps.count ? eps[last + 1] : eps.first }
        return eps[last]
    }

    /// De quoi lire [from] et enchaîner les suivants : toutes les vidéos de la série, et l'appareil.
    func playEpisodes(_ t: Tile, from: Item) -> (medias: [LanMedia], start: Int, device: LanDevice)? {
        guard let root = roots.first(where: { $0.key == from.root }) else { return nil }
        let eps = episodes(t)
        let medias = eps.enumerated().map { n, e -> LanMedia in
            let p = Catalog.parse(e.name)
            return LanMedia(url: e.url, title: String(format: "%@ S%02dE%02d", t.title, p.season ?? 1, p.episode ?? n + 1),
                            mime: e.mime ?? Lan.mimeOf(e.name), fileName: e.name, poster: e.poster, backdrop: e.backdrop, logo: e.logo,
                            season: p.season, episode: p.episode, nextUrl: n + 1 < eps.count ? eps[n + 1].url : nil,
                            startSec: LanStore.shared.resumeAt(e.url))
        }
        return (medias, eps.firstIndex(of: from) ?? 0, root.device())
    }

    /// Le dossier d'une série (ses saisons et épisodes), à ouvrir dans l'écran Réseau.
    func seriesFolder(_ t: Tile) -> LanStore.Folder? {
        guard let first = t.episodes?.first, let root = roots.first(where: { $0.key == first.root }), let ref = first.seriesRef else { return nil }
        return LanStore.Folder(kind: root.kind, host: root.host, port: root.port, deviceName: root.deviceName, ref: ref,
                               title: t.title, share: root.share, location: root.location)
    }

    // MARK: Lancer

    /// Un film : lu tout de suite (reprise où on en était) ; une série : l'épisode où l'on en est et les suivants.
    func start(_ t: Tile, cast: CastController, from: Item? = nil) {
        let store = LanStore.shared
        if let m = t.movie, let r = play(m) {
            store.remember(r.0, device: r.1)
            cast.playNow(r.0.item)
            return
        }
        guard let ep = from ?? nextEpisode(t, store.watched) ?? t.episodes?.first,
              let r = playEpisodes(t, from: ep), r.start < r.medias.count else { return }
        r.medias.forEach { store.remember($0, device: r.device) }
        cast.playNow(r.medias[r.start].item)
    }
}

/// Hasard reproductible (la rangée « Au hasard » change une fois par jour, pas à chaque affichage).
struct SeededRandom: RandomNumberGenerator {
    private var state: UInt64
    init(seed: UInt64) { state = seed &+ 0x9E3779B97F4A7C15 }
    mutating func next() -> UInt64 {
        state &+= 0x9E3779B97F4A7C15
        var z = state
        z = (z ^ (z >> 30)) &* 0xBF58476D1CE4E5B9
        z = (z ^ (z >> 27)) &* 0x94D049BB133111EB
        return z ^ (z >> 31)
    }
}
