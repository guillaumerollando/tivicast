import SwiftUI
import PhotosUI
import TVCastKit

/// La fenêtre Ambiance d'Android : mes ambiances / idées, photos ou visualiseurs, musique, affichage, puis
/// « Lancer sur la télé ». Sans le pack soutien : les idées toutes faites, le reste se voit avec un cadenas.
struct AmbianceSheet: View {
    @EnvironmentObject var cast: CastController
    @EnvironmentObject var nav: Nav
    @ObservedObject var amb = AmbianceEngine.shared
    @ObservedObject var pack = Supporter.shared
    @Environment(\.dismiss) private var dismiss
    @State private var photoItems: [PhotosPickerItem] = []
    @State private var pickingPhotos = false
    @State private var saving = false
    @State private var presetName = ""

    private var unlocked: Bool { pack.unlocked }

    var body: some View {
        AppSheet(title: tr("amb_title"), large: true) {
            VStack(alignment: .leading, spacing: 6) {
                HStack(spacing: 10) {
                    Image(systemName: "sparkles").foregroundStyle(.white)
                    Text(tr("amb_title")).font(AppFont.titleLarge).foregroundStyle(.white)
                }
                Text(tr("amb_sub")).font(AppFont.bodyMedium).foregroundStyle(.white.opacity(0.85))
            }
            .padding(18)
            .frame(maxWidth: .infinity, alignment: .leading)
            .background(tileGradient(ActionColors.ambiance), in: RoundedRectangle(cornerRadius: Radius.panel))

            AmbCard(icon: "heart.fill", title: tr(unlocked || !amb.presets.isEmpty ? "amb_presets" : "amb_ideas")) {
                if !amb.presets.isEmpty {
                    ScrollView(.horizontal, showsIndicators: false) {
                        HStack(spacing: 10) {
                            ForEach(amb.presets) { p in
                                // Rien ne part sans « Lancer sur la télé » : on charge seulement ses réglages.
                                Button { amb.applyPreset(p) } label: {
                                    IdeaTile(title: p.name, sub: p.mood.label, icon: p.theme.icon, color: ActionColors.ambiance, selected: amb.matches(p))
                                }
                                .buttonStyle(PressStyle())
                                .contextMenu { Button(role: .destructive) { amb.deletePreset(p) } label: { Label(tr("amb_radio_forget"), systemImage: "trash") } }
                            }
                        }
                    }
                    Text(tr("amb_ideas")).font(AppFont.labelLarge).foregroundStyle(Palette.muted)
                } else if unlocked {
                    AmbNote(text: tr("amb_presets_hint"))
                }
                if !unlocked { AmbNote(text: tr("amb_free_hint")) }
                ScrollView(.horizontal, showsIndicators: false) {
                    HStack(spacing: 10) {
                        ForEach(AmbIdea.all) { idea in
                            let fav = amb.isFavorite(idea)
                            Button { amb.apply(idea) } label: {
                                IdeaTile(title: idea.theme.label, sub: idea.mood.label, icon: idea.theme.icon, color: idea.color, selected: amb.matches(idea))
                            }
                            .buttonStyle(PressStyle())
                            // Étoile gratuite : l'idée va dans les favoris de l'accueil, comme une chaîne ou un site.
                            .overlay(alignment: .topTrailing) {
                                Button { amb.toggleFavorite(idea) } label: {
                                    Image(systemName: fav ? "star.fill" : "star").font(.system(size: 16, weight: .semibold))
                                        .foregroundStyle(fav ? Palette.amber : .white)
                                        .frame(width: 40, height: 40)
                                }
                                .accessibilityLabel(tr(fav ? "cd_bookmark_remove" : "cd_bookmark_add"))
                            }
                        }
                    }
                }
                Text(tr("amb_idea_star_hint")).font(AppFont.bodySmall).foregroundStyle(Palette.muted)
            }

            // Le reste est facultatif : dit comme tel, sous les idées.
            Text(tr("amb_customize")).font(AppFont.section).displayTracking(20).padding(.top, 6).accessibilityAddTraits(.isHeader)

            AmbCard(icon: "photo.on.rectangle", title: tr("amb_photos"), locked: !unlocked) {
                FlowLayout(spacing: 8) {
                    ForEach(AmbTheme.allCases, id: \.self) { t in
                        Chip(label: t.label, icon: t.icon, selected: amb.theme == t) {
                            if t == .mine && amb.myPhotos.isEmpty { pickingPhotos = true } else { amb.theme = t }
                        }
                    }
                }
                if amb.theme == .mine {
                    HStack {
                        Button(tr("style_photos")) { pickingPhotos = true }.font(AppFont.labelLarge)
                        Spacer()
                        Text(trp("style_photos_count", amb.myPhotos.count)).font(AppFont.bodyMedium).foregroundStyle(Palette.muted)
                    }
                }
                if amb.theme == .visualizer { VizPicker() }
            }
            .disabled(!unlocked)

            AmbMusicCard(locked: !unlocked).disabled(!unlocked)

            AmbCard(icon: "clock", title: tr("amb_display"), locked: !unlocked) {
                Toggle(tr("amb_clock"), isOn: Binding(get: { amb.clock || !unlocked }, set: { amb.clock = $0 }))
                    .font(AppFont.bodyLarge).tint(Palette.amber)
                let viz = amb.theme == .visualizer
                if !viz || amb.vizSet.count > 1 {
                    VStack(alignment: .leading, spacing: 4) {
                        Text(tr(viz ? "amb_viz_switch" : "amb_each") + " · " + Self.duration(amb.seconds)).font(AppFont.bodyMedium)
                        Slider(value: Binding(get: { Self.sliderValue(amb.seconds) }, set: { amb.seconds = Self.seconds(at: $0) }), in: 0...1)
                    }
                }
            }
            .disabled(!unlocked)

            VStack(spacing: Metrics.stack) {
                BigButton(text: tr(amb.running ? "amb_apply" : "amb_start"), icon: "tv", loading: amb.starting) { launch() }
                if unlocked {
                    BigButton(text: tr("amb_save_preset"), icon: "star", kind: .outlined) { presetName = amb.suggestedName; saving = true }
                }
                if cast.selected == nil { AmbNote(text: tr("notice_pick_tv")) }
                if let e = amb.error { Text(e).font(AppFont.bodyMedium).foregroundStyle(Palette.error) }
            }
            .padding(.top, 6)

            if !unlocked {
                VStack(alignment: .leading, spacing: 10) {
                    HStack(spacing: 10) { Image(systemName: "heart.fill").foregroundStyle(Palette.amber); Text(tr("pack_title")).font(AppFont.titleMedium) }
                    Text(tr("amb_pack_body")).font(AppFont.bodyMedium)
                    BigButton(text: pack.price.map { tr("pack_buy", $0) } ?? tr("pack_buy_noprice"), icon: "heart.fill", loading: pack.buying) { pack.buy() }
                }
                .padding(16)
                .background(Palette.primaryContainer.opacity(0.55), in: RoundedRectangle(cornerRadius: Radius.panel))
            }
            AmbNote(text: tr("amb_credits_note"))
        }
        .photosPicker(isPresented: $pickingPhotos, selection: $photoItems, maxSelectionCount: 30, matching: .images)
        .onChange(of: photoItems) { _, items in
            guard !items.isEmpty else { return }
            Task { await importPhotos(items); photoItems = [] }
        }
        .onAppear { amb.limitToIdeas() }
        .alert(tr("amb_save_preset"), isPresented: $saving) {
            TextField(tr("amb_preset_name"), text: $presetName)
            Button(tr("action_cancel"), role: .cancel) {}
            Button(tr("action_save")) { amb.savePreset(name: presetName) }
        } message: {
            Text(tr("amb_save_preset_sub"))
        }
    }

    private func launch() {
        RadioPreview.shared.stop()
        // Pas encore de télé choisie : on la choisit d'abord, et l'ambiance part aussitôt après.
        if cast.selected == nil {
            amb.startWhenTvChosen(cast: cast)
            dismiss()
            DispatchQueue.main.asyncAfter(deadline: .now() + 0.35) { nav.showTvs = true }
            return
        }
        amb.start(cast: cast)
        dismiss()
    }

    /// Photos de « Mes photos » : copiées dans l'appli, en JPEG (30 au plus, comme Android).
    private func importPhotos(_ items: [PhotosPickerItem]) async {
        let dir = FileManager.default.urls(for: .applicationSupportDirectory, in: .userDomainMask)[0].appendingPathComponent("ambiance-photos")
        try? FileManager.default.removeItem(at: dir)
        try? FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
        var paths: [String] = []
        for item in items {
            guard let data = try? await item.loadTransferable(type: Data.self), let img = UIImage(data: data),
                  let jpeg = AlbumImport.fitted(img, max: 2560).jpegData(compressionQuality: 0.9) else { continue }
            let u = dir.appendingPathComponent(UUID().uuidString + ".jpg")
            if (try? jpeg.write(to: u)) != nil { paths.append(u.path) }
        }
        amb.myPhotos = paths
        if !paths.isEmpty { amb.theme = .mine }
    }

    // Durée de chaque photo : de 10 s à 1 h, échelle douce.
    private static let steps = [10, 15, 20, 30, 45, 60, 90, 120, 180, 300, 600, 900, 1800, 3600]
    static func sliderValue(_ s: Int) -> Double { Double(steps.firstIndex { $0 >= s } ?? steps.count - 1) / Double(steps.count - 1) }
    static func seconds(at v: Double) -> Int { steps[Int((v * Double(steps.count - 1)).rounded())] }
    static func duration(_ s: Int) -> String {
        let f = DateComponentsFormatter()
        f.allowedUnits = s >= 3600 ? [.hour] : s >= 60 ? [.minute, .second] : [.second]
        f.unitsStyle = .short
        return f.string(from: TimeInterval(s)) ?? "\(s) s"
    }
}

/// Une rubrique de la fenêtre Ambiance (carte, titre, cadenas sans le pack).
struct AmbCard<Content: View>: View {
    let icon: String
    let title: String
    var locked = false
    @ViewBuilder var content: () -> Content

    var body: some View {
        VStack(alignment: .leading, spacing: 10) {
            HStack(spacing: 8) {
                Image(systemName: icon).foregroundStyle(ActionColors.ambiance)
                Text(title).font(AppFont.titleMedium)
                if locked { Image(systemName: "lock.fill").font(.system(size: 12)).foregroundStyle(Palette.muted).accessibilityLabel(tr("pack_locked")) }
            }
            content().opacity(locked ? 0.5 : 1)
        }
        .padding(16)
        .frame(maxWidth: .infinity, alignment: .leading)
        .background(Palette.surface, in: RoundedRectangle(cornerRadius: Radius.panel))
    }
}

struct AmbNote: View {
    let text: String
    var body: some View { Text(text).font(AppFont.bodySmall).foregroundStyle(Palette.muted) }
}

/// Carte d'une idée ou d'une ambiance gardée : sa couleur, son icône, images et musique.
struct IdeaTile: View {
    let title: String
    let sub: String
    let icon: String
    let color: Color
    let selected: Bool

    var body: some View {
        VStack(alignment: .leading, spacing: 4) {
            Image(systemName: icon).font(.system(size: 20, weight: .semibold)).foregroundStyle(.white)
            Spacer(minLength: 0)
            Text(title).font(AppFont.titleSmall).foregroundStyle(.white).lineLimit(1)
            Text(sub).font(AppFont.bodySmall).foregroundStyle(.white.opacity(0.85)).lineLimit(1)
        }
        .padding(12)
        .frame(width: 150, height: 96, alignment: .leading)
        .background(tileGradient(color), in: RoundedRectangle(cornerRadius: Radius.card))
        .overlay(RoundedRectangle(cornerRadius: Radius.card).strokeBorder(.white, lineWidth: selected ? 3 : 0))
    }
}

/// Choix des visualiseurs : un seul reste affiché, plusieurs passent à tour de rôle.
struct VizPicker: View {
    @ObservedObject var amb = AmbianceEngine.shared
    /// Le dernier visualiseur touché : sa description s'affiche.
    @State private var last: String?

    var body: some View {
        let shown = last ?? amb.vizSet.first ?? Visualizer.allStyles[0]
        VStack(alignment: .leading, spacing: 8) {
            Text(tr("amb_viz_hint")).font(AppFont.bodySmall).foregroundStyle(Palette.muted)
            FlowLayout(spacing: 8) {
                ForEach(Visualizer.allStyles, id: \.self) { s in
                    let on = amb.vizSet.contains(s)
                    Chip(label: tr(Visualizer.labelKey(s)), selected: on) {
                        last = s
                        if on { if amb.vizSet.count > 1 { amb.vizSet.removeAll { $0 == s } } } else { amb.vizSet.append(s) }
                    }
                }
            }
            HStack {
                Button(tr("amb_viz_all")) { amb.vizSet = Visualizer.allStyles }.font(AppFont.labelLarge)
                Spacer()
                Button(tr("amb_viz_one")) { amb.vizSet = [shown] }.font(AppFont.labelLarge)
            }
            Text(tr(Visualizer.labelKey(shown)) + " · " + tr(Visualizer.descKey(shown))).font(AppFont.bodySmall).foregroundStyle(Palette.muted)
            HStack(spacing: 10) {
                Image(systemName: "battery.25percent").foregroundStyle(Palette.teal)
                Text(tr("amb_viz_battery")).font(AppFont.bodySmall)
            }
            .padding(12)
            .frame(maxWidth: .infinity, alignment: .leading)
            .background(Palette.secondaryContainer.opacity(0.5), in: RoundedRectangle(cornerRadius: Radius.row))
            if amb.mood == .none { Text(tr("amb_viz_need_music")).font(AppFont.bodySmall).foregroundStyle(Palette.error) }
        }
    }
}

/// « Mes radios » : chercher une radio par son nom dans l'annuaire libre Radio Browser, ou coller son adresse.
struct RadioSearchSheet: View {
    @ObservedObject var amb = AmbianceEngine.shared
    @Environment(\.dismiss) private var dismiss
    @State private var query = ""
    @State private var results: [Radio.Station] = []
    @State private var searching = false

    var body: some View {
        AppSheet(title: tr("amb_add_radio")) {
            TextField(tr("amb_radio_search"), text: $query)
                .autocorrectionDisabled()
                .padding(14)
                .background(Palette.surfaceHigh, in: RoundedRectangle(cornerRadius: Radius.row))
                .onSubmit { search() }
            if searching { ProgressView().frame(maxWidth: .infinity) }
            if query.hasPrefix("http") {
                BigButton(text: tr("amb_radio_url"), icon: "link", kind: .tonal) {
                    add(Radio.Station(name: Bookmark.host(query), url: query))
                }
            }
            PreviewFailedNote()
            if short && !amb.myRadios.isEmpty {
                Text(tr("amb_my_radios")).font(AppFont.titleSmall).foregroundStyle(Palette.amber)
            }
            ForEach(short ? amb.myRadios : results, id: \.url) { st in row(st) }
        }
        .onDisappear { RadioPreview.shared.stop() }
        .task(id: query) {
            try? await Task.sleep(nanoseconds: 500_000_000)
            if !Task.isCancelled { search() }
        }
    }

    /// Rien de tapé : on montre « Mes radios ».
    private var short: Bool { query.trimmingCharacters(in: .whitespaces).count < 2 }

    /// Une radio : la toucher la choisit ; ▶ la fait écouter sur le téléphone.
    private func row(_ st: Radio.Station) -> some View {
        HStack(spacing: 4) {
            Button { add(st) } label: {
                HStack(spacing: 12) {
                    SiteIcon(host: Bookmark.host(st.url), size: 32, icon: st.logo)
                    VStack(alignment: .leading) {
                        Text(st.name).font(AppFont.bodyLarge).foregroundStyle(Palette.onSurface).lineLimit(1)
                        if let c = st.country { Text(c).font(AppFont.bodySmall).foregroundStyle(Palette.muted) }
                    }
                    Spacer()
                }
                .padding(.vertical, 6)
                .contentShape(Rectangle())
            }
            .buttonStyle(.plain)
            PreviewButton(url: st.url)
            if short { ForgetRadioButton(station: st) }
        }
    }

    private func add(_ st: Radio.Station) {
        amb.pickRadio(st)
        dismiss()
    }

    private func search() {
        let q = query.trimmingCharacters(in: .whitespaces)
        guard q.count >= 2, !q.hasPrefix("http") else { return }
        searching = true
        Task {
            results = await RadioDirectory.search(q)
            searching = false
        }
    }
}

/// L'annuaire libre Radio Browser (sans clé ni compte) : les radios MP3 ou AAC d'un nom, les plus écoutées d'abord,
/// celles du pays du téléphone en tête.
enum RadioDirectory {
    static let mirrors = ["all.api.radio-browser.info", "de1.api.radio-browser.info", "de2.api.radio-browser.info", "fi1.api.radio-browser.info"]

    static func search(_ name: String) async -> [Radio.Station] {
        let enc = name.addingPercentEncoding(withAllowedCharacters: .alphanumerics) ?? name
        let cc = Locale.current.region?.identifier ?? ""
        var out: [Radio.Station] = []
        if cc.count == 2 { out += await query("stations/search?name=\(enc)&countrycode=\(cc)&order=clickcount&reverse=true&limit=30&hidebroken=true") }
        out += await query("stations/search?name=\(enc)&order=clickcount&reverse=true&limit=60&hidebroken=true")
        let words = name.lowercased().split(separator: " ").map(String.init)
        var seen = Set<String>()
        return out.filter { st in
            let n = st.name.lowercased()
            return words.allSatisfy { n.contains($0) } && !st.name.hasPrefix("#") && seen.insert(n).inserted
        }.prefix(40).map { $0 }
    }

    private static func query(_ path: String) async -> [Radio.Station] {
        for h in mirrors {
            guard let u = URL(string: "https://\(h)/json/\(path)") else { continue }
            var r = URLRequest(url: u, timeoutInterval: 8)
            r.setValue("UniversalTVCast-iOS", forHTTPHeaderField: "User-Agent")
            guard let (data, _) = try? await URLSession.shared.data(for: r),
                  let a = (try? JSONSerialization.jsonObject(with: data)) as? [[String: Any]] else { continue }
            return a.compactMap { o in
                let codec = (o["codec"] as? String ?? "").uppercased()
                guard ["MP3", "AAC", "AAC+"].contains(codec) else { return nil }
                let url = (o["url_resolved"] as? String).flatMap { $0.isEmpty ? nil : $0 } ?? o["url"] as? String ?? ""
                let name = (o["name"] as? String ?? "").trimmingCharacters(in: .whitespaces)
                guard url.hasPrefix("http"), !name.isEmpty else { return nil }
                let logo = (o["favicon"] as? String).flatMap { $0.hasPrefix("http") ? $0 : nil }
                return Radio.Station(name: name, url: url, country: o["country"] as? String, logo: logo)
            }
        }
        return []
    }
}

/// L'écran Lecture pendant l'ambiance : l'aperçu, le thème, la radio et le morceau, photo suivante, changer, arrêter.
struct AmbiancePlayer: View {
    @EnvironmentObject var cast: CastController
    @ObservedObject var amb = AmbianceEngine.shared
    @State private var showSheet = false
    @State private var pickRadio = false

    var body: some View {
        // L'aperçu à gauche quand le téléphone est couché (PlayerLayout), comme sur Android.
        PlayerLayout {
                ZStack(alignment: .bottomLeading) {
                    if let p = amb.preview { Color.clear.overlay { Image(uiImage: p).resizable().scaledToFill() }.clipped() }
                    else { tileGradient(ActionColors.ambiance) }
                    LinearGradient(colors: [.clear, .black.opacity(0.7)], startPoint: .center, endPoint: .bottom)
                    HStack(spacing: 8) {
                        if amb.starting { ProgressView().tint(.white) } else { EqualizerBars(active: cast.phase == .playing, color: .white) }
                        Text(amb.starting ? tr("amb_preparing") : phaseLabel(cast) + (cast.selected.map { " · " + $0.name } ?? ""))
                            .font(AppFont.labelLarge).foregroundStyle(.white)
                    }
                    .padding(18)
                }
                .aspectRatio(16 / 9, contentMode: .fit)
                .frame(maxWidth: .infinity)
                .clipShape(RoundedRectangle(cornerRadius: Radius.hero))
        } controls: {
                if let n = amb.now {
                    Text(tr("amb_title") + " · " + n.theme.label).font(AppFont.titleLarge).displayTracking(22)
                    if let st = n.station {
                        Label(st, systemImage: "radio").font(AppFont.bodyMedium).foregroundStyle(Palette.muted)
                    }
                    if let t = n.track {
                        Label(t, systemImage: "music.note").font(AppFont.bodyLarge).foregroundStyle(Palette.onSurface)
                    }
                    if let c = n.credit { Text(c).font(AppFont.bodySmall).foregroundStyle(Palette.muted) }
                }
                if let e = amb.error ?? cast.error {
                    InfoCard(title: nil, text: e, icon: "exclamationmark.circle", tone: .problem, onDismiss: { amb.error = nil; cast.error = nil })
                }

                HStack(spacing: 10) {
                    BigButton(text: tr(amb.now?.theme == .visualizer ? "viz_next" : "amb_next"), icon: "forward.fill", kind: .tonal) { amb.skip() }
                    if !amb.radioChoices.isEmpty {
                        BigButton(text: tr("amb_pick_radio"), icon: "radio", kind: .tonal) { pickRadio = true }
                    }
                }
                BigButton(text: tr("amb_change"), icon: "slider.horizontal.3", kind: .outlined) { showSheet = true }
                BigButton(text: tr("action_stop"), icon: "stop.fill") { amb.stop(cast: cast) }
        }
        .sheet(isPresented: $showSheet) { AmbianceSheet() }
        .confirmationDialog(tr("amb_pick_radio"), isPresented: $pickRadio) {
            ForEach(amb.radioChoices, id: \.url) { st in Button(st.name) { amb.switchRadio(st) } }
        }
    }
}

/// Rangée qui passe à la ligne (pastilles de choix).
struct FlowLayout: Layout {
    var spacing: CGFloat = 8

    func sizeThatFits(proposal: ProposedViewSize, subviews: Subviews, cache: inout ()) -> CGSize {
        let width = proposal.width ?? .infinity
        var x: CGFloat = 0, y: CGFloat = 0, row: CGFloat = 0, maxX: CGFloat = 0
        for s in subviews {
            let size = s.sizeThatFits(.unspecified)
            if x > 0 && x + size.width > width { x = 0; y += row + spacing; row = 0 }
            x += size.width + spacing
            row = max(row, size.height)
            maxX = max(maxX, x - spacing)
        }
        return CGSize(width: proposal.width ?? maxX, height: y + row)
    }

    func placeSubviews(in bounds: CGRect, proposal: ProposedViewSize, subviews: Subviews, cache: inout ()) {
        var x = bounds.minX, y = bounds.minY, row: CGFloat = 0
        for s in subviews {
            let size = s.sizeThatFits(.unspecified)
            if x > bounds.minX && x + size.width > bounds.maxX { x = bounds.minX; y += row + spacing; row = 0 }
            s.place(at: CGPoint(x: x, y: y), proposal: ProposedViewSize(size))
            x += size.width + spacing
            row = max(row, size.height)
        }
    }
}
