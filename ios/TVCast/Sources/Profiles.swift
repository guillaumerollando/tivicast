import Foundation
import SwiftUI

/// Les profils de la famille (`data/Profiles.kt`) : chacun son « Reprendre » et ses « vu ». Un profil enfant ne montre
/// que ce qui est de son âge (âge conseillé de TMDB ; inconnu : caché, sauf s'il l'a permis).
/// Discret : sans profil ajouté, rien ne change (le profil de départ, sans nom, garde les données d'avant).
@MainActor
final class Profiles: ObservableObject {
    static let shared = Profiles()

    struct Profile: Codable, Hashable, Identifiable {
        var id: String
        var name: String
        /// Profil enfant : âge conseillé maximal (6, 10, 12, 16) ; nil : adulte.
        var maxAge: Int?
        var color: UInt32 = 0xFFB74D
        var gone = false
        /// Profil enfant : montrer aussi ce dont l'âge est inconnu (vidéos perso, fichiers non reconnus).
        var showUnknown = false
        /// Dernier changement (millisecondes ; nil : d'avant la date), pour garder le plus récent avec un PC relié.
        var at: Int64?
        var kid: Bool { maxAge != nil }
    }

    static func now() -> Int64 { Int64(Date().timeIntervalSince1970 * 1000) }

    /// Le profil de départ : ses données gardent les clés d'avant les profils.
    static let main = ""
    /// Âges proposés pour un profil enfant.
    static let ages = [6, 10, 12, 16]

    private let d = UserDefaults.standard
    /// Profils ajoutés (le profil de départ n'y est pas) ; vide : pas de profils.
    @Published private(set) var all: [Profile] = []
    @Published private(set) var current: String = Profiles.main
    /// Le profil de départ : nom vide (« Principal »), couleur 0 (celle de l'appli), adulte, tant qu'on ne le change pas
    /// (ici ou sur un PC relié).
    @Published private(set) var mainProfile = Profile(id: Profiles.main, name: "", maxAge: nil, color: 0)
    private var listeners: [() -> Void] = []

    init() {
        all = raw().filter { !$0.gone }
        if let data = d.data(forKey: "profile_main"), let m = try? JSONDecoder().decode(Profile.self, from: data) { mainProfile = m }
        let c = d.string(forKey: "profile_current") ?? Self.main
        current = c == Self.main || all.contains { $0.id == c } ? c : Self.main
    }

    /// Appelé au changement de profil (historique, « vu »…) pour relire ses données.
    func onSwitch(_ f: @escaping () -> Void) { listeners.append(f) }

    /// Le profil choisi (nil : celui de départ tel qu'à l'origine).
    func profile() -> Profile? { current == Self.main ? mainShown : all.first { $0.id == current } }
    /// Le profil de départ s'il a été changé (nom, couleur, enfant) ; nil : tel qu'à l'origine.
    var mainShown: Profile? {
        let m = mainProfile
        return m.name.isEmpty && m.color == 0 && m.maxAge == nil ? nil : m
    }

    /// Le nom d'un profil, celui de départ compris (vide : « Principal »).
    func nameOf(_ id: String) -> String {
        let n = id == Self.main ? mainProfile.name : all.first { $0.id == id }?.name ?? ""
        return n.isEmpty ? tr("profile_main") : n
    }
    var kid: Bool { profile()?.kid == true }
    var maxAge: Int? { profile()?.maxAge }

    /// Clé d'une donnée propre au profil choisi (« history » → « history:k3f… »).
    func key(_ base: String) -> String { current == Self.main ? base : "\(base):\(current)" }

    /// Même chose, lisible hors du fil principal.
    nonisolated static func keyNow(_ base: String) -> String {
        let c = UserDefaults.standard.string(forKey: "profile_current") ?? ""
        return c.isEmpty ? base : "\(base):\(c)"
    }

    /// Ce qui peut être montré : tout pour un adulte ; pour un enfant, l'âge connu et pas au-dessus, et l'inconnu
    /// seulement s'il l'a permis.
    func allows(_ age: Int?) -> Bool {
        guard let p = profile(), let m = p.maxAge else { return true }
        guard let age, age >= 0 else { return p.showUnknown }
        return age <= m
    }

    func switchTo(_ id: String) {
        guard id != current, id == Self.main || all.contains(where: { $0.id == id }) else { return }
        current = id
        d.set(id, forKey: "profile_current")
        listeners.forEach { $0() }
    }

    @discardableResult
    func add(name: String, maxAge: Int?, showUnknown: Bool = false) -> Profile {
        let colors: [UInt32] = [0x4FC3F7, 0x81C784, 0xF06292, 0xBA68C8, 0xFFD54F, 0x4DB6AC]
        let p = Profile(id: String(UUID().uuidString.lowercased().prefix(8)), name: String(name.trimmingCharacters(in: .whitespaces).prefix(30)),
                        maxAge: maxAge, color: colors[all.count % colors.count], showUnknown: showUnknown && maxAge != nil, at: Self.now())
        save(raw() + [p])
        return p
    }

    /// Modifie un profil ; le profil de départ aussi (son nom peut rester vide : « Principal ») ; il ne se supprime pas.
    func edit(_ id: String, name: String, maxAge: Int?, showUnknown: Bool = false) {
        if id == Self.main {
            var m = mainProfile
            m.name = String(name.trimmingCharacters(in: .whitespaces).prefix(30))
            m.maxAge = maxAge
            m.showUnknown = showUnknown && maxAge != nil
            m.at = Self.now()
            saveMain(m)
            return
        }
        save(raw().map { p in
            guard p.id == id else { return p }
            var x = p
            x.name = String(name.trimmingCharacters(in: .whitespaces).prefix(30))
            x.maxAge = maxAge
            x.showUnknown = showUnknown && maxAge != nil
            x.at = Self.now()
            return x
        })
    }

    /// Supprime un profil (ses « vu » et son historique partent avec lui).
    func remove(_ id: String) {
        if current == id { switchTo(Self.main) }
        save(raw().map { p in var x = p; if x.id == id { x.gone = true; x.at = Self.now() }; return x })
        for base in ["lan_watched", "history"] { d.removeObject(forKey: "\(base):\(id)") }
    }

    private func raw() -> [Profile] {
        d.data(forKey: "profiles").flatMap { try? JSONDecoder().decode([Profile].self, from: $0) } ?? []
    }

    private func save(_ list: [Profile]) {
        if let data = try? JSONEncoder().encode(list) { d.set(data, forKey: "profiles") }
        all = list.filter { !$0.gone }
    }

    private func saveMain(_ m: Profile) {
        var x = m
        x.id = Self.main
        x.gone = false
        if let data = try? JSONEncoder().encode(x) { d.set(data, forKey: "profile_main") }
        mainProfile = x
    }

    // MARK: En commun avec un PC relié (`/v1/profiles`, comme `Profiles.kt` d'Android)

    /// Un profil au format du PC : âge -1 pour un adulte, couleur ARGB.
    private static func json(_ p: Profile, main: Bool = false) -> [String: Any] {
        var o: [String: Any] = ["name": p.name, "age": p.maxAge ?? -1, "color": p.color == 0 ? 0 : Int64(0xFF00_0000) | Int64(p.color & 0xFFFFFF),
                                "unknown": p.showUnknown, "at": p.at ?? 0]
        if !main { o["id"] = p.id; o["gone"] = p.gone }
        return o
    }

    private static func decode(_ o: [String: Any], main: Bool = false) -> Profile? {
        let id = main ? Self.main : (o["id"] as? String ?? "")
        guard main || !id.isEmpty else { return nil }
        let age = (o["age"] as? NSNumber)?.intValue ?? -1
        let color = UInt32(truncatingIfNeeded: (o["color"] as? NSNumber)?.int64Value ?? 0) & 0xFFFFFF
        return Profile(id: id, name: String((o["name"] as? String ?? "").trimmingCharacters(in: .whitespaces).prefix(30)),
                       maxAge: age >= 0 ? age : nil, color: main ? color : (color == 0 ? 0xFFB74D : color),
                       gone: !main && (o["gone"] as? Bool) == true, showUnknown: age >= 0 && (o["unknown"] as? Bool) == true,
                       at: (o["at"] as? NSNumber)?.int64Value ?? 0)
    }

    /// Toute la liste (supprimés compris), pour le PC.
    func listJson() -> [[String: Any]] { raw().map { Self.json($0) } }
    func mainJson() -> [String: Any] { Self.json(mainProfile, main: true) }

    /// Les profils créés, changés ou supprimés sur le PC rejoignent la liste : un supprimé l'est partout ; sinon le
    /// changement le plus récent gagne (à égalité, celui du PC).
    func mergeFrom(_ list: [[String: Any]]) {
        var out: [Profile] = raw()
        for p in list.compactMap({ Self.decode($0) }) {
            guard let i = out.firstIndex(where: { $0.id == p.id }) else { out.append(p); continue }
            let o = out[i]
            if p.gone || o.gone { out[i].gone = true; out[i].at = max(o.at ?? 0, p.at ?? 0) }
            else if (p.at ?? 0) >= (o.at ?? 0) { out[i] = p }
        }
        if out != raw() { save(out) }
        if current != Self.main && !all.contains(where: { $0.id == current }) { switchTo(Self.main) }
    }

    /// Le profil de départ venu du PC : pris s'il a changé plus récemment qu'ici.
    func mainFrom(_ o: [String: Any]) {
        guard let p = Self.decode(o, main: true), (p.at ?? 0) > (mainProfile.at ?? 0) else { return }
        saveMain(p)
    }

    /// Âge conseillé d'une classification, quel que soit le pays : « 12 », « -12 », « FSK 16 », « PG-13 », « TV-14 »,
    /// « TP », « U », « G » (0), « PG » (7), « R », « TV-MA » (17)… nil : inconnu.
    nonisolated static func ageOf(_ cert: String?) -> Int? {
        guard let c = cert?.trimmingCharacters(in: .whitespaces).uppercased(), !c.isEmpty else { return nil }
        if ["NR", "NOT RATED", "UNRATED", "E", "EXEMPT"].contains(c) { return nil }
        if ["TP", "U", "G", "TV-G", "TV-Y", "AL", "T", "L", "ATP", "TOUS PUBLICS", "A", "ALL", "BTL", "S", "K-3"].contains(c) { return 0 }
        if ["PG", "TV-PG", "TV-Y7", "TV-Y7-FV", "UC", "M"].contains(c) { return 7 }
        if ["R", "TV-MA", "NC-17", "MA15+"].contains(c) { return 17 }
        if ["X", "XXX", "R18+", "R21"].contains(c) { return 18 }
        guard let m = LanRx("(\\d{1,2})").first(c), let n = Int(LanRx.group(m, 1, in: c) ?? ""), (0...21).contains(n) else { return nil }
        return n
    }
}
