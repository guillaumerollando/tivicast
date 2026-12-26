import SwiftUI
import TVCastKit

// « Réseau » (`ui/NetworkScreen.kt`, NetworkDialogs.kt, NetworkHelp.kt) : les ordinateurs, NAS et serveurs
// multimédias de la maison. On les trouve tout seuls, on parcourt leurs dossiers (mur d'affiches, séries par saison)
// et on envoie une vidéo à la télé d'un appui. Les appareils déjà ouverts sont retenus.

/// Ce que le reste de l'appli demande au réseau (onglet Rechercher, démo) : les appareils retenus.
@MainActor
final class NetworkModel: ObservableObject {
    static let shared = NetworkModel()
    /// Appareils retenus (serveurs multimédias et ordinateurs).
    @Published private(set) var servers: [LanStore.Saved] = []
    @Published var message: String?

    init() { servers = LanStore.readSaved() }

    func reload() { servers = LanStore.readSaved() }

    /// Ajout par adresse (« 192.168.1.40 », « nas:8200 », « \\PC\Films ») ; vrai si quelque chose répond.
    @discardableResult
    func addByAddress(_ text: String) async -> LanDevice? {
        guard let d = await LanAdd.find(text) else { message = tr("net_add_none"); return nil }
        // Ordinateur avec Tivicast : retenu seulement une fois relié.
        if d.kind == .pc { message = nil; return d }
        let store = LanStore.shared
        let old = store.find(d.kind, d.host, d.port)
        var s = old ?? LanStore.Saved(kind: d.kind, name: d.name, host: d.host, port: d.port)
        s.location = d.location ?? old?.location
        s.share = d.share ?? old?.share
        store.save(s, password: nil)
        message = nil
        return d
    }
}

/// Trouver ce qui répond à une adresse tapée : serveur multimédia ou dossiers partagés.
enum LanAdd {
    static func find(_ address: String) async -> LanDevice? {
        guard let parsed = Lan.parseAddress(address) else { return nil }
        let host0 = parsed.host, port = parsed.port
        let share = Lan.parseShare(address)
        let host = await Task.detached { Lan.resolve(host0) }.value ?? host0
        // Le programme Tivicast de l'ordinateur d'abord : rien à régler, pas de mot de passe.
        if share == nil, let pc = await PcLink.shared.probe(host, port: port > 0 ? port : PcLink.defaultPort) {
            return LanDevice(kind: .pc, name: pc.name, host: pc.id)
        }
        // Port donné : serveur multimédia d'abord (8200, 9000…), sinon dossiers partagés. Sans port : partage d'abord.
        func dlna() async -> LanDevice? {
            await MediaServers.probe(host, port: port > 0 ? port : nil).map { LanDevice.of($0) }
        }
        func smb() async -> LanDevice? {
            let open = await Task.detached { LocalNet.portOpen(host, port > 0 ? port : 445, timeoutMs: 1500) }.value
            guard open else { return nil }
            var name = host0
            if host == host0 { name = await Task.detached { LanSmb.netbiosName(host) }.value ?? host }
            return LanDevice(kind: .share, name: name, host: host, port: port, share: share)
        }
        if port > 0 && share == nil {
            if let d = await dlna() { return d }
            return await smb()
        }
        if let d = await smb() { return d }
        return await dlna()
    }
}

/// Un dossier ouvert : l'appareil, l'endroit (identifiant DLNA ou chemin du partage) et son nom affiché.
private struct Place: Equatable {
    var device: LanDevice
    var ref: String?
    var title: String
}

/// L'écran « Réseau », plein écran par-dessus l'appli.
struct NetworkScreen: View {
    @Environment(\.dismiss) private var dismiss
    @EnvironmentObject var cast: CastController
    @ObservedObject private var store = LanStore.shared
    @ObservedObject private var lib = Videotheque.shared
    @ObservedObject private var pcs = PcLink.shared
    @ObservedObject private var lanNav = LanNav.shared
    @State private var linkFor: PcToLink?
    @State private var devices: [LanDevice] = []
    @State private var scanning = false
    @State private var path: [Place] = []
    @State private var entries: [LanFile]?
    @State private var loading = false
    @State private var error: String?
    @State private var loginFor: LanDevice?
    @State private var adding = false
    @State private var query = ""
    @State private var styleFolder: LanStore.Folder?
    @State private var toast: String?
    /// Arrivé par un favori de l'accueil : revenir au premier niveau ramène à l'accueil.
    @State private var startedInFolder = false
    @State private var openTask: Task<Void, Never>?

    var body: some View {
        ZStack(alignment: .bottom) {
            AmbientBackdrop(image: nil)
            VStack(spacing: 0) {
                header
                if path.isEmpty { deviceList } else { folderContent }
            }
            if let toast {
                Text(toast).font(AppFont.bodyMedium).foregroundStyle(Palette.onSurface)
                    .padding(.horizontal, 16).padding(.vertical, 12)
                    .background(Palette.surfaceHighest, in: Capsule())
                    .padding(.bottom, 32)
                    .transition(.opacity)
            }
        }
        .background(Palette.background.ignoresSafeArea())
        .task { await start() }
        .onAppear { PcLink.shared.discover(true) }
        .onDisappear { PcLink.shared.discover(false) }
        // Ordinateurs avec le programme Tivicast : ils s'annoncent eux-mêmes.
        .onChange(of: pcs.found, initial: true) { _, found in
            for f in found { addDevice(LanDevice(kind: .pc, name: store.find(.pc, f.id, -1)?.name ?? f.name, host: f.id)) }
        }
        // Le contenu d'un PC vient de changer : le dossier ouvert suit, sans clignoter.
        .onChange(of: pcs.changes) { _, _ in
            guard let p = path.last, p.device.kind == .pc, entries != nil else { return }
            Task {
                if let list = try? await LanBrowser.list(p.device, p.ref), path.last == p { entries = list }
            }
        }
        // QR code lu par l'appareil photo.
        .onChange(of: lanNav.pendingInvite, initial: true) { _, i in
            guard let i else { return }
            lanNav.pendingInvite = nil
            linkFor = PcToLink(name: i.name, invite: i)
        }
        .sheet(item: $linkFor) { pc in
            PcLinkSheet(pc: pc) { d in
                linkFor = nil
                show(tr("pc_link_ok", d.name))
                addDevice(d)
                go(Place(device: d, ref: nil, title: d.name))
            }
        }
        .sheet(item: $loginFor) { d in
            LoginSheet(device: d) {
                loginFor = nil
                go(Place(device: d, ref: nil, title: d.name))
            }
        }
        .sheet(isPresented: $adding) {
            AddDeviceSheet { d in
                adding = false
                if d.kind == .pc {
                    addDevice(d)
                    if store.find(.pc, d.host, -1) == nil { askLink(d) } else { go(Place(device: d, ref: nil, title: d.name)) }
                    return
                }
                devices.removeAll { $0.kind == d.kind && $0.host == d.host && $0.port == d.port }
                devices.append(d)
                go(Place(device: d, ref: nil, title: d.name))
            }
        }
        .sheet(item: $styleFolder) { f in FolderStyleSheet(folder: f, justAdded: true) }
    }

    // MARK: En-tête

    private var header: some View {
        VStack(alignment: .leading, spacing: 2) {
            HStack(spacing: 4) {
                Button { back() } label: {
                    Image(systemName: "chevron.left").font(.system(size: 18, weight: .semibold)).frame(width: 44, height: 44)
                }
                .accessibilityLabel(tr("cd_back"))
                Text(path.last?.title ?? tr("home_network")).font(AppFont.titleLarge).displayTracking(22).lineLimit(1)
                    .frame(maxWidth: .infinity, alignment: .leading)
                actions
            }
            .foregroundStyle(Palette.onSurface)
            if !path.isEmpty { breadcrumb.padding(.leading, 48) }
        }
        .padding(.horizontal, 8)
        .padding(.bottom, 4)
    }

    @ViewBuilder private var actions: some View {
        // Tri et « masquer les vus », quand le dossier contient des vidéos.
        if (entries ?? []).contains(where: { $0.kind == .video }) { sortMenu }
        if let p = path.last {
            // Maison : ce dossier (ou tout l'appareil) remplit l'accueil de ses films et séries.
            let homeOn = lib.isRoot(p.device, p.ref)
            Button {
                lib.toggle(p.device, ref: p.ref, title: p.title)
                show(tr(homeOn ? "lib_off_home" : "lib_on_home"))
            } label: {
                Image(systemName: homeOn ? "house.fill" : "house").foregroundStyle(homeOn ? Palette.amber : Palette.onSurface)
                    .frame(width: 40, height: 44)
            }
            .accessibilityLabel(tr(homeOn ? "lib_remove_home" : "lib_show_on_home"))
            // ★ : le dossier ressort dans « Mes favoris » sur l'accueil (l'appareil entier aussi).
            let ref = p.ref ?? ""
            let on = store.isFolder(p.device, ref)
            Button {
                // Juste ajouté : on propose de le personnaliser (nom, icône, couleur), sans obligation.
                if store.toggleFolder(p.device, ref: ref, title: p.title) {
                    styleFolder = store.folders.last
                }
            } label: {
                Image(systemName: on ? "star.fill" : "star").foregroundStyle(on ? Palette.amber : Palette.onSurface)
                    .frame(width: 40, height: 44)
            }
            .accessibilityLabel(tr(on ? "cd_bookmark_remove" : "cd_bookmark_add"))
        } else if !scanning {
            Button { Task { await scan() } } label: { Image(systemName: "arrow.clockwise").frame(width: 40, height: 44) }
                .accessibilityLabel(tr("tv_search_again"))
        }
    }

    /// Comme l'explorateur de Windows : un tri et sa flèche ; retoucher le tri choisi inverse le sens. Un nouveau tri
    /// part dans son sens naturel (nom de A à Z ; ajout, année et note : les plus récents ou les mieux notés d'abord).
    private var sortMenu: some View {
        Menu {
            ForEach(["name", "recent", "year", "rating"], id: \.self) { k in
                Button {
                    if store.sort == k { store.sortDesc.toggle() } else { store.sort = k; store.sortDesc = k != "name" }
                } label: {
                    if store.sort == k {
                        Label(sortLabel(k) + " · " + tr(store.sortDesc ? "lan_sort_desc" : "lan_sort_asc"),
                              systemImage: store.sortDesc ? "arrow.up" : "arrow.down")
                    } else {
                        Text(sortLabel(k))
                    }
                }
            }
            Divider()
            Toggle(tr("lan_hide_watched"), isOn: $store.hideWatched)
            Toggle(tr("lan_show_details"), isOn: $store.showDetails)
        } label: {
            Image(systemName: "arrow.up.arrow.down").frame(width: 40, height: 44)
        }
        .accessibilityLabel(tr("lan_sort"))
    }

    private func sortLabel(_ k: String) -> String {
        switch k {
        case "recent": return tr("lan_sort_recent")
        case "year": return tr("lan_sort_year")
        case "rating": return tr("lan_sort_rating")
        default: return tr("lan_sort_name")
        }
    }

    /// Où l'on est : « NAS › Séries › Saison 1 », chaque étape touchable pour y remonter.
    private var breadcrumb: some View {
        var steps: [(Int, String)] = []
        if let first = path.first, first.ref != nil { steps.append((-1, first.device.name)) }
        for (i, p) in path.enumerated() { steps.append((i, p.title)) }
        return ScrollView(.horizontal, showsIndicators: false) {
            HStack(spacing: 0) {
                ForEach(steps.indices, id: \.self) { n in
                    let step = steps[n]
                    let last = n == steps.count - 1
                    Button(step.1) { pick(step.0) }
                        .font(AppFont.bodySmall).lineLimit(1)
                        .foregroundStyle(last ? Palette.muted : Palette.amber)
                        .disabled(last)
                    if !last { Text(" › ").font(AppFont.bodySmall).foregroundStyle(Palette.muted) }
                }
            }
        }
        .opacity(steps.count < 2 ? 0 : 1)
        .frame(height: steps.count < 2 ? 0 : 20)
    }

    // MARK: Appareils

    private var deviceList: some View {
        let saved = Set(store.saved.map(\.key))
        let sorted = devices.sorted { a, b in
            let sa = saved.contains(a.key), sb = saved.contains(b.key)
            if sa != sb { return sa }
            return a.name.lowercased() < b.name.lowercased()
        }
        return ScrollView {
            VStack(alignment: .leading, spacing: Metrics.stack) {
                HStack {
                    SectionTitle(tr("net_found")).padding(.horizontal, -Metrics.edge)
                    if scanning {
                        ProgressView().controlSize(.small)
                        Text(tr("net_searching")).font(AppFont.bodySmall).foregroundStyle(Palette.muted)
                    }
                }
                ForEach(sorted) { d in deviceRow(d, saved: saved.contains(d.key)) }
                if let error {
                    Text(error).font(AppFont.bodyMedium).foregroundStyle(Palette.error).padding(.vertical, 8)
                }
                if devices.isEmpty && !scanning {
                    Text(tr("net_none")).font(AppFont.bodyMedium).foregroundStyle(Palette.muted).padding(.vertical, 8)
                }
                Button { adding = true } label: {
                    Label(tr("net_add"), systemImage: "plus").font(AppFont.labelLarge)
                }
                .padding(.vertical, 8)
                // Le plus simple : le programme Tivicast sur l'ordinateur (toujours proposé, comme sur Android).
                ComputerAppCard()
                ShareHelp(startOpen: devices.isEmpty && !scanning)
            }
            .padding(.horizontal, Metrics.edge)
            .padding(.bottom, 24)
        }
    }

    private func deviceRow(_ d: LanDevice, saved: Bool) -> some View {
        Button {
            if d.kind == .pc && (!saved || pcs.status[d.host] == .removed) { askLink(d) } else { go(Place(device: d, ref: nil, title: d.name)) }
        } label: {
            HStack(spacing: 14) {
                IconBadge(icon: d.kind == .mediaServer ? "server.rack" : "desktopcomputer")
                VStack(alignment: .leading, spacing: 2) {
                    Text(d.name).font(AppFont.titleSmall).foregroundStyle(Palette.onSurface).lineLimit(1)
                    Text(subtitle(d, saved: saved))
                        .font(AppFont.bodySmall).foregroundStyle(Palette.muted).lineLimit(1)
                }
                .frame(maxWidth: .infinity, alignment: .leading)
            }
            .padding(14)
            .background(Palette.surfaceHigh, in: RoundedRectangle(cornerRadius: Radius.card))
            .contentShape(Rectangle())
        }
        .buttonStyle(PressStyle())
        .contextMenu {
            if saved {
                Button(role: .destructive) {
                    if d.kind == .pc {
                        PcLink.shared.forget(d.host)
                        if !pcs.found.contains(where: { $0.id == d.host }) { devices.removeAll { $0.key == d.key } }
                    } else {
                        store.forget(d.key)
                        LanSmb.closeAll()
                    }
                } label: { Label(tr("net_forget"), systemImage: "trash") }
            }
        }
    }

    /// « Serveur multimédia · 192.168.1.40 » ; un PC : « Tivicast sur cet ordinateur · Connecté ».
    private func subtitle(_ d: LanDevice, saved: Bool) -> String {
        guard d.kind == .pc else { return tr(d.kind == .mediaServer ? "net_media_server" : "net_shared_folders") + " · " + (d.model ?? d.address) }
        let s = pcs.status[d.host]
        let state: String
        if !saved || s == .removed { state = "pc_to_link" }
        else if s == .online { state = "pc_online" }
        else if s == .paused { state = "pc_paused" }
        else if s == .offline { state = "pc_off" }
        else { state = "pc_connecting" }
        return tr("pc_app") + " · " + tr(state)
    }

    /// Relier ce PC : il faut qu'il soit en vue sur le réseau (le code se vérifie avec son certificat).
    private func askLink(_ d: LanDevice) {
        if let f = pcs.found.first(where: { $0.id == d.host }) { linkFor = PcToLink(name: d.name, found: f) }
        else { error = tr("pc_err_off") }
    }

    // MARK: Dossier ouvert

    @ViewBuilder private var folderContent: some View {
        if loading {
            ProgressView().frame(maxWidth: .infinity, maxHeight: .infinity)
        } else if let error {
            Text(error).font(AppFont.bodyLarge).foregroundStyle(Palette.error).padding(16)
            Spacer()
        } else if let all = entries {
            if all.isEmpty {
                Text(tr("net_empty_folder")).font(AppFont.bodyLarge).foregroundStyle(Palette.muted).padding(16)
                Spacer()
            } else {
                // Dossier bien rempli : une recherche en pilule. Les images restent (ce sont les affiches).
                if all.filter({ $0.kind != .photo }).count > 12 { searchPill }
                let q = LanText.fold(query.trimmingCharacters(in: .whitespaces))
                let shown = q.isEmpty ? all : all.filter { e in
                    e.kind == .photo || LanText.fold(e.name).replacingOccurrences(of: "[._]+", with: " ", options: .regularExpression).contains(q)
                }
                LanFolderView(entries: shown, parents: path.map(\.title),
                              onFolder: { f in if let d = f.device { go(Place(device: d, ref: f.ref, title: f.name)) } },
                              onPlay: { e, list, infos in play(e, list, infos) })
            }
        } else {
            Spacer()
        }
    }

    private var searchPill: some View {
        HStack(spacing: 10) {
            Image(systemName: "magnifyingglass").foregroundStyle(Palette.muted)
            TextField(tr("xtream_search"), text: $query).autocorrectionDisabled().submitLabel(.search)
            if !query.isEmpty {
                Button { query = "" } label: { Image(systemName: "xmark.circle.fill").foregroundStyle(Palette.muted) }
                    .accessibilityLabel(tr("cd_clear"))
            }
        }
        .font(AppFont.bodyLarge)
        .padding(.horizontal, 16).frame(height: 44)
        .background(Palette.surfaceHigh.opacity(0.9), in: Capsule())
        .padding(.horizontal, Metrics.edge).padding(.bottom, 6)
    }

    // MARK: Actions

    private func start() async {
        // Ouvert depuis un dossier favori de l'accueil (ou une série) : directement dedans.
        if let f = LanNav.shared.pendingFolder {
            LanNav.shared.pendingFolder = nil
            startedInFolder = true
            go(Place(device: f.device(), ref: f.ref.isEmpty ? nil : f.ref, title: f.title))
        }
        await scan()
    }

    private func addDevice(_ d: LanDevice) {
        if let i = devices.firstIndex(where: { $0.kind == d.kind && $0.host == d.host && ($0.port == d.port || d.kind == .mediaServer) }) {
            // Le nom donné par l'appareil remplace l'adresse affichée en attendant.
            if devices[i].name == devices[i].host || devices[i].server == nil {
                var x = d
                if d.name == d.host { x.name = devices[i].name }
                devices[i] = x
            }
        } else {
            devices.append(d)
        }
    }

    /// Appareils retenus d'abord (affichés tout de suite), puis recherche sur le réseau.
    private func scan() async {
        for s in store.saved where !devices.contains(where: { $0.kind == s.kind && $0.host == s.host }) {
            devices.append(s.device)
        }
        scanning = true
        await withTaskGroup(of: Void.self) { g in
            g.addTask {
                await MediaServers.discover(timeout: 4) { s in Task { @MainActor in addDevice(LanDevice.of(s)) } }
            }
            g.addTask {
                await LanSmb.discover { d in Task { @MainActor in addDevice(d) } }
            }
            // Serveurs retenus qui n'ont pas répondu à la recherche : on les interroge directement.
            for s in await MainActor.run(body: { store.saved.filter { $0.kind == .mediaServer } }) {
                g.addTask {
                    if let d = await LanDlna.find(s) { await MainActor.run { addDevice(d) } }
                }
            }
        }
        scanning = false
    }

    private func open(_ place: Place) {
        loading = true
        error = nil
        entries = nil
        query = ""
        openTask?.cancel()
        openTask = Task {
            do {
                let list = try await LanBrowser.list(place.device, place.ref)
                guard !Task.isCancelled, path.last == place else { return }
                entries = list
                loading = false
            } catch let e as PcError {
                guard path.last == place else { return }
                loading = false
                if e.needsLink && pcs.found.contains(where: { $0.id == place.device.host }) {
                    path.removeLast()
                    if path.isEmpty { entries = nil }
                    askLink(place.device)
                } else {
                    self.error = e.text
                }
            } catch LanSmb.Failure.needLogin {
                guard path.last == place else { return }
                loading = false
                if path.last == place { path.removeLast() }
                if path.isEmpty { entries = nil }
                loginFor = place.device
            } catch LanSmb.Failure.denied {
                guard path.last == place else { return }
                loading = false
                self.error = tr("net_login_denied")
            } catch LanSmb.Failure.unreachable {
                guard path.last == place else { return }
                loading = false
                self.error = tr("net_unreachable", place.device.name)
            } catch {
                guard path.last == place else { return }
                loading = false
                self.error = tr("net_error")
            }
        }
    }

    private func go(_ place: Place) {
        path.append(place)
        open(place)
    }

    private func up() {
        path.removeLast()
        if let last = path.last { open(last) } else { entries = nil; error = nil; loading = false }
    }

    private func pick(_ i: Int) {
        // i = -1 : la racine de l'appareil (arrivé directement dans un dossier favori).
        if i < 0, let d = path.first?.device {
            path = []
            startedInFolder = false
            go(Place(device: d, ref: nil, title: d.name))
            return
        }
        while path.count > i + 1 { path.removeLast() }
        if let last = path.last { open(last) }
    }

    private func back() {
        if path.isEmpty || (startedInFolder && path.count <= 1) { close() } else { up() }
    }

    private func close() {
        Nav.shared.showNetwork = false
        dismiss()
    }

    private func show(_ text: String) {
        withAnimation { toast = text }
        Task {
            try? await Task.sleep(nanoseconds: 2_200_000_000)
            withAnimation { if toast == text { toast = nil } }
        }
    }

    private func play(_ e: LanFile, _ all: [LanFile], _ infos: [String: Catalog.Info]) {
        guard let d = e.device else { return }
        switch e.kind {
        case .photo:
            // Photos du dossier en diaporama, à partir de celle touchée (copiées sur le téléphone d'abord).
            let photos = all.filter { $0.kind == .photo }
            Task {
                let files = await LanBrowser.photoFiles(photos, from: e)
                guard !files.isEmpty else { return }
                cast.openPhotos(files)
                Nav.shared.tab = .player
                close()
            }
            return
        case .video:
            // Toutes les vidéos du dossier sont retenues dans l'ordre : « Épisode suivant » et « Reprendre » les
            // rouvrent sans repasser par le dossier.
            let p = LanBrowser.playlist(all, device: d, infos: infos, from: e)
            cast.playNow(p.list[p.start].item)
        default:
            let m = LanMedia(url: LanBrowser.playUrl(e), title: e.name, mime: e.mime ?? Lan.mimeOf(e.name), fileName: e.name, poster: e.thumb)
            store.remember(m, device: d)
            cast.playNow(m.item)
        }
        close()
    }
}

// MARK: - Se connecter, ajouter un ordinateur

/// Se connecter à un dossier partagé : nom, mot de passe, « Retenir sur ce téléphone » (trousseau d'iOS).
struct LoginSheet: View {
    let device: LanDevice
    let onDone: () -> Void
    @Environment(\.dismiss) private var dismiss
    @State private var user = ""
    @State private var password = ""
    @State private var show = false
    @State private var remember = true
    @State private var busy = false
    /// Pourquoi l'accès a échoué (refusé, appareil qui ne répond pas, autre).
    @State private var failed: String?
    @FocusState private var focus: Int?

    var body: some View {
        NavigationStack {
            ScrollView {
                VStack(alignment: .leading, spacing: 12) {
                    Text(tr("net_login_help")).font(AppFont.bodyMedium).foregroundStyle(Palette.muted)
                    field {
                        TextField(tr("net_user"), text: $user)
                            .textContentType(.username).keyboardType(.emailAddress)
                            .textInputAutocapitalization(.never).autocorrectionDisabled()
                            .focused($focus, equals: 0).submitLabel(.next).onSubmit { focus = 1 }
                    }
                    field {
                        HStack {
                            Group {
                                if show { TextField(tr("net_password"), text: $password) }
                                else { SecureField(tr("net_password"), text: $password) }
                            }
                            .textContentType(.password).textInputAutocapitalization(.never).autocorrectionDisabled()
                            .focused($focus, equals: 1).submitLabel(.done).onSubmit { submit() }
                            Button { show.toggle() } label: { Image(systemName: show ? "eye.slash" : "eye").foregroundStyle(Palette.muted) }
                                .accessibilityLabel(tr("net_password"))
                        }
                    }
                    Toggle(tr("net_remember"), isOn: $remember).tint(Palette.amber).font(AppFont.bodyMedium)
                    if let failed { Text(failed).font(AppFont.bodyMedium).foregroundStyle(Palette.error) }
                    BigButton(text: tr("net_login"), icon: "lock.open", enabled: !busy && !user.trimmingCharacters(in: .whitespaces).isEmpty,
                              loading: busy) { submit() }
                        .padding(.top, 6)
                }
                .padding(Metrics.sheetEdge)
            }
            .background(Palette.surfaceLow.ignoresSafeArea())
            .navigationTitle(tr("net_login_title", device.name))
            .navigationBarTitleDisplayMode(.inline)
            .toolbar { ToolbarItem(placement: .cancellationAction) { Button(tr("action_cancel")) { dismiss() } } }
        }
        .presentationDetents([.large])
        .presentationBackground(Palette.surfaceLow)
        .onAppear {
            user = LanStore.shared.find(.share, device.host, device.port)?.user ?? ""
            focus = user.isEmpty ? 0 : 1
        }
    }

    private func field<C: View>(@ViewBuilder _ c: () -> C) -> some View {
        c().font(AppFont.bodyLarge).padding(.horizontal, 14).frame(height: 52)
            .background(Palette.surfaceHighest, in: RoundedRectangle(cornerRadius: Radius.row))
    }

    private func submit() {
        guard !busy, !user.trimmingCharacters(in: .whitespaces).isEmpty else { return }
        busy = true
        failed = nil
        // « PC\nom » : le domaine est séparé de l'identifiant.
        let raw = user.trimmingCharacters(in: .whitespaces)
        var domain: String?
        var name = raw
        if let slash = raw.firstIndex(of: "\\") {
            domain = String(raw[..<slash])
            name = String(raw[raw.index(after: slash)...])
        }
        let pw = password, keep = remember, d = device
        Task {
            do {
                _ = try await LanSmb.login(d, user: name, password: pw, domain: domain, remember: keep)
                busy = false
                onDone()
            } catch {
                busy = false
                failed = Self.reason(error, d)
            }
        }
    }

    /// La cause, dite simplement : mot de passe refusé, appareil qui ne répond pas, ou autre chose (avec le détail).
    private static func reason(_ e: Error, _ d: LanDevice) -> String {
        switch e {
        case LanSmb.Failure.needLogin: return tr("net_login_failed")
        case LanSmb.Failure.denied: return tr("net_login_denied")
        case LanSmb.Failure.unreachable: return tr("net_unreachable", d.name)
        case LanSmb.Failure.badPath: return tr("net_error")
        default: return tr("net_login_error", e.localizedDescription)
        }
    }
}

/// Ajout à la main d'un ordinateur ou d'un NAS que la recherche ne trouve pas (autre réseau, nom inconnu…).
struct AddDeviceSheet: View {
    let onFound: (LanDevice) -> Void
    @Environment(\.dismiss) private var dismiss
    @State private var address = ""
    @State private var busy = false
    @State private var failed = false

    var body: some View {
        NavigationStack {
            VStack(alignment: .leading, spacing: 12) {
                TextField(tr("net_add_hint"), text: $address)
                    .keyboardType(.URL).textInputAutocapitalization(.never).autocorrectionDisabled()
                    .submitLabel(.done).onSubmit { submit() }
                    .onChange(of: address) { _, _ in failed = false }
                    .font(AppFont.bodyLarge).padding(.horizontal, 14).frame(height: 52)
                    .background(Palette.surfaceHighest, in: RoundedRectangle(cornerRadius: Radius.row))
                Text(tr("net_add_help")).font(AppFont.bodySmall).foregroundStyle(Palette.muted)
                if failed { Text(tr("net_add_none")).font(AppFont.bodyMedium).foregroundStyle(Palette.error) }
                BigButton(text: tr("action_ok"), enabled: !busy && !address.trimmingCharacters(in: .whitespaces).isEmpty, loading: busy) { submit() }
                Spacer()
            }
            .padding(Metrics.sheetEdge)
            .background(Palette.surfaceLow.ignoresSafeArea())
            .navigationTitle(tr("net_add"))
            .navigationBarTitleDisplayMode(.inline)
            .toolbar { ToolbarItem(placement: .cancellationAction) { Button(tr("action_cancel")) { dismiss() } } }
        }
        .presentationDetents([.medium])
        .presentationBackground(Palette.surfaceLow)
    }

    private func submit() {
        guard !busy else { return }
        busy = true
        let a = address
        Task {
            // Ajouté à la main : retenu tout de suite, même si l'identifiant reste à donner.
            let d = await NetworkModel.shared.addByAddress(a)
            busy = false
            if let d { onFound(d) } else { failed = true }
        }
    }
}

// MARK: - Aide

/// Comment partager un dossier depuis un ordinateur : Windows, Mac, Linux, NAS. Ouvert d'office tant que rien n'est trouvé.
struct ShareHelp: View {
    let startOpen: Bool
    @State private var open: Bool?

    var body: some View {
        let isOpen = open ?? startOpen
        VStack(alignment: .leading, spacing: 6) {
            Button { withAnimation { open = !isOpen } } label: {
                HStack {
                    Text(tr("net_help_title")).font(AppFont.titleSmall).foregroundStyle(Palette.onSurface)
                    Spacer()
                    Image(systemName: isOpen ? "chevron.up" : "chevron.down").foregroundStyle(Palette.muted)
                }
                .padding(16)
                .contentShape(Rectangle())
            }
            .buttonStyle(.plain)
            if isOpen {
                VStack(alignment: .leading, spacing: 6) {
                    Text(tr("net_help_intro")).font(AppFont.bodyMedium).foregroundStyle(Palette.muted)
                    // Chacun déplie seulement ce qui le concerne.
                    HelpBlock(title: "Windows", text: tr("net_help_windows"))
                    HelpBlock(title: "Mac", text: tr("net_help_mac"))
                    HelpBlock(title: "Linux", text: tr("net_help_linux"))
                    HelpBlock(title: tr("net_help_nas_title"), text: tr("net_help_nas"))
                }
                .padding(.horizontal, 16).padding(.bottom, 12)
            }
        }
        .background(Palette.surface, in: RoundedRectangle(cornerRadius: Radius.panel))
        .padding(.top, 8)
    }
}

/// Un système (Windows, Mac…) : replié, on ne déplie que le sien.
struct HelpBlock: View {
    let title: String
    let text: String
    @State private var open = false

    var body: some View {
        VStack(alignment: .leading, spacing: 0) {
            Button { withAnimation { open.toggle() } } label: {
                HStack {
                    Text(title).font(AppFont.labelLarge).foregroundStyle(Palette.amber)
                    Spacer()
                    Image(systemName: open ? "chevron.up" : "chevron.down").foregroundStyle(Palette.muted)
                }
                .padding(.horizontal, 14).padding(.vertical, 12)
                .contentShape(Rectangle())
            }
            .buttonStyle(.plain)
            if open {
                Text(text).font(AppFont.bodyMedium).foregroundStyle(Palette.onSurface)
                    .padding(.horizontal, 14).padding(.bottom, 14)
            }
        }
        .background(Palette.surfaceHigh, in: RoundedRectangle(cornerRadius: Radius.row))
    }
}
