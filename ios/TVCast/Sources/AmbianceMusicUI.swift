import SwiftUI
import UniformTypeIdentifiers
import TVCastKit

/// La musique de l'ambiance (comme sur Android) : mes radios (« Ajouter »), les styles gardés, « Ma musique » et « Gérer ».
struct AmbMusicCard: View {
    @ObservedObject private var amb = AmbianceEngine.shared
    @ObservedObject private var music = MyMusic.shared
    let locked: Bool
    @State private var radioSearch = false
    @State private var manage = false
    @State private var pickMusic = false

    init(locked: Bool) { self.locked = locked }

    private var moods: [AmbMood] { AmbMood.allCases.filter { $0 != .myRadio && !amb.hiddenMoods.contains($0) } }

    var body: some View {
        AmbCard(icon: "music.note", title: tr("amb_music"), locked: locked) {
            Text(tr("amb_my_radios")).font(AppFont.labelLarge).foregroundStyle(Palette.muted)
            radios
            HStack {
                Text(tr("amb_styles")).font(AppFont.labelLarge).foregroundStyle(Palette.muted)
                Spacer()
                // Écouter le style choisi sur le téléphone, sans lancer la télé.
                if !amb.mood.picks.isEmpty { StylePreviewButton(mood: amb.mood) }
            }
            .frame(minHeight: 40)
            PreviewFailedNote()
            styles
            if amb.mood == .myMusic { mine }
        }
        .fileImporter(isPresented: $pickMusic, allowedContentTypes: [.audio], allowsMultipleSelection: true) { result in
            guard case .success(let urls) = result, !urls.isEmpty else { return }
            Task {
                await music.add(urls)
                amb.mood = .myMusic
            }
        }
        .sheet(isPresented: $manage) {
            ManageMusicSheet {
                manage = false
                DispatchQueue.main.asyncAfter(deadline: .now() + 0.4) { radioSearch = true }
            }
        }
        .background { Color.clear.sheet(isPresented: $radioSearch) { RadioSearchSheet() } }
        .onDisappear { RadioPreview.shared.stop() }
    }

    private var radios: some View {
        FlowLayout(spacing: 8) {
            ForEach(amb.myRadios, id: \.url) { st in
                Chip(label: st.name, icon: "radio", selected: amb.mood == .myRadio && amb.myRadio?.url == st.url) { amb.useRadio(st) }
                    .contextMenu { Button(role: .destructive) { amb.forgetRadio(st) } label: { Text(tr("amb_radio_forget")) } }
            }
            Chip(label: tr(amb.myRadios.isEmpty ? "amb_add_radio_first" : "amb_add_radio"), icon: "plus", selected: false) { radioSearch = true }
        }
    }

    private var styles: some View {
        FlowLayout(spacing: 8) {
            ForEach(moods, id: \.self) { m in
                Chip(label: m.label, selected: amb.mood == m) {
                    amb.mood = m
                    if m == .myMusic && music.tracks.isEmpty { pickMusic = true }
                }
            }
            Chip(label: tr("amb_manage"), icon: "slider.horizontal.3", selected: false) { manage = true }
        }
    }

    /// « Ma musique » : les morceaux choisis, en ajouter, tout retirer.
    private var mine: some View {
        VStack(alignment: .leading, spacing: 8) {
            HStack(spacing: 10) {
                Image(systemName: "music.note.list").foregroundStyle(ActionColors.ambiance)
                Text(trp("amb_music_count", music.tracks.count)).font(AppFont.bodyLarge)
                Spacer()
                if music.importing { ProgressView() }
                else { Button(tr("amb_pick_music")) { pickMusic = true }.font(AppFont.labelLarge) }
            }
            if !music.tracks.isEmpty { Button(tr("amb_music_clear")) { music.clear() }.font(AppFont.labelLarge).disabled(music.importing) }
            AmbNote(text: tr("amb_music_note"))
        }
    }
}

/// « Gérer » : « Mes radios » (écouter, retirer) et les styles à garder.
struct ManageMusicSheet: View {
    @ObservedObject private var amb = AmbianceEngine.shared
    let onAddRadio: () -> Void

    init(onAddRadio: @escaping () -> Void) { self.onAddRadio = onAddRadio }

    private var styles: [AmbMood] { AmbMood.allCases.filter { $0 != .myRadio && $0 != .none } }

    var body: some View {
        AppSheet(title: tr("amb_manage"), large: true) {
            Text(tr("amb_my_radios")).font(AppFont.titleSmall).foregroundStyle(Palette.amber)
            if amb.myRadios.isEmpty { Text(tr("amb_no_radio_chosen")).font(AppFont.bodyMedium).foregroundStyle(Palette.muted) }
            ForEach(amb.myRadios, id: \.url) { st in
                HStack(spacing: 10) {
                    Image(systemName: "radio").foregroundStyle(Palette.muted)
                    Text(st.name).font(AppFont.bodyLarge).lineLimit(1)
                    Spacer()
                    PreviewButton(url: st.url)
                    ForgetRadioButton(station: st)
                }
            }
            PreviewFailedNote()
            Button(tr("amb_add_radio"), action: onAddRadio).font(AppFont.labelLarge)
            Text(tr("amb_styles")).font(AppFont.titleSmall).foregroundStyle(Palette.amber).padding(.top, 8)
            ForEach(styles, id: \.self) { m in
                SwitchRow(icon: nil, title: m.label, on: Binding(get: { !amb.hiddenMoods.contains(m) }, set: { amb.setHidden(m, !$0) }))
            }
        }
        .onDisappear { RadioPreview.shared.stop() }
    }
}

/// Retirer une radio de « Mes radios ».
struct ForgetRadioButton: View {
    let station: Radio.Station
    var body: some View {
        Button { AmbianceEngine.shared.forgetRadio(station) } label: {
            Image(systemName: "xmark").font(.system(size: 14, weight: .semibold)).foregroundStyle(Palette.muted)
                .frame(width: 40, height: 40)
                .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .accessibilityLabel(tr("amb_radio_forget"))
    }
}
