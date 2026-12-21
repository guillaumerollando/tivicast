import Foundation

/// Mise en scène pour les captures de la fiche App Store (build « verifier » sur le Mac de GitHub, avec la fausse télé
/// et le faux NAS de tools/test-tele). Inactive sans les arguments de lancement :
///   -demo YES           cherche les télés et choisit la première trouvée
///   -demoScreen remote  lance Sintel sur la télé (télécommande à l'accueil)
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
        // Le script de captures attend ce fichier avant de photographier (le Mac de GitHub est parfois très lent).
        let ready = URL.documentsDirectory.appendingPathComponent("demo-prete")
        try? FileManager.default.removeItem(at: ready)
        await stage(cast)
        try? Data().write(to: ready)
    }

    @MainActor
    private static func stage(_ cast: CastController) async {
        // Sur le Mac de GitHub, la fausse télé et le faux NAS tournent sur la même machine que le simulateur : on les
        // ajoute par leur adresse (le Mac n'a pas de Wi-Fi privé à balayer).
        if screen == "network" { await NetworkModel.shared.addByAddress("127.0.0.1:8200") }
        // L'écran Réseau seul ne montre qu'un nom d'appareil : la capture « NAS » montre ses films en affiches.
        if screen == "nas", let nas = await NetworkModel.shared.addByAddress("127.0.0.1:8200"),
           !Videotheque.shared.isRoot(nas, "films") {
            Videotheque.shared.toggle(nas, ref: "films", title: "Films")
        }
        if screen == "nas" {
            for _ in 0..<60 where Videotheque.shared.scanning { try? await Task.sleep(for: .seconds(1)) }
        }
        for _ in 0..<5 {
            if await cast.addByIp("127.0.0.1") { break }
            try? await Task.sleep(for: .seconds(2))
        }
        cast.error = nil
        guard let tv = cast.tvs.first(where: { $0.kind == .dlna }) ?? cast.tvs.first else { return }
        cast.chooseTv(tv)
        if screen == "remote", let m = FreeCatalog.movies.first(where: { $0.name == "Sintel" }) ?? FreeCatalog.movies.first {
            // L'image large du film, comme celle qu'ont les films du réseau.
            let wide = await Catalog.info(m.title, asSeries: false).backdrop
            cast.playNow(MediaItem(url: m.url, title: m.title, image: wide ?? m.poster))
        }
        if screen == "network" { Nav.shared.showNetwork = true }
        if screen == "tvs" { Nav.shared.showTvs = true }
    }
}
