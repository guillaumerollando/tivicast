import SwiftUI
import PhotosUI
import UIKit

/// La couleur et le noir intégral valent aussi pour le PC relié : on le dit (comme sur Android).
struct PcSharedNote: View {
    @ObservedObject private var pc = PcLink.shared

    var body: some View {
        if pc.status.values.contains(where: { $0 != .removed }) {
            Text(tr("style_pc_shared")).font(AppFont.bodySmall).foregroundStyle(Palette.muted)
        }
    }
}

/// Personnalisation, rubrique « Écran d'attente de la télé » : aperçu (la même image que celle envoyée), disposition
/// (classique, photo, message) et ses réglages, puis « Voir sur la télé ». Sans le pack, tout se voit mais reste grisé.
struct IdleStyleSection: View {
    @EnvironmentObject var cast: CastController
    @ObservedObject private var look = Look.shared
    @ObservedObject private var pack = Supporter.shared
    @State private var picking = false
    @State private var picked: PhotosPickerItem?
    @State private var cropping = false

    var body: some View {
        let enabled = pack.unlocked
        VStack(alignment: .leading, spacing: 12) {
            StyleSection(text: tr("style_idle"), locked: !enabled)
            IdlePreview()
            settings.disabled(!enabled).opacity(enabled ? 1 : 0.45)
            BigButton(text: tr("style_show_tv"), icon: "tv", kind: .outlined, enabled: canShow) { cast.showIdle() }
        }
        .photosPicker(isPresented: $picking, selection: $picked, matching: .images)
        .onChange(of: picked) { _, item in
            guard let item else { return }
            Task { await take(item) }
        }
        .fullScreenCover(isPresented: $cropping) { IdleCropScreen() }
    }

    /// Une télé est choisie et rien n'y passe.
    private var canShow: Bool { cast.selected != nil && !cast.linkedChosen && !cast.active && !cast.ambianceOn }

    @ViewBuilder private var settings: some View {
        VStack(alignment: .leading, spacing: 12) {
            FlowLayout(spacing: 8) {
                ForEach(Look.Idle.allCases, id: \.self) { i in
                    Chip(label: i.label, selected: look.idle == i) {
                        look.idle = i
                        if i == .photo && look.idlePhotoPath == nil { picking = true }
                    }
                }
            }
            if look.idle == .message { MessageChoices() }
            if look.idle != .classic { ScriptAndEmblem() }
            if look.idle == .photo { photoRow }
            IdleTextField(label: tr("style_message"), hint: tr("style_message_hint"), max: 60, initial: look.message) { look.message = $0 }
            if look.idle != .classic {
                IdleTextField(label: tr("style_subline"), hint: tr("style_subline_hint"), max: 40, initial: look.subline) { look.subline = $0 }
            }
        }
    }

    private var photoRow: some View {
        HStack(spacing: 12) {
            SmallButton(text: tr("style_photo_one"), icon: "photo.on.rectangle") { picking = true }
            if look.idleOriginalPath != nil {
                Button(tr("style_photo_recrop")) { cropping = true }.font(AppFont.labelLarge)
            }
        }
    }

    /// La photo choisie : gardée entière, puis on choisit le cadre.
    private func take(_ item: PhotosPickerItem) async {
        let data = try? await item.loadTransferable(type: Data.self)
        picked = nil
        guard let data, let img = UIImage(data: data), look.setIdleOriginal(img) else { return }
        // Laisse la fenêtre des photos se fermer : iOS n'en ouvre pas deux à la fois.
        try? await Task.sleep(nanoseconds: 500_000_000)
        cropping = true
    }
}

/// L'image de l'écran d'attente, refaite à chaque réglage.
private struct IdlePreview: View {
    @ObservedObject private var look = Look.shared
    @ObservedObject private var pack = Supporter.shared
    @State private var image: UIImage?

    var body: some View {
        Color.black
            .aspectRatio(16 / 9, contentMode: .fit)
            .overlay { if let image { Image(uiImage: image).resizable().scaledToFit() } }
            .clipShape(RoundedRectangle(cornerRadius: Radius.card))
            .accessibilityElement()
            .accessibilityLabel(tr("style_idle"))
            .task(id: IdleScreen.key()) { image = IdleScreen.jpeg().flatMap { UIImage(data: $0) } }
    }
}

/// Bouton discret d'une rangée (choisir une photo, une image ronde).
private struct SmallButton: View {
    let text: String
    let icon: String
    let action: () -> Void

    var body: some View {
        Button(action: action) {
            HStack(spacing: 8) {
                Image(systemName: icon).font(.system(size: 14, weight: .semibold))
                Text(text).font(AppFont.labelLarge).lineLimit(1)
            }
            .foregroundStyle(Palette.amber)
            .padding(.horizontal, 16)
            .frame(height: 40)
            .overlay(Capsule().strokeBorder(Palette.outline, lineWidth: 1))
            .contentShape(Capsule())
        }
        .buttonStyle(PressStyle())
    }
}

/// Un choix guidé : son titre, puis des pastilles.
private struct ChoiceRow<T: Hashable>: View {
    let title: String
    let options: [T]
    let label: (T) -> String
    @Binding var value: T

    var body: some View {
        VStack(alignment: .leading, spacing: 6) {
            Text(title).font(AppFont.labelLarge).foregroundStyle(Palette.muted)
            FlowLayout(spacing: 8) {
                ForEach(options, id: \.self) { o in
                    Chip(label: label(o), selected: value == o) { value = o }
                }
            }
        }
    }
}

/// Message : thème de couleurs, fond, place, motif.
private struct MessageChoices: View {
    @ObservedObject private var look = Look.shared

    var body: some View {
        VStack(alignment: .leading, spacing: 12) {
            Text(tr("idle_theme")).font(AppFont.labelLarge).foregroundStyle(Palette.muted)
            ScrollView(.horizontal, showsIndicators: false) {
                HStack(alignment: .top, spacing: 14) {
                    ForEach(Look.IdleTheme.allCases, id: \.self) { t in ThemeDot(theme: t, on: look.idleTheme == t) { look.idleTheme = t } }
                }
                .padding(.horizontal, Metrics.sheetEdge)
            }
            .padding(.horizontal, -Metrics.sheetEdge)
            ChoiceRow(title: tr("idle_background"), options: Look.ClockBg.allCases, label: { $0.label }, value: $look.clockBg)
            ChoiceRow(title: tr("idle_place"), options: Look.Place.allCases, label: { $0.label }, value: $look.place)
            ChoiceRow(title: tr("idle_motif"), options: Look.Motif.allCases, label: { $0.label }, value: $look.motif)
        }
    }
}

private struct ThemeDot: View {
    let theme: Look.IdleTheme
    let on: Bool
    let action: () -> Void

    var body: some View {
        let (a, b) = theme.colors
        Button(action: action) {
            VStack(spacing: 4) {
                Circle()
                    .fill(LinearGradient(colors: [Color(hex: a), Color(hex: b)], startPoint: .topLeading, endPoint: .bottomTrailing))
                    .frame(width: 56, height: 56)
                    .overlay(Circle().strokeBorder(Palette.onSurface, lineWidth: on ? 3 : 0))
                    .overlay { if on { Image(systemName: "checkmark").font(.system(size: 18, weight: .bold)).foregroundStyle(.white) } }
                Text(theme.label).font(AppFont.labelMedium).multilineTextAlignment(.center)
                    .lineLimit(2, reservesSpace: true)
                    .foregroundStyle(on ? Palette.onSurface : Palette.muted)
            }
            .frame(width: 84)
        }
        .buttonStyle(PressStyle())
        .accessibilityAddTraits(on ? .isSelected : [])
    }
}

/// Message et photo : l'écriture du texte, et l'image ronde.
private struct ScriptAndEmblem: View {
    @ObservedObject private var look = Look.shared
    @State private var picking = false
    @State private var picked: PhotosPickerItem?

    var body: some View {
        let has = look.emblemPath != nil
        VStack(alignment: .leading, spacing: 12) {
            ChoiceRow(title: tr("idle_script"), options: Look.Script.allCases, label: { $0.label }, value: $look.script)
            HStack(spacing: 12) {
                SmallButton(text: tr(has ? "emblem_change" : "emblem_add"), icon: "person.crop.circle") { picking = true }
                if has { Button(tr("emblem_remove")) { look.setEmblem(nil) }.font(AppFont.labelLarge) }
            }
        }
        .photosPicker(isPresented: $picking, selection: $picked, matching: .images)
        .onChange(of: picked) { _, item in
            guard let item else { return }
            Task {
                let data = try? await item.loadTransferable(type: Data.self)
                picked = nil
                if let data, let img = UIImage(data: data) { look.setEmblem(img) }
            }
        }
    }
}

/// Un texte enregistré pendant la frappe (0,4 s après la dernière lettre) ; l'aperçu suit.
private struct IdleTextField: View {
    let label: String
    let hint: String
    let max: Int
    let save: (String) -> Void
    @State private var text: String
    @State private var saved: String

    init(label: String, hint: String, max: Int, initial: String, save: @escaping (String) -> Void) {
        self.label = label
        self.hint = hint
        self.max = max
        self.save = save
        _text = State(initialValue: initial)
        _saved = State(initialValue: initial)
    }

    var body: some View {
        VStack(alignment: .leading, spacing: 6) {
            Text(label).font(AppFont.labelLarge).foregroundStyle(Palette.muted)
            TextField(hint, text: $text)
                .font(AppFont.bodyLarge)
                .padding(14)
                .background(Palette.surfaceHigh, in: RoundedRectangle(cornerRadius: Radius.row))
                .accessibilityLabel(label)
        }
        .onChange(of: text) { _, t in if t.count > max { text = String(t.prefix(max)) } }
        .task(id: text) {
            try? await Task.sleep(nanoseconds: 400_000_000)
            if !Task.isCancelled { keep() }
        }
        .onDisappear { keep() }
    }

    private func keep() {
        let t = String(text.prefix(max))
        guard t != saved else { return }
        saved = t
        save(t)
    }
}

/// Choisir le cadre de la photo (16:9) : on la déplace et on l'agrandit avec deux doigts ; elle remplit toujours le cadre.
struct IdleCropScreen: View {
    @Environment(\.dismiss) private var dismiss
    @State private var image: UIImage?
    @State private var zoom: CGFloat = 1
    @State private var startZoom: CGFloat = 1
    @State private var offset: CGSize = .zero
    @State private var startOffset: CGSize = .zero
    @State private var box: CGSize = .zero

    var body: some View {
        VStack(spacing: 16) {
            Text(tr("crop_title")).font(AppFont.titleLarge).foregroundStyle(.white)
            Text(tr("crop_hint")).font(AppFont.bodyMedium).foregroundStyle(.white.opacity(0.8)).multilineTextAlignment(.center)
            Spacer(minLength: 0)
            window
            Spacer(minLength: 0)
            HStack(spacing: 12) {
                BigButton(text: tr("action_cancel"), kind: .outlined) { dismiss() }
                BigButton(text: tr("action_ok"), enabled: image != nil && box.width > 0) {
                    Look.shared.crop(part())
                    dismiss()
                }
            }
        }
        .padding(20)
        .frame(maxWidth: .infinity, maxHeight: .infinity)
        .background(Color.black.ignoresSafeArea())
        .onAppear { image = Look.shared.idleOriginalPath.flatMap { UIImage(contentsOfFile: $0) } }
    }

    private var window: some View {
        Color.black
            .aspectRatio(16 / 9, contentMode: .fit)
            .overlay {
                GeometryReader { geo in
                    ZStack {
                        if let image {
                            let size = shown(image, in: geo.size, zoom: zoom)
                            Image(uiImage: image).resizable()
                                .frame(width: size.width, height: size.height)
                                .offset(offset)
                        }
                    }
                    .frame(width: geo.size.width, height: geo.size.height)
                    .onAppear { box = geo.size }
                    .onChange(of: geo.size) { _, s in
                        box = s
                        settle()
                    }
                }
            }
            .clipped()
            .overlay(Rectangle().strokeBorder(Palette.amber, lineWidth: 2))
            .contentShape(Rectangle())
            .gesture(drag.simultaneously(with: pinch))
    }

    private var drag: some Gesture {
        DragGesture()
            .onChanged { g in
                let moved = CGSize(width: startOffset.width + g.translation.width, height: startOffset.height + g.translation.height)
                offset = clamped(moved, zoom)
            }
            .onEnded { _ in startOffset = offset }
    }

    private var pinch: some Gesture {
        MagnifyGesture()
            .onChanged { g in
                zoom = min(5, max(1, startZoom * g.magnification))
                offset = clamped(offset, zoom)
            }
            .onEnded { _ in
                startZoom = zoom
                startOffset = offset
            }
    }

    private func settle() {
        offset = clamped(offset, zoom)
        startOffset = offset
    }

    /// Taille de la photo à l'écran : elle remplit le cadre, fois l'agrandissement.
    private func shown(_ img: UIImage, in f: CGSize, zoom z: CGFloat) -> CGSize {
        guard img.size.width > 0, img.size.height > 0 else { return .zero }
        let k = max(f.width / img.size.width, f.height / img.size.height) * z
        return CGSize(width: img.size.width * k, height: img.size.height * k)
    }

    private func clamped(_ o: CGSize, _ z: CGFloat) -> CGSize {
        guard let image else { return .zero }
        let s = shown(image, in: box, zoom: z)
        let mx = max(0, (s.width - box.width) / 2)
        let my = max(0, (s.height - box.height) / 2)
        return CGSize(width: min(mx, max(-mx, o.width)), height: min(my, max(-my, o.height)))
    }

    /// Le cadre, en parts de la photo (0 à 1).
    private func part() -> CGRect {
        let full = CGRect(x: 0, y: 0, width: 1, height: 1)
        guard let image else { return full }
        let s = shown(image, in: box, zoom: zoom)
        guard s.width > 0, s.height > 0 else { return full }
        let x = ((s.width - box.width) / 2 - offset.width) / s.width
        let y = ((s.height - box.height) / 2 - offset.height) / s.height
        return CGRect(x: x, y: y, width: box.width / s.width, height: box.height / s.height).intersection(full)
    }
}
