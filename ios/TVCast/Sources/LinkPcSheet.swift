import SwiftUI

/// Réglages → « Relier un ordinateur » (`ui/LinkPc.kt` d'Android) : présente Tivicast pour ordinateur (lien vers sa page
/// de téléchargement), la marche à suivre, les ordinateurs reliés et ceux qui s'annoncent sur le réseau. Relier passe
/// par la même fenêtre que l'écran Réseau (`PcLinkSheet`) ; le QR code se scanne avec l'appareil photo.
struct LinkPcSheet: View {
    @ObservedObject private var pcs = PcLink.shared
    @ObservedObject private var store = LanStore.shared
    @Environment(\.openURL) private var openURL
    @State private var linkFor: PcToLink?

    private var linked: [LanStore.Saved] { store.all().filter { $0.kind == .pc } }
    private var others: [PcLink.Found] { pcs.found.filter { f in !linked.contains { $0.host == f.id } } }

    var body: some View {
        AppSheet(title: tr("link_pc_title")) {
            Text(tr("link_pc_intro")).font(AppFont.bodyMedium).foregroundStyle(Palette.muted)
            BigButton(text: tr("link_pc_download"), icon: "arrow.down.circle") {
                if let u = URL(string: tr("link_pc_url")) { openURL(u) }
            }
            Text(tr("link_pc_steps")).font(AppFont.bodyMedium).foregroundStyle(Palette.onSurface)

            if !linked.isEmpty {
                Text(tr("link_pc_linked")).font(AppFont.titleSmall).foregroundStyle(Palette.onSurface)
                    .padding(.top, 8).accessibilityAddTraits(.isHeader)
                ForEach(linked, id: \.host) { s in
                    HStack(spacing: 16) {
                        Image(systemName: "desktopcomputer").font(.system(size: 20)).foregroundStyle(Palette.amber).frame(width: 24)
                        VStack(alignment: .leading, spacing: 2) {
                            Text(s.name).font(AppFont.bodyLarge).foregroundStyle(Palette.onSurface)
                            Text(tr(statusKey(s.host))).font(AppFont.bodyMedium).foregroundStyle(Palette.muted)
                        }
                        Spacer()
                        Button(tr("tv_forget")) { pcs.forget(s.host) }.font(AppFont.labelLarge)
                    }
                    .padding(.horizontal, 16).padding(.vertical, 12)
                    .background(Palette.surface, in: RoundedRectangle(cornerRadius: Radius.row))
                    .contentShape(Rectangle())
                    // Plus relié du côté du PC : le toucher le relie de nouveau (s'il s'annonce sur le réseau).
                    .onTapGesture {
                        if pcs.status[s.host] == .removed, let f = pcs.found.first(where: { $0.id == s.host }) {
                            linkFor = PcToLink(name: s.name, found: f)
                        }
                    }
                }
            }

            if others.isEmpty && linked.isEmpty {
                HStack(spacing: 12) {
                    ProgressView()
                    Text(tr("link_pc_searching")).font(AppFont.bodyLarge).foregroundStyle(Palette.muted)
                }
                .frame(maxWidth: .infinity).padding(.vertical, 24)
            }
            ForEach(others, id: \.id) { pc in
                Button { linkFor = PcToLink(name: pc.name, found: pc) } label: {
                    HStack(spacing: 16) {
                        Image(systemName: "desktopcomputer").font(.system(size: 20)).foregroundStyle(Palette.onSurface).frame(width: 24)
                        VStack(alignment: .leading, spacing: 2) {
                            Text(pc.name).font(AppFont.bodyLarge).foregroundStyle(Palette.onSurface)
                            Text(tr("pc_to_link")).font(AppFont.bodyMedium).foregroundStyle(Palette.muted)
                        }
                        Spacer()
                        Image(systemName: "chevron.right").foregroundStyle(Palette.muted)
                    }
                    .padding(.horizontal, 16).padding(.vertical, 12)
                    .background(Palette.surface, in: RoundedRectangle(cornerRadius: Radius.row))
                }
                .buttonStyle(.plain)
            }
        }
        .sheet(item: $linkFor) { pc in
            PcLinkSheet(pc: pc) { _ in linkFor = nil }
        }
    }

    private func statusKey(_ id: String) -> String {
        switch pcs.status[id] {
        case .online: return "pc_online"
        case .paused: return "pc_paused"
        case .offline: return "pc_off"
        case .removed: return "pc_to_link"
        default: return "pc_connecting"
        }
    }
}

/// Rangée « Relier un ordinateur » des réglages, sous « Relier une télé ».
struct LinkPcSettingsRow: View {
    @State private var open = false

    var body: some View {
        Button { open = true } label: {
            SettingRow(icon: "desktopcomputer", title: tr("link_pc_title"), sub: tr("link_pc_sub")) {
                Image(systemName: "chevron.right").foregroundStyle(Palette.muted)
            }
        }
        .buttonStyle(.plain)
        .sheet(isPresented: $open) { LinkPcSheet() }
    }
}
