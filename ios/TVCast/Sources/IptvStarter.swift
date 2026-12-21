import SwiftUI
import UIKit

// « À découvrir » : la carte « Chaînes TV gratuites » et sa fenêtre avec le lien de la liste du pays (port de
// `FreeChannelsDialog`, `ui/Starter.kt`). On montre le lien, on le copie, on le colle dans « Coller un lien » :
// l'utilisateur apprend le geste, et comprend qu'il marche avec toute autre liste.

enum FreeChannels {
    /// Identifiant de la carte dans les suggestions écartées (le même que sur Android).
    static let starterId = "free-tv"

    /// La carte est à proposer (pas écartée, et la liste gratuite pas encore importée).
    @MainActor
    static func visible(_ library: Library) -> Bool {
        !library.dismissedStarters.contains(starterId) && !hasFreeList(IptvStore.shared.lists.map(\.source))
    }
}

/// La carte « Chaînes TV gratuites » de « À découvrir » (rien si elle a été écartée).
struct FreeChannelsCard: View {
    @EnvironmentObject var library: Library
    @ObservedObject private var store = IptvStore.shared
    @State private var open = false

    var body: some View {
        if FreeChannels.visible(library) {
            StarterCard(title: tr("start_tv_title"), desc: tr("start_tv_sub"), color: ActionColors.lists, id: FreeChannels.starterId,
                        action: { open = true }) {
                Image(systemName: "tv").font(.system(size: 20, weight: .semibold)).foregroundStyle(.white)
            }
            .sheet(isPresented: $open) { FreeChannelsSheet() }
        }
    }
}

/// Les chaînes TV gratuites du pays (nos listes) : le lien en entier (sélectionnable), « Copier » et « Coller un lien ».
struct FreeChannelsSheet: View {
    @EnvironmentObject var nav: Nav
    @Environment(\.dismiss) private var dismiss
    @State private var copied = false

    var body: some View {
        AppSheet(title: tr("start_tv_title")) {
            Image(systemName: "tv").font(.system(size: 28)).foregroundStyle(Palette.amber)
                .frame(maxWidth: .infinity).padding(.top, 4)
            Text(tr("start_tv_sub")).font(AppFont.bodyMedium).foregroundStyle(Palette.onSurface)
            // Le lien, en entier, sélectionnable : c'est lui qu'on apprend à coller.
            Text(FREE_TV_LIST).font(.system(size: 12, design: .monospaced)).foregroundStyle(Palette.onSurface)
                .textSelection(.enabled)
                .frame(maxWidth: .infinity, alignment: .leading)
                .padding(.horizontal, 12).padding(.vertical, 10)
                .background(Palette.surfaceHighest, in: RoundedRectangle(cornerRadius: Radius.tile))
            Text(tr("start_tv_steps")).font(AppFont.bodySmall).foregroundStyle(Palette.muted)
            HStack(spacing: Metrics.stack) {
                BigButton(text: tr(copied ? "start_copied" : "start_copy"), icon: copied ? "checkmark" : "doc.on.doc", kind: .outlined) {
                    UIPasteboard.general.string = FREE_TV_LIST
                    copied = true
                }
                BigButton(text: tr("home_link"), icon: "link") {
                    dismiss()
                    DispatchQueue.main.asyncAfter(deadline: .now() + 0.5) { nav.showLink = true }
                }
            }
            .padding(.top, 4)
        }
    }
}
