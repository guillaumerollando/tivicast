import StoreKit
import SwiftUI
import UIKit

/// Ce que l'appli surveille en permanence, à part de `RootView` : profil enfant (ni Navigateur ni chaînes), « Reprendre »
/// la page d'un site, demande d'avis, présence des appareils de la maison et mise à jour des widgets.
struct AppWatch: ViewModifier {
    @EnvironmentObject var cast: CastController
    @EnvironmentObject var nav: Nav
    @EnvironmentObject var browser: BrowserModel
    @ObservedObject private var profiles = Profiles.shared
    @Environment(\.scenePhase) private var phase
    @Environment(\.requestReview) private var requestReview

    func body(content: Content) -> some View {
        content
            // Un enfant n'a ni navigateur ni écran des chaînes : on le ramène à l'accueil.
            .onChange(of: profiles.kid, initial: true) { _, kid in
                AppGroup.publishNow()
                guard kid else { return }
                IptvStore.shared.showScreen = false
                if nav.tab == .browser { nav.tab = .home }
            }
            .onChange(of: profiles.current) { _, _ in AppGroup.publishNow() }
            // « Reprendre » : la page est rouverte sans quitter l'écran ; la vidéo part dès qu'elle est retrouvée.
            .onChange(of: nav.pageResume) { _, r in
                guard let r else { return }
                nav.pageResume = nil
                browser.resume(page: r.page, startAt: r.at)
            }
            .onChange(of: phase, initial: true) { _, p in
                Presence.shared.live(p == .active)
                if p == .background { AppGroup.publishNow() }
            }
            .onReceive(IptvStore.shared.$recents.dropFirst()) { _ in AppGroup.publish() }
            .task(id: calm) { await askReview() }
    }

    /// Au calme : sur l'accueil, ou sur le lecteur quand la lecture vient de s'arrêter ; jamais pendant une lecture.
    private var calm: Bool { (nav.tab == .home || nav.tab == .player) && !cast.active && !cast.onPhone }

    @MainActor private func askReview() async {
        guard calm else { return }
        // Le temps d'arriver : pas de fenêtre en plein mouvement.
        try? await Task.sleep(nanoseconds: 1_500_000_000)
        if Task.isCancelled || UIApplication.shared.applicationState != .active || !ReviewPrompt.due() { return }
        ReviewPrompt.asked()
        requestReview()
    }
}

/// Fenêtre « Renommer » (chaîne, site) : un champ, Enregistrer, Annuler.
struct RenameAlert: ViewModifier {
    let title: String
    let label: String
    @Binding var shown: Bool
    @Binding var name: String
    let save: (String) -> Void

    func body(content: Content) -> some View {
        content.alert(title, isPresented: $shown) {
            TextField(label, text: $name)
            Button(tr("action_save")) { save(name) }
            Button(tr("action_cancel"), role: .cancel) {}
        }
    }
}
