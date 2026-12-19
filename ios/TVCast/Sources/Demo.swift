import Foundation

/// Mise en scène pour les captures de la fiche App Store (build « verifier » sur le Mac de GitHub, avec la fausse télé
/// et le faux NAS de tools/test-tele). Inactive sans les arguments de lancement :
///   -demo YES           cherche les télés et choisit la première trouvée
///   -demoScreen remote  lance Big Buck Bunny sur la télé (télécommande à l'accueil)
///   -demoScreen film | network | tvs   ouvre la fiche d'un film, l'écran Réseau, le choix de la télé
///   -demoScreen nas     range le dossier Films du faux NAS sur l'accueil (vidéothèque en affiches)
///   -demoUrl <adresse>  ouvre cette page dans le navigateur
enum Demo {
    static var on: Bool { UserDefaults.standard.bool(forKey: "demo") }
    static var screen: String { UserDefaults.standard.string(forKey: "demoScreen") ?? "" }
    static var url: String? { UserDefaults.standard.string(forKey: "demoUrl") }

    @MainActor
    static func run(_ cast: CastController) async {
        guard on else { return }
        // Sur le Mac de GitHub, la fausse télé et le faux NAS tournent sur la même machine que le simulateur : on les
        // ajoute par leur adresse (le Mac n'a pas de Wi-Fi privé à balayer).
        if screen == "network" { await NetworkModel.shared.addByAddress("127.0.0.1:8200") }
        // L'écran Réseau seul ne montre qu'un nom d'appareil : la capture « NAS » montre ses films en affiches.
        if screen == "nas", let nas = await NetworkModel.shared.addByAddress("127.0.0.1:8200"),
           !Videotheque.shared.isRoot(nas, "films") {
            Videotheque.shared.toggle(nas, ref: "films", title: "Films")
        }
        _ = await cast.addByIp("127.0.0.1")
        cast.error = nil
        guard let tv = cast.tvs.first(where: { $0.kind == .dlna }) ?? cast.tvs.first else { return }
        cast.chooseTv(tv)
        if screen == "remote", let m = FreeCatalog.movies.first {
            cast.playNow(MediaItem(url: m.url, title: m.title, image: m.poster))
        }
        if screen == "network" { Nav.shared.showNetwork = true }
        if screen == "tvs" { Nav.shared.showTvs = true }
    }
}
