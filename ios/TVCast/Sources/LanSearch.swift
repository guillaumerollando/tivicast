import SwiftUI
import TVCastKit

/// Rechercher dans ses vidéos (`data/OpenSources.kt`, partie réseau, et `ui/SearchScreen.kt`) : la vidéothèque
/// (instantané, avec affiches et fiche), puis ce que les appareils du réseau trouvent : serveurs multimédias (ils
/// cherchent eux-mêmes) et dossiers favoris des ordinateurs (index refait au plus toutes les 30 minutes).
enum LanSearch {
    private static var index: [LanFile] = []
    private static var indexAt = Date.distantPast
    private static let lock = NSLock()

    /// Il y a des appareils retenus ou des dossiers favoris : l'onglet Rechercher a de quoi chercher.
    @MainActor static var hasLan: Bool {
        !LanStore.shared.saved.isEmpty || !LanStore.shared.folders.isEmpty || !Videotheque.shared.roots.isEmpty
    }

    private static func fold(_ s: String) -> String {
        LanText.fold(s).replacingOccurrences(of: "[._]+", with: " ", options: .regularExpression)
    }

    /// Les vidéos des dossiers partagés suivis (★), en profondeur (4 niveaux, 5 000 vidéos au plus).
    private static func indexShares(_ folders: [LanStore.Folder]) async -> [LanFile] {
        lock.lock()
        let fresh = Date().timeIntervalSince(indexAt) < 30 * 60
        let cached = index
        lock.unlock()
        if fresh { return cached }
        var out: [LanFile] = []
        for f in folders where f.kind == .share {
            let d = f.device()
            var queue: [(String, Int)] = [(f.ref, 0)]
            while let next = queue.first, out.count <= 5000 {
                queue.removeFirst()
                let (ref, depth) = next
                guard !ref.isEmpty, let list = try? await LanSmb.list(d, ref) else { continue }
                out += list.filter { $0.kind == .video }
                if depth < 4 { queue += list.filter(\.folder).map { ($0.ref, depth + 1) } }
            }
        }
        lock.lock()
        index = out
        indexAt = Date()
        lock.unlock()
        return out
    }

    /// Les vidéos du réseau dont le nom contient [query], prêtes pour les cartes de Rechercher (`HitCard`).
    static func search(_ query: String) async -> [OpenSources.Hit] {
        let q = fold(query.trimmingCharacters(in: .whitespaces))
        guard q.count >= 2 else { return [] }
        let (servers, folders, libRefs) = await MainActor.run {
            (LanStore.shared.saved.filter { $0.kind == .mediaServer }, LanStore.shared.folders, Set(Videotheque.shared.items.map(\.ref)))
        }
        var found: [LanFile] = []
        await withTaskGroup(of: [LanFile].self) { g in
            for s in servers {
                g.addTask {
                    guard let d = await LanDlna.find(s) else { return [] }
                    return await LanDlna.search(d, query) ?? []
                }
            }
            for await r in g { found += r }
        }
        found += await indexShares(folders).filter { fold($0.name).contains(q) }
        var seen = Set<String>()
        // Déjà dans la vidéothèque (montrée au-dessus, avec son affiche) : pas deux fois.
        let list = found.filter { seen.insert($0.ref).inserted && !libRefs.contains($0.ref) }.prefix(60)
        return list.map { e in
            let info = Catalog.parse(e.name)
            let title = info.isEpisode ? String(format: "%@ S%02dE%02d", info.title, info.season ?? 0, info.episode ?? 0) : info.title
            return OpenSources.Hit(id: "lan:" + e.ref, title: title, image: e.thumb, sub: e.device?.name, wide: false) {
                await MainActor.run {
                    let m = LanMedia(url: LanBrowser.playUrl(e), title: title, mime: e.mime ?? Lan.mimeOf(e.name), fileName: e.name,
                                     poster: e.thumb, season: info.season, episode: info.episode,
                                     startSec: LanStore.shared.resumeAt(LanBrowser.playUrl(e)))
                    LanStore.shared.remember(m, device: e.device)
                    return m.item
                }
            }
        }
    }
}

/// « Mes vidéos » dans Rechercher : la vidéothèque (affiches, fiche au toucher), puis « Sur ton réseau » (ce que les
/// appareils ont trouvé). Vide tant que moins de deux lettres sont tapées. À insérer en tête des résultats de
/// SearchScreen (dans son ScrollView), avec la requête tapée.
struct LanSearchSection: View {
    let query: String
    /// Filtre de Rechercher (films ou séries, genre) appliqué à la vidéothèque.
    var keep: (Videotheque.Tile) -> Bool = { _ in true }
    @EnvironmentObject var cast: CastController
    @ObservedObject private var lib = Videotheque.shared
    @ObservedObject private var store = LanStore.shared
    @ObservedObject private var profiles = Profiles.shared
    @ObservedObject private var presence = Presence.shared
    @State private var hits: [OpenSources.Hit] = []
    @State private var searching = false
    @State private var detail: LibDetail?

    var body: some View {
        let tiles = presence.here(lib.search(query)).filter(keep)
        // Profil enfant : seulement la vidéothèque de son âge (pas les fichiers non reconnus du réseau).
        let lan = profiles.kid ? [] : hits
        VStack(alignment: .leading, spacing: 0) {
            if !tiles.isEmpty {
                SectionTitle(tr("sources_videos"))
                LazyVGrid(columns: LanTiles.grid, spacing: Metrics.tileGap) {
                    ForEach(tiles) { t in
                        MediaCard(title: t.title, image: t.poster, icon: t.isSeries ? "rectangle.stack" : "film",
                                  seen: lib.seen(t, store.watched)) { detail = LibDetail.of(t, cast: cast) }
                    }
                }
                .padding(.horizontal, Metrics.edge)
                .padding(.bottom, Metrics.section)
            }
            if !lan.isEmpty {
                SectionTitle(tr("search_lan"))
                ScrollView(.horizontal, showsIndicators: false) {
                    LazyHStack(alignment: .top, spacing: Metrics.tileGap) { ForEach(lan) { h in HitCard(hit: h) } }
                        .padding(.horizontal, Metrics.edge)
                }
                .padding(.bottom, Metrics.section)
            }
            if searching && lan.isEmpty { ProgressView().frame(maxWidth: .infinity).padding(.vertical, 8) }
        }
        .sheet(item: $detail) { d in DetailSheet(d: d) }
        .task(id: query + (profiles.kid ? "|kid" : "")) {
            let q = query.trimmingCharacters(in: .whitespaces)
            guard q.count >= 2, LanSearch.hasLan, !profiles.kid else { hits = []; searching = false; return }
            try? await Task.sleep(nanoseconds: 450_000_000)
            if Task.isCancelled { return }
            searching = true
            let r = await LanSearch.search(q)
            if !Task.isCancelled { hits = r; searching = false }
        }
    }
}
