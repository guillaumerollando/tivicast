import SwiftUI

/// Ce que montre la fiche d'un film ou d'une série (`ui/DetailSheet.kt`). [watchUrl] : vidéo du réseau (reprise,
/// « vu ») ; [lookup] : titre et année à chercher dans l'annuaire (résumé, durée, genres qui manquent).
struct LibDetail: Identifiable {
    let id = UUID()
    var title: String
    var year: Int?
    var image: String?
    var logo: String?
    var genres: [String] = []
    var durationSec: Double?
    var rating: Double?
    var plot: String?
    var series = false
    var watchUrl: String?
    var lookup: (title: String, year: Int?)?
    /// Lire le film (série sans [seriesInfo] : ouvre les épisodes).
    var onPlay: () -> Void
    /// Série : saisons, épisodes, épisode à lancer.
    var seriesInfo: SeriesInfo?
    /// Série : la liste des épisodes (bouton « Épisodes »).
    var onEpisodes: (() -> Void)?
    /// La tuile du catalogue : la fiche montre « À voir » (nil : vidéo sans tuile, pas de bouton).
    var tile: CatalogTile?
}

/// Une série vue de la fiche : ce qu'on en a, l'épisode à lancer, et le lancer.
struct SeriesInfo {
    struct Next { var season: Int; var episode: Int; var resume: Bool; var started: Bool }
    var seasons: Int
    var episodes: Int
    var avgSec: Double?
    var next: Next?
    var play: () -> Void
}

extension LibDetail {
    /// La fiche d'une tuile de la vidéothèque.
    @MainActor
    static func of(_ t: Videotheque.Tile, cast: CastController) -> LibDetail {
        let lib = Videotheque.shared
        let m = t.movie
        let f = t.first
        var lookup: (String, Int?)?
        if let f, f.known {
            let p = Catalog.parse(f.name)
            lookup = (p.title, m?.year ?? p.year)
        }
        var info: SeriesInfo?
        if m == nil {
            let facts = lib.facts(t)
            let watched = LanStore.shared.watched
            var next: SeriesInfo.Next?
            if let e = lib.nextEpisode(t, watched) {
                let p = Catalog.parse(e.name)
                let started = (t.episodes ?? []).contains { x in watched[x.url].map { $0.finished || $0.progress != nil } ?? false }
                next = .init(season: p.season ?? 1, episode: p.episode ?? 1, resume: watched[e.url]?.progress != nil, started: started)
            }
            info = SeriesInfo(seasons: facts.seasons, episodes: facts.episodes, avgSec: facts.avgSec, next: next) {
                lib.start(t, cast: cast)
            }
        }
        let openEpisodes: (() -> Void)? = m == nil ? {
            if let folder = lib.seriesFolder(t) { LanNav.shared.open(folder) }
        } : nil
        return LibDetail(title: t.title, year: m?.year, image: f?.backdrop ?? f?.poster, logo: f?.logo, genres: m?.genres ?? [],
                         durationSec: m?.dur, rating: m?.rating, series: m == nil, watchUrl: m?.url, lookup: lookup,
                         onPlay: { lib.start(t, cast: cast) }, seriesInfo: info, onEpisodes: openEpisodes,
                         tile: CatalogTile.of(t))
    }
}

/// Fiche rapide d'un film ou d'une série : l'image et le titre (ou son logo), l'année, la durée ou les saisons, les
/// genres, le résumé, et un grand bouton « Lire » (« Reprendre à … », « Suivant : S1 E4 »). Vidéo du réseau : « Vu ».
struct DetailSheet: View {
    let d: LibDetail
    @Environment(\.dismiss) private var dismiss
    @ObservedObject private var store = LanStore.shared
    @State private var extra: Catalog.Overview?
    @State private var looked = false
    @State private var open = false
    @State private var logoOk = false

    var body: some View {
        let w = d.watchUrl.flatMap { store.watched[$0] }
        let year = d.year ?? extra?.year
        let genres = (d.genres.isEmpty ? extra?.genres ?? [] : d.genres).prefix(3).map { LanText.genre($0) }
        let title = extra?.title ?? d.title
        // Titre traduit différent : le logo (titre d'origine dessiné) n'est pas montré.
        let logo = (extra?.title == nil || extra?.title?.caseInsensitiveCompare(d.title) == .orderedSame) ? d.logo : nil
        let meta = seriesMeta
        let duration = d.series ? nil : (LanText.runtime(d.durationSec.flatMap { $0 > 60 ? $0 : nil }) ?? extra?.runtime)
        let onImage = ([year.map { String($0) }] + [d.series ? meta.first : duration]).compactMap { $0 }.joined(separator: "  ·  ")
        let plot = (extra?.description).flatMap { $0.isEmpty ? nil : $0 } ?? (looked ? d.plot : nil)
        let rating = LanText.ratingValue(d.rating ?? extra?.rating)
        VStack(alignment: .leading, spacing: 0) {
            header(title: title, logo: logo, onImage: onImage, rating: rating)
            VStack(alignment: .leading, spacing: 8) {
                let line = (Array(meta.dropFirst()) + (genres.isEmpty ? [] : [genres.joined(separator: ", ")])).joined(separator: "  ·  ")
                if !line.isEmpty { Text(line).font(AppFont.labelLarge).foregroundStyle(Palette.muted) }
                if let t = d.tile { WatchChip(tile: t) }
                if let plot {
                    Text(plot).font(AppFont.bodyMedium).foregroundStyle(Palette.onSurface).lineLimit(open ? 30 : 4)
                        .onTapGesture { open.toggle() }
                }
            }
            .padding(.horizontal, 18).padding(.vertical, 6)
            Spacer(minLength: 0)
            buttons(w)
        }
        .background(Palette.surfaceLow.ignoresSafeArea())
        .presentationDetents([.fraction(0.62), .large])
        .presentationDragIndicator(.visible)
        .presentationBackground(Palette.surfaceLow)
        .task {
            if let l = d.lookup { extra = await Catalog.overview(l.title, l.year, series: d.series) }
            looked = true
        }
    }

    /// Série : saisons, épisodes (la série entière d'après l'annuaire quand on n'en a qu'une partie), durée moyenne.
    private var seriesMeta: [String] {
        guard let si = d.seriesInfo else { return [] }
        let all = extra?.episodes.flatMap { $0 > si.episodes ? $0 : nil }
        let seasons = all != nil ? max(extra?.seasons ?? si.seasons, si.seasons) : si.seasons
        var eps = trp("lan_episodes", all ?? si.episodes)
        if all != nil { eps += " (" + trp("detail_available", si.episodes) + ")" }
        let avg = si.avgSec.map { tr("detail_avg", Int($0 / 60)) } ?? extra?.runtime.map { "≈ " + $0 }
        return [trp("lan_seasons", seasons), eps] + (avg.map { [$0] } ?? [])
    }

    private func header(title: String, logo: String?, onImage: String, rating: Double?) -> some View {
        ZStack(alignment: .bottomLeading) {
            LanImage(url: d.image).frame(maxWidth: .infinity).frame(height: 190).clipped()
            LinearGradient(stops: [.init(color: .clear, location: 0.35), .init(color: Palette.surfaceLow, location: 1)],
                           startPoint: .top, endPoint: .bottom)
            VStack(alignment: .leading, spacing: 2) {
                if let logo {
                    LanImage(url: logo, fill: false) { ok in logoOk = ok }
                        .frame(width: 220, height: logoOk ? 54 : 0, alignment: .bottomLeading)
                }
                if logo == nil || !logoOk {
                    Text(title).font(AppFont.headlineSmall).displayTracking(24).foregroundStyle(Palette.onSurface)
                        .lineLimit(2).shadow(color: .black.opacity(0.6), radius: 6)
                }
                if !onImage.isEmpty {
                    Text(onImage).font(AppFont.labelLarge).foregroundStyle(Palette.onSurface.opacity(0.8))
                        .shadow(color: .black.opacity(0.7), radius: 5)
                }
            }
            .padding(.horizontal, 18).padding(.vertical, 10)
        }
        .frame(height: 190)
        .background(Palette.surfaceHigh)
        .overlay(alignment: .topTrailing) {
            if let rating { ImageBadge(text: LanText.rating(rating)).padding(6) }
        }
    }

    private func playLabel(_ w: LanStore.Watch?) -> String {
        if d.series {
            guard let n = d.seriesInfo?.next else { return tr("detail_episodes") }
            if n.resume { return tr("detail_resume_ep", n.season, n.episode) }
            if n.started { return tr("detail_next_ep", n.season, n.episode) }
            return tr("detail_play_ep", n.season, n.episode)
        }
        if let w, w.progress != nil, Int(w.pos / 60) >= 1 { return tr("detail_resume", Int(w.pos / 60)) }
        return tr("detail_play")
    }

    private func buttons(_ w: LanStore.Watch?) -> some View {
        HStack(spacing: Metrics.stack) {
            Button {
                dismiss()
                if let p = d.seriesInfo?.play { p() } else { d.onPlay() }
            } label: {
                VStack(spacing: 4) {
                    HStack(spacing: 8) {
                        Image(systemName: d.series && d.seriesInfo == nil ? "rectangle.stack" : "play.fill").font(.system(size: 20, weight: .semibold))
                        if d.series { Text(playLabel(w)).font(AppFont.titleMedium).lineLimit(1) }
                    }
                    if !d.series, let p = w?.progress { WatchStrip(value: p).frame(width: 44, height: 3) }
                }
                .frame(maxWidth: .infinity, minHeight: 56)
                .foregroundStyle(Palette.onPrimary)
                .background(Palette.amber, in: Capsule())
                .contentShape(Capsule())
            }
            .buttonStyle(PressStyle())
            .accessibilityLabel(playLabel(w))
            if d.series, let ep = d.onEpisodes, d.seriesInfo != nil {
                outlined(tr("detail_ep_list"), icon: "rectangle.stack", tint: Palette.muted) { dismiss(); ep() }
            }
            if let url = d.watchUrl, !d.series {
                let seen = w?.finished == true
                outlined(tr(seen ? "detail_seen" : "detail_mark_seen"), icon: seen ? "checkmark.circle.fill" : "circle",
                         tint: seen ? Palette.amber : Palette.muted) {
                    if seen { store.unmark(url) } else { store.finished(url) }
                }
            }
        }
        .padding(.horizontal, 18).padding(.top, 8).padding(.bottom, 16)
    }

    private func outlined(_ text: String, icon: String, tint: Color, action: @escaping () -> Void) -> some View {
        Button(action: action) {
            HStack(spacing: 6) {
                Image(systemName: icon).foregroundStyle(tint)
                Text(text).font(AppFont.labelLarge).foregroundStyle(Palette.onSurface).lineLimit(1)
            }
            .padding(.horizontal, 16).frame(minHeight: 56)
            .overlay(Capsule().strokeBorder(Palette.outline, lineWidth: 1))
            .contentShape(Capsule())
        }
        .buttonStyle(PressStyle())
    }
}
