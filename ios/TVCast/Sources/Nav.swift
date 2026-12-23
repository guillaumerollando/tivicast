import SwiftUI

/// Les onglets d'Android : Accueil, Rechercher (quand une source est active), Navigateur, Lecture.
enum Tab: Int { case home, search, browser, player }

/// La navigation de l'appli : l'onglet affiché, les fenêtres demandées d'un écran à l'autre (équivalent de `Nav` d'Android).
@MainActor
final class Nav: ObservableObject {
    static let shared = Nav()

    @Published var tab: Tab = .home
    @Published var showTvs = false
    @Published var showSettings = false
    @Published var showHelp = false
    @Published var showLink = false
    @Published var showSources = false
    @Published var showNetwork = false
    @Published var showAmbiance = false
    @Published var showStyle = false
    /// Fiche d'un film ou d'une série à ouvrir (lien « universaltvcast://title/… » venu de Contrechamp).
    @Published var openTitle: LibDetail?
    @Published var sourceAdded = false
    /// Sélecteurs système demandés par une tuile : photothèque, Fichiers.
    @Published var pickPhotos = false
    @Published var pickFile = false
    /// Page à ouvrir dans le navigateur.
    @Published var openUrl: String?
    /// Filtre à cocher dans Rechercher (« Tout voir » d'une rangée de l'accueil), lu puis remis à nil par Rechercher.
    @Published var searchFilter: CatalogFilter?
    /// Mots à chercher dans Rechercher (« Chercher » d'un titre « À voir » plus disponible), lus puis remis à nil.
    @Published var searchQuery: String?

    init() {
        // Captures d'écran automatiques (build « verifier ») : « -tab 3 » ouvre directement l'onglet Lecture.
        if let t = Int(UserDefaults.standard.string(forKey: "tab") ?? ""), let tab = Tab(rawValue: t) { self.tab = tab }
    }

    /// Ouvre une page dans le navigateur de l'appli.
    func browse(_ url: String?) {
        if let url { openUrl = url }
        tab = .browser
    }
}

extension CastController {
    /// Lance une vidéo (sur la télé ou le téléphone, selon le choix en cours) et montre l'écran de lecture.
    func playNow(_ m: MediaItem, toTv: Bool = false) {
        open(m, toTv: toTv)
        Nav.shared.tab = .player
    }
}
