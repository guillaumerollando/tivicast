import SwiftUI
import TVCastKit

/// Catalogue « Films libres » (core/src/main/assets/free-catalog.json, même fichier que l'appli Android) :
/// films ouverts de la Blender Foundation et longs métrages du domaine public d'Internet Archive.
struct FreeMovie: Decodable, Identifiable, Hashable {
    let id: String
    let name: String
    let year: Int?
    let category: String
    let poster: String?
    let url: String
    let dur: Int?
    let plot: String?

    var title: String { year.map { "\(name) (\($0))" } ?? name }
}

enum FreeCatalog {
    static let movies: [FreeMovie] = {
        struct Root: Decodable { let movies: [FreeMovie] }
        guard let u = Bundle.main.url(forResource: "free-catalog", withExtension: "json"),
              let d = try? Data(contentsOf: u), let r = try? JSONDecoder().decode(Root.self, from: d) else { return [] }
        return r.movies
    }()

    /// Genres dans l'ordre de l'appli Android, avec leur nom traduit.
    static let genres: [(key: String, label: String)] = [
        ("blender", tr("free_cat_blender")), ("classic", tr("free_cat_classic")), ("comedy", tr("free_cat_comedy")),
        ("noir", tr("free_cat_noir")), ("horror", tr("free_cat_horror")), ("scifi", tr("free_cat_scifi")),
        ("western", tr("free_cat_western")), ("adventure", tr("free_cat_adventure")), ("drama", tr("free_cat_drama")),
        ("animation", tr("free_cat_animation")),
    ]
}

struct Poster: View {
    let url: String?
    let title: String

    var body: some View {
        AsyncImage(url: url.flatMap(URL.init(string:))) { img in
            img.resizable().aspectRatio(contentMode: .fill)
        } placeholder: {
            ZStack {
                Palette.surfaceHigh
                Text(title).font(.caption).multilineTextAlignment(.center).padding(6).foregroundStyle(Palette.muted)
            }
        }
        .frame(width: 112, height: 168)
        .clipShape(RoundedRectangle(cornerRadius: Radius.tile))
        .accessibilityLabel(title)
    }
}

/// Fiche d'un film : affiche, année, durée, résumé, et « Lire » (sur la télé ou le téléphone, selon le choix en cours).
struct FreeMovieSheet: View {
    @EnvironmentObject var cast: CastController
    @Environment(\.dismiss) private var dismiss
    let movie: FreeMovie

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 16) {
                HStack(alignment: .top, spacing: 14) {
                    Poster(url: movie.poster, title: movie.name)
                    VStack(alignment: .leading, spacing: 6) {
                        Text(movie.name).font(AppFont.titleLarge).displayTracking(22)
                        Text([movie.year.map(String.init), movie.dur.map { "\($0 / 60) min" }].compactMap { $0 }.joined(separator: " · "))
                            .font(AppFont.bodyMedium).foregroundStyle(Palette.muted)
                    }
                }
                WatchChip(tile: CatalogTile.of(movie))
                BigButton(text: tr("detail_play"), icon: "play.fill") {
                    dismiss()
                    cast.playNow(MediaItem(url: movie.url, title: movie.title, image: movie.poster))
                    Task { await cast.enrich(title: movie.title, url: movie.url) }
                }
                if let p = movie.plot { Text(p).font(AppFont.bodyLarge).foregroundStyle(Palette.onSurface) }
            }
            .padding(20)
        }
        .background(Palette.surfaceLow.ignoresSafeArea())
        .presentationDetents([.medium, .large])
        .presentationBackground(Palette.surfaceLow)
    }
}
