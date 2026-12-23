import Combine
import SwiftUI
import Foundation

/// Où en est la télé que pilote le PC relié : [active] faux quand elle ne lit plus rien.
struct PcCastStatus {
    let active: Bool
    let playing: Bool
    let position: Double
    let duration: Double
    let live: Bool
    /// 0 à 100, -1 si inconnu.
    let volume: Int
}

/// La télé pilotée en commun avec le PC relié (« /v1/cast »), comme `PcRemote.kt` et `PcAnnounce.kt` d'Android.
///
/// - Ce que le PC passe sur une télé (lancé depuis son programme) arrive dans l'écran de lecture du téléphone, qui le
///   pilote par le PC ; quand le téléphone lit déjà quelque chose, le bandeau propose « Rejoindre la lecture ». Le PC ne
///   donne jamais l'adresse de la vidéo ; pour une de ses vidéos ou un partage du réseau, il donne sa clé commune : le
///   téléphone sait alors la lire lui-même (« Regarder sur le téléphone »).
/// - Le dernier qui lance gagne. Ce que le téléphone passe lui-même sur une télé est annoncé aux PC reliés (« PUT
///   /v1/cast ») : au moment où il prend la télé, puis à chaque changement et toutes les 30 s (le PC oublie après 90 s).
@MainActor
final class PcCast {
    static let shared = PcCast()

    private var ticks: [String: AsyncStream<Void>.Continuation] = [:]
    /// Télé (adresse, nom) où chaque PC passe une vidéo, d'après son dernier « /v1/cast ».
    private var hosts: [String: (host: String, tv: String)] = [:]
    /// Dernière lecture vue de chaque PC ; vide : rien sur la télé ; absente : pas encore relu.
    private var seen: [String: String] = [:]
    /// PC qui ont refusé l'annonce (programme d'avant) : plus rien ne leur est annoncé jusqu'au redémarrage de l'appli.
    private var old: Set<String> = []

    /// Le PC a prévenu (« cast_changed ») : relire ce qui passe.
    func changed(_ id: String) { ticks[id]?.yield() }

    /// Pendant la liaison avec le PC [id] : ce qu'il passe sur une télé, relu à la liaison, à chaque changement annoncé et
    /// quand la lecture du téléphone commence ou s'arrête ; et l'annonce de celle du téléphone.
    func run(_ id: String) async {
        let (stream, tick) = AsyncStream.makeStream(of: Void.self, bufferingPolicy: .bufferingNewest(1))
        ticks[id] = tick
        let announce = Task { @MainActor [weak self] in await self?.announce(id) }
        let watch = CastController.shared?.$active.removeDuplicates().dropFirst().sink { _ in tick.yield() }
        defer {
            announce.cancel()
            watch?.cancel()
            tick.finish()
            ticks[id] = nil
            hosts[id] = nil
            seen[id] = nil
            CastController.shared?.dropOffer(pc: id)
        }
        tick.yield()
        for await _ in stream {
            if Task.isCancelled { return }
            let o: [String: Any]
            do { o = try await PcLink.shared.ask(id, "GET", "/v1/cast", timeout: 8) } catch let e as PcError {
                if e.code == "introuvable" { return } // programme du PC d'avant la télé pilotée
                continue
            } catch { continue }
            guard let cast = CastController.shared else { continue }
            let state = o["state"] as? String ?? ""
            if (o["playing"] as? Bool) != true || state == "failed" {
                hosts[id] = nil
                seen[id] = ""
                cast.dropOffer(pc: id) // plus rien sur la télé : plus de bandeau
                continue
            }
            let tvName = o["tv"] as? String ?? ""
            let host = o["host"] as? String ?? ""
            let key = o["key"] as? String ?? ""
            let url = key.hasPrefix("pc:") || key.hasPrefix("smb:") ? PcLink.shared.localUrl(key, pc: id) : nil
            let title = o["title"] as? String ?? ""
            var m = MediaItem(url: url ?? CastController.pcCastScheme + id, title: title)
            if let p = o["poster"] as? String, p.hasPrefix("http") { m.image = p }
            m.startAt = PcCast.number(o["pos"]) ?? 0
            hosts[id] = (host, tvName)
            // Ce qui distingue une lecture d'une autre : sa télé et son début (programme d'avant « since » : son titre).
            let since = (o["since"] as? NSNumber)?.int64Value ?? 0
            let offerId = "\(id)|\(tvName)|" + (since > 0 ? String(since) : title)
            let before = seen.updateValue(offerId, forKey: id)
            // Une lecture nouvelle du PC sur la télé de ce téléphone (pas celle qu'il y avait à la liaison) : le PC l'a
            // reprise ; ce téléphone la lâche, sans rien lui envoyer.
            if let before, before != offerId { cast.takenBack(host: host, tv: tvName) }
            let shown = tvName.isEmpty ? (PcLink.shared.saved(id)?.name ?? "") : tvName
            cast.showRemote(pc: id, tv: shown, media: m, handOff: url != nil,
                            offer: PcOffer(pc: id, id: offerId, tv: tvName, media: m, handOff: url != nil))
        }
    }

    /// L'état donné par le PC. Il relève la télé toutes les 2 s : en lecture, la place avance du temps écoulé depuis
    /// (5 s au plus, les horloges du PC et du téléphone peuvent différer).
    nonisolated static func status(_ o: [String: Any], now: Int64) -> PcCastStatus {
        let state = o["state"] as? String ?? ""
        let playing = state == "playing"
        var pos = number(o["pos"]) ?? 0
        if playing { pos += Double(max(0, min(5000, now - ((o["at"] as? NSNumber)?.int64Value ?? now)))) / 1000 }
        let dur = number(o["dur"]) ?? 0
        if dur > 0 { pos = min(pos, dur) }
        return PcCastStatus(active: (o["playing"] as? Bool) == true && state != "failed", playing: playing || state == "loading",
                            position: pos, duration: dur, live: (o["live"] as? Bool) == true,
                            volume: (o["volume"] as? NSNumber)?.intValue ?? -1)
    }

    nonisolated static func number(_ v: Any?) -> Double? { (v as? NSNumber)?.doubleValue }

    // MARK: Annonce de ce que passe le téléphone

    /// Ce qui compte pour le PC : une place qui avance d'elle-même ne vaut pas une nouvelle annonce.
    private static func key(_ o: [String: Any]) -> String {
        ["playing", "title", "state", "tv", "host", "live"].map { o[$0].map { "\($0)" } ?? "" }.joined(separator: "|")
            + "|" + String(Int((number(o["dur"]) ?? 0) / 5))
    }

    func send(_ id: String, _ o: [String: Any], timeout: TimeInterval) async {
        if old.contains(id) { return }
        do { _ = try await PcLink.shared.ask(id, "PUT", "/v1/cast", o, timeout: timeout) } catch let e as PcError {
            if e.code == "introuvable" { old.insert(id) }
        } catch {}
    }

    /// À chaque changement (relevé toutes les 2 s), et redite toutes les 30 s pendant une lecture.
    private func announce(_ id: String) async {
        var last: String?
        var sentAt = Date.distantPast
        while !Task.isCancelled {
            if let cast = CastController.shared {
                let o = cast.announcement()
                let k = Self.key(o)
                let playing = (o["playing"] as? Bool) == true
                if k != last || (playing && Date().timeIntervalSince(sentAt) >= 30) {
                    last = k
                    sentAt = Date()
                    await send(id, o, timeout: 8)
                }
            }
            try? await Task.sleep(nanoseconds: 2_000_000_000)
        }
    }

    /// PC reliés joignables en ce moment.
    var reachable: [String] {
        PcLink.shared.status.filter { $0.value == .online || $0.value == .paused }.map(\.key).filter { !old.contains($0) }
    }

    /// Ce téléphone va envoyer une vidéo à [tv] : chaque PC relié joignable l'apprend d'abord (1,5 s au plus, en même
    /// temps), pour lâcher la télé s'il y passait quelque chose.
    func taking(tv: TvTarget, title: String, image: String?, start: Double, live: Bool = false) async {
        let ids = reachable
        if ids.isEmpty { return }
        let o = PcLink.castBody(tv: tv, title: title, image: image, state: "loading", pos: start, dur: 0, live: live)
        await withTaskGroup(of: Void.self) { g in
            g.addTask { try? await Task.sleep(nanoseconds: 1_500_000_000) }
            g.addTask { @MainActor in
                await withTaskGroup(of: Void.self) { h in
                    for id in ids { h.addTask { @MainActor in await PcCast.shared.send(id, o, timeout: 1.5) } }
                }
            }
            _ = await g.next()
            g.cancelAll()
        }
    }
}

extension PcLink {
    /// Où en est la télé du PC [id] ; nil : il ne répond pas.
    func castStatus(_ id: String) async -> PcCastStatus? {
        guard let o = try? await ask(id, "GET", "/v1/cast", timeout: 5) else { return nil }
        return PcCast.status(o, now: Int64(Date().timeIntervalSince1970 * 1000))
    }

    /// « toggle », « seek » (vers [value] secondes), « stop », « volume » (0 à 100) : envoyés au PC, qui pilote sa télé.
    func castControl(_ id: String, _ action: String, _ value: Double = 0) async {
        _ = try? await ask(id, "POST", "/v1/cast/\(action)", ["value": value], timeout: 8)
    }

    /// Voir [PcCast.taking].
    func announceTaking(tv: TvTarget, title: String, image: String?, start: Double, live: Bool = false) async {
        await PcCast.shared.taking(tv: tv, title: title, image: image, start: start, live: live)
    }

    /// La forme de « /v1/cast », pour une lecture de ce téléphone sur [tv].
    nonisolated static func castBody(tv: TvTarget, title: String, image: String?, state: String, pos: Double, dur: Double,
                                     live: Bool) -> [String: Any] {
        var o: [String: Any] = ["playing": true, "title": title, "state": state, "pos": pos, "dur": dur, "live": live,
                                "tv": tv.name, "host": tv.host ?? ""]
        if let image, image.hasPrefix("http") { o["poster"] = image }
        return o
    }

    /// La télé [t] du téléphone est-elle celle que le PC nomme ? À son adresse ; sinon (le PC ne la voit pas à la même,
    /// ou ne la donne pas) à son nom.
    nonisolated static func sameTv(_ t: TvTarget, host: String, name: String) -> Bool {
        (!host.isEmpty && t.host == host) || (!name.isEmpty && t.name.caseInsensitiveCompare(name) == .orderedSame)
    }
}

/// L'ordinateur relié passe une vidéo pendant que le téléphone a la sienne : « Rejoindre la lecture » (comme
/// `PcJoinBanner.kt`), au-dessus de la barre d'onglets ; sur l'écran de lecture, en haut, pour ne pas cacher les commandes.
struct PcJoinBanner: View {
    @EnvironmentObject var cast: CastController
    @EnvironmentObject var nav: Nav

    var body: some View {
        let top = nav.tab == .player
        VStack {
            if !top { Spacer(minLength: 0) }
            if let o = cast.offer { card(o).transition(.move(edge: top ? .top : .bottom).combined(with: .opacity)) }
            if top { Spacer(minLength: 0) }
        }
        .padding(.horizontal, 12)
        .padding(.top, top ? 64 : 0)
        .padding(.bottom, top ? 0 : (cast.onPhone ? 184 : 100))
        .animation(.easeInOut(duration: 0.25), value: cast.offer)
    }

    private func card(_ o: PcOffer) -> some View {
        VStack(spacing: 10) {
            HStack(spacing: 12) {
                if o.media.image != nil {
                    RemoteImage(url: o.media.image).frame(width: 40, height: 60).clipShape(RoundedRectangle(cornerRadius: 6))
                } else {
                    Image(systemName: "desktopcomputer").font(.system(size: 22)).foregroundStyle(Palette.amber)
                        .frame(width: 40, height: 40)
                }
                VStack(alignment: .leading, spacing: 2) {
                    Text(o.tv.isEmpty ? tr("pc_join_any") : tr("pc_join_on", o.tv))
                        .font(AppFont.labelMedium).foregroundStyle(Palette.muted).lineLimit(1)
                    Text(o.media.title).font(AppFont.titleSmall).foregroundStyle(Palette.onSurface).lineLimit(2)
                }
                .frame(maxWidth: .infinity, alignment: .leading)
                Button { cast.dismissOffer() } label: {
                    Image(systemName: "xmark").font(.system(size: 16, weight: .semibold)).foregroundStyle(Palette.muted)
                        .frame(width: 40, height: 40)
                }
                .accessibilityLabel(tr("action_close"))
            }
            Button {
                cast.joinOffer()
                nav.tab = .player
            } label: {
                Text(tr("pc_join_do")).font(AppFont.labelLarge).foregroundStyle(Palette.onPrimary)
                    .frame(maxWidth: .infinity).padding(.vertical, 12)
                    .background(Palette.amber, in: Capsule())
            }
        }
        .padding(12)
        .background(Palette.surfaceHighest, in: RoundedRectangle(cornerRadius: Radius.card))
        .shadow(color: .black.opacity(0.3), radius: 8, y: 4)
        .accessibilityElement(children: .contain)
    }
}
