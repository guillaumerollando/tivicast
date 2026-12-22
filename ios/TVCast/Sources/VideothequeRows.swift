import SwiftUI

// Les rangées de la vidéothèque sur l'accueil sont maintenant celles du catalogue commun (`HomeCatalog.swift`).

/// « Mes vidéos » dans l'écran Sources : les dossiers du réseau qui remplissent l'accueil, un interrupteur chacun,
/// « Actualiser » et « Retirer ». À insérer dans SourcesSheet (sous « Les tiennes »).
struct VideothequeSources: View {
    @ObservedObject private var lib = Videotheque.shared
    var onAdd: () -> Void = { Nav.shared.showNetwork = true }

    var body: some View {
        VStack(alignment: .leading, spacing: Metrics.stack) {
            Text(tr("sources_videos")).font(AppFont.titleSmall).foregroundStyle(Palette.amber).padding(.top, 12)
            Text(tr("sources_videos_sub")).font(AppFont.bodySmall).foregroundStyle(Palette.muted)
            if lib.roots.isEmpty {
                Text(tr("sources_videos_empty")).font(AppFont.bodyMedium).foregroundStyle(Palette.muted).padding(.vertical, 4)
            }
            ForEach(lib.roots) { r in
                SwitchRow(icon: r.ref.isEmpty ? (r.kind == .mediaServer ? "server.rack" : "desktopcomputer") : "folder",
                          title: r.title, sub: r.deviceName + " · " + tr("sources_videos_count", lib.count(r)),
                          on: Binding(get: { r.on }, set: { lib.setOn(r.key, $0) }))
                    .padding(.horizontal, 14)
                    .background(Palette.surface, in: RoundedRectangle(cornerRadius: Radius.card))
                    .contextMenu {
                        Button(role: .destructive) { lib.remove(r.key) } label: { Label(tr("sources_videos_remove"), systemImage: "trash") }
                    }
            }
            HStack(spacing: 16) {
                Button { onAdd() } label: { Label(tr("sources_videos_add"), systemImage: "plus") }
                if !lib.roots.isEmpty {
                    Button { lib.refresh(force: true) } label: { Label(tr("sources_videos_refresh"), systemImage: "arrow.clockwise") }
                        .disabled(lib.scanning)
                }
                if lib.scanning { ProgressView().controlSize(.small) }
            }
            .font(AppFont.labelLarge)
            .padding(.top, 4)
        }
    }
}
