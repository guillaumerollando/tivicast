import Combine
import Foundation
import Network
import SwiftUI

/// Quels appareils de la vidéothèque (NAS, ordinateurs) répondent en ce moment (`lan/Presence.kt`). Les films d'un
/// appareil éteint, ou resté à la maison, ne sont pas montrés : on ne pourrait pas les lire. Rien n'est oublié
/// (`Videotheque` garde tout) : ils reviennent dès que l'appareil répond.
///
/// On ne demande rien quand l'appli n'est pas à l'écran.
@MainActor
final class Presence: ObservableObject {
    static let shared = Presence()

    private static let store = "presence_away"

    /// Les appareils absents (`key`). Retenu d'un lancement à l'autre : à l'hôtel, rien n'apparaît pour disparaître ensuite.
    @Published private(set) var away: Set<String>

    private var loop: Task<Void, Never>?
    private var pcs: Task<Void, Never>?
    private var monitor: NWPathMonitor?
    private var home = true
    private var bag = Set<AnyCancellable>()

    init() {
        let kept = UserDefaults.standard.stringArray(forKey: Self.store) ?? []
        away = Demo.on ? [] : Set(kept)
    }

    nonisolated static func key(_ kind: LanDevice.Kind, _ host: String) -> String { kind.rawValue + ":" + host }
    private nonisolated static func deviceKey(_ r: Videotheque.Root) -> String { key(r.kind, r.host) }

    /// Cette vidéo de la vidéothèque vient d'un appareil absent.
    func hides(root: String) -> Bool { !away.isEmpty && away.contains { root.hasPrefix($0 + ":") } }

    /// Les tuiles qu'on peut lire maintenant.
    func here(_ tiles: [Videotheque.Tile]) -> [Videotheque.Tile] {
        guard !away.isEmpty else { return tiles }
        return tiles.filter { t in !(t.first.map { hides(root: $0.root) } ?? false) }
    }

    /// Cette vidéo (historique, « Reprendre ») vient d'un appareil absent.
    func hides(url: String) -> Bool {
        guard !away.isEmpty else { return false }
        if let pc = PcLink.parse(url) { return away.contains(Self.key(.pc, pc.pc)) }
        guard let host = URLComponents(string: url)?.host else { return false }
        return away.contains(Self.key(url.hasPrefix("smb://") ? .share : .mediaServer, host))
    }

    /// Les noms des appareils absents dont des films sont cachés, pour le dire sur l'accueil.
    var missing: [String] {
        guard !away.isEmpty else { return [] }
        let filled = Set(Videotheque.shared.items.map(\.root))
        var out: [String] = []
        for r in Videotheque.shared.roots where r.on && away.contains(Self.deviceKey(r)) && filled.contains(r.key) {
            if !out.contains(r.deviceName) { out.append(r.deviceName) }
        }
        return out
    }

    private func set(_ k: String, _ off: Bool) {
        guard away.contains(k) != off else { return }
        if off { away.insert(k) } else { away.remove(k) }
        UserDefaults.standard.set(away.sorted(), forKey: Self.store)
    }

    // MARK: Suivi, appli à l'écran

    func live(_ on: Bool) {
        if !on {
            loop?.cancel(); loop = nil
            pcs?.cancel(); pcs = nil
            monitor?.cancel(); monitor = nil
            bag.removeAll()
            return
        }
        // Captures d'écran : le faux NAS répond toujours.
        guard monitor == nil, !Demo.on else { return }
        let m = NWPathMonitor()
        m.pathUpdateHandler = { path in
            // Un réseau où un appareil de la maison peut être joint : Wi-Fi, câble, ou VPN vers chez soi. Pas la 4G seule.
            let ok = path.usesInterfaceType(.wifi) || path.usesInterfaceType(.wiredEthernet) || path.usesInterfaceType(.other)
            Task { @MainActor in Presence.shared.network(ok) }
        }
        monitor = m
        m.start(queue: .main)
        Videotheque.shared.$roots.map { $0.filter(\.on).map(\.key) }.removeDuplicates().dropFirst()
            .sink { _ in Task { @MainActor in Presence.shared.wake() } }
            .store(in: &bag)
        PcLink.shared.$status.removeDuplicates()
            .sink { s in Task { @MainActor in Presence.shared.follow(s) } }
            .store(in: &bag)
        wake()
    }

    private func network(_ ok: Bool) {
        guard monitor != nil else { return }
        home = ok
        wake()
    }

    /// Refait le contrôle tout de suite (plusieurs annonces du réseau d'affilée : un seul), puis de temps en temps ; un
    /// appareil absent est guetté de près.
    private func wake() {
        guard monitor != nil else { return }
        loop?.cancel()
        loop = Task {
            try? await Task.sleep(nanoseconds: 500_000_000)
            while !Task.isCancelled {
                let waiting = await check()
                try? await Task.sleep(nanoseconds: waiting ? 20_000_000_000 : 300_000_000_000)
            }
        }
    }

    /// Les ordinateurs reliés : leur liaison dit tout de suite s'ils sont là.
    private func follow(_ status: [String: PcLink.Status]) {
        for (id, s) in status where s == .online { set(Self.key(.pc, id), false) }
        pcs?.cancel()
        let off = status.filter { $0.value == .offline || $0.value == .paused || $0.value == .removed }.map(\.key)
        guard !off.isEmpty else { return }
        pcs = Task {
            // Une coupure d'un instant ne vide pas l'accueil.
            if home { try? await Task.sleep(nanoseconds: 4_000_000_000) }
            if Task.isCancelled { return }
            for id in off { set(Self.key(.pc, id), true) }
        }
    }

    /// Demande aux NAS s'ils sont là. Vrai s'il en manque un.
    private func check() async -> Bool {
        let roots = Videotheque.shared.roots
        let all = Set(roots.map { Self.deviceKey($0) })
        // Un appareil retiré de la vidéothèque n'a plus à être retenu comme absent.
        for k in away where !all.contains(k) { set(k, false) }
        var seen = Set<String>()
        let ask = roots.filter { $0.on && seen.insert(Self.deviceKey($0)).inserted }
        guard home else {
            for r in ask { set(Self.deviceKey(r), true) }
            return false  // un réseau qui revient réveille
        }
        let answers: [(String, Bool)] = await withTaskGroup(of: (String, Bool).self) { g in
            for r in ask where r.kind != .pc {
                let k = Self.deviceKey(r)
                g.addTask {
                    if await Self.answers(r) { return (k, true) }
                    try? await Task.sleep(nanoseconds: 2_000_000_000)
                    if Task.isCancelled { return (k, true) }
                    return (k, await Self.answers(r))
                }
            }
            var out: [(String, Bool)] = []
            for await a in g { out.append(a) }
            return out
        }
        if Task.isCancelled { return false }
        for (k, ok) in answers { set(k, !ok) }
        return answers.contains { !$0.1 }
    }

    /// Une vraie demande à l'appareil : ailleurs, une autre machine peut avoir la même adresse.
    private nonisolated static func answers(_ r: Videotheque.Root) async -> Bool {
        await withTaskGroup(of: Bool.self) { g in
            g.addTask { await probe(r) }
            g.addTask {
                try? await Task.sleep(nanoseconds: 12_000_000_000)
                return false
            }
            let first = await g.next() ?? false
            g.cancelAll()
            return first
        }
    }

    private nonisolated static func probe(_ r: Videotheque.Root) async -> Bool {
        let d = r.device()
        if r.kind == .mediaServer { return (try? await LanDlna.resolve(d)) != nil }
        let host = r.host
        let port = r.port > 0 ? r.port : 445
        let open = await Task.detached { Lan.portOpen(host, port, timeoutMs: 3000) }.value
        guard open else { return false }
        if r.ref.isEmpty { return true }
        return (try? await LanSmb.list(d, r.ref)) != nil
    }
}

/// « NAS du salon ne répond pas » : en tête de l'accueil, quand ses films sont cachés. Un toucher ouvre les sources (pas
/// pour un profil enfant : la ligne reste, sans les ouvrir).
struct AwayNote: View {
    let names: [String]
    let kid: Bool

    var body: some View {
        Button { Nav.shared.showSources = true } label: {
            HStack(spacing: 10) {
                Image(systemName: "icloud.slash").font(.system(size: 16))
                Text(tr("home_away", names.joined(separator: ", "))).font(AppFont.bodyMedium)
                    .multilineTextAlignment(.leading)
                    .frame(maxWidth: .infinity, alignment: .leading)
            }
            .foregroundStyle(Palette.muted)
            .padding(.vertical, 6)
        }
        .buttonStyle(.plain)
        .disabled(kid)
        .padding(.horizontal, Metrics.edge)
    }
}
